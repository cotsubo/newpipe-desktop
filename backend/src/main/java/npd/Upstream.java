package npd;

import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonWriter;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Watches the official NewPipe projects for new releases: NewPipe Extractor (the engine inside
 * this app) and NewPipe (what NewPipe Sync on the phone is built on). This app can't take those
 * in by itself, so the window says to ask Claude to merge them.
 */
final class Upstream {
    /** The NewPipe Extractor this app is built with (backend/build.gradle.kts). */
    static final String EXTRACTOR = "v0.27.1";
    /** The NewPipe release NewPipe Sync is built on (android/upstream.properties). */
    static final String NEWPIPE = "v0.29.3";

    private static final String API = "https://api.github.com/repos/TeamNewPipe/";
    private static final long EVERY_MS = 12 * 3600_000L;

    private final Path file;
    private JsonObject state;
    private ScheduledExecutorService timer;

    Upstream(final Path dataDir) {
        this.file = dataDir.resolve("upstream.json");
        JsonObject s;
        try {
            s = Files.exists(file) ? JsonParser.object().from(Files.readString(file)) : new JsonObject();
        } catch (final Exception e) {
            s = new JsonObject();
        }
        state = s;
    }

    /** Checks a minute after start, then twice a day. */
    synchronized void start() {
        if (timer != null) {
            return;
        }
        timer = Executors.newSingleThreadScheduledExecutor(r -> {
            final Thread t = new Thread(r, "upstream-check");
            t.setDaemon(true);
            return t;
        });
        timer.scheduleWithFixedDelay(() -> {
            if (System.currentTimeMillis() - state().getLong("checked", 0) > EVERY_MS - 60_000) {
                check();
            }
        }, 1, 60, TimeUnit.MINUTES);
    }

    synchronized void stop() {
        if (timer != null) {
            timer.shutdownNow();
            timer = null;
        }
    }

    private synchronized JsonObject state() {
        return state;
    }

    /** Asks GitHub now. Returns the status, with "error" set if GitHub could not be asked. */
    JsonObject check() {
        final JsonObject extractor;
        final JsonObject newpipe;
        try {
            extractor = latest("NewPipeExtractor");
            newpipe = latest("NewPipe");
        } catch (final Exception e) {
            final JsonObject st = status();
            st.put("error", "Could not ask GitHub: " + e.getMessage());
            return st;
        }
        synchronized (this) {
            state.put("checked", System.currentTimeMillis());
            state.put("extractor", extractor);
            state.put("newpipe", newpipe);
            save();
        }
        return status();
    }

    private static JsonObject latest(final String repo) throws Exception {
        final HttpRequest req = HttpRequest.newBuilder(URI.create(API + repo + "/releases/latest"))
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "NewPipe-Desktop/" + Server.VERSION)
                .timeout(Duration.ofSeconds(20)).build();
        final HttpResponse<String> r = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL).build()
                .send(req, HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) {
            throw new Exception("HTTP " + r.statusCode() + " for " + repo);
        }
        final JsonObject o = JsonParser.object().from(r.body());
        final JsonObject out = new JsonObject();
        out.put("tag", o.getString("tag_name"));
        out.put("url", o.getString("html_url"));
        out.put("published", o.getString("published_at"));
        return out;
    }

    /** What the window shows: for each project, what we're on, the newest, and whether it's newer. */
    synchronized JsonObject status() {
        final JsonObject o = new JsonObject();
        o.put("checked", state.getLong("checked", 0));
        o.put("extractor", item("NewPipe Extractor", EXTRACTOR, state.getObject("extractor")));
        o.put("newpipe", item("NewPipe", NEWPIPE, state.getObject("newpipe")));
        final StringBuilder news = new StringBuilder();
        for (final String k : new String[]{"newpipe", "extractor"}) {
            final JsonObject i = o.getObject(k);
            if (i.getBoolean("newer", false)) {
                news.append(news.length() == 0 ? "" : " ").append(i.getString("name")).append(' ')
                        .append(i.getString("latest").replaceFirst("^v", ""));
            }
        }
        o.put("news", news.toString());
        o.put("dismissed", news.length() > 0 && news.toString().equals(state.getString("dismissed")));
        return o;
    }

    private static JsonObject item(final String name, final String current, final JsonObject latest) {
        final JsonObject i = new JsonObject();
        i.put("name", name);
        i.put("current", current);
        i.put("latest", latest.getString("tag"));
        i.put("url", latest.getString("url"));
        i.put("newer", latest.getString("tag") != null && compare(latest.getString("tag"), current) > 0);
        return i;
    }

    /** Hides the notice until another release comes out. */
    synchronized void dismiss() {
        state.put("dismissed", status().getString("news"));
        save();
    }

    private void save() {
        try {
            Files.writeString(file, JsonWriter.string(state));
        } catch (final Exception e) {
            System.err.println("upstream: could not save " + file + ": " + e);
        }
    }

    /** Compares version numbers like "v0.27.1" and "0.28.0". */
    static int compare(final String a, final String b) {
        final String[] x = a.replaceFirst("^v", "").split("[.-]");
        final String[] y = b.replaceFirst("^v", "").split("[.-]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            final int p = i < x.length ? number(x[i]) : 0;
            final int q = i < y.length ? number(y[i]) : 0;
            if (p != q) {
                return Integer.compare(p, q);
            }
        }
        return 0;
    }

    private static int number(final String s) {
        try {
            return Integer.parseInt(s);
        } catch (final NumberFormatException e) {
            return 0;
        }
    }
}
