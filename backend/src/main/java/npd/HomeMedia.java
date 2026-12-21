package npd;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonWriter;

import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.services.home.HomeMediaConfig;
import org.schabi.newpipe.extractor.services.home.HomeMediaException;
import org.schabi.newpipe.extractor.services.home.MacHome;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Home Media on the Mac: the family's movies, shows, courses and music on their Jellyfin server,
 * as NewPipe Sync has them on the phone. The browsing is NewPipe Sync's own code (the Home Media
 * service, android/extractor/home); this class is the Mac's part of it: the sign-in (kept in
 * home-media.json, readable by this user only), finding the server on the home network (the Mac
 * has no Tailscale: the address that worked last, then Jellyfin's discovery, then a look round
 * the home network for the family server's id), what the Mac's player can play of an item, and
 * telling the server where you are, so Continue watching and the TV pick up where you stopped.
 */
final class HomeMedia {
    /** Converted qualities, as on the phone: label, height, width, video bits per second. */
    private static final Object[][] LADDER = {
            {"1080p", 1080, 1920, 4_000_000},
            {"720p", 720, 1280, 1_800_000},
            {"480p", 480, 854, 1_000_000},
            {"360p", 360, 640, 600_000},
    };
    private static final int AUDIO_BPS = 160_000;
    private static final long SPEED_TTL_MS = 10 * 60_000;
    private static final long CODE_TTL_MS = 10 * 60_000;

    private final Path file;
    private final HttpDownloader downloader;
    private final String builtIn;
    private final String familyServerId;
    private final ExecutorService background = Executors.newSingleThreadExecutor(r -> {
        final Thread t = new Thread(r, "home-media");
        t.setDaemon(true);
        return t;
    });
    private JsonObject state;
    private volatile long speedBps;
    private volatile long speedAt;
    private String codeSecret;
    private String codeAddress;
    private String code;
    private long codeAt;
    private volatile boolean kiosksKnown;

    HomeMedia(final Path dataDir, final HttpDownloader downloader) {
        this.file = dataDir.resolve("home-media.json");
        this.downloader = downloader;
        final Properties p = new Properties();
        try (InputStream in = HomeMedia.class.getResourceAsStream("/npd/upstream.properties")) {
            if (in != null) {
                p.load(in);
            }
        } catch (final IOException ignored) {
            // the built-in address stays empty
        }
        this.builtIn = strip(p.getProperty("home_media_server", "").trim());
        this.familyServerId = p.getProperty("home_media_server_id", "").trim();
        JsonObject s;
        try {
            s = Files.exists(file) ? JsonParser.object().from(Files.readString(file)) : new JsonObject();
        } catch (final Exception e) {
            s = new JsonObject();
        }
        state = s;
        if (state.getString("deviceId", "").isEmpty()) {
            state.put("deviceId", "newpipe-desktop-" + HexFormat.of().formatHex(new SecureRandom().generateSeed(8)));
            save();
        }
        configure();
        if (signedIn()) {
            background.execute(this::refreshKiosks);
        }
    }

    // ------------------------------------------------------------------ state

    private synchronized void configure() {
        final Set<String> addresses = new LinkedHashSet<>();
        for (final String key : new String[]{"lan", "custom"}) {
            final String a = state.getString(key, "");
            if (!a.isBlank()) {
                addresses.add(strip(a));
            }
        }
        if (!builtIn.isEmpty()) {
            addresses.add(builtIn);
        }
        HomeMediaConfig.configure(builtIn, new ArrayList<>(addresses), state.getString("token", ""),
                state.getString("userId", ""), state.getString("deviceId", ""), deviceName(),
                Server.VERSION);
        HomeMediaConfig.setServerId(serverId());
        HomeMediaConfig.setMoviesView(state.getString("moviesCategory", ""), state.getString("moviesSort", ""));
    }

    /**
     * How Movies is shown, as on the phone: a category (all, Kids &amp; family, a genre; those the
     * last look at Movies found, with counts) and an order. Kept here, in home-media.json.
     */
    JsonObject moviesView() {
        final JsonArray categories = new JsonArray();
        for (final String[] c : HomeMediaConfig.movieCategories()) {
            categories.add(obj("id", c[0], "label", HomeMediaConfig.movieCategoryLabel(c[0]), "count", Long.parseLong(c[1])));
        }
        final JsonArray sorts = new JsonArray();
        for (final String[] o : HomeMediaConfig.movieSorts()) {
            sorts.add(obj("id", o[0], "label", o[1]));
        }
        return obj("category", HomeMediaConfig.moviesCategory(),
                "categoryLabel", HomeMediaConfig.movieCategoryLabel(HomeMediaConfig.moviesCategory()),
                "sort", HomeMediaConfig.moviesSort(), "sortLabel", HomeMediaConfig.movieSortLabel(HomeMediaConfig.moviesSort()),
                "categories", categories, "sorts", sorts);
    }

    synchronized void setMoviesView(final String category, final String sort) {
        if (category != null) {
            state.put("moviesCategory", category);
        }
        if (sort != null) {
            state.put("moviesSort", sort);
        }
        save();
        HomeMediaConfig.setMoviesView(state.getString("moviesCategory", ""), state.getString("moviesSort", ""));
    }

    private String serverId() {
        final String s = state.getString("serverId", "");
        return s.isEmpty() ? familyServerId : s;
    }

    private static String deviceName() {
        return System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("mac") ? "Mac" : "Linux computer";
    }

    private synchronized void save() {
        try {
            final Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, JsonWriter.string(state));
            try {
                Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------"));
            } catch (final UnsupportedOperationException ignored) {
                // not a POSIX file system
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (final IOException e) {
            System.err.println("home-media.json not saved: " + e);
        }
    }

    boolean signedIn() {
        return HomeMediaConfig.isSignedIn();
    }

    synchronized String token() {
        return state.getString("token", "");
    }

    synchronized String deviceId() {
        return state.getString("deviceId", "");
    }

    /** What the window shows in Settings → Home Media and on the Home Media page. */
    synchronized JsonObject status() {
        final JsonObject o = new JsonObject();
        o.put("signedIn", signedIn());
        o.put("user", state.getString("userName", ""));
        o.put("lan", state.getString("lan", ""));
        o.put("custom", state.getString("custom", ""));
        o.put("builtIn", builtIn);
        o.put("kiosks", new JsonArray(HomeMediaConfig.getKiosks()));
        o.put("kiosksKnown", kiosksKnown);
        if (code != null && System.currentTimeMillis() - codeAt < CODE_TTL_MS) {
            o.put("code", code);
        }
        return o;
    }

    /** Which categories have something in them (network). */
    void refreshKiosks() {
        if (!signedIn()) {
            return;
        }
        try {
            address();
            HomeMediaConfig.setKiosks(HomeMediaConfig.fetchAvailableKiosks());
            kiosksKnown = true;
        } catch (final Exception e) {
            System.err.println("home media categories: " + e.getMessage());
        }
    }

    List<String> kiosks() {
        if (!kiosksKnown && signedIn()) {
            refreshKiosks();
        }
        return HomeMediaConfig.getKiosks();
    }

    // ------------------------------------------------------------------ finding the server

    /**
     * The address to use now (network). When none of the known ones answers, looks for the server
     * on the home network and remembers where it found it.
     */
    String address() throws ExtractionException {
        try {
            return HomeMediaConfig.address();
        } catch (final ExtractionException e) {
            final String found = findOnNetwork();
            if (found == null) {
                throw new HomeMediaException("Can't reach your home media server. Join your home"
                        + " Wi-Fi (or turn on Tailscale), then try again.");
            }
            synchronized (this) {
                state.put("lan", found);
                save();
                configure();
            }
            return HomeMediaConfig.address();
        }
    }

    private String findOnNetwork() {
        final String id = serverId();
        final String found = HomeMediaConfig.discover(id);   // Jellyfin's own discovery (UDP 7359)
        if (found != null && HomeMediaConfig.reachable(found)) {
            return found;
        }
        return scan(id);
    }

    /**
     * Asks every address on the home network (the /24 around each of this computer's private
     * addresses) whether it is the family's Jellyfin, on its usual port. Jellyfin's discovery
     * often doesn't get through (a VPN on the Mac, the laptop's firewall).
     */
    private static String scan(final String wantedId) {
        final List<String> hosts = new ArrayList<>();
        try {
            for (final NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback() || nif.isPointToPoint()) {
                    continue;
                }
                for (final InterfaceAddress ia : nif.getInterfaceAddresses()) {
                    if (!(ia.getAddress() instanceof Inet4Address) || !ia.getAddress().isSiteLocalAddress()
                            || ia.getNetworkPrefixLength() > 30 || ia.getNetworkPrefixLength() < 16) {
                        continue;
                    }
                    final byte[] b = ia.getAddress().getAddress();
                    for (int i = 1; i < 255; i++) {
                        if (i != (b[3] & 0xff)) {
                            hosts.add((b[0] & 0xff) + "." + (b[1] & 0xff) + "." + (b[2] & 0xff) + "." + i);
                        }
                    }
                }
            }
        } catch (final IOException e) {
            return null;
        }
        if (hosts.isEmpty()) {
            return null;
        }
        final ExecutorService pool = Executors.newFixedThreadPool(64, r -> {
            final Thread t = new Thread(r, "home-media-scan");
            t.setDaemon(true);
            return t;
        });
        try {
            final List<Future<String>> answers = new ArrayList<>();
            for (final String h : hosts) {
                answers.add(pool.submit(() -> probe("http://" + h + ":8096", wantedId)));
            }
            for (final Future<String> f : answers) {
                try {
                    final String a = f.get(6, TimeUnit.SECONDS);
                    if (a != null) {
                        return a;
                    }
                } catch (final Exception ignored) {
                    // no answer from that one
                }
            }
            return null;
        } finally {
            pool.shutdownNow();
        }
    }

    /** {@code base} when a Jellyfin with that id (any, when empty) answers there, else null. */
    private static String probe(final String base, final String wantedId) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(base + "/System/Info/Public").openConnection();
            c.setConnectTimeout(700);
            c.setReadTimeout(2000);
            if (c.getResponseCode() != 200) {
                return null;
            }
            final String body;
            try (InputStream in = c.getInputStream()) {
                body = new String(in.readNBytes(64 * 1024), StandardCharsets.UTF_8);
            }
            final JsonObject o = JsonParser.object().from(body);
            return wantedId.isEmpty() || wantedId.equalsIgnoreCase(o.getString("Id", "")) ? base : null;
        } catch (final Exception e) {
            return null;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    /** A server address typed in Settings (or "" to forget it). Network: checks it answers. */
    synchronized JsonObject setAddress(final String typed) throws Exception {
        String a = typed == null ? "" : typed.trim();
        if (!a.isEmpty()) {
            if (!a.startsWith("http://") && !a.startsWith("https://")) {
                a = "http://" + a;
            }
            a = strip(a);
            final URI u = URI.create(a);
            if (u.getHost() == null) {
                throw new IllegalArgumentException("That is not a server address.");
            }
            if (u.getPort() < 0 && "http".equals(u.getScheme()) && probe(a, "") == null && probe(a + ":8096", "") != null) {
                a = a + ":8096";
            }
            if (probe(a, "") == null) {
                throw new IllegalArgumentException("No Jellyfin server answers at " + a + ".");
            }
        }
        state.put("custom", a);
        save();
        configure();
        return status();
    }

    // ------------------------------------------------------------------ signing in

    /** Starts Quick Connect: returns the code to approve in a signed-in Jellyfin app. Network. */
    JsonObject startCode() throws Exception {
        final String base = address();
        final String[] sc = HomeMediaConfig.quickConnectStart(base);
        synchronized (this) {
            codeSecret = sc[0];
            code = sc[1];
            codeAddress = base;
            codeAt = System.currentTimeMillis();
        }
        return status();
    }

    /** Whether the code was approved yet; signs in when it was. Network. */
    JsonObject pollCode() throws Exception {
        final String secret;
        final String base;
        synchronized (this) {
            if (codeSecret == null || System.currentTimeMillis() - codeAt > CODE_TTL_MS) {
                code = null;
                codeSecret = null;
                final JsonObject o = status();
                o.put("expired", true);
                return o;
            }
            secret = codeSecret;
            base = codeAddress;
        }
        if (HomeMediaConfig.quickConnectApproved(base, secret)) {
            final HomeMediaConfig.Account a = HomeMediaConfig.quickConnectFinish(base, secret);
            signedIn(a, base);
        }
        return status();
    }

    synchronized void cancelCode() {
        code = null;
        codeSecret = null;
    }

    /** Signs in with a user name and password (typed in the window; only the token is kept). */
    JsonObject signIn(final String user, final String password) throws Exception {
        if (user == null || user.isBlank()) {
            throw new IllegalArgumentException("Type your user name.");
        }
        final String base = address();
        signedIn(HomeMediaConfig.signIn(base, user.trim(), password == null ? "" : password), base);
        return status();
    }

    private void signedIn(final HomeMediaConfig.Account a, final String base) {
        if (a.token.isEmpty() || a.userId.isEmpty()) {
            throw new IllegalStateException("The server didn't sign you in.");
        }
        final String id = HomeMediaConfig.serverIdOf(base);
        synchronized (this) {
            state.put("token", a.token);
            state.put("userId", a.userId);
            state.put("userName", a.userName);
            if (!id.isEmpty()) {
                state.put("serverId", id);
            }
            if (!base.equals(builtIn) && !base.equals(state.getString("custom", ""))) {
                state.put("lan", base);
            }
            code = null;
            codeSecret = null;
            save();
            configure();
        }
        kiosksKnown = false;
        background.execute(this::refreshKiosks);
    }

    /** Signs out here (and ends the sign-in on the server, when it can be reached). */
    JsonObject signOut() {
        final String token;
        synchronized (this) {
            token = state.getString("token", "");
        }
        if (!token.isEmpty()) {
            try {
                final String base = HomeMediaConfig.address();
                downloader.client().send(HttpRequest.newBuilder(URI.create(base + "/Sessions/Logout"))
                        .timeout(Duration.ofSeconds(5)).header("Authorization", authorization(token))
                        .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.discarding());
            } catch (final Exception ignored) {
                // signed out here anyway
            }
        }
        synchronized (this) {
            state.remove("token");
            state.remove("userId");
            state.remove("userName");
            save();
            configure();
        }
        kiosksKnown = false;
        return status();
    }

    /**
     * Jellyfin's sign-in header for this computer: the same client name as Home Media's own
     * requests (HomeMediaConfig), so the server sees one device for this Mac, not two.
     */
    String authorization(final String withToken) {
        return "MediaBrowser Client=\"NewPipe Sync\", Device=\"" + deviceName() + "\", DeviceId=\""
                + deviceId().replace("\"", "") + "\", Version=\"" + Server.VERSION + "\""
                + (withToken.isEmpty() ? "" : ", Token=\"" + withToken + "\"");
    }

    // ------------------------------------------------------------------ playing

    /**
     * Tells the server where you are ("start", "progress" every 15 s and on pause, "stop"), so
     * Continue watching and the other apps know, and a conversion stops when you stop.
     */
    void report(final JsonObject j) {
        final String id = itemId(j.getString("url", ""));
        if (id == null || !signedIn()) {
            return;
        }
        final String path = switch (j.getString("event", "progress")) {
            case "start" -> "/Sessions/Playing";
            case "stop" -> "/Sessions/Playing/Stopped";
            default -> "/Sessions/Playing/Progress";
        };
        final String method = switch (j.getString("kind", "")) {
            case "original" -> "DirectPlay";
            case "remux" -> "DirectStream";
            default -> "Transcode";
        };
        final JsonObject body = new JsonObject();
        body.put("ItemId", id);
        body.put("CanSeek", true);
        body.put("PlayMethod", method);
        if (!j.getString("mediaSourceId", "").isEmpty()) {
            body.put("MediaSourceId", j.getString("mediaSourceId"));
        }
        if (!j.getString("playSessionId", "").isEmpty()) {
            body.put("PlaySessionId", j.getString("playSessionId"));
        }
        body.put("PositionTicks", Math.max(0, j.getLong("ms", 0)) * 10_000L);
        body.put("IsPaused", j.getBoolean("paused", false));
        final String json = JsonWriter.string(body);
        background.execute(() -> {
            try {
                HomeMediaConfig.report(path, json);
            } catch (final Exception e) {
                System.err.println("home media report " + path + ": " + e.getMessage());
            }
        });
    }

    /** The Jellyfin item id in a Home Media link, or null. */
    static String itemId(final String url) {
        final java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?:details\\?id=|list\\?parentId=)([0-9a-fA-F]{32})").matcher(url);
        return m.find() ? m.group(1).toLowerCase(Locale.ROOT) : null;
    }

    /** How fast the server sends to this computer (bits per second; 0 when unknown). Network. */
    long speed() {
        if (System.currentTimeMillis() - speedAt < SPEED_TTL_MS && speedBps > 0) {
            return speedBps;
        }
        try {
            final String base = address();
            final long size = 2_000_000;
            final long start = System.nanoTime();
            final HttpResponse<InputStream> r = downloader.client().send(HttpRequest.newBuilder(
                            URI.create(base + "/Playback/BitrateTest?size=" + size)).timeout(Duration.ofSeconds(20))
                    .header("Authorization", authorization(token())).GET().build(), HttpResponse.BodyHandlers.ofInputStream());
            long got = 0;
            try (InputStream in = r.body()) {
                final byte[] buf = new byte[64 * 1024];
                for (int n; (n = in.read(buf)) > 0; ) {
                    got += n;
                }
            }
            final double seconds = Math.max((System.nanoTime() - start) / 1e9, 0.001);
            if (r.statusCode() == 200 && got > 100_000) {
                speedBps = (long) (got * 8 / seconds);
                speedAt = System.currentTimeMillis();
            }
        } catch (final Exception e) {
            System.err.println("home media speed test: " + e.getMessage());
        }
        return speedBps;
    }

    /**
     * What the Mac's player can play of one movie, episode, lesson or song, best first, and which
     * of them to start with. {@code caps}: what this Mac's web engine plays besides H.264 and AAC
     * ("hevc", "av1", "ac3", "eac3", "flac", "opus"), as the window found out. Paths go through
     * this engine ("hm/…", which adds the sign-in and follows the server to its current address).
     */
    JsonObject player(final String id, final Set<String> caps) throws Exception {
        address();
        final JsonObject item = MacHome.item(id);
        final JsonObject out = sources(item, caps, deviceId());
        if (out.getArray("sources").size() > 1) {
            // start with the best that keeps ahead of the connection (Smart Play's choice on the phone)
            final long speed = speed();
            out.put("default", pick(out.getArray("sources"), speed));
            out.put("speed", speed);
        }
        return out;
    }

    /** The first source whose bits per second fit 85% of {@code speed} (any when unknown), else the smallest. */
    static String pick(final JsonArray list, final long speed) {
        for (final Object o : list) {
            final JsonObject s = (JsonObject) o;
            if (speed <= 0 || s.getLong("bps", 0) <= speed * 0.85) {
                return s.getString("id");
            }
        }
        return list.isEmpty() ? null : ((JsonObject) list.get(list.size() - 1)).getString("id");
    }

    /**
     * What the Mac's player can play of {@code item} (the server's description of it, with
     * MediaSources), best first: {sources, audio, default, itemId, mediaSourceId, serverResumeMs}.
     * No network: the tests check it with made-up items (backend/test).
     */
    static JsonObject sources(final JsonObject item, final Set<String> caps, final String deviceId) {
        final String id = item.getString("Id", "");
        final JsonArray sources = item.getArray("MediaSources");
        final JsonObject source = sources == null || sources.isEmpty() ? null : sources.getObject(0);
        final JsonObject out = new JsonObject();
        final JsonArray list = new JsonArray();
        out.put("sources", list);
        final JsonObject data = item.getObject("UserData");
        out.put("serverResumeMs", data == null ? 0 : data.getLong("PlaybackPositionTicks", 0) / 10_000L);
        if (source == null) {
            return out;
        }
        final String msid = source.getString("Id", id);
        out.put("itemId", id);
        out.put("mediaSourceId", msid);
        final String common = "&MediaSourceId=" + enc(msid) + "&DeviceId=" + enc(deviceId);
        final String type = item.getString("Type", "");
        final boolean audioItem = "Audio".equals(type) || "AudioBook".equals(type);
        final JsonObject video = audioItem ? null : first(source, "Video");
        final JsonObject audio = defaultAudio(source);
        final String acodec = audio == null ? "" : lower(audio.getString("Codec", ""));
        final String audioIndex = audio == null ? "" : "&AudioStreamIndex=" + audio.getInt("Index", 0);
        final String container = lower(source.getString("Container", ""));
        final Set<String> macAudio = new LinkedHashSet<>(List.of("aac", "mp3", "alac"));
        for (final String c : new String[]{"ac3", "eac3", "flac", "opus"}) {
            if (caps.contains(c)) {
                macAudio.add(c);
            }
        }
        final boolean audioOk = audio == null || macAudio.contains(acodec);

        // sound alone: songs as they are when the Mac plays the file, else AAC made by the server
        final String audioFile = audioFileType(container, acodec, caps);
        if (audioItem && audioFile != null) {
            out.put("audio", obj("url", "hm/Audio/" + id + "/stream?static=true" + common, "mime", audioFile,
                    "kind", "original"));
        } else if (audio != null) {
            out.put("audio", obj("url", "hm/Audio/" + id + "/master.m3u8?AudioCodec=aac" + audioIndex
                            + "&AudioBitrate=192000&TranscodingMaxAudioChannels=2&SegmentContainer=ts" + common,
                    "mime", "application/x-mpegurl", "kind", "transcode"));
        }
        if (video == null) {
            if (out.get("audio") instanceof JsonObject a) {
                final JsonObject s = new JsonObject(a);
                s.put("id", "audio");
                s.put("label", "Sound");
                s.put("bps", audio == null ? 0 : audio.getLong("BitRate", 0));
                list.add(s);
                out.put("default", "audio");
            }
            return out;
        }

        final String vcodec = lower(video.getString("Codec", ""));
        final int width = video.getInt("Width", 0);
        final String label = MacHome.label(width, video.getInt("Height", 0));
        final int labelHeight = Integer.parseInt(label.replace("p", ""));
        final long audioBps = audio == null ? 0 : Math.max(audio.getLong("BitRate", 0), 128_000);
        final long sourceBps = sourceVideoBitrate(item, source, video);
        final Set<String> macVideo = new LinkedHashSet<>(List.of("h264"));
        if (caps.contains("hevc")) {
            macVideo.add("hevc");
        }
        if (caps.contains("av1")) {
            macVideo.add("av1");
        }
        final boolean mp4 = container.contains("mp4") || container.contains("m4v") || container.contains("mov");
        final boolean direct = mp4 && macVideo.contains(vcodec) && audioOk;
        final boolean copy = !direct && ("h264".equals(vcodec) || "hevc".equals(vcodec) && caps.contains("hevc"));
        if (direct) {
            list.add(obj("id", "original", "kind", "original", "label", label + " · original",
                    "url", "hm/Videos/" + id + "/stream?static=true" + common, "mime", "video/mp4",
                    "height", labelHeight, "bps", sourceBps + audioBps));
        } else if (copy) {
            // the picture as it is, put into pieces the Mac plays (the file's own container or
            // sound isn't one the Mac plays): no quality lost, and little work for the server
            final StringBuilder ac = new StringBuilder("aac");   // what the sound may stay as
            for (final String c : new String[]{"ac3", "eac3"}) {
                if (macAudio.contains(c)) {
                    ac.append(',').append(c);
                }
            }
            list.add(obj("id", "remux", "kind", "remux", "label", label + " · original",
                    "url", "hm/Videos/" + id + "/master.m3u8?VideoCodec=" + vcodec + "&AudioCodec=" + ac + audioIndex
                            + "&AllowVideoStreamCopy=true&AllowAudioStreamCopy=true&VideoBitrate="
                            + Math.max(sourceBps * 2, 20_000_000L) + "&AudioBitrate=" + Math.max(audioBps, 192_000)
                            + "&TranscodingMaxAudioChannels=6&SegmentContainer=mp4&MinSegments=1" + common,
                    "mime", "application/x-mpegurl", "height", labelHeight, "bps", sourceBps + audioBps));
        }
        final boolean original = direct || copy;
        for (final Object[] rung : LADDER) {
            final String rungLabel = (String) rung[0];
            final int height = (int) rung[1];
            final int bps = (int) rung[3];
            if (height > Math.max(labelHeight, 360)
                    || original && (rungLabel.equals(label) || bps >= sourceBps * 0.9)) {
                continue;   // no bigger than the original, and one entry per quality
            }
            list.add(obj("id", "h264-" + height, "kind", "transcode", "label", rungLabel,
                    "url", "hm/Videos/" + id + "/master.m3u8?VideoCodec=h264&AudioCodec=aac" + audioIndex
                            + "&VideoBitrate=" + bps + "&AudioBitrate=" + AUDIO_BPS + "&MaxWidth=" + rung[2]
                            + "&MaxHeight=" + height + "&TranscodingMaxAudioChannels=2&SegmentContainer=ts"
                            + "&MinSegments=1&BreakOnNonKeyFrames=True" + common,
                    "mime", "application/x-mpegurl", "height", height, "bps", bps + AUDIO_BPS));
        }
        out.put("default", list.isEmpty() ? null : ((JsonObject) list.get(0)).getString("id"));
        return out;
    }

    /**
     * The type of a song's file when the window's player takes it as it is, else null (then the
     * server makes AAC of it). Not MP3: WebKit's own player stops MP3s from a server at once
     * (it takes them for a fraction of a second long); the AAC copy plays.
     */
    private static String audioFileType(final String container, final String codec, final Set<String> caps) {
        return switch (codec) {
            case "aac", "alac" -> container.contains("m4a") || container.contains("mp4") || container.contains("m4b")
                    ? "audio/mp4" : null;
            case "flac" -> caps.contains("flac") && container.contains("flac") ? "audio/flac" : null;
            case "pcm_s16le", "pcm_s24le" -> container.contains("wav") ? "audio/wav" : null;
            case "opus" -> caps.contains("opus") && container.contains("ogg") ? "audio/ogg" : null;
            default -> null;
        };
    }

    private static JsonObject first(final JsonObject source, final String type) {
        final JsonArray streams = source.getArray("MediaStreams");
        if (streams != null) {
            for (final Object o : streams) {
                if (o instanceof JsonObject s && type.equals(s.getString("Type"))) {
                    return s;
                }
            }
        }
        return null;
    }

    private static JsonObject defaultAudio(final JsonObject source) {
        final int wanted = source.getInt("DefaultAudioStreamIndex", -1);
        final JsonArray streams = source.getArray("MediaStreams");
        if (streams != null) {
            for (final Object o : streams) {
                if (o instanceof JsonObject s && "Audio".equals(s.getString("Type")) && s.getInt("Index", -2) == wanted) {
                    return s;
                }
            }
        }
        return first(source, "Audio");
    }

    /** The original's video bits per second: file size over length, less its sound. */
    private static long sourceVideoBitrate(final JsonObject item, final JsonObject source, final JsonObject video) {
        final long seconds = item.getLong("RunTimeTicks", 0) / 10_000_000L;
        final long fromSize = seconds > 0 ? source.getLong("Size", 0) * 8 / seconds : 0;
        final long total = Math.max(fromSize, source.getLong("Bitrate", 0));
        long audioBps = 0;
        final JsonArray streams = source.getArray("MediaStreams");
        if (streams != null) {
            for (final Object o : streams) {
                if (o instanceof JsonObject s && "Audio".equals(s.getString("Type"))) {
                    audioBps += s.getLong("BitRate", 0);
                }
            }
        }
        final long estimate = total > 0 ? total - audioBps : video.getLong("BitRate", 0);
        return Math.max(Math.max(estimate, video.getLong("BitRate", 0)), 100_000);
    }

    /** The original file, for Downloads: its address now (with the sign-in) and its extension. */
    JsonObject originalFile(final String id) throws Exception {
        final String base = address();
        final JsonObject item = MacHome.item(id);
        final JsonArray sources = item.getArray("MediaSources");
        if (sources == null || sources.isEmpty()) {
            throw new HomeMediaException("This has no file to download.");
        }
        final JsonObject source = sources.getObject(0);
        String path = source.getString("Path", item.getString("Path", ""));
        String ext = path.contains(".") ? path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
        if (ext.isEmpty() || ext.length() > 5 || ext.contains("/")) {
            ext = lower(source.getString("Container", "mp4")).split(",")[0];
        }
        final String type = item.getString("Type", "");
        final boolean audioItem = "Audio".equals(type) || "AudioBook".equals(type);
        final String url = base + (audioItem ? "/Audio/" : "/Videos/") + id + "/stream?static=true&MediaSourceId="
                + enc(source.getString("Id", id)) + "&DeviceId=" + enc(deviceId()) + "&ApiKey=" + token();
        return obj("url", url, "ext", ext, "size", source.getLong("Size", -1), "name", item.getString("Name", ""));
    }

    // ------------------------------------------------------------------ helpers

    static String enc(final String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String lower(final String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }

    private static String strip(final String s) {
        String r = s;
        while (r.endsWith("/")) {
            r = r.substring(0, r.length() - 1);
        }
        return r;
    }

    private static JsonObject obj(final Object... kv) {
        final JsonObject o = new JsonObject();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            o.put((String) kv[i], kv[i + 1]);
        }
        return o;
    }

    void shutdown() {
        background.shutdownNow();
    }
}
