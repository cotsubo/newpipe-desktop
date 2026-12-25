package npd;

import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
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
import java.security.KeyStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/**
 * Which way YouTube's requests leave this computer (Route.java), with the whole engine and a
 * made-up YouTube reached two ways, as through a VPN and past it: YouTube refuses the one, or
 * the other, or both; nothing goes past the VPN without a yes, and never anything that isn't
 * YouTube's; a video's data goes the way it was looked up; the VPN gets its next try. No
 * internet. Run: bash backend/test/run.sh
 */
public final class RouteTest {
    private static final String VIDEO = "https://www.youtube.com/watch?v=";
    private static final byte[] DATA = new byte[100_000];
    private static int failed;
    private static int checks;

    static {
        for (int i = 0; i < DATA.length; i++) {
            DATA[i] = (byte) (i * 31 + (i >> 9));
        }
        System.arraycopy("ID3".getBytes(StandardCharsets.US_ASCII), 0, DATA, 0, 3);     // as live sound starts
    }

    private static void check(final String what, final Object got, final Object wanted) {
        checks++;
        if (!String.valueOf(wanted).equals(String.valueOf(got))) {
            failed++;
            System.out.println("FAIL  " + what + ": " + got + ", not " + wanted);
        }
    }

    // ------------------------------------------------------------------ a YouTube, seen one way

    /** What answers on one way out: YouTube as it treats the address that way comes from. */
    private static final class Side {
        final String ip;
        final List<String> asked = Collections.synchronizedList(new ArrayList<>());
        final List<String> connected = Collections.synchronizedList(new ArrayList<>());
        final int port;                      // of its proxy, which stands for the way
        volatile String player = "OK";       // OK, BOT, SIGN_IN, AGE, LATER, NOT_AVAILABLE, 429, SORRY, SILENT
        volatile String notAvailable;        // it says so of this video only
        volatile boolean tooMany;            // everything else: 429
        volatile boolean noSearch;           // … its search
        volatile boolean noData;             // looks videos up, but refuses their data
        volatile boolean closed;             // nothing gets through at all
        volatile boolean silent;             // … and nobody says so
        volatile String sendsTo;             // where its search is now
        volatile boolean breaksOff;          // its data ends halfway
        volatile CountDownLatch gate;        // it answers when this opens
        private final List<Socket> open = Collections.synchronizedList(new ArrayList<>());
        private final java.util.Set<Socket> dead = java.util.concurrent.ConcurrentHashMap.newKeySet();

        Side(final String ip, final SSLContext ssl) throws Exception {
            this.ip = ip;
            final HttpsServer s = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            s.setHttpsConfigurator(new HttpsConfigurator(ssl));
            s.setExecutor(Executors.newCachedThreadPool(RouteTest::daemon));
            s.createContext("/", ex -> {
                try (ex) {
                    answer(ex);
                }
            });
            s.start();
            final ServerSocket proxy = new ServerSocket(0, 0, InetAddress.getLoopbackAddress());
            port = proxy.getLocalPort();
            daemon(() -> {
                while (true) {
                    try {
                        final Socket c = proxy.accept();
                        daemon(() -> tunnel(c, s.getAddress().getPort())).start();
                    } catch (final IOException e) {
                        return;
                    }
                }
            }).start();
        }

