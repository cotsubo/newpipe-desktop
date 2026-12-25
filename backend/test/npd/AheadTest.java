package npd;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/**
 * The queue's next songs, loaded ahead (Ahead.java), from a server on this computer that can be
 * slow, go away and come back: the next three and no more, in order, whole and right; what the
 * player's requests get from them; a skipped song stops; a dropped connection carries on where it
 * was; of an hour-long talk only the start. No internet. Run: bash backend/test/run.sh
 */
public final class AheadTest {
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final Map<String, Integer> SIZES = new ConcurrentHashMap<>();
    private static final List<String> ASKED = Collections.synchronizedList(new ArrayList<>());
    private static volatile boolean out;
    private static volatile boolean refused;        // YouTube takes the connection for a robot's
    private static volatile int slowMs;
    private static int failed;
    private static int checks;

    private static void check(final String what, final boolean ok, final Object detail) {
        checks++;
        if (!ok) {
            failed++;
            System.out.println("FAIL  " + what + ": " + detail);
        }
    }

    private static boolean until(final BooleanSupplier what) throws InterruptedException {
        for (int i = 0; i < 1000; i++) {
            if (what.getAsBoolean()) {
                return true;
            }
            Thread.sleep(10);
        }
        return false;
    }

    private static byte at(final String song, final long i) {
        return (byte) (song.hashCode() * 31 + i * 7 + (i >> 11));
    }

    private static boolean right(final String song, final Ahead.Slice s) throws IOException {
        final ByteArrayOutputStream b = new ByteArrayOutputStream();
        s.copy(b);
        final byte[] a = b.toByteArray();
        for (int i = 0; i < a.length; i++) {
            if (a[i] != at(song, s.from() + i)) {
                return false;
            }
        }
        return a.length == s.length();
    }

    private static long count(final String song) {
        synchronized (ASKED) {
            return ASKED.stream().filter(x -> x.startsWith(song + " ")).count();
        }
    }

    private static boolean ready(final Ahead a) {
        final JsonArray s = a.state();
        return !s.isEmpty() && s.stream().allMatch(x -> ((JsonObject) x).getBoolean("ready"));
    }

