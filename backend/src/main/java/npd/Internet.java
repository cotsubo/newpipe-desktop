package npd;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Whether the internet can be reached. A Mac on a home network whose line is down is still "on
 * Wi-Fi", so this asks two sites the app uses anyway; an answer from either will do (YouTube
 * alone being down is not the internet being out). Asked only when something suggests an outage
 * (a request failed, the app just opened) and while one lasts, never all the time.
 */
final class Internet {
    /** Looking up a name can hang much longer than connecting when the line is down. */
    private static final int LIMIT_MS = 5000;
    private static final long FRESH_MS = 4000;

    // -Dnpd.internetCheck=url,url: tests only, to play an outage
    private static final String[] ASK = System.getProperty("npd.internetCheck",
            "https://www.youtube.com/generate_204,https://github.com/robots.txt").split(",");

    private static final ExecutorService POOL = Executors.newCachedThreadPool(r -> {
        final Thread t = new Thread(r, "internet-check");
        t.setDaemon(true);
        return t;
    });

    private volatile boolean out;
    private long checkedAt;

    /** What the last check found (true before the first one). */
    boolean wasUp() {
        return !out;
    }

    /** Checks now (or uses an answer a few seconds old). Up to five seconds. */
    synchronized boolean up() {
        if (System.currentTimeMillis() - checkedAt < FRESH_MS) {
            return !out;
        }
        final CompletionService<Boolean> answers = new ExecutorCompletionService<>(POOL);
        final List<Future<Boolean>> asked = new ArrayList<>();
        for (final String url : ASK) {
            asked.add(answers.submit(() -> answers(url)));
        }
        boolean up = false;
        final long until = System.currentTimeMillis() + LIMIT_MS;
        try {
            for (int i = 0; i < asked.size() && !up; i++) {
                final Future<Boolean> f = answers.poll(Math.max(0, until - System.currentTimeMillis()),
                        TimeUnit.MILLISECONDS);
                if (f == null) {
                    break;
                }
                try {
                    up = f.get();
                } catch (final ExecutionException e) {
                    // no answer from that one
                }
            }
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        for (final Future<Boolean> f : asked) {
            f.cancel(true);
        }
        out = !up;
        checkedAt = System.currentTimeMillis();
        return up;
    }

    private static boolean answers(final String url) throws IOException {
        final HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(LIMIT_MS);
            c.setReadTimeout(LIMIT_MS);
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setRequestProperty("User-Agent", HttpDownloader.USER_AGENT);
            c.setRequestProperty("Connection", "close");    // a new connection every time
            return c.getResponseCode() > 0;
        } finally {
            c.disconnect();
        }
    }
}