        private void tunnel(final Socket c, final int to) {
            open.add(c);
            try (c; Socket s = new Socket(InetAddress.getLoopbackAddress(), to)) {
                final StringBuilder head = new StringBuilder();
                final InputStream in = c.getInputStream();
                while (head.indexOf("\r\n\r\n") < 0) {
                    final int b = in.read();
                    if (b < 0) {
                        return;
                    }
                    head.append((char) b);
                }
                connected.add(head.substring(8, head.indexOf(":")));
                if (closed) {
                    return;
                }
                if (silent) {
                    Thread.sleep(60_000);
                    return;
                }
                c.getOutputStream().write("HTTP/1.1 200 Connection established\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                final Thread back = daemon(() -> pipe(s, c, c));
                back.start();
                pipe(c, s, c);
                back.join();
            } catch (final Exception e) {
                // that connection is over
            }
        }

        private void pipe(final Socket from, final Socket to, final Socket connection) {
            try {
                final byte[] b = new byte[8192];
                for (int n; (n = from.getInputStream().read(b)) >= 0; ) {
                    if (!dead.contains(connection)) {
                        to.getOutputStream().write(b, 0, n);
                    }
                }
                to.shutdownOutput();
            } catch (final IOException e) {
                try {
                    from.close();
                    to.close();
                } catch (final IOException ignored) {
                    // closed already
                }
            }
        }

        private void answer(final HttpExchange ex) throws IOException {
            final String host = ex.getRequestHeaders().getFirst("Host");
            final URI u = ex.getRequestURI();
            final String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            asked.add(host + u.getPath());
            final CountDownLatch wait = gate;
            if (wait != null && !u.getPath().equals("/generate_204")) {
                sleep(() -> wait.await(60, TimeUnit.SECONDS));
            }
            if (u.getPath().equals("/generate_204")) {
                ex.sendResponseHeaders(204, -1);
            } else if (host.endsWith("googlevideo.com")) {
                data(ex, u);
            } else if (host.equals("youtubei.googleapis.com") && u.getPath().endsWith("/player")) {
                final Matcher id = Pattern.compile("\"videoId\":\"([^\"]+)\"").matcher(body);
                id.find();
                if (player.equals("429")) {
                    ex.sendResponseHeaders(429, -1);
                } else if (player.equals("SORRY")) {
                    sorry(ex);
                } else if (player.equals("SILENT") && !id.group(1).equals(notAvailable)) {
                    return;                                   // (the connection ends without an answer)
                } else {
                    json(ex, id.group(1).equals(notAvailable) ? refusal("NOT_AVAILABLE")
                            : player.equals("OK") ? video(id.group(1)) : refusal(player));
                }
            } else if (tooMany || noSearch && u.getPath().equals("/results")) {
                ex.sendResponseHeaders(429, -1);
            } else if (sendsTo != null && u.getPath().equals("/results")) {
                ex.getResponseHeaders().set("Location", sendsTo);
                final byte[] b = "This page is somewhere else".getBytes(StandardCharsets.US_ASCII);
                ex.sendResponseHeaders(302, b.length);
                ex.getResponseBody().write(b);
            } else if (u.getPath().equals("/sw.js_data")) {
                json(ex, ")]}'[[null,null,[[[null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,"
                        + "\"2.20261201.01.00\"]]]]]");
            } else {
                json(ex, "{\"responseContext\":{\"visitorData\":\"Cgtmb3ItYS10ZXN0\"},\"contents\":{},\"for\":\"" + ip + "\"}");
            }
        }

        private void data(final HttpExchange ex, final URI u) throws IOException {
            final boolean mine = ip.equals(Route.mediaFor("https://googlevideo.com" + u));
            if (noData || !mine) {
                ex.sendResponseHeaders(403, -1);
                return;
            }
            if (u.getPath().contains("/hls_")) {
                final boolean qualities = u.getPath().contains("hls_variant");
                final String of = "/ip/" + ip + "/id/" + u.getPath().replaceAll(".*/id/([\\w-]+).*", "$1") + ".1/playlist/index.m3u8";
                json(ex, "#EXTM3U\n" + (qualities ? "#EXT-X-STREAM-INF:BANDWIDTH=1\n" : "#EXTINF:5,\n") + "https://"
                        + (qualities ? "manifest.googlevideo.com/api/manifest/hls_playlist" + of
                        : "rr1---sn-a.googlevideo.com/videoplayback" + of + "/sq/1/file/seg.ts") + "\n");
                return;
            }
            final Matcher r = Pattern.compile("bytes=(\\d+)-(\\d+)").matcher(
                    String.valueOf(ex.getRequestHeaders().getFirst("Range")));
            final int from = r.matches() ? Integer.parseInt(r.group(1)) : 0;
            final int to = r.matches() ? Math.min(DATA.length - 1, Integer.parseInt(r.group(2))) : DATA.length - 1;
            final boolean live = u.getPath().endsWith(".ts");
            ex.getResponseHeaders().set("Content-Type", live ? "application/octet-stream" : "audio/mp4");
            if (ex.getRequestMethod().equals("HEAD")) {
                ex.sendResponseHeaders(200, -1);
                return;
            }
            if (r.matches()) {
                ex.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + to + "/" + DATA.length);
            }
            ex.sendResponseHeaders(r.matches() ? 206 : 200, to - from + 1);
            if (u.getPath().contains("/id/stuck")) {
                ex.getResponseBody().flush();
                sleep(() -> Thread.sleep(60_000));
            }
            ex.getResponseBody().write(DATA, from, (to - from + 1) / (breaksOff ? 2 : 1));
        }

        private interface Wait {
            void until() throws InterruptedException;
        }

