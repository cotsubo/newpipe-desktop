package npd;

import com.grack.nanojson.JsonObject;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.feed.FeedInfo;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Refreshes "What's New" the way NewPipe's fast feed mode does: one small YouTube feed
 * request per subscribed channel, several at a time.
 */
final class FeedUpdater {
    private static final int PARALLEL = 6;

    private final Db db;
    private volatile boolean running;
    private volatile boolean cancel;
    private final AtomicInteger done = new AtomicInteger();
    private final AtomicInteger failed = new AtomicInteger();
    private volatile int total;
    private volatile long finishedAt;
    private volatile String lastError;
    private Thread worker;

    FeedUpdater(final Db db) {
        this.db = db;
    }

    synchronized boolean start(final Long groupId) {
        return start(groupId, false);
    }

    /** Fetch only channels never fetched yet (just subscribed to, for example from the phone). */
    synchronized boolean startNew() {
        return start(null, true);
    }

    private synchronized boolean start(final Long groupId, final boolean onlyNew) {
        if (running) {
            return false;
        }
        running = true;
        cancel = false;
        done.set(0);
        failed.set(0);
        total = 0;
        lastError = null;
        worker = new Thread(() -> run(groupId, onlyNew), "feed-refresh");
        worker.setDaemon(true);
        worker.start();
        return true;
    }

    /** Stop a refresh in progress and wait for it (before an import swaps the library). */
    void cancelAndWait() {
        final Thread t;
        synchronized (this) {
            cancel = true;
            t = worker;
        }
        if (t != null) {
            try {
                t.join(30000);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    JsonObject status() {
        final JsonObject o = new JsonObject();
        o.put("running", running);
        o.put("done", done.get());
        o.put("failed", failed.get());
        o.put("total", total);
        o.put("finishedAt", finishedAt);
        o.put("lastError", lastError);
        try {
            o.put("lastUpdated", db.lastFeedUpdate());
        } catch (final Exception e) {
            o.put("lastUpdated", 0);
        }
        return o;
    }

    private void run(final Long groupId, final boolean onlyNew) {
        final ExecutorService pool = Executors.newFixedThreadPool(PARALLEL, r -> {
            final Thread t = new Thread(r, "feed-fetch");
            t.setDaemon(true);
            return t;
        });
        try {
            List<Map<String, Object>> subs = db.subscriptions();
            if (groupId != null) {
                final List<Long> members = new ArrayList<>();
                for (final Map<String, Object> g : db.feedGroups()) {
                    if (Db.asLong(g.get("uid")) == groupId) {
                        @SuppressWarnings("unchecked") final List<Long> ids = (List<Long>) g.get("subscriptions");
                        members.addAll(ids);
                    }
                }
                subs = subs.stream().filter(s -> members.contains(Db.asLong(s.get("uid")))).toList();
            }
            if (onlyNew) {
                subs = subs.stream().filter(s -> s.get("last_updated") == null).toList();
            }
            total = subs.size();
            for (final Map<String, Object> s : subs) {
                pool.submit(() -> fetchOne(s));
            }
            pool.shutdown();
            while (!pool.awaitTermination(500, TimeUnit.MILLISECONDS)) {
                if (cancel) {
                    pool.shutdownNow();
                }
            }
            if (!cancel) {
                db.pruneFeed();
            }
        } catch (final Exception e) {
            lastError = e.getMessage();
            System.err.println("feed refresh failed: " + e);
        } finally {
            pool.shutdownNow();
            finishedAt = System.currentTimeMillis();
            synchronized (this) {
                running = false;
                worker = null;
            }
        }
    }

    private void fetchOne(final Map<String, Object> sub) {
        if (cancel) {
            return;
        }
        final String url = (String) sub.get("url");
        try {
            final FeedInfo info = FeedInfo.getInfo(ServiceList.YouTube, url);
            final List<Db.StreamRow> rows = new ArrayList<>();
            for (final StreamInfoItem item : info.getRelatedItems()) {
                rows.add(Items.fromItem(item));
            }
            if (!cancel) {
                db.addFeedItems(Db.asLong(sub.get("uid")), rows);
            }
        } catch (final Exception e) {
            failed.incrementAndGet();
            lastError = sub.get("name") + ": " + e.getMessage();
        } finally {
            done.incrementAndGet();
        }
    }
}