    public static void main(final String[] args) throws Exception {
        final HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            final Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        }));
        server.createContext("/", ex -> {
            try (ex) {
                final String song = ex.getRequestURI().getPath().substring(1);
                final String range = ex.getRequestHeaders().getFirst("Range");
                ASKED.add(song + " " + range);
                final int size = SIZES.get(song);
                final String[] r = range.substring(6).split("-");
                final long from = Long.parseLong(r[0]);
                final long to = Math.min(size - 1, Long.parseLong(r[1]));
                if (from >= size) {
                    ex.sendResponseHeaders(416, -1);
                    return;
                }
                ex.getResponseHeaders().set("Content-Type", "audio/mp4");
                ex.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + to + "/" + size);
                ex.sendResponseHeaders(206, to - from + 1);
                final OutputStream o = ex.getResponseBody();
                final byte[] buf = new byte[32 * 1024];
                for (long at = from; at <= to; at += buf.length) {
                    if (out) {
                        return;         // hangs up in the middle
                    }
                    final int n = (int) Math.min(buf.length, to - at + 1);
                    for (int i = 0; i < n; i++) {
                        buf[i] = at(song, at + i);
                    }
                    o.write(buf, 0, n);
                    if (slowMs > 0) {
                        try {
                            Thread.sleep(slowMs);
                        } catch (final InterruptedException e) {
                            return;
                        }
                    }
                }
            }
        });
        server.start();
        final String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        final Path tmp = Files.createTempDirectory("ahead");
        final Path dir = tmp.resolve("songs-ahead");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("song-9"), "left behind by a crash");
        final List<String> found = Collections.synchronizedList(new ArrayList<>());
        final Ahead.Finder finder = (url, like) -> {
            found.add(url + " " + like);
            if (refused) {
                throw new SignInConfirmNotBotException("Sign in to confirm that you're not a bot");
            }
            if (url.startsWith("live")) {
                return null;
            }
            return new Ahead.Song() {
                @Override
                public String key() {
                    return "yt/" + url + "/140";
                }

                @Override
                public HttpResponse<InputStream> open(final String range) throws Exception {
                    if (out) {
                        throw new java.net.ConnectException("no network");
                    }
                    return HTTP.send(HttpRequest.newBuilder(URI.create(base + url)).header("Range", range).build(),
                            HttpResponse.BodyHandlers.ofInputStream());
                }
            };
        };
        final Ahead a = new Ahead(dir, finder, 50);
        check("files left by a crash are gone", !Files.exists(dir.resolve("song-9")), "still there");
        for (final String s : List.of("a", "b", "c", "d", "e", "f", "g", "h", "i", "j", "k", "l", "m")) {
            SIZES.put(s, 2_500_000 + s.charAt(0) * 1000);
        }

        // ---- the next three, in order, whole
        a.want("a", List.of("b", "c", "d", "e"), "251");
        check("the next three load", until(() -> ready(a)) && a.state().size() == 3, a.state());
        check("in the queue's order", found.equals(List.of("b 251", "c 251", "d 251")), found);
        check("the fourth is left alone, and the one playing", count("e") == 0 && count("a") == 0, ASKED);
        for (final String s : List.of("b", "c", "d")) {
            final Ahead.Slice all = a.slice("yt/" + s + "/140", null);
            check(s + " is here whole and right", all != null && all.length() == SIZES.get(s) && right(s, all), all);
        }

        // ---- what the player's requests get
        final int size = SIZES.get("b");
        final Ahead.Slice mid = a.slice("yt/b/140", "bytes=1048000-1049999");
        check("a part from the middle", mid != null && mid.from() == 1048000 && mid.length() == 2000 && right("b", mid)
                && mid.size() == size && mid.ranged() && "audio/mp4".equals(mid.mime()), mid);
        final Ahead.Slice open = a.slice("yt/b/140", "bytes=100-");
        check("an open end", open != null && open.to() == size - 1 && right("b", open), open);
        final Ahead.Slice last = a.slice("yt/b/140", "bytes=-10");
        check("the last bytes", last != null && last.from() == size - 10 && right("b", last), last);
        final Ahead.Slice over = a.slice("yt/b/140", "bytes=0-999999999");
        check("past the end gives what there is", over != null && over.to() == size - 1, over);
        check("a start past the end is the network's to refuse", a.slice("yt/b/140", "bytes=" + size + "-") == null, "");
        check("several ranges, nonsense and other streams go to the network", a.slice("yt/b/140", "bytes=0-1,5-6") == null
                && a.slice("yt/b/140", "bytes=-") == null && a.slice("yt/b/251", "bytes=0-1") == null, "");
        check("the sound that is here is known", "yt/b/140".equals(a.wholeKey("yt/b/")) && a.wholeKey("yt/a/") == null
                && a.whole("b") && !a.whole("a") && a.sizeOf("yt/b/140") == size, a.here());

        // ---- the queue moves on: only what is new is downloaded
        ASKED.clear();
        a.want("b", List.of("c", "d", "e"), null);
        check("the next song: one more loads", until(() -> ready(a)) && count("e") > 0 && count("c") + count("d") == 0, ASKED);
        check("the one playing stays", a.whole("b"), a.here());

        // ---- skipped while it loads
        slowMs = 20;
        ASKED.clear();
        a.want("e", List.of("f", "g", "h"), null);
        check("the first bytes of f", until(() -> count("f") > 0), ASKED);
        Thread.sleep(100);
        a.want("f", List.of("g", "h", "i"), null);
        check("f starts to play: loading goes on with g", until(() -> count("g") > 0), ASKED);
        final long f = count("f");
        a.want("m", List.of("j"), null);
        slowMs = 0;
        check("another list: j", until(() -> ready(a)) && a.whole("j"), a.state());
        Thread.sleep(100);
        check("and nothing more of the skipped ones", count("f") == f && count("h") == 0 && !a.whole("f") && !a.whole("g"), ASKED);

        // ---- the connection drops in the middle, and comes back
        slowMs = 5;
        ASKED.clear();
        a.want("j", List.of("k", "l"), null);
        check("k has begun", until(() -> a.state().getObject(0).getLong("have", 0) > 1_100_000), a.state());
        out = true;
        Thread.sleep(300);
        final long had = a.state().getObject(0).getLong("have", 0);
        check("it stops where it was", had > 1_100_000 && !a.whole("k"), a.state());
        check("what is here still plays", a.slice("yt/k/140", "bytes=0-1000") != null
                && a.slice("yt/k/140", "bytes=0-") == null && a.slice("yt/j/140", "bytes=0-") != null, a.state());
        out = false;
        slowMs = 0;
        ASKED.clear();
        check("and carries on when it is back", until(() -> ready(a)) && a.whole("k") && a.whole("l"), a.state());
        check("from there, not from the start", ASKED.get(0).equals("k bytes=" + had + "-" + (Math.min(SIZES.get("k"), had + (1 << 20)) - 1)), ASKED);
        check("k is right", right("k", a.slice("yt/k/140", null)), "");

        // ---- another song starts: the connection is that one's until it plays, or for a while
        SIZES.put("p", 2_600_000);
        slowMs = 5;
        a.want("l", List.of("p"), null);
        check("p has begun", until(() -> a.state().getObject(0).getLong("have", 0) > 300_000), a.state());
        a.hold(60_000);
        Thread.sleep(150);
        final long held = a.state().getObject(0).getLong("have", 0);
        ASKED.clear();
        Thread.sleep(200);
        check("held: nothing more comes", a.state().getObject(0).getLong("have", 0) == held && ASKED.isEmpty() && !a.whole("p"), a.state());
        a.hold(0);
        check("it plays: on from there", until(() -> !ASKED.isEmpty()) && ASKED.get(0).startsWith("p bytes=" + held + "-"), ASKED);
        a.hold(200);
        slowMs = 0;
        check("held for a while only", until(() -> ready(a)) && right("p", a.slice("yt/p/140", null)), a.state());

        // ---- YouTube refuses the connection: tried again before long, and at once after a yes to another
        SIZES.put("o", 1_500_000);
        refused = true;
        found.clear();
        a.want("k", List.of("o"), null);
        check("refused: asked for", until(() -> !found.isEmpty()) && !ready(a), a.state());
        refused = false;
        check("refused: loaded all the same", until(() -> ready(a)), a.state());
        refused = true;
        found.clear();
        Files.createDirectories(tmp.resolve("patient"));
        final Ahead patient = new Ahead(tmp.resolve("patient"), finder, 60_000);
        patient.want("k", List.of("o"), null);
        check("refused, and patient: asked for", until(() -> !found.isEmpty()), patient.state());
        refused = false;
        Thread.sleep(100);
        patient.again();
        check("a yes: loaded at once", until(() -> ready(patient)), patient.state());
        patient.shutdown();
        Files.deleteIfExists(tmp.resolve("patient"));

        // ---- an hour-long talk, a live stream, the same song twice
        SIZES.put("talk", 70 << 20);
        a.want("k", List.of("talk", "live", "l", "l"), null);
        check("of a talk only the start; nothing of a live stream", until(() -> a.state().getObject(0).getBoolean("ready")
                && a.state().getObject(1).getBoolean("nothing")) && a.state().size() == 3, a.state());
        check("the start is served, the rest comes from the network", a.slice("yt/talk/140", "bytes=0-1000000") != null
                && a.slice("yt/talk/140", "bytes=0-") == null && a.state().getObject(0).getLong("have", 0) == Ahead.START
                && !a.whole("talk"), a.state());

        // ---- the file on the server changes: never a mix of the two
        SIZES.put("n", 3_000_000);
        slowMs = 10;
        a.want("l", List.of("n"), null);
        check("n has begun", until(() -> a.state().getObject(0).getLong("have", 0) > 1_100_000), a.state());
        SIZES.put("n", 2_000_001);
        slowMs = 0;
        check("a changed file is loaded again from the start", until(() -> ready(a))
                && a.sizeOf("yt/n/140") == 2_000_001 && right("n", a.slice("yt/n/140", null)), a.state());

        // ---- a few stay for going back; stopping ends it, closing empties it
        for (final String s : List.of("b", "c", "d", "e", "f", "g", "h", "i")) {
            a.want("", List.of(s), null);
            until(() -> ready(a));
        }
        check("songs played lately stay, the oldest go", a.here().size() <= 8 && a.here().size() >= 5
                && a.whole("h") && !a.whole("n"), a.here());
        try (Stream<Path> files = Files.list(dir)) {
            check("and their files with them", files.count() == a.here().size(), a.here());
        }
        ASKED.clear();
        slowMs = 20;
        a.want("", List.of("m"), null);
        until(() -> count("m") > 0);
        a.want("", List.of(), null);
        Thread.sleep(150);
        final long m = count("m");
        Thread.sleep(300);
        check("the player closed: nothing loads any more", a.state().isEmpty() && count("m") == m && m <= 2, ASKED);
        a.shutdown();
        try (Stream<Path> files = Files.list(dir)) {
            check("the app closed: the files are gone", files.count() == 0, "files left");
        }
        server.stop(0);
        Files.deleteIfExists(dir);
        Files.deleteIfExists(tmp);
        System.out.println(failed == 0 ? "Songs ahead: all " + checks + " checks passed"
                : "Songs ahead: " + failed + " of " + checks + " checks FAILED");
        System.exit(failed == 0 ? 0 : 1);
    }
}