        private static void sleep(final Wait w) {
            try {
                w.until();
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private static String refusal(final String how) {
            final String[] r = switch (how) {
                case "BOT" -> new String[]{"LOGIN_REQUIRED", "Sign in to confirm you\u2019re not a bot"};
                case "SIGN_IN" -> new String[]{"LOGIN_REQUIRED", "Please sign in"};
                case "AGE" -> new String[]{"LOGIN_REQUIRED", "Sign in to confirm your age"};
                case "NOT_AVAILABLE" -> new String[]{"UNPLAYABLE", "This content isn't available."};
                default -> new String[]{"UNPLAYABLE", "This content isn\u2019t available, try again later."};
            };
            return "{\"responseContext\":{},\"playabilityStatus\":{\"status\":\"" + r[0] + "\",\"reason\":\"" + r[1] + "\"}}";
        }

        private String video(final String id) {
            final String url = "https://rr1---sn-a.googlevideo.com/videoplayback?expire=1&ip=" + ip + "&ipbits=0&id=" + id
                    + "&sparams=expire%2Cip%2Cid&itag=";
            final String same = "\"initRange\":{\"start\":\"0\",\"end\":\"631\"},\"indexRange\":{\"start\":\"632\",\"end\":\"900\"},"
                    + "\"lastModified\":\"1\",\"contentLength\":\"" + DATA.length + "\",\"approxDurationMs\":\"60000\",";
            return "{\"responseContext\":{},\"playabilityStatus\":{\"status\":\"OK\"},\"streamingData\":{"
                    + "\"hlsManifestUrl\":\"https://manifest.googlevideo.com/api/manifest/hls_variant/ip/" + ip + "/id/" + id
                    + "/file/index.m3u8\",\"adaptiveFormats\":["
                    + "{\"itag\":137,\"url\":\"" + url + "137\",\"mimeType\":\"video/mp4; codecs=\\\"avc1.640028\\\"\",\"bitrate\":4000000,"
                    + "\"width\":1920,\"height\":1080,\"fps\":30,\"quality\":\"hd1080\",\"qualityLabel\":\"1080p\"," + same
                    + "\"averageBitrate\":3000000},"
                    + "{\"itag\":140,\"url\":\"" + url + "140\",\"mimeType\":\"audio/mp4; codecs=\\\"mp4a.40.2\\\"\",\"bitrate\":130000,"
                    + "\"quality\":\"tiny\"," + same + "\"averageBitrate\":129000,\"audioSampleRate\":\"44100\",\"audioChannels\":2}]},"
                    + "\"videoDetails\":{\"videoId\":\"" + id + "\",\"title\":\"A video\",\"lengthSeconds\":\"60\","
                    + "\"channelId\":\"UCaaaaaaaaaaaaaaaaaaaaaa\",\"shortDescription\":\"\",\"thumbnail\":{\"thumbnails\":[]},"
                    + "\"viewCount\":\"1\",\"author\":\"Somebody\",\"isLiveContent\":false}}";
        }

        /** Connections that are open end too. */
        void cut(final boolean quietly) throws IOException {
            closed = !quietly;
            silent = quietly;
            synchronized (open) {
                for (final Socket c : open) {
                    c.close();
                }
                open.clear();
            }
        }

        /** The computer slept: connections that are open lead nowhere any more, and nobody says so. */
        void sleep() {
            synchronized (open) {
                dead.addAll(open);
            }
        }

        long lookups() {
            return count("youtubei.googleapis.com/youtubei/v1/player");
        }

        long count(final String part) {
            synchronized (asked) {
                return asked.stream().filter(x -> x.contains(part)).count();
            }
        }

        void reset() {
            asked.clear();
            connected.clear();
            player = "OK";
            tooMany = noSearch = noData = closed = silent = breaksOff = false;
            sendsTo = notAvailable = null;
            gate = null;
        }
    }

    private static void json(final HttpExchange ex, final String s) throws IOException {
        final byte[] b = s.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        ex.sendResponseHeaders(200, b.length);
        try (OutputStream o = ex.getResponseBody()) {
            o.write(b);
        }
    }

    /** As YouTube's player answered some of GitHub's machines on 2026-12-25 (shortened). */
    private static void sorry(final HttpExchange ex) throws IOException {
        final byte[] b = ("<html><head><meta http-equiv=\"content-type\" content=\"text/html; charset=utf-8\"/><title>Sorry..."
                + "</title></head><body><h1>We're sorry...</h1><p>... but your computer or network may be sending automated"
                + " queries. To protect our users, we can't process your request right now.</p></body></html>")
                .getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
        ex.sendResponseHeaders(403, b.length);
        ex.getResponseBody().write(b);
    }

    private static Thread daemon(final Runnable r) {
        final Thread t = new Thread(r);
        t.setDaemon(true);
        return t;
    }

    /** A certificate for the made-up YouTube, and what trusts it. */
    private static SSLContext certificate(final Path dir) throws Exception {
        final Path file = dir.resolve("fake.p12");
        final Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "fake", "-keyalg", "RSA", "-keysize", "2048", "-storetype", "PKCS12",
                "-storepass", "changeit", "-validity", "30", "-keystore", file.toString(), "-dname", "CN=made-up YouTube", "-ext",
                "san=dns:www.youtube.com,dns:youtubei.googleapis.com,dns:*.googlevideo.com,dns:archive.org").redirectErrorStream(true).start();
        p.getInputStream().readAllBytes();
        if (p.waitFor() != 0) {
            throw new IllegalStateException("keytool failed");
        }
        final KeyStore keys = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(file)) {
            keys.load(in, "changeit".toCharArray());
        }
        final KeyManagerFactory k = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        k.init(keys, "changeit".toCharArray());
        final KeyStore trusted = KeyStore.getInstance("PKCS12");
        trusted.load(null, null);
        trusted.setCertificateEntry("fake", keys.getCertificate("fake"));
        final TrustManagerFactory t = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        t.init(trusted);
        final SSLContext c = SSLContext.getInstance("TLS");
        c.init(k.getKeyManagers(), t.getTrustManagers(), null);
        return c;
    }

    // ------------------------------------------------------------------ a computer with a VPN on

    private static final class Computer implements Route.Network {
        volatile String state = "vpn at home";
        volatile boolean vpn = true;
        volatile List<InetAddress> own = List.of();

        @Override
        public String state() {
            return state;
        }

        @Override
        public boolean vpn() {
            return vpn && !own.isEmpty();
        }

        @Override
        public List<InetAddress> own() {
            return own;
        }
    }

    private static final HttpClient WINDOW = HttpClient.newHttpClient();
    private static String base;

