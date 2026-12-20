package org.schabi.newpipe.torrents;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Search jobs: one item or a whole list, searched across every source that is on; with
 * "save the best match automatically" each item's best result is saved by itself. Torrent
 * Finder's engine.py (sending to qBittorrent became saving to Home Media).
 */
public final class Finder {
    private static final Pattern SPACES = Pattern.compile("\\s+");

    private Finder() {
    }

    /** One source's problem with one search. */
    public static final class SourceError {
        public final String source;
        public final String error;

        SourceError(final String source, final String error) {
            this.source = source;
            this.error = error;
        }
    }

    /** Saving a result, as the app does it (to Home Media). Returns what to tell you. */
    public interface Saver {
        String save(TorrentResult result, String item) throws Exception;
    }

    /** What was saved before: item words and info hashes. */
    public interface History {
        boolean itemDoneBefore(String item);

        Set<String> infohashes();
    }

    public interface Listener {
        /** An item started, finished or changed (on a background thread). */
        void changed(Job job, Item item);

        /** Every item is done (on a background thread). */
        void finished(Job job);
    }

    /** One thing to look for, and what was found. */
    public static final class Item {
        public final String query;
        /** waiting, searching, done, cancelled. */
        public volatile String state = "waiting";
        public volatile List<TorrentResult> results = Collections.emptyList();
        public volatile List<SourceError> errors = Collections.emptyList();
        public volatile int hidden;
        /** null, or skipped, none, added, error (automatic saving). */
        public volatile String outcome;
        public volatile String outcomeMessage = "";

        Item(final String query) {
            this.query = query;
        }

        public int eligibleCount() {
            int n = 0;
            for (final TorrentResult r : results) {
                if (r.eligible) {
                    n++;
                }
            }
            return n;
        }
    }

    /** A search of one item or a list. */
    public static final class Job {
        public final List<Item> items;
        public final boolean auto;
        public volatile boolean cancelled;
        /** running, done, cancelled. */
        public volatile String state = "running";
        public volatile String notice = "";
        final AtomicInteger done = new AtomicInteger();

        Job(final List<Item> items, final boolean auto) {
            this.items = items;
            this.auto = auto;
        }

        public int done() {
            return done.get();
        }

        public void cancel() {
            cancelled = true;
        }
    }

    /** The lines of a list: spaces tidied, repeats and empty lines dropped. */
    public static List<String> items(final String text) {
        final Set<String> out = new LinkedHashSet<>();
        for (final String line : (text == null ? "" : text).split("\\r?\\n")) {
            final String q = SPACES.matcher(line).replaceAll(" ").trim();
            if (!q.isEmpty()) {
                out.add(q);
            }
        }
        return new ArrayList<>(out);
    }

    /** Searches one item across the sources that are on (all at once). */
    static void searchItem(final Item it, final List<Sources.Source> sources,
                           final FinderSettings s, final Set<String> savedHashes) {
        final List<Sources.Source> on = new ArrayList<>();
        for (final Sources.Source src : sources) {
            if (src.enabled) {
                on.add(src);
            }
        }
        final List<TorrentResult> results = new ArrayList<>();
        final List<SourceError> errors = new ArrayList<>();
        if (!on.isEmpty()) {
            final ExecutorService pool = Executors.newFixedThreadPool(Math.min(8, on.size()));
            try {
                final List<Future<List<TorrentResult>>> futures = new ArrayList<>();
                for (final Sources.Source src : on) {
                    futures.add(pool.submit(() -> Sources.search(src, it.query, s)));
                }
                for (int i = 0; i < on.size(); i++) {
                    final String name = on.get(i).displayName();
                    try {
                        results.addAll(futures.get(i).get());
                    } catch (final java.util.concurrent.ExecutionException e) {
                        final Throwable c = e.getCause();
                        if (c instanceof Sources.SourceException) {
                            errors.add(new SourceError(name, c.getMessage()));
                        } else {
                            // a site with very odd pages shouldn't end the search
                            errors.add(new SourceError(name, "Unexpected problem: " + c));
                        }
                    } catch (final InterruptedException e) {
                        Thread.currentThread().interrupt();
                        errors.add(new SourceError(name, "Stopped"));
                    }
                }
            } finally {
                pool.shutdownNow();
            }
        }
        final Matching.Ranked ranked = Matching.rank(results, it.query, s);
        for (final TorrentResult r : ranked.results) {
            r.seen = r.infohash != null && savedHashes.contains(r.infohash);
        }
        it.results = ranked.results.size() > 200
                ? new ArrayList<>(ranked.results.subList(0, 200)) : ranked.results;
        it.errors = errors;
        it.hidden = ranked.hidden;
    }

    /** Starts searching (in the background); the listener hears how it goes. */
    public static Job start(final List<String> queries, final boolean auto,
                            final List<Sources.Source> sources, final FinderSettings s,
                            final History history, final Saver saver,
                            final Listener listener) {
        final List<Item> items = new ArrayList<>();
        for (final String q : queries) {
            items.add(new Item(q));
        }
        final Job job = new Job(items, auto);
        boolean anyOn = false;
        for (final Sources.Source src : sources) {
            anyOn |= src.enabled;
        }
        if (!anyOn) {
            job.notice = "Nothing to search: turn on a source first (Sources).";
        }
        Web.setDelay(s.requestDelay);
        final Set<String> saved = history.infohashes();
        final ExecutorService pool = Executors.newFixedThreadPool(3);
        for (final Item it : items) {
            pool.submit(() -> doItem(job, it, sources, s, history, saved, saver, listener));
        }
        pool.shutdown();
        new Thread(() -> {
            try {
                while (!pool.awaitTermination(1, TimeUnit.SECONDS)) {
                    if (job.cancelled) {
                        pool.shutdownNow();
                    }
                }
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            job.state = job.cancelled ? "cancelled" : "done";
            listener.finished(job);
        }, "torrent-finder-job").start();
        return job;
    }

    private static void doItem(final Job job, final Item it, final List<Sources.Source> sources,
                               final FinderSettings s, final History history,
                               final Set<String> saved, final Saver saver,
                               final Listener listener) {
        try {
            if (job.cancelled) {
                it.state = "cancelled";
                return;
            }
            if (job.auto && s.skipDownloaded && history.itemDoneBefore(it.query)) {
                it.outcome = "skipped";
                it.outcomeMessage = "Saved before, skipped";
                it.state = "done";
                return;
            }
            it.state = "searching";
            listener.changed(job, it);
            searchItem(it, sources, s, saved);
            if (job.auto && !job.cancelled) {
                TorrentResult best = null;
                for (final TorrentResult r : it.results) {
                    if (r.eligible && !(s.skipDownloaded && r.seen)) {
                        best = r;
                        break;
                    }
                }
                if (best == null) {
                    it.outcome = "none";
                    it.outcomeMessage = "No result matched well enough";
                } else {
                    try {
                        it.outcomeMessage = saver.save(best, it.query);
                        best.picked = true;
                        best.seen = true;
                        it.outcome = "added";
                    } catch (final Exception e) {
                        it.outcome = "error";
                        it.outcomeMessage = String.valueOf(e.getMessage());
                    }
                }
            }
            it.state = job.cancelled && it.results.isEmpty() ? "cancelled" : "done";
        } catch (final RuntimeException e) {
            it.state = "done";
            final List<SourceError> errs = new ArrayList<>(it.errors);
            errs.add(new SourceError("Find torrents", String.valueOf(e)));
            it.errors = errs;
        } finally {
            job.done.incrementAndGet();
            listener.changed(job, it);
        }
    }
}
