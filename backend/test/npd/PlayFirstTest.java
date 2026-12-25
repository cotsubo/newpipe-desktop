package npd;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonWriter;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.services.home.HomePictures;
import org.schabi.newpipe.extractor.services.home.HomeSpeed;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/**
 * A song that is started goes first (PlayFirst.java, SongStart.java, api/stream?start=now), with
 * the whole engine and a made-up Home Media server: only what playing needs is asked for, the
 * song's start and index before its rest, pictures (also those on their way) wait until it is
 * heard and never for good, and what the player gets is the file, byte for byte. No internet. Run: bash backend/test/run.sh
 */
public final class PlayFirstTest {
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final String SERVER_ID = "0123456789abcdef0123456789abcdef";
    private static final String SONG = "a".repeat(32);
    private static final String OTHER = "b".repeat(32);
    private static final String NEXT = "9".repeat(32);
    private static final String GONE = "c".repeat(32);
    private static final int MDAT = 3_000_000;
    private static final int INDEX = 160_000;
    private static final int TABLES = 30_000;                      // of the index, the rest is a picture
    private static final byte[] FILE = file(MDAT, "mvhd", 108, "trak", TABLES, "udta", INDEX - 8 - 108 - TABLES);
    /** What the player gets of it: nothing where the picture is. */
    private static final byte[] SERVED = without(FILE, INDEX - 8 - 108 - TABLES);
    /** Where the engine begins to fetch the index: a little before it, as players do. */
    private static final int INDEX_AT = (36 + MDAT) / 32768 * 32768;
    /** As far as the tables of such a file may go. */
    private static final int INDEX_END = 36 + MDAT + FILE.length / 80 + 4096 - 1;
    private static final List<String> ASKED = Collections.synchronizedList(new ArrayList<>());
    private static final AtomicLong SENT = new AtomicLong();       // of songs
    private static volatile byte[] MADE;
    private static volatile boolean noRanges;
    private static volatile int slowMs;                            // for every 16 KB of a song
    private static volatile CountDownLatch indexGate = new CountDownLatch(0);
    private static volatile int breaksOffAt = Integer.MAX_VALUE;
    private static final AtomicInteger BREAKS = new AtomicInteger();             // how often, there
    private static volatile int stallsAt = Integer.MAX_VALUE;                    // once
    private static volatile int most = Integer.MAX_VALUE;                        // that it sends of a song at a time
    private static final Set<String> HANGS = ConcurrentHashMap.newKeySet();      // no answer to these, once
    private static final byte[] PICTURE = Arrays.copyOf(FILE, 40_000);
    private static volatile CountDownLatch halfway = new CountDownLatch(0);      // of a picture
    private static volatile CountDownLatch otherGate = new CountDownLatch(0);    // before the second half of OTHER's parts
    private static volatile CountDownLatch detailsGate = new CountDownLatch(0);  // before OTHER's details
    private static final AtomicInteger OTHER_CUT = new AtomicInteger();          // its parts nobody wanted any more
    private static final AtomicInteger CUT = new AtomicInteger();                // pictures nobody wanted any more
    private static String home;
    private static String base;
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
        for (int i = 0; i < 500; i++) {
            if (what.getAsBoolean()) {
                return true;
            }
            Thread.sleep(10);
        }
        return false;
    }

    /** An M4A as YouTube's come: its index ("moov") after its sound ("mdat"); {@code in} it: names and sizes. */
    private static byte[] file(final int sound, final Object... in) {
        int index = 8;
        for (int i = 1; i < in.length; i += 2) {
            index += (int) in[i];
        }
        final byte[] b = new byte[28 + 8 + sound + index];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) (i * 31 + (i >> 9));
        }
        box(b, 0, 28, "ftyp");
        box(b, 28, 8, "free");
        box(b, 36, sound, "mdat");
        int at = 36 + sound;
        box(b, at, index, "moov");
        at += 8;
        for (int i = 0; i < in.length; i += 2) {
            box(b, at, (int) in[i + 1], (String) in[i]);
            at += (int) in[i + 1];
        }
        return b;
    }

    /** The same file with an empty box in place of its last {@code length} bytes. */
    private static byte[] without(final byte[] file, final int length) {
        final byte[] b = Arrays.copyOf(file, file.length);
        Arrays.fill(b, b.length - length, b.length, (byte) 0);
        box(b, b.length - length, length, "free");
        return b;
    }

    private static void box(final byte[] b, final int at, final int length, final String type) {
        for (int i = 0; i < 4; i++) {
            b[at + i] = (byte) (length >> 24 - 8 * i);
            b[at + 4 + i] = (byte) type.charAt(i);
        }
    }

    // ------------------------------------------------------------------ the media server

    private static JsonObject song(final String id) {
        final JsonObject stream = new JsonObject();
        stream.put("Type", "Audio");
        stream.put("Index", 0);
        stream.put("Codec", "aac");
        stream.put("BitRate", 128_000);
        final JsonObject source = new JsonObject();
        source.put("Id", id);
        source.put("Container", "m4a");
        source.put("Size", FILE.length);
        source.put("Path", "/srv/media/music/song.m4a");
        source.put("MediaStreams", new JsonArray(List.of(stream)));
        final JsonObject o = new JsonObject();
        o.put("Id", id);
        o.put("Name", "Song " + id.charAt(0));
        o.put("Type", "Audio");
        o.put("MediaType", "Audio");
        o.put("IsFolder", false);
        o.put("AlbumId", "d".repeat(32));
        o.put("RunTimeTicks", 1_880_000_000L);
        o.put("MediaSources", new JsonArray(List.of(source)));
        return o;
    }

    private static JsonObject film(final String id) {
        final JsonObject stream = new JsonObject();
        stream.put("Type", "Video");
        stream.put("Index", 0);
        stream.put("Codec", "h264");
        stream.put("Width", 1280);
        stream.put("Height", 720);
        final JsonObject o = song(id);
        o.put("Name", "Film " + id.substring(28));
        o.put("Type", "Movie");
        o.put("MediaType", "Video");
        o.remove("AlbumId");
        o.getArray("MediaSources").getObject(0).put("MediaStreams", new JsonArray(List.of(stream)));
        return o;
    }

    private static void answer(final HttpExchange ex) throws IOException {
        final String path = ex.getRequestURI().getPath();
        final String query = String.valueOf(ex.getRequestURI().getQuery());
        final String range = ex.getRequestHeaders().getFirst("Range");
        final String asked = path + (query.contains("ParentId=") ? " (the album)" : "") + (range == null ? "" : " " + range);
        ASKED.add(asked);
        if (HANGS.remove(asked)) {
            pause(20_000);
            return;
        }
        if (path.equals("/made")) {
            final String[] p = range.substring(6).split("-", 2);
            final int from = Integer.parseInt(p[0]);
            final byte[] b = Arrays.copyOfRange(MADE, from, Math.min(MADE.length, Integer.parseInt(p[1]) + 1));
            ex.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + (from + b.length - 1) + "/" + MADE.length);
            send(ex, 206, "audio/mp4", b);
        } else if (List.of(SONG, OTHER, NEXT).stream().anyMatch(id -> path.equals("/Audio/" + id + "/stream"))) {
            sound(ex, range, path.contains(SONG));
        } else if (path.contains("/Images/")) {
            picture(ex);
        } else if (path.equals("/System/Info/Public")) {
            json(ex, "{\"Id\":\"" + SERVER_ID + "\",\"ProductName\":\"Jellyfin Server\"}");
        } else if (List.of(SONG, OTHER, NEXT).stream().anyMatch(id -> path.equals("/Items/" + id))) {
            if (path.contains(OTHER)) {
                await(detailsGate);
            }
            json(ex, JsonWriter.string(song(path.substring(7))));
        } else if (path.matches("/Items/f0[0-9a-f]{30}")) {
            await(detailsGate);
            json(ex, JsonWriter.string(film(path.substring(7))));
        } else if (path.matches("/Items/f0[0-9a-f]{30}/Similar")) {
            json(ex, "{\"Items\":[" + JsonWriter.string(film("f1".repeat(16))) + "],\"TotalRecordCount\":1}");
        } else if (path.equals("/Items/" + GONE)) {
            send(ex, 404, "text/plain", new byte[0]);
        } else if (path.equals("/Items") && query.contains("ParentId=")) {
            json(ex, "{\"Items\":[" + JsonWriter.string(song(SONG)) + "," + JsonWriter.string(song(OTHER)) + "],\"TotalRecordCount\":2}");
        } else {
            json(ex, "{\"Items\":[],\"TotalRecordCount\":0}");
        }
    }

    /** {@code first}: the song that is started here, over whatever connection a check wants for it. */
    private static void sound(final HttpExchange ex, final String range, final boolean first) throws IOException {
        int from = 0;
        int to = FILE.length - 1;
        if (range != null && !noRanges) {
            final String[] p = range.substring(6).split("-", 2);
            from = Integer.parseInt(p[0]);
            to = (int) Math.min(p[1].isEmpty() ? to : Math.min(to, Integer.parseInt(p[1])),
                    first ? from + (long) most - 1 : Integer.MAX_VALUE);
            ex.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + to + "/" + FILE.length);
        }
        ex.getResponseHeaders().set("Content-Type", "audio/mp4");
        ex.sendResponseHeaders(range == null || noRanges ? 200 : 206, to - from + 1);
        int slowly = 0;
        for (int at = from; at <= to; at += 16 * 1024) {
            final int n = Math.min(16 * 1024, to - at + 1);
            if (first && at > breaksOffAt && BREAKS.getAndDecrement() > 0) {
                return;                  // hangs up
            }
            if (first && at > stallsAt) {
                stallsAt = Integer.MAX_VALUE;
                pause(20_000);
            }
            try {
                if (first && from == INDEX_AT) {
                    indexGate.await();
                }
            } catch (final InterruptedException e) {
                throw new IOException(e);
            }
            pause(first ? slowMs : 0);
            if (!first && at > from && otherGate.getCount() > 0) {
                await(otherGate);
                slowly = 5;                     // (a closed connection isn't noticed at once)
            }
            pause(slowly);
            try {
                ex.getResponseBody().write(FILE, at, n);
                ex.getResponseBody().flush();
            } catch (final IOException e) {
                OTHER_CUT.addAndGet(first ? 0 : 1);
                throw e;
            }
            SENT.addAndGet(first ? n : 0);
        }
    }

    private static void await(final CountDownLatch gate) throws IOException {
        try {
            gate.await();
        } catch (final InterruptedException e) {
            throw new IOException(e);
        }
    }

    private static void picture(final HttpExchange ex) throws IOException {
        ex.getResponseHeaders().set("Content-Type", "image/png");
        ex.sendResponseHeaders(200, PICTURE.length);
        ex.getResponseBody().write(PICTURE, 0, 20_000);
        ex.getResponseBody().flush();
        try {
            halfway.await();
            for (int at = 20_000; at < PICTURE.length; at += 2000) {
                pause(5);
                ex.getResponseBody().write(PICTURE, at, 2000);
                ex.getResponseBody().flush();
            }
        } catch (final InterruptedException e) {
            throw new IOException(e);
        } catch (final IOException e) {
            CUT.incrementAndGet();
            throw e;
        }
    }

    private static void pause(final int ms) throws IOException {
        try {
            Thread.sleep(ms);
        } catch (final InterruptedException e) {
            throw new IOException(e);
        }
    }

    private static void json(final HttpExchange ex, final String s) throws IOException {
        send(ex, 200, "application/json", s.getBytes(StandardCharsets.UTF_8));
    }

    private static void send(final HttpExchange ex, final int code, final String type, final byte[] b) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.sendResponseHeaders(code, b.length == 0 ? -1 : b.length);
        if (b.length > 0) {
            ex.getResponseBody().write(b);
        }
    }

    // ------------------------------------------------------------------ the window's requests

    private static String url(final String id) {
        return home + "/web/#/details?id=" + id;
    }

    private static HttpResponse<byte[]> get(final String path, final String range) throws Exception {
        final HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(15));
        if (range != null) {
            b.header("Range", range);
        }
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    /** Of a song's file, as the window has it. */
    private static String link(final String id) {
        return "hm/Audio/" + id + "/stream?static=true&MediaSourceId=" + id;
    }

    private static JsonObject stream(final String id, final String start) throws Exception {
        return JsonParser.object().from(new String(get("api/stream?url=" + URLEncoder.encode(url(id), StandardCharsets.UTF_8)
                + (start == null ? "" : "&start=" + start), null).body(), StandardCharsets.UTF_8));
    }

    private static CompletableFuture<HttpResponse<byte[]>> picture() {
        return picture(OTHER);
    }

    private static CompletableFuture<HttpResponse<byte[]>> picture(final String id) {
        return HTTP.sendAsync(HttpRequest.newBuilder(URI.create(base.replace("127.0.0.1", "localhost")
                + "hm/Items/" + id + "/Images/Primary?tag=t")).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static void started() throws Exception {
        post("api/started", "{}");
    }

    private static void post(final String path, final String what) throws Exception {
        HTTP.send(HttpRequest.newBuilder(URI.create(base + path)).POST(HttpRequest.BodyPublishers.ofString(what)).build(),
                HttpResponse.BodyHandlers.discarding());
    }

    private static List<String> asked(final String part) {
        synchronized (ASKED) {
            return ASKED.stream().filter(s -> s.contains(part)).toList();
        }
    }

    /** As it is on the server, or without its picture. */
    private static boolean same(final byte[] got, final int from, final int to) {
        return Arrays.equals(got, Arrays.copyOfRange(FILE, from, to + 1)) || Arrays.equals(got, Arrays.copyOfRange(SERVED, from, to + 1));
    }

    // ------------------------------------------------------------------ the checks

    private static void song() throws Exception {
        ASKED.clear();
        slowMs = 5;
        indexGate = new CountDownLatch(1);
        final JsonObject s = stream(SONG, "now");
        final String at = s.getObject("player").getObject("audio").getString("url");
        check("a song to be played now says that something is missing", s.getBoolean("lean"), s);
        check("its album isn't asked for", asked("(the album)").isEmpty() && s.getArray("related").isEmpty(), ASKED);
        check("one small question", asked("/Items/" + SONG).size() == 1, ASKED);
        final CompletableFuture<HttpResponse<byte[]>> picture = picture();

        // what Apple's player does: is it a file with parts, then all of it, then its end after all
        HttpResponse<byte[]> r = get(at, "bytes=0-1");
        check("the first two bytes", r.statusCode() == 206 && same(r.body(), 0, 1), r.statusCode());
        check("… of how many", ("bytes 0-1/" + FILE.length).equals(r.headers().firstValue("content-range").orElse("")), r.headers().map());
        final HttpResponse<InputStream> all = HTTP.send(HttpRequest.newBuilder(URI.create(base + at)).header("Range", "bytes=0-").build(),
                HttpResponse.BodyHandlers.ofInputStream());
        final byte[] begun = all.body().readNBytes(40_000);
        all.body().close();
        check("the start of all of it", same(begun, 0, 39_999), begun.length);
        final int index = 36 + MDAT;
        Thread.sleep(200);
        check("nothing more of it is fetched before the index is here", asked("/Audio/").size() == 2, asked("/Audio/"));
        indexGate.countDown();
        r = get(at, "bytes=" + index / 16384 * 16384 + "-" + (FILE.length - 1));
        check("its end, from a little before the index", r.statusCode() == 206
                && Arrays.equals(r.body(), Arrays.copyOfRange(SERVED, index / 16384 * 16384, FILE.length)), r.statusCode());
        check("... without another question", asked("bytes=" + index / 16384 * 16384).isEmpty(), asked("/Audio/"));
        check("the start, then the index, are fetched before all else", asked("/Audio/").subList(0, 2).equals(List.of(
                "/Audio/" + SONG + "/stream bytes=0-65535", "/Audio/" + SONG + "/stream bytes=" + INDEX_AT + "-" + INDEX_END)), asked("/Audio/"));
        check("little is fetched for nothing, and not the picture in it", SENT.get() < 65_536 + INDEX_END - INDEX_AT + 3 * 128 * 1024, SENT.get());

        check("a picture waits", !picture.isDone() && asked("/Images/").isEmpty(), ASKED);
        started();
        check("… until the song is heard", until(picture::isDone) && picture.get().statusCode() == 200, asked("/Images/"));

        ASKED.clear();
        final HttpResponse<InputStream> rest = HTTP.send(HttpRequest.newBuilder(URI.create(base + at)).header("Range", "bytes=2159-").build(),
                HttpResponse.BodyHandlers.ofInputStream());
        check("the rest begins", same(rest.body().readNBytes(100_000), 2159, 102_158), "");
        rest.body().close();
        check("… with a small piece, after what is here", asked("/Audio/").get(0).endsWith(" bytes=65536-196607"), asked("/Audio/"));
        slowMs = 0;
        r = get(at, "bytes=2159-" + (index - 1));
        check("the rest", r.statusCode() == 206 && same(r.body(), 2159, index - 1), r.body().length);
        r = get(at, "bytes=1500000-");
        check("from the middle, through the index", same(r.body(), 1_500_000, FILE.length - 1), r.body().length);
        r = get(at, "bytes=-1000");
        check("the last thousand", same(r.body(), FILE.length - 1000, FILE.length - 1), r.body().length);
        r = get(at, null);
        check("all of it, not asked for in parts", r.statusCode() == 200 && same(r.body(), 0, FILE.length - 1), r.statusCode());

        // the connection breaks off in the middle: the player doesn't notice
        breaksOffAt = 1_000_000;
        BREAKS.set(2);
        r = get(at, "bytes=500000-");
        check("a connection that breaks off twice", r.statusCode() == 206 && same(r.body(), 500_000, FILE.length - 1), r.body().length);

        // ... and goes on breaking off: the answer ends (the player then asks again)
        BREAKS.set(1000);
        final long broken = System.nanoTime();
        String end = "whole";
        try {
            HTTP.sendAsync(HttpRequest.newBuilder(URI.create(base + at)).header("Range", "bytes=0-").build(),
                    HttpResponse.BodyHandlers.ofByteArray()).get(8, TimeUnit.SECONDS);
        } catch (final ExecutionException e) {
            end = "ended early";
        } catch (final TimeoutException e) {
            end = "went on waiting";
        }
        check("a connection that breaks off ends the answer", end.equals("ended early"), end + " after " + (System.nanoTime() - broken) / 1_000_000 + " ms");
        BREAKS.set(0);
        r = get(at, "bytes=1000000-");
        check("… and the player gets the rest when it asks again", same(r.body(), 1_000_000, FILE.length - 1), r.body().length);

        final JsonObject full = stream(SONG, null);
        check("later the others of its album are there", !full.getBoolean("lean") && full.getArray("related").size() == 1, full.get("related"));
        check("… and stay", stream(SONG, "now").getArray("related").size() == 1, "");
        started();
    }

    private static void others() throws Exception {
        ASKED.clear();
        stream(OTHER, "next");
        check("a song looked up early holds nothing up", picture().get().statusCode() == 200, "");
        check("… and isn't fetched", asked("/Audio/").isEmpty(), ASKED);
        final JsonObject gone = stream(GONE, "now");
        check("a song that isn't there says so", gone.has("error"), gone);
        final long start = System.nanoTime();
        picture().get();
        check("… and holds nothing up", System.nanoTime() - start < 3_000_000_000L, "");

        stream(SONG, "now");
        final String at = link(SONG);
        get(at, "bytes=0-1");
        noRanges = true;
        String end = "whole";
        try {
            get(at, "bytes=0-");
        } catch (final IOException e) {
            end = "ended early";
        }
        HttpResponse<byte[]> r = get(at, "bytes=0-");
        check("a server that stops sending parts: the player asks again", end.equals("ended early") && r.statusCode() == 200
                && same(r.body(), 0, FILE.length - 1), end + ", " + r.statusCode());
        stream(SONG, "now");
        r = get(at, "bytes=0-");
        check("one that never does", r.statusCode() == 200 && same(r.body(), 0, FILE.length - 1), r.statusCode());
        noRanges = false;
        started();
    }

    /** Every one of the four questions a song needs hangs, the first time it is asked. */
    private static void hanging() throws Exception {
        final long[] before = AskAgain.patienceMs;
        AskAgain.patienceMs = new long[]{300, 600, 5000};
        anotherSong();
        final String file = "/Audio/" + SONG + "/stream bytes=";
        HANGS.addAll(List.of("/Items/" + SONG, file + "0-65535", file + INDEX_AT + "-" + INDEX_END, file + "65536-196607"));
        final long start = System.nanoTime();
        final JsonObject s = stream(SONG, "now");
        final HttpResponse<byte[]> r = get(s.getObject("player").getObject("audio").getString("url"), "bytes=0-");
        final long ms = (System.nanoTime() - start) / 1_000_000;
        check("a song over a connection that hangs again and again", r.statusCode() == 206 && same(r.body(), 0, FILE.length - 1), r.body().length);
        check("... all of them did", HANGS.isEmpty(), HANGS);
        check("... and it cost moments", ms < 4000, ms + " ms");
        AskAgain.patienceMs = before;
        started();
    }

    /** The list has just come up, and its pictures load: one has no answer yet, of one half is here. */
    private static void onTheirWay() throws Exception {
        ASKED.clear();
        CUT.set(0);
        halfway = new CountDownLatch(1);
        HANGS.add("/Items/" + OTHER + "/Images/Primary");
        final CompletableFuture<HttpResponse<byte[]>> asked = picture(OTHER);
        final CompletableFuture<HttpResponse<byte[]>> half = picture(SONG);
        check("two pictures are on their way", until(() -> asked("/Images/").size() == 2), ASKED);
        Thread.sleep(200);
        final JsonObject s = stream(SONG, "now");
        final HttpResponse<byte[]> r = get(s.getObject("player").getObject("audio").getString("url"), "bytes=0-");
        check("the song", same(r.body(), 0, FILE.length - 1), r.body().length);
        halfway.countDown();
        check("the picture that was half here isn't loaded any further", until(() -> CUT.get() == 1), CUT);
        check("... and both wait", !asked.isDone() && !half.isDone() && asked("/Images/").size() == 2, asked("/Images/"));
        started();
        for (final CompletableFuture<HttpResponse<byte[]>> p : List.of(asked, half)) {
            final HttpResponse<byte[]> got = p.get(5, TimeUnit.SECONDS);
            check("... until the song is heard, and are whole", got.statusCode() == 200 && Arrays.equals(got.body(), PICTURE)
                    && "image/png".equals(got.headers().firstValue("content-type").orElse("")), got.body().length);
        }
        check("... from the server again", asked("/Images/").size() == 4, asked("/Images/"));
    }

    private static CompletableFuture<JsonObject> click(final String id) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return stream(id, "now");
            } catch (final Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private static CompletableFuture<HttpResponse<byte[]>> song(final String id, final String range) {
        return HTTP.sendAsync(HttpRequest.newBuilder(URI.create(base + link(id))).header("Range", range).build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    /** A song that is left before it could play: nothing more is fetched of it, and its player gets an end. */
    private static void skipped() throws Exception {
        // its beginning is on its way
        ASKED.clear();
        OTHER_CUT.set(0);
        otherGate = new CountDownLatch(1);
        stream(OTHER, "now");
        final CompletableFuture<HttpResponse<byte[]>> player = song(OTHER, "bytes=0-");
        check("a song's beginning is on its way", until(() -> asked("/Audio/" + OTHER).size() == 1), ASKED);
        Thread.sleep(200);
        stream(SONG, "now");
        check("another one is started: that one's player gets an end", player.get(1, TimeUnit.SECONDS).statusCode() == 410, "");
        check("... also when it asks again", song(OTHER, "bytes=0-").get(1, TimeUnit.SECONDS).statusCode() == 410, "");
        final HttpResponse<byte[]> r = get(link(SONG), "bytes=0-");
        check("... the new song comes", same(r.body(), 0, FILE.length - 1), r.body().length);
        otherGate.countDown();
        check("... what was on its way is dropped", until(() -> OTHER_CUT.get() == 1), OTHER_CUT);
        check("... and nothing more is fetched of it", asked("/Audio/" + OTHER).size() == 1, asked("/Audio/" + OTHER));
        started();
        check("the new one plays: the other can be had again", song(OTHER, "bytes=0-99").get(5, TimeUnit.SECONDS).statusCode() == 206, "");

        // its index is on its way, and its player waits in the middle of an answer
        anotherSong();
        indexGate = new CountDownLatch(1);
        stream(SONG, "now");
        final String index = "/Audio/" + SONG + "/stream bytes=" + INDEX_AT + "-" + INDEX_END;
        check("the index of a song is on its way", until(() -> asked(index).size() == 1), ASKED);
        final CompletableFuture<HttpResponse<byte[]>> middle = song(SONG, "bytes=0-");
        Thread.sleep(200);
        check("... its player waits for it", !middle.isDone(), "");
        detailsGate = new CountDownLatch(1);
        final CompletableFuture<JsonObject> next = click(OTHER);
        boolean ended = false;
        try {
            middle.get(1, TimeUnit.SECONDS);
        } catch (final java.util.concurrent.ExecutionException e) {
            ended = true;                          // (in the middle: no answer can say so)
        }
        check("... and gets an end when another one is started, before anything is known of that", ended && !next.isDone(), ended);
        detailsGate.countDown();
        indexGate.countDown();
        next.get(10, TimeUnit.SECONDS);
        get(link(OTHER), "bytes=" + INDEX_AT + "-");     // (all of it is here)
        started();
    }

    /** The server takes its time to say what a song is, and another one is started meanwhile. */
    private static void late() throws Exception {
        Thread.sleep(1000);                 // (what was asked a moment ago isn't asked again)
        ASKED.clear();
        detailsGate = new CountDownLatch(1);
        final CompletableFuture<JsonObject> slow = click(OTHER);
        check("a song is looked up", until(() -> !asked("/Items/" + OTHER).isEmpty()), ASKED);
        stream(SONG, "now");
        check("another one goes first", until(() -> asked("/Audio/" + SONG).size() == 2), ASKED);
        detailsGate.countDown();
        slow.get(10, TimeUnit.SECONDS);
        Thread.sleep(200);
        check("... nothing of the late one is fetched", asked("/Audio/" + OTHER).isEmpty(), asked("/Audio/"));
        final HttpResponse<byte[]> r = get(link(SONG), "bytes=" + INDEX_AT + "-");
        check("... and the one that was started last is still the first", same(r.body(), INDEX_AT, FILE.length - 1)
                && asked("/Audio/" + SONG).size() == 2, asked("/Audio/"));
        started();
    }

    /** The start of the song comes slowly, or not in one go: nothing is fetched twice. */
    private static void slowly() throws Exception {
        final long[] patience = AskAgain.patienceMs;
        final long stall = SongStart.stallMs;
        AskAgain.patienceMs = new long[]{300, 600, 5000};
        SongStart.stallMs = 400;
        final String file = "/Audio/" + SONG + "/stream bytes=";

        slowMs = 150;                       // 64 KB: 600 ms
        clicked("a slow connection", List.of(file + "0-65535"));
        slowMs = 0;
        breaksOffAt = 20_000;
        BREAKS.set(1);
        clicked("one that breaks off", List.of(file + "0-65535", file + "32768-65535"));
        breaksOffAt = Integer.MAX_VALUE;
        stallsAt = 40_000;
        clicked("one that comes to a halt", List.of(file + "0-65535", file + "49152-65535"));
        most = 30_000;
        clicked("a server that sends less than asked for", List.of(file + "0-65535", file + "30000-65535", file + "60000-65535"));
        most = Integer.MAX_VALUE;

        // an impatient second click
        anotherSong();
        indexGate = new CountDownLatch(1);
        stream(SONG, "now");
        check("the index is on its way", until(() -> asked("/Audio/").size() == 2), asked("/Audio/"));
        stream(SONG, "now");
        indexGate.countDown();
        final HttpResponse<byte[]> r = get(link(SONG), "bytes=" + INDEX_AT + "-");
        check("a second click on the same song", same(r.body(), INDEX_AT, FILE.length - 1), r.body().length);
        check("... fetches nothing again", asked("/Audio/").size() == 2, asked("/Audio/"));
        AskAgain.patienceMs = patience;
        SongStart.stallMs = stall;
        started();
    }

    private static void clicked(final String what, final List<String> start) throws Exception {
        anotherSong();
        final JsonObject s = stream(SONG, "now");
        final HttpResponse<byte[]> r = get(s.getObject("player").getObject("audio").getString("url"), "bytes=0-65535");
        check(what + ": the start of the song", r.statusCode() == 206 && same(r.body(), 0, 65535), r.body().length);
        final List<String> asked = asked("/Audio/" + SONG).stream().filter(a -> a.endsWith("-65535")).toList();
        check(what + ": is asked for so", asked.equals(start), asked);
        get(s.getObject("player").getObject("audio").getString("url"), "bytes=" + INDEX_AT + "-");     // (all of it is here)
    }

    /** Else the next click on the song counts as the same one still. */
    private static void anotherSong() throws Exception {
        ASKED.clear();
        stream(OTHER, "now");
        check("another song", get(link(OTHER), "bytes=" + INDEX_AT + "-").statusCode() == 206, ASKED);
        ASKED.clear();
    }

    /** It plays, over a slow connection: what waits comes when the song can do without it. */
    private static void store() throws Exception {
        anotherSong();
        slowMs = 25;                                   // 3 MB in 5 seconds
        SENT.set(0);
        stream(SONG, "now");
        final CompletableFuture<HttpResponse<byte[]>> all = HTTP.sendAsync(HttpRequest.newBuilder(URI.create(base + link(SONG)))
                .header("Range", "bytes=0-").build(), HttpResponse.BodyHandlers.ofByteArray());
        final CompletableFuture<HttpResponse<byte[]>> picture = picture();
        final AtomicLong atPicture = new AtomicLong();
        final AtomicLong atNext = new AtomicLong();
        check("the start of the song is here", until(() -> asked("/Audio/" + SONG).size() >= 3), ASKED);
        started();
        HTTP.send(HttpRequest.newBuilder(URI.create(base + "api/ahead")).POST(HttpRequest.BodyPublishers.ofString(
                "{\"playing\":\"" + url(SONG) + "\",\"next\":[\"" + url(NEXT) + "\"]}")).build(), HttpResponse.BodyHandlers.discarding());
        check("a picture comes", until(() -> !asked("/Images/").isEmpty() && atPicture.compareAndSet(0, SENT.get())), ASKED);
        check("… when the song has some in store", atPicture.get() > SongStart.STORE && atPicture.get() < 2 * SongStart.STORE, atPicture);
        check("the next song comes", until(() -> !asked("/Audio/" + NEXT).isEmpty() && atNext.compareAndSet(0, SENT.get())), ASKED);
        check("… when all of this one is here", atNext.get() > MDAT && all.get(5, TimeUnit.SECONDS).body().length == FILE.length, atNext);
        check("… and it is right", Arrays.equals(all.get().body(), SERVED) && picture.get().statusCode() == 200, "");
        slowMs = 0;
        HTTP.send(HttpRequest.newBuilder(URI.create(base + "api/ahead")).POST(HttpRequest.BodyPublishers.ofString(
                "{\"playing\":\"" + url(SONG) + "\",\"next\":[]}")).build(), HttpResponse.BodyHandlers.discarding());
    }

    /** A player that has enough for now: it leaves the connection to the others, and is no longer waited for. */
    private static void enough() throws Exception {
        final SongStart s = new SongStart(new PlayFirst());
        final Ahead.Song song = made(FILE, Collections.synchronizedList(new ArrayList<>()));
        s.begin(song);
        final Semaphore takes = new Semaphore(3);
        final Thread player = new Thread(() -> {
            try {
                s.answer("made", "bytes=0-", (part, size, mime) -> new java.io.OutputStream() {
                    @Override
                    public void write(final int b) {
                        throw new IllegalStateException();
                    }

                    @Override
                    public void write(final byte[] b, final int off, final int len) throws IOException {
                        try {
                            takes.acquire();
                        } catch (final InterruptedException e) {
                            throw new IOException(e);
                        }
                    }
                });
            } catch (final Exception e) {
                // the end
            }
        });
        player.setDaemon(true);
        player.start();
        check("the player has taken some", until(() -> takes.availablePermits() == 0), takes);
        final long start = System.nanoTime();
        check("it waits for more, it seems", s.hungry(Long.MAX_VALUE), "");
        check("… no, it has enough", until(() -> !s.hungry(Long.MAX_VALUE)), "");
        final long ms = (System.nanoTime() - start) / 1_000_000;
        check("… said after a second", ms > 500 && ms < 2000, ms);
        takes.release(1000);
        check("it goes on to the end", until(() -> !player.isAlive()), "");
        check("… and is whole", !s.hungry(Long.MAX_VALUE), "");
    }

    /** The picture in a song's index is left out where it can be, and nothing else ever is. */
    private static void pictureInside() throws Exception {
        final byte[] tail = new byte[1000];
        box(tail, 0, 1000, "free");
        final byte[] plain = file(500_000, "mvhd", 108, "trak", 9000, "udta", 90_000);
        final byte[] moreAfter = Arrays.copyOf(plain, plain.length + 1000);
        System.arraycopy(tail, 0, moreAfter, plain.length, 1000);
        final byte[] noBoxes = file(500_000, "mvhd", 108, "trak", 99_000);
        box(noBoxes, 36 + 500_000 + 8, 3, "\0\0\0\0");
        final byte[] tooBig = file(500_000, "mvhd", 108, "trak", 99_000);
        box(tooBig, 36 + 500_000 + 8 + 108, 0x7fffffff, "trak");
        reads("a picture at the end", plain, without(plain, 90_000), 1);
        final byte[] long1 = file(500_000, "mvhd", 108, "trak", 70_000, "trak", 60_000, "udta", 90_000);
        reads("tables longer than usual", long1, without(long1, 90_000), 3);
        final byte[] small = file(500_000, "mvhd", 108, "trak", 9000, "udta", 300);
        reads("only a title", small, small, 1);
        final byte[] none = file(500_000, "mvhd", 108, "trak", 99_000);
        reads("neither", none, none, 2);
        final byte[] before = file(500_000, "mvhd", 108, "udta", 90_000, "trak", 9000);
        reads("a picture before the tables", before, before, 3);
        reads("something after the index", moreAfter, moreAfter, 2);
        reads("an index that isn't one", noBoxes, noBoxes, 2);
        reads("one with a wrong length", tooBig, tooBig, 2);
    }

    /** Reads {@code file} as a player does; {@code questions}: how many its index takes, at most. */
    private static void reads(final String what, final byte[] file, final byte[] wanted, final int questions) throws Exception {
        final List<String> ranges = Collections.synchronizedList(new ArrayList<>());
        final SongStart s = new SongStart(new PlayFirst());
        s.begin(made(file, ranges));
        final int index = 36 + 500_000;
        final java.io.ByteArrayOutputStream end = new java.io.ByteArrayOutputStream();
        check(what + ": it is answered", s.answer("made", "bytes=" + index + "-", (part, size, mime) -> end), "");
        check(what + ": the index", Arrays.equals(end.toByteArray(), Arrays.copyOfRange(wanted, index, wanted.length)), end.size());
        check(what + ": questions", ranges.size() <= 1 + questions, ranges);
        final java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
        s.answer("made", "bytes=0-", (part, size, mime) -> all);
        check(what + ": all of it", Arrays.equals(all.toByteArray(), wanted), all.size());
    }

    private static Ahead.Song made(final byte[] file, final List<String> ranges) {
        return new Ahead.Song() {
            @Override
            public String key() {
                return "made";
            }

            @Override
            public HttpResponse<InputStream> open(final String range) throws Exception {
                ranges.add(range);
                MADE = file;
                return HTTP.send(HttpRequest.newBuilder(URI.create(home + "/made")).header("Range", range).build(),
                        HttpResponse.BodyHandlers.ofInputStream());
            }
        };
    }

    private static void askAgain() throws Exception {
        final long[] before = AskAgain.patienceMs;
        AskAgain.patienceMs = new long[]{150, 150, 400};
        final AtomicInteger asked = new AtomicInteger();
        check("an answer at once: asked once", AskAgain.ask(() -> "yes " + asked.incrementAndGet()).equals("yes 1") && asked.get() == 1, asked);

        asked.set(0);
        final List<String> late = Collections.synchronizedList(new ArrayList<>());
        final String first = AskAgain.ask(() -> {
            final int n = asked.incrementAndGet();
            Thread.sleep(n == 1 ? 400 : 10);
            return "answer " + n;
        }, late::add);
        check("a late answer: the second one counts", first.equals("answer 2") && asked.get() == 2, first);
        check("... and the first is cleared away", until(() -> late.equals(List.of("answer 1"))), late);

        asked.set(0);
        final String slow = AskAgain.ask(() -> {
            final int n = asked.incrementAndGet();
            Thread.sleep(n == 1 ? 200 : 5000);
            return "answer " + n;
        });
        check("the first may still be the first", slow.equals("answer 1"), slow);

        asked.set(0);
        final String third = AskAgain.ask(() -> {
            if (asked.incrementAndGet() < 3) {
                throw new IOException("no connection");
            }
            return "at last";
        });
        check("two failures", third.equals("at last"), third);

        for (final Exception e : List.of(new IOException("no connection"), new IllegalStateException("no such song"))) {
            asked.set(0);
            Exception got = null;
            try {
                AskAgain.ask(() -> {
                    asked.incrementAndGet();
                    throw e;
                });
            } catch (final Exception x) {
                got = x;
            }
            check("what can't be asked says why: " + e.getMessage(), got == e && asked.get() == (e instanceof IOException ? 3 : 1), got + ", asked " + asked);
        }
        AskAgain.patienceMs = before;
    }

    private static void waiting() throws Exception {
        final PlayFirst f = new PlayFirst(300);
        final AtomicInteger in = new AtomicInteger();
        final AtomicInteger out = new AtomicInteger();
        final Semaphore gate = new Semaphore(0);
        f.starts();
        final long start = System.nanoTime();
        for (int i = 0; i < 6; i++) {
            final Thread t = new Thread(() -> {
                try {
                    f.picture(() -> null, q -> {
                        in.incrementAndGet();
                        gate.acquire();
                        throw new IOException("no such picture");
                    });
                } catch (final Exception e) {
                    if ("no such picture".equals(e.getMessage())) {
                        out.incrementAndGet();
                    }
                }
            });
            t.setDaemon(true);
            t.start();
        }
        check("pictures wait for a song that never starts", until(() -> in.get() == 4), in);
        final long ms = (System.nanoTime() - start) / 1_000_000;
        check("… but not for good", ms >= 290 && ms < 3000, ms);
        Thread.sleep(100);
        check("four at once", in.get() == 4, in);
        gate.release();
        check("then the next", until(() -> in.get() == 5) && out.get() == 1, in + ", " + out);
    }

    /** Over a slow connection a picture only goes on its way when the one before it is nearly here. */
    private static void oneByOne() throws Exception {
        over(500_000);
        final PlayFirst f = new PlayFirst();
        final AtomicInteger in = new AtomicInteger();
        final Semaphore gate = new Semaphore(0);
        for (int i = 0; i < 3; i++) {
            final Thread t = new Thread(() -> {
                try {
                    f.picture(() -> null, q -> {
                        in.incrementAndGet();
                        gate.acquire();
                        throw new IOException("no such picture");
                    });
                } catch (final Exception e) {
                    // (as it should)
                }
            });
            t.setDaemon(true);
            t.start();
        }
        check("over a slow connection: one picture", until(() -> in.get() == 1), in);
        Thread.sleep(200);
        check("... at a time", in.get() == 1, in);
        gate.release();
        check("... then the next", until(() -> in.get() == 2), in);
        Thread.sleep(200);
        check("... and only that", in.get() == 2, in);
        gate.release(2);
        over(100_000_000);
    }

    /** The pointer rests on something, which is clicked then. */
    private static void pointedAt() throws Exception {
        final String that = "{\"url\":\"" + url(NEXT) + "\"}";
        ASKED.clear();
        post("api/home/soon", that);
        check("what the pointer rests on is looked up", until(() -> asked("/Items/" + NEXT).size() == 1), ASKED);
        final CompletableFuture<HttpResponse<byte[]>> picture = picture();
        check("... and the pictures go on", until(picture::isDone), ASKED);
        check("... then a click knows all about it", "Song 9".equals(stream(NEXT, "now").getString("title"))
                && asked("/Items/" + NEXT).size() == 1, ASKED);
        post("api/home/soon", "{\"url\":\"" + url(OTHER) + "\"}");
        Thread.sleep(200);
        check("while something is about to play, nothing is", asked("/Items/" + OTHER).stream().noneMatch(a -> a.endsWith(OTHER)), ASKED);
        started();
        post("api/home/playing", "{\"url\":\"" + url(NEXT) + "\",\"event\":\"stop\",\"ms\":5000}");
        check("it was played", until(() -> !asked("/Sessions/Playing/Stopped").isEmpty()), ASKED);
        Thread.sleep(100);
        stream(NEXT, "now");
        check("... so where to go on is asked anew", asked("/Items/" + NEXT).size() == 2, ASKED);
        started();

        final HomeSpeed slow = new HomeSpeed();
        try (InputStream in = slow.measure(new FilterInputStream(new ByteArrayInputStream(new byte[60_000])) {
            @Override
            public int read(final byte[] b, final int off, final int len) throws IOException {
                pause(50);
                return super.read(b, off, Math.min(len, 10_000));       // 1.6 Mbit/s
            }
        })) {
            in.readAllBytes();
        }
        HomePictures.over(slow);
        Thread.sleep(1000);              // (until the engine is sure that the song has enough)
        ASKED.clear();
        post("api/home/soon", that);
        final CompletableFuture<HttpResponse<byte[]>> later = picture();
        Thread.sleep(500);
        check("over a slow connection a picture waits meanwhile", asked("/Images/").isEmpty(), ASKED);
        check("... but not for long", until(later::isDone), ASKED);
        over(100_000_000);
    }

    /**
     * The click comes before the server has said what the pointer rests on: both make a short answer of what
     * it says then, at the same moment. Neither is the whole one, else nothing would come up next.
     */
    private static void overtaken() throws Exception {
        final List<String> whole = new ArrayList<>();
        String id = "";
        for (int i = 0; i < 24; i++) {
            id = "f0" + String.format("%030x", i);
            final String details = "/Items/" + id;
            detailsGate = new CountDownLatch(1);
            post("api/home/soon", "{\"url\":\"" + url(id) + "\"}");
            until(() -> !asked(details).isEmpty());
            final CompletableFuture<JsonObject> click = click(id);
            Thread.sleep(10);
            detailsGate.countDown();
            if (!click.get(10, TimeUnit.SECONDS).getBoolean("lean")) {
                whole.add(id.substring(30));
            }
            started();
        }
        check("a click before the answer to the early question says that something is missing", whole.isEmpty(), whole);
        final JsonObject full = stream(id, null);
        check("... which comes when it is asked for", !full.getBoolean("lean") && full.getArray("related").size() == 1, full.get("related"));
        check("... and isn't missing then", !stream(id, "now").getBoolean("lean"), "");
        started();
    }

    /** The connection to the home media server is so fast, in bits per second. */
    private static void over(final long bps) {
        final HomeSpeed speed = new HomeSpeed();
        speed.lastTime(bps);
        HomePictures.over(speed);
    }

    /** A film plays, and has little in store. */
    private static void low() throws Exception {
        final PlayFirst f = new PlayFirst(300);
        final AtomicInteger in = new AtomicInteger();
        f.starts();
        final long start = System.nanoTime();
        f.runsLow();
        final Thread t = new Thread(() -> {
            try {
                f.picture(() -> null, q -> {
                    in.incrementAndGet();
                    throw new IOException("no such picture");
                });
            } catch (final Exception e) {
                // (as it should)
            }
        });
        t.setDaemon(true);
        t.start();
        Thread.sleep(400);
        f.plays();
        f.runsLow();
        check("pictures wait while a film has little in store", until(() -> in.get() == 1), in);
        final long ms = (System.nanoTime() - start) / 1_000_000;
        check("... and until it hasn't said so for two seconds", ms >= 400 + PlayFirst.LOW - 10 && ms < 4000, ms);
    }

    /** A picture that has no answer yet: its connection is closed, not just forgotten. */
    private static void dropped() throws Exception {
        final PlayFirst f = new PlayFirst();
        final HttpDownloader net = new HttpDownloader();
        final CompletableFuture<Boolean> closed = new CompletableFuture<>();
        final CompletableFuture<String> got = new CompletableFuture<>();
        try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            final URI at = URI.create("http://127.0.0.1:" + server.getLocalPort() + "/picture");
            final Thread window = new Thread(() -> {
                try {
                    final PlayFirst.Picture p = f.picture(() -> HttpRequest.newBuilder(at).build(),
                            q -> net.send(q, HttpResponse.BodyHandlers.ofInputStream()));
                    got.complete(new String(p.data(), StandardCharsets.US_ASCII) + " " + p.answer().statusCode()
                            + (Thread.currentThread().isInterrupted() ? " and an interrupted thread" : ""));
                } catch (final Exception e) {
                    got.complete(e.toString());
                }
            });
            window.setDaemon(true);
            window.start();
            server.setSoTimeout(5000);
            try (Socket first = server.accept()) {
                question(first);
                final Thread end = new Thread(() -> {
                    try {
                        closed.complete(first.getInputStream().read() < 0);
                    } catch (final IOException e) {
                        closed.complete(true);
                    }
                });
                end.setDaemon(true);
                end.start();
                Thread.sleep(50);
                check("a connection without an answer stays", !closed.isDone(), "");
                f.starts();
                check("… until something else goes first", until(closed::isDone) && closed.get(), closed);
            }
            f.plays();
            try (Socket second = server.accept()) {
                question(second);
                second.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 3\r\n\r\nabc".getBytes(StandardCharsets.US_ASCII));
                second.getOutputStream().flush();
                check("then it is asked for again", got.get(5, TimeUnit.SECONDS).equals("abc 200"), got);
            }
        }
    }

    private static void question(final Socket s) throws IOException {
        final StringBuilder b = new StringBuilder();
        while (b.indexOf("\r\n\r\n") < 0) {
            final int c = s.getInputStream().read();
            if (c < 0) {
                throw new IOException("no question");
            }
            b.append((char) c);
        }
    }

    private static void index() {
        final int size = FILE.length;
        final byte[] head = Arrays.copyOf(FILE, SongStart.HEAD);
        check("an index at the end", SongStart.indexAt(head, size) == 36 + MDAT, SongStart.indexAt(head, size));
        final byte[] front = head.clone();
        box(front, 28, 5000, "moov");
        check("an index at the front", SongStart.indexAt(front, size) == 0, "");
        final byte[] big = head.clone();
        box(big, 36, 1, "mdat");
        box(big, 44, 0, "\0\0\0\0");
        big[44 + 4] = 0x01;                      // 2^24 bytes
        check("a long file's", SongStart.indexAt(big, 1 << 25) == 36 + (1 << 24), SongStart.indexAt(big, 1 << 25));
        check("no MP4", SongStart.indexAt("ID3 and so on, a song".getBytes(StandardCharsets.US_ASCII), 5000) == 0, "");
        check("cut off", SongStart.indexAt(new byte[3], 3) == 0 && SongStart.indexAt(Arrays.copyOf(head, 40), size) == 0, "");
        check("sound to the very end", SongStart.indexAt(head, 36 + MDAT) == 0, "");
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
                answer(ex);
            }
        });
        server.start();
        home = "http://127.0.0.1:" + server.getAddress().getPort();
        final Path tmp = Files.createTempDirectory("npd-play-first");
        final JsonObject account = new JsonObject();
        account.put("custom", home);
        account.put("token", "t");
        account.put("userId", "e".repeat(32));
        account.put("userName", "tester");
        account.put("serverId", SERVER_ID);
        Files.writeString(tmp.resolve("home-media.json"), JsonWriter.string(account));
        final HttpDownloader net = new HttpDownloader();
        NewPipe.init(net);
        final Settings settings = new Settings(tmp.resolve("settings.json"));
        final Server engine = new Server(Db.open(tmp.resolve("newpipe.db")), settings, net, tmp, null);
        base = engine.start(0);
        over(100_000_000);
        try {
            index();
            pictureInside();
            enough();
            waiting();
            oneByOne();
            overtaken();
            pointedAt();
            low();
            dropped();
            askAgain();
            song();
            onTheirWay();
            skipped();
            late();
            slowly();
            store();
            hanging();
            others();
        } catch (final Exception e) {
            failed++;                   // (and an end: other threads would go on for good)
            e.printStackTrace(System.out);
        } finally {
            engine.stop();
            server.stop(0);
            try (Stream<Path> files = Files.walk(tmp)) {
                for (final Path p : files.sorted(Collections.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
        System.out.println(failed == 0 ? "Play first: all " + checks + " checks passed"
                : "Play first: " + failed + " of " + checks + " checks FAILED");
        System.exit(failed == 0 ? 0 : 1);
    }
}