    private static HttpResponse<String> get(final String path) throws Exception {
        return WINDOW.send(HttpRequest.newBuilder(URI.create(path.startsWith("http") ? path : base + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static JsonObject choose(final String s) throws Exception {
        return JsonParser.object().from(WINDOW.send(HttpRequest.newBuilder(URI.create(base + "api/route"))
                .POST(HttpRequest.BodyPublishers.ofString("{\"aroundVpn\":\"" + s + "\"}")).build(),
                HttpResponse.BodyHandlers.ofString()).body());
    }

    /** The first address in an HLS playlist. */
    private static String first(final String playlist) {
        final Matcher m = Pattern.compile("(?m)^/\\S+").matcher(playlist);
        return m.find() ? URI.create(base).resolve(m.group()).toString() : "nothing in " + playlist;
    }

    private static int videos;

    /** A new video each time: one that was looked up already is not looked up again. */
    private static String next() {
        return String.format("video%06d", ++videos);
    }

    private static JsonObject play(final String id) throws Exception {
        final HttpResponse<String> r = get("api/stream?url=" + URLEncoder.encode(VIDEO + id, StandardCharsets.UTF_8));
        final JsonObject o = JsonParser.object().from(r.body());
        o.put("http", r.statusCode());
        return o;
    }

    /** What the page does when the player says that a stream failed. */
    private static JsonObject playAgain(final String id) throws Exception {
        return JsonParser.object().from(get("api/stream?fresh=1&url=" + URLEncoder.encode(VIDEO + id, StandardCharsets.UTF_8)).body());
    }

    private static void until(final java.util.function.BooleanSupplier done) throws Exception {
        for (int i = 0; i < 500 && !done.getAsBoolean(); i++) {
            Thread.sleep(10);
        }
    }

    /** What the player gets of a video's sound: "206", with the right bytes. */
    private static String sound(final JsonObject video) throws Exception {
        final String mpd = get(video.getObject("player").getString("dash")).body();
        final Matcher m = Pattern.compile("<BaseURL>([^<]*s=140[^<]*)").matcher(mpd);
        if (!m.find()) {
            return "no sound in " + mpd;
        }
        final URI at = URI.create(base).resolve(m.group(1).replace("&amp;", "&"));
        final HttpResponse<byte[]> r = WINDOW.send(HttpRequest.newBuilder(at).header("Range", "bytes=5000-5099").build(),
                HttpResponse.BodyHandlers.ofByteArray());
        boolean right = r.body().length == 100;
        for (int i = 0; right && i < 100; i++) {
            right = r.body()[i] == DATA[5000 + i];
        }
        return r.statusCode() + (right ? "" : " with the wrong data");
    }

    public static void main(final String[] args) throws Exception {
        // (the made-up servers would keep this going)
        Thread.currentThread().setUncaughtExceptionHandler((t, e) -> {
            e.printStackTrace(System.out);
            System.exit(1);
        });
        final Path tmp = Files.createTempDirectory("route");
        final SSLContext ssl = certificate(tmp);
        final Side vpn = new Side("203.0.113.7", ssl);
        final Side home = new Side("198.51.100.9", ssl);
        final InetAddress wifi = InetAddress.getByAddress(new byte[]{(byte) 192, 0, 2, 10});
        final InetAddress cable = InetAddress.getByAddress(new byte[]{(byte) 192, 0, 2, 20});
        final Side dead = new Side("192.0.2.99", ssl);
        dead.closed = true;
        final Computer me = new Computer();
        me.own = List.of(wifi);
        final AtomicLong time = new AtomicLong(1_000_000);
        final Path choice = tmp.resolve("youtube-route.json");
        final java.util.function.Function<InetAddress, HttpClient> clients = from -> HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5)).sslContext(ssl).followRedirects(Route.redirects(from))
                .proxy(ProxySelector.of(new InetSocketAddress(InetAddress.getLoopbackAddress(),
                        (from == null ? vpn : from.equals(wifi) ? home : dead).port))).build();
        final Route route = new Route(choice, me, clients, time::get);
        final HttpDownloader net = new HttpDownloader(route);
        final var pool = Executors.newFixedThreadPool(12, RouteTest::daemon);
        NewPipe.init(net);
        final Settings settings = new Settings(tmp.resolve("settings.json"));
        settings.update(java.util.Map.of("feedAutoRefresh", false));
        final Server engine = new Server(Db.open(tmp.resolve("newpipe.db")), settings, net, tmp, null);
        base = engine.start(0);

        // ---- the VPN is fine: everything goes through it
        JsonObject v = play(next());
        check("accepted: plays", v.getInt("http"), 200);
        check("accepted: sound", sound(v), 206);
        check("accepted: nothing past the VPN", home.connected, "[]");
        check("accepted: nothing to tell", v.getString("news"), null);

        // ---- refused, and nobody has said yes: it says so, and nothing goes past the VPN
        vpn.player = "BOT";
        v = play(next());
        check("unasked: refused", v.getInt("http"), 429);
        check("unasked: what", v.getString("kind"), "RobotCheck");
        check("unasked: why", v.getObject("route").getString("why"), "ask");
        check("unasked: a VPN is on", v.getObject("route").getBoolean("vpn"), true);
        check("unasked: says it is the VPN", v.getString("error").contains("your VPN’s address"), true);
        check("unasked: nothing past the VPN", home.connected, "[]");
        check("off", choose("off").getString("aroundVpn"), "off");
        v = play(next());
        check("off: refused", v.getInt("http") + " " + v.getObject("route").getString("why"), "429 off");
        check("off: nothing past the VPN", home.connected, "[]");

        // ---- yes: refused through the VPN, played past it, with one check whether that is possible
        check("yes", choose("on").getString("aroundVpn"), "on");
        check("yes: kept", new Route(choice).choice(), "on");
        v = play(next());
        check("yes: plays", v.getInt("http"), 200);
        check("yes: one check", home.count("generate_204"), 1);
        check("yes: no news, it was just picked", v.getString("news"), null);
        vpn.asked.clear();
        check("yes: sound", sound(v), 206);
        check("yes: status", JsonParser.object().from(get("api/route").body()).getBoolean("around"), true);
        v = play(next());
        check("then: plays", v.getInt("http") + " " + sound(v), "200 206");
        check("then: YouTube only past the VPN", vpn.asked, "[]");
        check("then: no more checks", home.count("generate_204"), 1);
        final String quality = first(get(v.getObject("player").getString("hls")).body());
        final String piece = first(get(quality).body());
        final HttpResponse<byte[]> live = WINDOW.send(HttpRequest.newBuilder(URI.create(piece)).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        check("live: a piece of it", live.statusCode() + " " + java.util.Arrays.equals(live.body(), DATA) + " "
                + live.headers().firstValue("content-type").orElse(null), "200 true audio/aac");
        check("live: what the player is told of it", WINDOW.send(HttpRequest.newBuilder(URI.create(piece))
                .method("HEAD", HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.discarding())
                .headers().firstValue("content-type").orElse(null), "audio/aac");
        check("live: picture", Server.pieceType(new byte[]{0x47, 0x40, 0}), "video/mp2t");
        check("live: sound without a tag", Server.pieceType(new byte[]{(byte) 0xff, (byte) 0xf1, 0x50}), "audio/aac");
        check("live: something else", Server.pieceType(new byte[]{0, 0, 0, 24, 'f', 't', 'y', 'p'}), null);
        check("other sites: through the VPN", net.get("https://archive.org/details/x").responseCode() + " "
                + home.connected.contains("archive.org") + " " + vpn.connected.contains("archive.org"), "200 false true");

        // ---- taken back: at once, also for what was looked up already
        home.connected.clear();
        home.asked.clear();
        choose("off");
        check("off again: its sound", sound(v).startsWith("429") + " " + home.asked, "true []");
        check("off again: refused", play(next()).getObject("route").getString("why") + " " + home.asked, "off []");
        choose("on");
        check("on again: its sound", sound(v) + " " + (home.count("videoplayback") > 0), "206 true");

        // ---- told once, not at every start
        Files.writeString(choice, "{\"aroundVpn\":\"on\"}");
        final Route again = new Route(choice, me, clients, time::get);
        check("news: none before", again.news(), null);
        check("news: switched", again.refused(Route.SYSTEM), true);
        check("news: said", String.valueOf(again.news()).contains("your normal connection"), true);
        check("news: once", again.news(), null);
        final Route third = new Route(choice, me, clients, time::get);
        third.refused(Route.SYSTEM);
        check("news: not after a restart", third.now().own() + " " + third.news(), "true null");

        // ---- the connection changes: the VPN gets its next try; what was looked up before still plays
        final JsonObject before = play(next());
        vpn.reset();
        home.asked.clear();
        me.state = "vpn, another server";
        v = play(next());
        check("other server: plays through the VPN", v.getInt("http") + " " + home.lookups(), "200 0");
        check("other server: its sound", sound(v), 206);
        check("other server: the one from before still plays", sound(before) + " " + home.count("videoplayback"), "206 1");
        // … and when that connection is gone, it is looked up again
        me.own = List.of(cable);
        home.cut(false);
        final long lookups = vpn.lookups();
        final int connected = home.connected.size();
        check("gone: looked up again", sound(before) + " " + (vpn.lookups() - lookups), "206 1");
        check("gone: not even tried", home.connected.size() - connected, 0);
        me.own = List.of(wifi);
        home.reset();

        // ---- the VPN is tried again after some hours, though nothing seems to have changed
        vpn.player = "BOT";
        check("hours: past the VPN", play(next()).getInt("http") + " " + route.now().own(), "200 true");
        time.addAndGet(Route.VPN_AGAIN_MS - 1);
        check("hours: still", route.now().own(), true);
        time.addAndGet(2);
        vpn.reset();
        home.asked.clear();
        check("hours: the VPN again", play(next()).getInt("http") + " " + vpn.lookups() + " " + home.lookups(), "200 1 0");

        // ---- the VPN lets nothing past it
        vpn.player = "BOT";
        home.reset();
        home.cut(false);
        me.state = "vpn with a kill switch";
        v = play(next());
        check("kill switch: refused", v.getInt("http") + " " + v.getObject("route").getString("why"), "429 blocked");
        final int tried = home.connected.size();
        check("kill switch: tried", tried > 0, true);
        v = play(next());
        check("kill switch: known for a while", v.getObject("route").getString("why") + " " + (home.connected.size() - tried),
                "blocked 0");
        time.addAndGet(Route.BLOCKED_MS + 1);
        home.closed = false;
        check("kill switch off: plays", play(next()).getInt("http"), 200);
        // … turned on while YouTube goes past it: the player's picture stops, and what is wrong is said
        final JsonObject playing = play(next());
        check("kill switch, later: played until then", sound(playing), "206");
        home.cut(false);
        check("kill switch, later: the one playing", sound(playing).startsWith("429"), true);
        final int asked = home.connected.size();
        check("kill switch, later: not tried for each piece", sound(playing).startsWith("429") + " "
                + (home.connected.size() - asked), "true 0");
        v = play(next());
        check("kill switch, later: refused", v.getInt("http") + " " + v.getObject("route").getString("why"), "429 blocked");
        check("kill switch, later: back to the VPN", route.now().own(), false);
        home.reset();
        home.cut(true);
        me.state = "vpn that drops everything else";
        final long t = System.nanoTime();
        v = play(next());
        final long s = (System.nanoTime() - t) / 1_000_000_000L;
        check("silent VPN: refused", v.getInt("http") + " " + v.getObject("route").getString("why"), "429 blocked");
        check("silent VPN: said within some seconds", s < 9 ? "yes" : s + " s", "yes");

        // ---- two connections of its own, one of them dead
        home.reset();
        me.own = List.of(cable, wifi);
        me.state = "vpn, cable without internet, wi-fi";
        check("two connections: the one that works", play(next()).getInt("http") + " " + route.now().from(), "200 " + wifi);
        me.own = List.of(wifi);

        // ---- refused both ways: said so, then the VPN first again
        home.player = "BOT";
        me.state = "vpn, refused everywhere";
        v = play(next());
        check("both: refused", v.getInt("http") + " " + v.getObject("route").getString("why"), "429 both");
        check("both: through the VPN again", route.now().own(), false);
        home.asked.clear();
        v = play(next());
        check("both: not asked past the VPN each time", v.getObject("route").getString("why") + " " + home.lookups(),
                "both 0");
        time.addAndGet(Route.BOTH_MS + 1);
        home.player = "OK";
        check("both, later: plays", play(next()).getInt("http"), 200);
        // … refused past the VPN some hours on, while the VPN is fine again
        time.addAndGet(Route.BOTH_MS + 1);
        vpn.reset();
        home.player = "BOT";
        check("turned round: plays through the VPN", play(next()).getInt("http") + " " + route.now().own(), "200 false");

        // ---- the other ways YouTube says it
        for (final String how : List.of("SIGN_IN", "LATER", "429", "SORRY", "NOT_AVAILABLE")) {
            vpn.reset();
            home.reset();
            vpn.player = how;
            me.state = "vpn, " + how;
            check(how + ": plays past the VPN", play(next()).getInt("http") + " " + route.now().own(), "200 true");
            // (that it isn't available may be about the video, so another one is asked for as well)
            check(how + ": asked", vpn.lookups() + " " + home.lookups(), how.equals("NOT_AVAILABLE") ? "2 1" : "1 1");
        }
        // ---- one video that isn't available is only that: YouTube's own words, and all else stays as it is
        vpn.reset();
        home.reset();
        me.state = "vpn, one video isn't available";
        final String isGone = next();
        vpn.notAvailable = home.notAvailable = isGone;
        v = play(isGone);
        check("one not available: YouTube's words", v.getInt("http") + " " + v.getString("error"), "404 This content isn't available.");
        check("one not available: nothing past the VPN", home.connected + " " + route.now().own(), "[] false");
        check("one not available: the next one plays", play(next()).getInt("http") + " " + route.now().own(), "200 false");
        vpn.player = "BOT";
        check("one not available: refused, others play past the VPN", play(next()).getInt("http") + " " + route.now().own(), "200 true");
        v = play(isGone);
        check("one not available, past the VPN: YouTube's words", v.getInt("http") + " " + v.getString("error"),
                "404 This content isn't available.");
        check("one not available, past the VPN: the next one plays", play(next()).getInt("http") + " " + route.now().own(), "200 true");
        // … also when the question whether others play gets no answer
        vpn.reset();
        home.reset();
        me.state = "vpn, one video isn't available, and then nothing";
        vpn.player = "SILENT";
        vpn.notAvailable = home.notAvailable = next();
        v = play(vpn.notAvailable);
        check("one not available, then nothing: YouTube's words", v.getInt("http") + " " + v.getString("error"),
                "404 This content isn't available.");
        check("one not available, then nothing: not past the VPN", home.connected + " " + route.now().own(), "[] false");
        // ---- refused in one way through the VPN, in the other past it
        vpn.reset();
        home.reset();
        vpn.player = "SORRY";
        home.player = "NOT_AVAILABLE";
        me.state = "vpn, refused everywhere, differently";
        v = play(next());
        check("both, differently: refused", v.getInt("http") + " " + v.getObject("route").getString("why"), "429 both");
        vpn.reset();
        home.reset();
        vpn.player = home.player = "AGE";
        me.state = "vpn, a video for adults";
        v = play(next());
        check("for adults: about the video", v.getInt("http") + " " + v.getString("error").contains("age-restricted") + " "
                + route.now().own() + " " + home.connected, "403 true false []");

        // ---- too much from the VPN's address, for something else than a video
        vpn.reset();
        vpn.tooMany = true;
        me.state = "vpn, 429";
        check("429: asked past the VPN", net.get("https://www.youtube.com/results").responseBody().contains(home.ip), true);
        check("429: stays there", route.now().own(), true);

        // ---- videos looked up through the VPN, their data refused
        vpn.reset();
        home.reset();
        vpn.noData = true;
        me.state = "vpn, no data";
        v = play(next());
        check("no data: looked up through the VPN", v.getInt("http") + " " + home.lookups(), "200 0");
        check("no data: comes past the VPN", sound(v), 206);
        home.noData = true;
        me.state = "vpn, no data anywhere";
        v = play(next());
        check("no data anywhere: said", sound(v).startsWith("403"), true);
        check("no data anywhere: it isn't the VPN", route.now().own(), false);

        // ---- the same with a live stream: the page has it looked up again, and that one plays
        vpn.reset();
        home.reset();
        vpn.noData = true;
        me.state = "vpn, no live data";
        String id = next();
        check("live, no data: said so", get(play(id).getObject("player").getString("hls")).statusCode(), 403);
        final HttpResponse<String> lists = get(playAgain(id).getObject("player").getString("hls"));
        check("live, no data: then it comes past the VPN", lists.statusCode() + " " + get(first(get(first(lists.body())).body())).statusCode()
                + " " + route.now().own(), "200 200 true");
        // … its list came, its pieces don't
        vpn.reset();
        me.state = "vpn, no live pieces";
        final String refused = first(get(first(get(play(next()).getObject("player").getString("hls")).body())).body());
        vpn.noData = true;
        check("live, no pieces: past the VPN", get(refused).statusCode() + " " + route.now().own(), "403 true");

        // ---- many at once: all play, after one check
        vpn.reset();
        home.reset();
        vpn.player = "BOT";
        me.state = "vpn, many at once";
        final List<Future<Integer>> all = new ArrayList<>();
        for (int i = 0; i < 24; i++) {
            final String one = next();
            all.add(pool.submit(() -> play(one).getInt("http")));
        }
        int good = 0;
        for (final Future<Integer> f : all) {
            good += f.get() == 200 ? 1 : 0;
        }
        check("at once: all play", good, 24);
        check("at once: one check", home.count("generate_204"), 1);

        // ---- YouTube sends a request on: past the VPN only to itself
        home.sendsTo = "https://archive.org/somewhere";
        home.connected.clear();
        check("sent on to another site: through the VPN", net.get("https://www.youtube.com/results").responseBody().contains(vpn.ip)
                + " " + home.connected.contains("archive.org"), "true false");
        home.sendsTo = "https://rr1---sn-a.googlevideo.com/videoplayback?ip=" + home.ip;
        vpn.connected.clear();
        check("sent on within YouTube: past the VPN too", net.get("https://www.youtube.com/results").responseCode() + " "
                + vpn.connected, "200 []");
        home.sendsTo = "/results?again";
        home.asked.clear();
        check("sent on in circles: that ends", net.get("https://www.youtube.com/results").responseCode() + " " + home.asked.size(), "302 6");
        home.sendsTo = null;

        // ---- too much past the VPN, for something else than a video: that goes through the VPN, videos stay
        home.noSearch = true;
        vpn.asked.clear();
        check("429 past the VPN: asked through it", net.get("https://www.youtube.com/results").responseBody().contains(vpn.ip), true);
        check("429 past the VPN: videos stay there", play(next()).getInt("http") + " " + vpn.lookups(), "200 0");
        vpn.tooMany = true;
        try {
            net.get("https://www.youtube.com/results");
            check("429 both ways", "answered", "refused");
        } catch (final ReCaptchaException e) {
            check("429 both ways: said so", route.status().getString("why"), "both");
        }
        final JsonObject other = JsonParser.object().from(get("api/stream?url=https%3A%2F%2Farchive.org%2Fdetails%2Fx").body());
        check("429 from another site: not YouTube's", other.getString("kind") + " " + other.getString("error").startsWith("archive.org gets too many"),
                "ReCaptchaException true");
        home.noSearch = vpn.tooMany = false;

        // ---- the data breaks off halfway: the player's connection ends with it, so that it asks again
        v = play(next());
        home.breaksOff = true;
        final JsonObject broken = v;
        final Future<String> half = pool.submit(() -> {
            try {
                return sound(broken);
            } catch (final IOException e) {
                return "ends";
            }
        });
        check("breaks off: the player is told", half.get(10, TimeUnit.SECONDS), "ends");
        home.breaksOff = false;
        check("breaks off: asked again", sound(v), 206);

        // ---- the computer slept, its connections are dead
        home.sleep();
        long began = System.nanoTime();
        check("a dead connection: the way is open all the same", route.closed(route.now()) + " " + route.now().own(), "false true");
        check("a dead connection: the next one plays", play(next()).getInt("http"), 200);
        home.sleep();
        vpn.sleep();
        time.addAndGet(Route.REST_MS + 1);
        check("after a night: plays past the VPN", play(next()).getInt("http") + " " + sound(v), "200 206");
        check("after a night: other things through it", net.get("https://archive.org/details/x").responseCode(), 200);
        began = (System.nanoTime() - began) / 1_000_000_000L;
        check("after a night: at once", began < 4 ? "yes" : began + " s", "yes");

        // ---- a request that was given up (an import stops the feeds) says nothing about the way
        home.gate = new CountDownLatch(1);
        home.asked.clear();
        final Thread feed = daemon(() -> {
            try {
                net.get("https://www.youtube.com/feeds/videos.xml");
            } catch (final Exception e) {
                // given up
            }
        });
        feed.start();
        until(() -> home.count("feeds") > 0);
        feed.interrupt();
        feed.join(10_000);
        home.gate.countDown();
        home.gate = null;
        check("given up: videos stay past the VPN", route.now().own() + " " + play(next()).getInt("http") + " "
                + home.count("generate_204"), "true 200 0");
        Thread.currentThread().interrupt();
        final Route asking = new Route(choice, me, clients, time::get);
        check("given up while looking for a way: no answer", asking.refused(Route.SYSTEM) + " " + Thread.interrupted(), "false true");
        check("given up while looking for a way: the next one looks", asking.refused(Route.SYSTEM), true);

        // ---- the line was down for a moment: as soon as it is back, all is as before
        v = play(next());
        home.cut(false);
        vpn.cut(false);
        check("line down", sound(v), "502 with the wrong data");
        home.reset();
        vpn.reset();
        vpn.player = "BOT";
        check("line back: the one that was playing", sound(v), 206);
        check("line back: the next one", play(next()).getInt("http"), 200);

        // ---- taken back while something is on its way past the VPN: that ends, and nothing more goes there
        v = play(next());
        sound(v);
        home.gate = new CountDownLatch(1);
        home.asked.clear();
        final JsonObject last = v;
        final Future<String> waiting = pool.submit(() -> sound(last));
        until(() -> home.count("videoplayback") > 0);
        home.asked.clear();
        home.connected.clear();
        choose("off");
        if (Runtime.version().feature() < 21) {
            home.cut(false);              // (Java can't end them itself)
        }
        check("taken back: what was on its way", waiting.get(20, TimeUnit.SECONDS).startsWith("429"), true);
        check("taken back: nothing more past the VPN", home.asked + " " + home.connected, "[] []");
        home.gate.countDown();
        home.reset();
        choose("on");
        check("allowed again: plays", play(next()).getInt("http"), 200);

        // ---- no VPN: nothing to go around
        vpn.reset();
        home.reset();
        vpn.player = "BOT";
        me.vpn = false;
        me.state = "no vpn";
        v = play(next());
        check("no VPN: refused", v.getInt("http") + " " + v.getObject("route").getString("why"), "429 none");
        check("no VPN: not blamed on one", v.getString("error").contains("your VPN"), false);
        check("no VPN: nothing else tried", home.connected, "[]");
        for (final String how : List.of("SORRY", "NOT_AVAILABLE")) {
            vpn.player = how;
            v = play(next());
            check("no VPN, " + how + ": said so", v.getInt("http") + " " + v.getObject("route").getString("why") + " "
                    + v.getString("error").contains("YouTube refuses the internet connection you’re on"), "429 none true");
        }
        vpn.player = "LATER";
        v = play(next());
        check("no VPN: YouTube's own words", v.getInt("http") + " " + v.getString("error"),
                "404 This content isn’t available, try again later.");

        // ---- names and addresses
        check("media address", Route.mediaFor("https://r1.googlevideo.com/videoplayback?a=1&ip=2001%3Adb8%3A%3A1&ipbits=0"), "2001:db8::1");
        check("media address, live", Route.mediaFor("https://r1.googlevideo.com/videoplayback/id/x/ip/192.0.2.1/itag/9"), "192.0.2.1");
        check("media address, none", Route.mediaFor("https://www.youtube.com/watch?ip=192.0.2.1"), null);
        for (final String u : List.of("https://www.youtube.com/x", "https://youtubei.googleapis.com/x", "https://rr1---sn-a.googlevideo.com/x")) {
            check(u, Route.isYouTube(URI.create(u)), true);
        }
        for (final String u : List.of("https://archive.org/x", "https://notyoutube.com/x", "https://youtube.com.example.org/x", "http://192.0.2.1/x",
                "https://www.googleapis.com/x")) {
            check(u, Route.isYouTube(URI.create(u)), false);
        }
        check("robot check", Route.robotCheck(new RuntimeException(new SignInConfirmNotBotException("x"))), true);
        check("429", Route.robotCheck(new ReCaptchaException("x", "https://www.youtube.com/y")), true);
        check("429 from another site", Route.refusal(new ReCaptchaException("x", "https://archive.org/y")), false);
        check("private", Route.refusal(new ContentNotAvailableException("Got error LOGIN_REQUIRED: \"Private video\"")), false);
        check("a page, not an age", Route.refusal(new ContentNotAvailableException("Got error LOGIN_REQUIRED: \"Sign in to see this page\"")), true);
        check("gone", Route.refusal(new ContentNotAvailableException("Got error ERROR: \"This video is unavailable\"")), false);
        check("gone: clear", Route.unclear(new ContentNotAvailableException("Got error ERROR: \"This video is unavailable\"")), false);
        final var html = java.net.http.HttpHeaders.of(java.util.Map.of("content-type", List.of("text/html; charset=UTF-8")), (a, b) -> true);
        final var json = java.net.http.HttpHeaders.of(java.util.Map.of("content-type", List.of("application/json; charset=UTF-8")), (a, b) -> true);
        final URI api = URI.create("https://youtubei.googleapis.com/youtubei/v1/player?id=x");
        check("sorry", Route.sorry(api, 403, html), true);
        check("sorry: not an error of its own", Route.sorry(api, 403, json) + " " + Route.sorry(api, 500, html), "false false");
        check("sorry: not a page of the site", Route.sorry(URI.create("https://www.youtube.com/watch?v=x"), 403, html), false);
        check("sorry: not another site", Route.sorry(URI.create("https://archive.org/youtubei/x"), 403, html), false);

        // ---- a piece of a live stream that stops right after its headers
        vpn.reset();
        Net.stallMs = 500;
        final String going = first(get(first(get(play(next()).getObject("player").getString("hls")).body())).body());
        final Future<Integer> stuck = pool.submit(() ->
                get(going.replace("%2Fvideoplayback%2F", "%2Fvideoplayback%2Fid%2Fstuck%2F")).statusCode());
        check("live, a stuck piece: given up", stuck.get(10, TimeUnit.SECONDS), 504);

        thisComputer();
        engine.stop();
        try (Stream<Path> files = Files.walk(tmp)) {
            files.sorted(Collections.reverseOrder()).forEach(p -> p.toFile().delete());
        }
        System.out.println("YouTube past a VPN: " + (checks - failed) + " of " + checks + " checks passed");
        System.exit(failed == 0 ? 0 : 1);
    }

    /** The real thing, as far as it goes without the internet: a request that leaves from a chosen address. */
    private static void thisComputer() throws Exception {
        final Route.Network real = new Route.ThisComputer();
        check("this computer: no loopback among its own", real.own().stream().anyMatch(InetAddress::isLoopbackAddress), false);
        check("this computer: the same twice", real.state(), real.state());
        final HttpServer s = HttpServer.create(new InetSocketAddress(InetAddress.getByAddress(new byte[4]), 0), 0);
        s.createContext("/", ex -> json(ex, ex.getRemoteAddress().getAddress().getHostAddress()));
        s.start();
        InetAddress from = InetAddress.getByAddress(new byte[]{127, 0, 0, 2});    // Linux has these; the Mac only .1
        try (ServerSocket x = new ServerSocket(0, 0, from)) {
            // it does
        } catch (final IOException e) {
            from = real.own().isEmpty() ? InetAddress.getLoopbackAddress() : real.own().get(0);
        }
        final Route r = new Route(null);
        final HttpClient c = r.client(new Route.Way(from));
        if (Runtime.version().feature() >= 19) {
            check("a request leaves from the address it should", c.send(HttpRequest.newBuilder(URI.create("http://"
                    + (from.getHostAddress().equals("127.0.0.2") ? "127.0.0.1" : from.getHostAddress()) + ":"
                    + s.getAddress().getPort() + "/")).build(), HttpResponse.BodyHandlers.ofString()).body(), from.getHostAddress());
        } else {
            check("before Java 19: as the system does", c == r.client(Route.SYSTEM), true);
        }
        s.stop(0);
    }
}
