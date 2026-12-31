package npd;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonWriter;

import npd.shuffle.SmartOrder;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.ListExtractor.InfoItemsPage;
import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.channel.ChannelInfo;
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo;
import org.schabi.newpipe.extractor.comments.CommentsInfo;
import org.schabi.newpipe.extractor.comments.CommentsInfoItem;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException;
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException;
import org.schabi.newpipe.extractor.exceptions.PaidContentException;
import org.schabi.newpipe.extractor.exceptions.ParsingException;
import org.schabi.newpipe.extractor.exceptions.PrivateContentException;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException;
import org.schabi.newpipe.extractor.kiosk.KioskInfo;
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler;
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler;
import org.schabi.newpipe.extractor.localization.ContentCountry;
import org.schabi.newpipe.extractor.localization.Localization;
import org.schabi.newpipe.extractor.playlist.PlaylistInfo;
import org.schabi.newpipe.extractor.services.archive.MacArchive;
import org.schabi.newpipe.extractor.services.home.HomeFilm;
import org.schabi.newpipe.extractor.services.home.HomeFilms;
import org.schabi.newpipe.extractor.services.home.HomeLibrary;
import org.schabi.newpipe.extractor.services.home.HomeMediaConfig;
import org.schabi.newpipe.extractor.services.home.HomePictures;
import org.schabi.newpipe.extractor.services.home.MacHome;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamSegment;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.extractor.stream.SubtitlesStream;
import org.schabi.newpipe.extractor.stream.VideoStream;
import org.schabi.newpipe.music.MusicSong;
import org.schabi.newpipe.music.SongsLike;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;

/** The local web server the app window talks to (127.0.0.1 only, behind a secret path). */
final class Server {
    static final String VERSION = "1.9.3";
    private static final StreamingService YT = ServiceList.YouTube;
    /** "Me at the zoo": there for everybody, but not for an address that YouTube refuses. (Some famous ones are even there.) */
    static final String KNOWN_VIDEO = "https://www.youtube.com/watch?v=jNQXAC9IVRw";
    private static final long INFO_TTL_MS = 3L * 3600 * 1000; // stream addresses last about 6 h
    private static final long LIVE_FRESH_MS = 10 * 60_000;    // a live stream's that are this young haven't run out
    // How the extractor passes on YouTube's own reason: Got error LIVE_STREAM_OFFLINE: "This live…"
    private static final java.util.regex.Pattern YT_REASON =
            java.util.regex.Pattern.compile("Got error ([A-Z_]+): \"(.*)\"", java.util.regex.Pattern.DOTALL);

    private final Db db;
    private final Settings settings;
    private final HttpDownloader downloader;
    private final FeedUpdater feed;
    private final Downloads downloads;
    private final BackupIO backups;
    private final PhoneSync phoneSync;
    private final Upstream upstream;
    private final Ahead ahead;
    private volatile Set<String> aheadCaps = Set.of();     // what the window plays (its CAPS)
    private final Internet internet = new Internet();
    private final HomeMedia home;
    private final Films films;
    private final HomeSaves saves;
    private final Torrents torrents;
    private final Music music;
    private final Path dataDir;
    private final Path devWebDir;
    private final String token = HexFormat.of().formatHex(new SecureRandom().generateSeed(16));
    private HttpServer http;
    private int port;

    private record Cached<T>(T value, long at) {
    }

    private final Map<String, Cached<StreamInfo>> streams = lru(48);
    private final Map<String, Cached<StreamInfo>> alone = lru(48);     // see playInfo
    private final PlayFirst first = new PlayFirst();
    private final SongStart starting = new SongStart(first);
    private final AtomicInteger starts = new AtomicInteger();
    private final Map<String, Cached<ChannelInfo>> channels = lru(32);
    private final Map<String, Object> pages = lru(2000);

    private record SearchPage(StreamingService service, SearchQueryHandler query, Page page) {
    }

    private record TabPage(ListLinkHandler tab, Page page) {
    }

    private record UrlPage(String kind, String url, Page page) {
    }

    private static <V> Map<String, V> lru(final int max) {
        return Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(final Map.Entry<String, V> e) {
                return size() > max;
            }
        });
    }

    Server(final Db db, final Settings settings, final HttpDownloader downloader,
           final Path dataDir, final Path devWebDir) {
        this.db = db;
        this.settings = settings;
        this.downloader = downloader;
        this.dataDir = dataDir;
        this.devWebDir = devWebDir;
        this.feed = new FeedUpdater(db);
        this.backups = new BackupIO(db, dataDir);
        this.home = new HomeMedia(dataDir, downloader);
        this.films = new Films(home.speed, at -> {
            final int q = at.indexOf('?');
            return homeMedia(q < 0 ? at : at.substring(0, q), q < 0 ? null : at.substring(q + 1), null, false);
        }, HomeMediaConfig::stopConversion, () -> first.starting() || starting.hungry(SongStart.STORE));
        this.saves = new HomeSaves(dataDir, home);
        this.torrents = new Torrents(dataDir, saves);
        this.music = new Music(dataDir, db, home, new Music.NewSongs() {
            @Override
            public Map<MusicSong, List<MusicSong>> like(final List<MusicSong> songs) throws Exception {
                return SongsLike.all(songs);
            }

            @Override
            public void lookUp(final String url) throws Exception {
                info(url, false);
            }

            @Override
            public List<String> downloaded() {
                return downloads.urls();
            }
        });
        this.downloads = new Downloads(dataDir, settings, downloader, this::info, new Downloads.FileSource() {
            @Override
            public JsonArray choices(final String url) throws Exception {
                return fileChoices(url);
            }

            @Override
            public JsonObject resolve(final String url, final String id) throws Exception {
                return fileResolve(url, id);
            }
        });
        this.phoneSync = new PhoneSync(db, settings, dataDir, backups, feed::startNew, music);
        this.upstream = new Upstream(dataDir);
        this.ahead = new Ahead(dataDir.resolve("songs-ahead"), this::songAhead);
    }

    String start(final int preferredPort) throws IOException {
        final InetAddress lo = InetAddress.getLoopbackAddress();
        try {
            http = HttpServer.create(new InetSocketAddress(lo, preferredPort), 64);
        } catch (final IOException busy) {
            http = HttpServer.create(new InetSocketAddress(lo, 0), 64);
        }
        http.setExecutor(Executors.newCachedThreadPool(r -> {
            final Thread t = new Thread(r, "http");
            t.setDaemon(true);
            return t;
        }));
        http.createContext("/", this::handle);
        http.start();
        port = http.getAddress().getPort();
        maybeAutoRefresh();
        return "http://127.0.0.1:" + port + "/" + token + "/";
    }

    private void maybeAutoRefresh() {
        if (!settings.bool("feedAutoRefresh")) {
            return;
        }
        try {
            final long age = System.currentTimeMillis() - db.lastFeedUpdate();
            if (age > settings.num("feedAutoRefreshMinutes") * 60_000 && !db.subscriptions().isEmpty()) {
                feed.start(null);
            }
        } catch (final Exception e) {
            System.err.println("auto refresh skipped: " + e);
        }
    }

    // ================================================================== plumbing

    private static final class Req {
        final HttpExchange ex;
        final String path;
        final Map<String, String> q = new HashMap<>();
        private byte[] body;
        int start;                       // the how manieth, of what is to play now

        Req(final HttpExchange ex, final String path) {
            this.ex = ex;
            this.path = path;
            final String raw = ex.getRequestURI().getRawQuery();
            if (raw != null) {
                for (final String kv : raw.split("&")) {
                    final int i = kv.indexOf('=');
                    final String k = URLDecoder.decode(i < 0 ? kv : kv.substring(0, i), StandardCharsets.UTF_8);
                    final String v = i < 0 ? "" : URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8);
                    q.put(k, v);
                }
            }
        }

        String p(final String k) {
            return q.get(k);
        }

        String need(final String k) {
            final String v = q.get(k);
            if (v == null || v.isEmpty()) {
                throw new IllegalArgumentException("missing " + k);
            }
            return v;
        }

        int i(final String k, final int d) {
            try {
                return Integer.parseInt(q.getOrDefault(k, String.valueOf(d)));
            } catch (final NumberFormatException e) {
                return d;
            }
        }

        boolean b(final String k) {
            return "1".equals(q.get(k)) || "true".equals(q.get(k));
        }

        byte[] bytes() throws IOException {
            if (body == null) {
                body = ex.getRequestBody().readAllBytes();
            }
            return body;
        }

        JsonObject json() throws Exception {
            final byte[] b = bytes();
            return b.length == 0 ? new JsonObject()
                    : JsonParser.object().from(new String(b, StandardCharsets.UTF_8));
        }
    }

    private void handle(final HttpExchange ex) {
        try (ex) {
            final String host = ex.getRequestHeaders().getFirst("Host");
            if (host == null || !(host.equals("127.0.0.1:" + port) || host.equals("localhost:" + port))) {
                send(ex, 403, "text/plain", "forbidden".getBytes(StandardCharsets.UTF_8));
                return;
            }
            final String full = ex.getRequestURI().getRawPath();
            final String prefix = "/" + token;
            if (!full.startsWith(prefix + "/") && !full.equals(prefix)) {
                send(ex, 404, "text/plain", "not found".getBytes(StandardCharsets.UTF_8));
                return;
            }
            final String path = full.length() <= prefix.length() ? "/" : full.substring(prefix.length());
            final Req r = new Req(ex, path);
            try {
                route(r);
            } catch (final Throwable t) {
                fail(r, t);
            }
        } catch (final Exception ignored) {
            // the window went away mid-answer
        }
    }

    private void fail(final Req r, final Throwable t) throws IOException {
        Throwable e = t;
        while ((e instanceof RuntimeException) && e.getCause() != null && e.getMessage() == null) {
            e = e.getCause();
        }
        int code = 500;
        String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        final boolean robotCheck = downloader.route().toBlame(e);
        if (robotCheck) {
            code = 429;
            msg = downloader.route().words();
        } else if (e instanceof ReCaptchaException x) {
            code = 429;
            msg = URI.create(x.getUrl()).getHost() + " gets too many requests from your internet connection right now."
                    + " Try again in a few minutes.";
        } else if (e instanceof AgeRestrictedContentException || msg.contains("Sign in to confirm your age")) {
            code = 403;
            msg = "This video is age-restricted, and YouTube only shows it to signed-in accounts.";
        } else if (e instanceof PrivateContentException) {
            code = 403;
            msg = "This video is private.";
        } else if (e instanceof GeographicRestrictionException) {
            code = 403;
            msg = "This video is not available in your country.";
        } else if (e instanceof PaidContentException) {
            code = 403;
            msg = "This video is only for paying members.";
        } else if (e instanceof ContentNotAvailableException) {
            code = 404;
            final java.util.regex.Matcher m = YT_REASON.matcher(msg);
            if (m.matches()) {
                // a live stream or premiere that has not started yet exists, it just cannot play
                code = "LIVE_STREAM_OFFLINE".equals(m.group(1)) ? 403 : 404;
                msg = m.group(2).isBlank() ? "YouTube does not offer this video right now." : m.group(2);
            }
        } else if (e instanceof IllegalArgumentException) {
            code = 400;
        } else if (e instanceof ParsingException && msg.startsWith("URL not accepted")) {
            code = 400;
            msg = "That is not a YouTube address this app can open.";
        } else if (e instanceof HttpTimeoutException || e instanceof Net.StalledException) {
            code = 504;
            msg = "YouTube is taking too long to answer. Check your connection (a VPN can slow it"
                    + " down) and try again.";
        } else if (e instanceof SongStart.Left) {
            code = 410;
        } else if (e instanceof IOException) {
            code = 502;
            msg = "Network problem: " + msg;
        }
        if ((r.path.equals("/proxy") || r.path.equals("/media") || r.path.startsWith("/hm/")
                || r.path.startsWith("/ia/")) && Net.clientGone(e)) {
            return; // the player stopped reading (seek or a new video): nothing went wrong
        }
        if (code >= 500) {
            System.err.println("error on " + r.path + ": " + t);
            if (!(e instanceof IOException)) {
                t.printStackTrace();
            }
        }
        final JsonObject o = new JsonObject();
        o.put("error", msg);
        o.put("kind", robotCheck ? "RobotCheck" : e.getClass().getSimpleName());
        if (robotCheck) {
            o.put("route", downloader.route().status());
        }
        try {
            sendJson(r.ex, code, o);
        } catch (final IOException ignored) {
            // headers already sent (a proxied stream broke off)
        }
    }

    private static void send(final HttpExchange ex, final int code, final String type, final byte[] b)
            throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        if ("HEAD".equals(ex.getRequestMethod())) {
            ex.sendResponseHeaders(code, -1);
            return;
        }
        ex.sendResponseHeaders(code, b.length == 0 ? -1 : b.length);
        try (OutputStream o = ex.getResponseBody()) {
            o.write(b);
        }
    }

    private static void sendJson(final HttpExchange ex, final int code, final Object o) throws IOException {
        send(ex, code, "application/json; charset=utf-8",
                JsonWriter.string(o).getBytes(StandardCharsets.UTF_8));
    }

    private static void ok(final Req r, final Object o) throws IOException {
        sendJson(r.ex, 200, o);
    }

    private static JsonObject obj(final Object... kv) {
        final JsonObject o = new JsonObject();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            o.put((String) kv[i], kv[i + 1]);
        }
        return o;
    }

    private String pageToken(final Object ctx) {
        if (ctx == null) {
            return null;
        }
        final String id = HexFormat.of().formatHex(new SecureRandom().generateSeed(8));
        pages.put(id, ctx);
        return id;
    }

    private Object page(final Req r) {
        final Object ctx = pages.get(r.need("page"));
        if (ctx == null) {
            throw new IllegalArgumentException("That list has expired. Reload the page.");
        }
        return ctx;
    }

    private static boolean hasPage(final Page p) {
        return Page.isValid(p);
    }

    /**
     * NewPipe's lists keep what went wrong beside the items instead of throwing: with nothing
     * to show, say why (Home Media: "Sign in…", "Can't reach your home media server…").
     */
    private static void failIfEmpty(final List<?> items, final List<Throwable> errors) throws Exception {
        if ((items == null || items.isEmpty()) && errors != null && !errors.isEmpty()) {
            final Throwable e = errors.get(0);
            if (e instanceof Exception ex) {
                throw ex;
            }
            throw new RuntimeException(e);
        }
    }

    // ================================================================== routes

    private void route(final Req r) throws Exception {
        final String p = r.path;
        switch (p) {
            case "/", "/index.html" -> staticFile(r, "index.html");
            case "/api/ping" -> ok(r, obj("ok", true, "version", VERSION));
            case "/api/log" -> {
                // what went wrong in the window's player, for engine.log
                final String m = r.json().getString("message", "");
                System.err.println("window: " + (m.length() > 600 ? m.substring(0, 600) : m));
                ok(r, obj("ok", true));
            }
            case "/api/settings" -> settingsRoute(r);
            case "/api/route" -> {
                // which way YouTube's requests go; POST {aroundVpn: on | off}: may they go around a VPN
                if ("POST".equals(r.ex.getRequestMethod())) {
                    downloader.route().choose(r.json().getString("aroundVpn"));
                    ahead.again();
                }
                ok(r, downloader.route().status());
            }
            case "/api/suggest" -> suggest(r);
            case "/api/search" -> search(r);
            case "/api/search/more" -> searchMore(r);
            case "/api/stream" -> {
                // start=now: something that is to play at once, start=next: a song looked up early
                final boolean now = "now".equals(r.p("start")) && !ahead.whole(aheadUrl(r.need("url")));
                if (now) {
                    r.start = starts.incrementAndGet();
                    first.starts();
                    starting.leave(HomeMedia.itemId(r.need("url")));
                    ahead.hold(PlayFirst.LONGEST);
                }
                try {
                    stream(r);
                } catch (final Exception e) {
                    if (now && r.start == starts.get()) {
                        itPlays();          // it won't
                    }
                    throw e;
                }
            }
            case "/api/manifest.mpd" -> manifest(r);
            case "/api/hls.m3u8" -> hls(r);
            case "/api/mp3.m3u8" -> archiveMp3(r);
            case "/api/subtitle.vtt" -> subtitle(r);
            case "/api/chapters.vtt" -> chaptersVtt(r);
            case "/api/ahead" -> ahead(r);
            case "/api/started" -> {
                itPlays();
                ok(r, obj("ok", true));
            }
            case "/proxy" -> proxy(r);
            case "/media" -> media(r);
            case "/api/comments" -> comments(r);
            case "/api/comments/more" -> commentsMore(r);
            case "/api/channel" -> channel(r);
            case "/api/channel/tab" -> channelTab(r);
            case "/api/more" -> more(r);
            case "/api/playlist" -> playlist(r);
            case "/api/kiosks" -> kiosks(r);
            case "/api/kiosk" -> kiosk(r);
            case "/api/resolve" -> resolve(r);
            case "/api/subscriptions" -> ok(r, subscriptionsJson());
            case "/api/subscribe" -> subscribe(r);
            case "/api/unsubscribe" -> {
                db.unsubscribe(r.json().getString("url"));
                ok(r, obj("ok", true));
            }
            case "/api/feed" -> feedList(r);
            case "/api/feed/refresh" -> {
                final String g = r.json().getString("group");
                feed.start(g == null || g.isEmpty() ? null : Long.parseLong(g));
                ok(r, feed.status());
            }
            case "/api/feed/status" -> ok(r, feed.status());
            case "/api/upstream" -> ok(r, upstream.status());
            case "/api/upstream/check" -> ok(r, upstream.check());
            case "/api/upstream/dismiss" -> {
                upstream.dismiss();
                ok(r, upstream.status());
            }
            case "/api/sync" -> ok(r, phoneSync.status());
            case "/api/sync/enable" -> {
                phoneSync.setEnabled(r.json().getBoolean("on", false));
                ok(r, phoneSync.status());
            }
            case "/api/sync/pair" -> ok(r, phoneSync.pair());
            case "/api/sync/pair/cancel" -> {
                phoneSync.cancelPairing();
                ok(r, phoneSync.status());
            }
            case "/api/sync/unpair" -> {
                phoneSync.unpair(r.json().getString("key"));
                ok(r, phoneSync.status());
            }
            case "/api/feed/groups" -> ok(r, db.feedGroups());
            case "/api/feed/groups/save" -> saveGroup(r);
            case "/api/feed/groups/delete" -> {
                db.deleteFeedGroup(r.json().getLong("uid"));
                ok(r, obj("ok", true));
            }
            case "/api/history" -> ok(r, obj("items", Items.rows(db.history(r.i("limit", 60),
                    r.i("offset", 0), r.p("q")))));
            case "/api/history/viewed" -> viewed(r);
            case "/api/smart-shuffle" -> smartShuffle(r);
            case "/api/history/progress" -> progress(r);
            case "/api/history/delete" -> {
                final JsonObject j = r.json();
                if (j.getBoolean("all", false)) {
                    db.clearWatchHistory();
                    music.forget(null);
                } else {
                    final Map<String, Object> s = db.one("SELECT url FROM streams WHERE uid = ?", j.getLong("uid"));
                    db.deleteHistoryFor(j.getLong("uid"));
                    if (s != null) {
                        music.forget((String) s.get("url"));
                    }
                }
                ok(r, obj("ok", true));
            }
            case "/api/search-history" -> ok(r, db.searchHistory(r.p("q"), r.i("limit", 50)));
            case "/api/search-history/delete" -> {
                final JsonObject j = r.json();
                if (j.getBoolean("all", false)) {
                    db.clearSearchHistory();
                } else {
                    db.deleteSearch(j.getString("search"));
                }
                ok(r, obj("ok", true));
            }
            case "/api/playlists" -> ok(r, obj("local", playlistsJson(), "remote", db.remotePlaylists()));
            case "/api/playlists/create" -> {
                final JsonObject j = r.json();
                final long id = db.createPlaylist(j.getString("name", "Playlist"));
                if (j.has("item") && j.getObject("item") != null) {
                    db.addToPlaylist(id, Items.fromJson(j.getObject("item")));
                }
                ok(r, obj("uid", id));
            }
            case "/api/playlists/rename" -> {
                final JsonObject j = r.json();
                db.renamePlaylist(j.getLong("uid"), j.getString("name"));
                ok(r, obj("ok", true));
            }
            case "/api/playlists/delete" -> {
                db.deletePlaylist(r.json().getLong("uid"));
                ok(r, obj("ok", true));
            }
            case "/api/playlists/add" -> {
                final JsonObject j = r.json();
                db.addToPlaylist(j.getLong("uid"), Items.fromJson(j.getObject("item")));
                ok(r, obj("ok", true));
            }
            case "/api/playlists/thumbnail" -> {
                final JsonObject j = r.json();
                db.setPlaylistThumbnail(j.getLong("uid"), j.getLong("stream"));
                ok(r, obj("ok", true));
            }
            case "/api/playlists/order" -> {
                final JsonObject j = r.json();
                final List<Long> ids = new ArrayList<>();
                for (final Object o : j.getArray("streams")) {
                    ids.add(((Number) o).longValue());
                }
                db.setPlaylistOrder(j.getLong("uid"), ids);
                ok(r, obj("ok", true));
            }
            case "/api/local-playlist" -> {
                final long uid = Long.parseLong(r.need("uid"));
                final Map<String, Object> pl = db.playlist(uid);
                if (pl == null) {
                    throw new ContentNotAvailableException("That playlist no longer exists.");
                }
                ok(r, obj("uid", uid, "name", pl.get("name"), "thumbnail", db.playlistThumbnail(uid),
                        "thumbnailStream", pl.get("thumbnail_stream_id"),
                        "items", Items.rows(db.playlistItems(uid))));
            }
            case "/api/bookmark" -> {
                final JsonObject j = r.json();
                db.bookmark(j.getString("url"), j.getString("name"), j.getString("thumbnail"),
                        j.getString("uploader"), j.get("streamCount") == null ? null : j.getLong("streamCount"));
                ok(r, obj("ok", true));
            }
            case "/api/unbookmark" -> {
                db.unbookmark(r.json().getString("url"));
                ok(r, obj("ok", true));
            }
            case "/api/import" -> importBackup(r);
            case "/api/export" -> exportBackup(r);
            case "/api/stats" -> ok(r, statsJson());
            case "/api/open" -> openExternal(r);
            case "/api/download/options" -> ok(r, downloads.options(r.need("url")));
            case "/api/online" -> online(r);
            case "/api/home/refused" -> {
                home.refused(r.json().getBoolean("refused", false));
                ok(r, obj("ok", true));
            }
            case "/api/home" -> ok(r, home.status());
            case "/api/home/address" -> ok(r, home.setAddress(r.json().getString("address", "")));
            case "/api/home/code" -> ok(r, home.startCode());
            case "/api/home/code/poll" -> ok(r, home.pollCode());
            case "/api/home/code/cancel" -> {
                home.cancelCode();
                ok(r, home.status());
            }
            case "/api/home/signin" -> {
                final JsonObject j = r.json();
                ok(r, home.signIn(j.getString("user"), j.getString("password")));
            }
            case "/api/home/signout" -> {
                streams.clear();
                alone.clear();
                ok(r, home.signOut());
            }
            case "/api/home/playing" -> {
                final JsonObject j = r.json();
                films.reported(j);
                home.report(j);
                if ("stop".equals(j.getString("event"))) {
                    home.rememberSpeed();
                }
                ok(r, obj("ok", true));
            }
            case "/api/home/soon" -> {
                soon(r.json().getString("url", ""));
                ok(r, obj("ok", true));
            }
            case "/api/home/film" -> {
                final JsonObject j = r.json();
                ok(r, films.begin(j.getString("url", ""), j.getInt("lines", 0)));
            }
            case "/api/home/film/next" -> {
                final JsonObject a = films.next(r.json());
                if (a.getBoolean("first", false)) {
                    first.runsLow();
                }
                ok(r, a);
            }
            case "/api/home/film/end" -> {
                films.end(r.json().getString("session", ""));
                ok(r, obj("ok", true));
            }
            case "/api/home/speed" -> {
                if (home.signedIn()) {
                    films.test();
                }
                ok(r, obj("speed", home.speed.bps(), "known", home.speed.known()));
            }
            case "/api/home/save/choices" -> ok(r, HomeSaves.choices(r.need("url"), r.b("playlist"), r.b("sound")));
            case "/api/home/movies" -> {
                if ("POST".equals(r.ex.getRequestMethod())) {
                    final JsonObject j = r.json();
                    home.setMoviesView(j.getString("category"), j.getString("sort"));
                }
                ok(r, home.moviesView());
            }
            case "/api/home/save" -> {
                final JsonObject j = r.json();
                ok(r, saves.save(j.getString("url"), j.getString("kind"), j.getString("title"),
                        j.getBoolean("playlist", false)));
            }
            case "/api/home/saves" -> ok(r, saves.rows(r.b("send")));
            case "/api/home/saves/command" -> {
                final JsonObject j = r.json();
                saves.command(j.getString("action"), j.getString("target"));
                ok(r, obj("ok", true));
            }
            case "/api/home/saves/dontsend" -> ok(r, obj("ok", saves.dontSend(r.json().getString("id"))));
            case "/api/home/item" -> ok(r, homeItem(r.need("url")));
            case "/api/home/move" -> {
                final JsonObject j = r.json();
                final String id = HomeLibrary.itemId(j.getString("url", ""));
                if (id == null) {
                    throw new IllegalArgumentException("Only a video in Home Media can be moved.");
                }
                // a movie: "Jonah (2002)" as typed, read the phone's way
                final String typed = j.getString("nameWithYear", "");
                saves.moveItem(id, j.getString("to"), j.getString("name", ""),
                        typed.isBlank() ? j.getString("title", "") : HomeLibrary.titleIn(typed.trim()),
                        typed.isBlank() ? j.getInt("year", 0) : HomeLibrary.yearIn(typed.trim()),
                        j.getInt("season", 0), j.getInt("episode", 0));
                ok(r, obj("ok", true));
            }
            case "/api/home/move/save" -> {
                final JsonObject j = r.json();
                saves.moveSave(j.getString("request"), j.getString("to"));
                ok(r, obj("ok", true));
            }
            case "/api/home/move/again" -> {
                saves.moveAgain(r.json().getString("id"));
                ok(r, obj("ok", true));
            }
            case "/api/home/shelves" -> ok(r, shelves(r.need("url")));
            case "/api/home/shelves/add" -> {
                final JsonObject j = r.json();
                ok(r, obj("added", addToShelf(j.getString("url"), j.getString("shelf"))));
            }
            case "/api/home/shelves/new" -> {
                final JsonObject j = r.json();
                ok(r, newShelf(j.getString("url"), j.getBoolean("series", false), j.getString("name", "")));
            }
            case "/api/home/shelves/remove" -> {
                final JsonObject j = r.json();
                home.address();
                final String id = HomeLibrary.itemId(j.getString("url", ""));
                if (id == null) {
                    throw new IllegalArgumentException("Only something in Home Media can be taken out.");
                }
                ok(r, obj("removed", HomeLibrary.takeOut(j.getString("list", ""), id)));
            }
            case "/api/music" -> ok(r, music.front(r.b("again")));
            case "/api/music/list" -> ok(r, music.list(r.need("kind"), r.q.getOrDefault("key", ""), r.p("sort")));
            case "/api/music/play" -> ok(r, music.play(r.need("kind"), r.q.getOrDefault("key", ""), r.p("how")));
            case "/api/music/radio" -> ok(r, music.radio(r.need("url")));
            case "/api/music/flow" -> ok(r, music.flow(r.json()));
            case "/api/music/new" -> ok(r, music.newSongs(r.json()));
            case "/api/music/song" -> ok(r, music.song(r.need("url")));
            case "/api/music/genres" -> ok(r, Music.genres());
            case "/api/music/genre" -> {
                final JsonObject j = r.json();
                music.choose(j.getString("url"), j.getString("genre", ""));
                ok(r, music.song(j.getString("url")));
            }
            case "/api/torrents/sources" -> ok(r, torrents.sourcesJson());
            case "/api/torrents/sources/put" -> {
                final JsonObject j = r.json();
                ok(r, torrents.putSource(j.getInt("index", -1), j.getObject("source")));
            }
            case "/api/torrents/sources/delete" -> ok(r, torrents.deleteSource(r.json().getInt("index", -1)));
            case "/api/torrents/sources/move" -> {
                final JsonObject j = r.json();
                ok(r, torrents.moveSource(j.getInt("index", -1), j.getInt("by", 0)));
            }
            case "/api/torrents/sources/enable" -> {
                final JsonObject j = r.json();
                ok(r, torrents.enableSource(j.getInt("index", -1), j.getBoolean("on", true)));
            }
            case "/api/torrents/sources/detect" -> ok(r, Torrents.detect(r.json().getString("address")));
            case "/api/torrents/sources/test" -> {
                final JsonObject j = r.json();
                ok(r, torrents.test(j.getObject("source"), j.getString("words", "")));
            }
            case "/api/torrents/settings" -> ok(r, "POST".equals(r.ex.getRequestMethod())
                    ? torrents.setSettings(r.json()) : torrents.settingsJson());
            case "/api/torrents/history" -> ok(r, obj("items", torrents.history()));
            case "/api/torrents/history/clear" -> {
                torrents.clearHistory();
                ok(r, obj("ok", true));
            }
            case "/api/torrents/kinds" -> ok(r, HomeSaves.choices("magnet:?", false, false));
            case "/api/torrents/search" -> {
                final JsonObject j = r.json();
                final String kind = j.getString("auto", "");
                ok(r, torrents.start(j.getString("text", ""), kind.isEmpty() ? null : kind));
            }
            case "/api/torrents/job" -> ok(r, torrents.job(r.need("id")));
            case "/api/torrents/cancel" -> {
                torrents.cancel(r.json().getString("id"));
                ok(r, obj("ok", true));
            }
            case "/api/torrents/pick" -> {
                final JsonObject j = r.json();
                ok(r, torrents.pick(j.getString("job"), j.getArray("picks"), j.getString("kind")));
            }
            case "/api/home/saves/hide" -> {
                saves.hide(r.json().getString("id"));
                ok(r, obj("ok", true));
            }
            case "/api/downloads" -> ok(r, downloads.list());
            case "/api/downloads/add" -> ok(r, downloads.add(r.json()));
            case "/api/downloads/pause" -> {
                downloads.pause(r.json().getString("id"));
                ok(r, downloads.list());
            }
            case "/api/downloads/resume" -> {
                downloads.resume(r.json().getString("id"));
                ok(r, downloads.list());
            }
            case "/api/downloads/remove" -> {
                downloads.remove(r.json().getString("id"));
                ok(r, downloads.list());
            }
            case "/api/downloads/folder" -> {
                downloads.openFolder();
                ok(r, obj("ok", true));
            }
            case "/api/downloads/clear" -> {
                downloads.clearFinished();
                ok(r, downloads.list());
            }
            case "/api/downloads/show" -> {
                final JsonObject j = r.json();
                downloads.show(j.getString("id"), j.getBoolean("open", false));
                ok(r, obj("ok", true));
            }
            default -> {
                if (p.startsWith("/hm/")) {
                    homeProxy(r);
                } else if (p.startsWith("/ia/")) {
                    archiveProxy(r);
                } else if (p.startsWith("/api/")) {
                    send(r.ex, 404, "text/plain", "no such call".getBytes(StandardCharsets.UTF_8));
                } else {
                    staticFile(r, p.substring(1));
                }
            }
        }
    }

    // ------------------------------------------------------------------ is the internet out?

    /**
     * {internet, home}: whether the internet can be reached and, when it can't, whether Home
     * Media can be, over the home network (web/app.js then goes there by itself).
     */
    private void online(final Req r) throws IOException {
        final boolean up = internet.up();
        ok(r, obj("internet", up, "signedIn", home.signedIn(),
                "home", !up && home.signedIn() && home.answersNow()));
    }

    // ------------------------------------------------------------------ static files

    private static final Map<String, String> TYPES = Map.of(
            "html", "text/html; charset=utf-8", "js", "text/javascript; charset=utf-8",
            "css", "text/css; charset=utf-8", "svg", "image/svg+xml", "png", "image/png",
            "json", "application/json", "woff2", "font/woff2", "map", "application/json");

    private void staticFile(final Req r, final String name) throws IOException {
        if (name.contains("..") || name.contains("\\")) {
            send(r.ex, 404, "text/plain", new byte[0]);
            return;
        }
        byte[] data = null;
        if (devWebDir != null) {
            final Path f = devWebDir.resolve(name);
            if (Files.isRegularFile(f)) {
                data = Files.readAllBytes(f);
            }
        } else {
            try (InputStream in = Server.class.getResourceAsStream("/web/" + name)) {
                if (in != null) {
                    data = in.readAllBytes();
                }
            }
        }
        if (data == null) {
            send(r.ex, 404, "text/plain", "not found".getBytes(StandardCharsets.UTF_8));
            return;
        }
        final String ext = name.substring(name.lastIndexOf('.') + 1);
        send(r.ex, 200, TYPES.getOrDefault(ext, "application/octet-stream"), data);
    }

    // ------------------------------------------------------------------ settings

    private void settingsRoute(final Req r) throws Exception {
        if ("POST".equals(r.ex.getRequestMethod())) {
            final JsonObject changes = r.json();
            settings.update(changes);
            if (changes.containsKey("restricted")) {
                downloader.setRestrictedMode(settings.bool("restricted"));
                streams.clear();
                alone.clear();
            }
            if (changes.containsKey("country") || changes.containsKey("language")) {
                applyLocalization(settings);
                streams.clear();
                alone.clear();
                channels.clear();
            }
        }
        final JsonObject all = settings.all();
        all.put("version", VERSION);
        all.put("dataDir", dataDir.toString());
        all.put("platform", Os.platform());
        ok(r, all);
    }

    static void applyLocalization(final Settings s) {
        final String lang = s.str("language").isEmpty() ? "en" : s.str("language");
        final String country = s.str("country").isEmpty() ? "US" : s.str("country");
        NewPipe.setupLocalization(new Localization(lang, country), new ContentCountry(country));
    }

    // ------------------------------------------------------------------ search

    private void suggest(final Req r) throws Exception {
        final String q = r.p("q") == null ? "" : r.p("q");
        final JsonArray local = new JsonArray();
        if (settings.bool("searchHistory")) {
            local.addAll(db.searchHistory(q, q.isEmpty() ? 12 : 4));
        }
        final JsonArray remote = new JsonArray();
        if (!q.isBlank() && settings.bool("remoteSuggestions") && internet.wasUp()) {
            try {
                remote.addAll(YT.getSuggestionExtractor().suggestionList(q));
            } catch (final Exception e) {
                // suggestions are optional
            }
        }
        ok(r, obj("local", local, "remote", remote));
    }

    private void search(final Req r) throws Exception {
        final String q = r.need("q").trim();
        final StreamingService svc = Services.byName(r.p("service"));
        final List<String> filters = Arrays.asList(svc.getSearchQHFactory().getAvailableContentFilter());
        String filter = r.p("filter") == null || r.p("filter").isEmpty() ? "all" : r.p("filter");
        if (svc != YT && !filters.contains(filter)) {
            filter = filters.isEmpty() ? "" : filters.get(0);
        }
        if (svc == Services.HOME_MEDIA) {
            home.address();
        }
        if (settings.bool("searchHistory")) {
            db.onSearched(q);
        }
        final SearchQueryHandler h = svc.getSearchQHFactory().fromQuery(q,
                filter.isEmpty() ? List.of() : List.of(filter), "");
        final var info = org.schabi.newpipe.extractor.search.SearchInfo.getInfo(svc, h);
        failIfEmpty(info.getRelatedItems(), info.getErrors());
        ok(r, obj("items", Items.items(info.getRelatedItems()),
                "next", hasPage(info.getNextPage()) ? pageToken(new SearchPage(svc, h, info.getNextPage())) : null,
                "suggestion", info.getSearchSuggestion(),
                "corrected", info.isCorrectedSearch(),
                "service", Services.name(svc), "filter", filter,
                "filters", svc == YT ? null : new JsonArray(filters)));
    }

    private void searchMore(final Req r) throws Exception {
        final SearchPage sp = (SearchPage) page(r);
        final InfoItemsPage<InfoItem> pg = org.schabi.newpipe.extractor.search.SearchInfo
                .getMoreItems(sp.service(), sp.query(), sp.page());
        ok(r, obj("items", Items.items(pg.getItems()),
                "next", hasPage(pg.getNextPage())
                        ? pageToken(new SearchPage(sp.service(), sp.query(), pg.getNextPage())) : null));
    }

    /** Work out what a pasted YouTube link points to. */
    private void resolve(final Req r) throws Exception {
        final String url = r.need("url").trim();
        final String kind;
        final String canonical;
        if (HomeSaves.isTorrent(url)) {
            ok(r, obj("kind", "torrent", "url", url, "t", 0));
            return;
        }
        if (!Services.isYouTube(url)) {
            // a Home Media or Internet Archive link
            final StreamingService svc = Services.forUrl(url);
            if (svc.getStreamLHFactory().acceptUrl(url)) {
                ok(r, obj("kind", "stream", "url", svc.getStreamLHFactory().fromUrl(url).getUrl(), "t", 0));
            } else if (svc.getPlaylistLHFactory().acceptUrl(url)) {
                ok(r, obj("kind", "playlist", "url", svc.getPlaylistLHFactory().fromUrl(url).getUrl(), "t", 0));
            } else {
                ok(r, obj("kind", "none", "url", url, "t", 0));
            }
            return;
        }
        if (YT.getStreamLHFactory().acceptUrl(url)) {
            kind = "stream";
            canonical = YT.getStreamLHFactory().fromUrl(url).getUrl();
        } else if (YT.getPlaylistLHFactory().acceptUrl(url)) {
            kind = "playlist";
            canonical = YT.getPlaylistLHFactory().fromUrl(url).getUrl();
        } else if (YT.getChannelLHFactory().acceptUrl(url)) {
            kind = "channel";
            canonical = YT.getChannelLHFactory().fromUrl(url).getUrl();
        } else {
            kind = "none";
            canonical = url;
        }
        long t = 0;
        try {
            final String query = URI.create(url).getRawQuery();
            if (query != null) {
                for (final String kv : query.split("&")) {
                    if (kv.startsWith("t=")) {
                        t = parseTime(kv.substring(2));
                    }
                }
            }
        } catch (final Exception ignored) {
            // no start time
        }
        ok(r, obj("kind", kind, "url", canonical, "t", t));
    }

    /** A YouTube start time: "95", "95s", "1m35s" or "1h2m3s". */
    static long parseTime(final String s) {
        if (s.matches("\\d+s?")) {
            return Long.parseLong(s.replace("s", ""));
        }
        long total = 0;
        final var m = java.util.regex.Pattern.compile("(\\d+)([hms])").matcher(s);
        while (m.find()) {
            final long n = Long.parseLong(m.group(1));
            total += switch (m.group(2)) {
                case "h" -> n * 3600;
                case "m" -> n * 60;
                default -> n;
            };
        }
        return total;
    }

    // ------------------------------------------------------------------ videos

    private String streamUrl(final String url) throws Exception {
        return Services.forUrl(url).getStreamLHFactory().fromUrl(url).getUrl();
    }

    /**
     * What was started plays, or won't: what waited for it may go on ({@link PlayFirst}). The pictures as
     * soon as the song has some in store, the next songs when all of it is here: over a slow connection
     * they would take from it what it needs to go on.
     */
    private void itPlays() {
        final int start = starts.get();
        final long until = System.nanoTime() + PlayFirst.LONGEST * 1_000_000;
        final Thread t = new Thread(() -> {
            try {
                while (starting.hungry(SongStart.STORE) && start == starts.get() && System.nanoTime() < until) {
                    Thread.sleep(100);
                }
                if (start == starts.get()) {
                    first.plays();
                }
                while (starting.hungry(Long.MAX_VALUE) && start == starts.get()) {
                    ahead.hold(2000);
                    Thread.sleep(100);
                }
                if (start == starts.get()) {
                    ahead.hold(0);
                }
            } catch (final InterruptedException e) {
                // the end
            }
        }, "it-plays");
        t.setDaemon(true);
        t.start();
    }

    /**
     * What it takes to play something: of Home Media's, not the rest of its album or series
     * ("related"), which can be a hundred times that. The window asks for it once this plays.
     */
    private StreamInfo playInfo(final String url) throws Exception {
        if (Services.forUrl(url) != Services.HOME_MEDIA) {
            return info(url, false);
        }
        final String key = streamUrl(url);
        for (final Map<String, Cached<StreamInfo>> known : List.of(streams, alone)) {
            final Cached<StreamInfo> c = known.get(key);
            if (c != null && (System.currentTimeMillis() - c.at() < 20 * 60_000 || ahead.whole(key))) {
                return c.value();
            }
        }
        final StreamInfo i = MacHome.alone(Services.HOME_MEDIA, key, home.about(HomeMedia.itemId(key)));
        alone.put(key, new Cached<>(i, System.currentTimeMillis()));
        return i;
    }

    /**
     * The pointer rests on a film: it is likely to be started in a moment. What a click has to ask the server
     * is looked up by then, and over a slow connection no more pictures are asked for: those on their way
     * would come before what the film needs.
     */
    private void soon(final String url) {
        final String id = HomeMedia.itemId(url);
        if (id == null || !home.signedIn() || first.starting() || starting.hungry(SongStart.STORE)) {
            return;
        }
        if (HomePictures.small()) {
            first.runsLow();
        }
        final Thread t = new Thread(() -> {
            try {
                home.soon(id);
                playInfo(url);
            } catch (final Exception e) {
                // (the click asks again, and says it)
            }
        }, "soon");
        t.setDaemon(true);
        t.start();
    }

    private StreamInfo info(final String url, final boolean fresh) throws Exception {
        // -Dnpd.skipSessionCheck=true: tests only, to see the in-playback recovery work
        return info(url, fresh, !Boolean.getBoolean("npd.skipSessionCheck"));
    }

    private StreamInfo info(final String url, final boolean fresh, final boolean checkSession) throws Exception {
        final StreamingService svc = Services.forUrl(url);
        if (svc != YT) {
            // Home Media and the Internet Archive: no sessions to check
            final String key = streamUrl(url);
            final Cached<StreamInfo> c = streams.get(key);
            if (!fresh && c != null && (System.currentTimeMillis() - c.at() < 20 * 60_000 || ahead.whole(key))) {
                return c.value();
            }
            if (svc == Services.HOME_MEDIA) {
                home.address();
            }
            final StreamInfo i = StreamInfo.getInfo(svc, key);
            streams.put(key, new Cached<>(i, System.currentTimeMillis()));
            return i;
        }
        final String key = streamUrl(url);
        final Cached<StreamInfo> c = streams.get(key);
        if (!fresh && c != null && (System.currentTimeMillis() - c.at() < INFO_TTL_MS || ahead.whole(key))) {
            return c.value();
        }
        final StreamInfo i = lookUp(key, !checkSession);
        streams.put(key, new Cached<>(i, System.currentTimeMillis()));
        return i;
    }

    /**
     * Look a video up, and again if YouTube handed out a session that stops serving the video
     * after its first minute (see {@link SessionCheck}).
     */
    private StreamInfo lookUp(final String url, final boolean skipCheck) throws Exception {
        StreamInfo i = askYouTube(url);
        for (int n = 1; !skipCheck && n < SessionCheck.MAX_SESSIONS
                && SessionCheck.restricted(i, downloader); n++) {
            System.err.println("YouTube gave " + i.getId() + " a one-minute session; looking it up again ("
                    + n + ")");
            i = askYouTube(url);
        }
        return i;
    }

    /** One lookup; if YouTube refuses the connection it came over, another one the other way, if there is one (Route). */
    private StreamInfo askYouTube(final String url) throws Exception {
        final Route route = downloader.route();
        for (int n = 1; ; n++) {
            final Route.Way way = route.now();
            try {
                final StreamInfo i = route.through(way, () -> StreamInfo.getInfo(YT, url));
                route.remember(way, i);
                return i;
            } catch (final Exception said) {
                final Exception e = Route.unclear(said) && refusesAll(way)
                        ? new SignInConfirmNotBotException(said.getMessage()) : said;
                // (no answer: once more too, if that way was closed in the meantime)
                if (n > 3 || !(Route.refusal(e) ? route.refused(way) : e instanceof IOException && !way.equals(route.now()))) {
                    throw e;
                }
            }
        }
    }

    /** Whether YouTube refuses this way, and not only the one video: then it refuses {@link #KNOWN_VIDEO}, too. */
    private boolean refusesAll(final Route.Way way) {
        try {
            downloader.route().through(way, () -> StreamInfo.getInfo(YT, KNOWN_VIDEO));
            return false;
        } catch (final Exception e) {
            return Route.refusal(e) || Route.unclear(e);
        }
    }

    private final Map<String, Object> refreshLocks = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * A current address for one stream of a video. With {@code newerThan} > 0 the video is looked
     * up again unless another request already did that after {@code newerThan}.
     */
    private String mediaAddress(final String id, final String key, final long newerThan) throws Exception {
        final String url = "https://www.youtube.com/watch?v=" + id;
        final StreamInfo i;
        if (newerThan > 0) {
            synchronized (refreshLocks.computeIfAbsent(id, k -> new Object())) {
                final Cached<StreamInfo> c = streams.get(url);
                i = c != null && c.at() > newerThan ? c.value() : info(url, true, true);
            }
        } else {
            i = info(url, false);
        }
        final String found = findStream(i, key);
        if (found == null) {
            throw new ContentNotAvailableException("That stream of the video is no longer offered.");
        }
        return found;
    }

    private static String findStream(final StreamInfo i, final String key) {
        final List<org.schabi.newpipe.extractor.stream.Stream> all = new ArrayList<>(i.getAudioStreams());
        all.addAll(i.getVideoOnlyStreams());
        all.addAll(i.getVideoStreams());
        for (final var s : all) {
            if (Dash.key(s).equals(key)) {
                return s.getContent();
            }
        }
        // YouTube's extra tags can change between lookups: settle for the same format
        final String itag = key.split(":", 2)[0];
        for (final var s : all) {
            if (Dash.key(s).split(":", 2)[0].equals(itag)) {
                return s.getContent();
            }
        }
        return null;
    }

    private String mediaPrefix(final StreamInfo i) {
        return "/" + token + "/media?v=" + URLEncoder.encode(i.getId(), StandardCharsets.UTF_8) + "&s=";
    }

    private void stream(final Req r) throws Exception {
        if (!Services.isYouTube(r.need("url"))) {
            otherStream(r);
            return;
        }
        final StreamInfo i = info(r.need("url"), r.b("fresh"));
        final String enc = URLEncoder.encode(i.getUrl(), StandardCharsets.UTF_8);
        final long stamp = streams.get(i.getUrl()) == null ? 0 : streams.get(i.getUrl()).at();
        final JsonObject o = new JsonObject();
        o.put("url", i.getUrl());
        o.put("id", i.getId());
        o.put("title", i.getName());
        o.put("description", Items.description(i.getDescription()));
        o.put("descriptionType", Items.descriptionType(i.getDescription()));
        o.put("duration", i.getDuration());
        o.put("viewCount", i.getViewCount());
        o.put("likeCount", i.getLikeCount());
        o.put("dislikeCount", i.getDislikeCount());
        o.put("uploadDate", Items.millis(i.getUploadDate()));
        o.put("textualUploadDate", i.getTextualUploadDate());
        o.put("uploader", i.getUploaderName());
        o.put("uploaderUrl", i.getUploaderUrl());
        o.put("uploaderAvatar", Items.image(i.getUploaderAvatars(), 88));
        o.put("uploaderSubscriberCount", i.getUploaderSubscriberCount());
        o.put("uploaderVerified", i.isUploaderVerified());
        o.put("thumbnail", Items.image(i.getThumbnails(), 720));
        o.put("streamType", i.getStreamType().name());
        o.put("category", i.getCategory());
        o.put("license", i.getLicence());
        o.put("tags", new JsonArray(i.getTags()));
        o.put("ageLimit", i.getAgeLimit());
        o.put("startPosition", i.getStartPosition());
        o.put("related", Items.items(i.getRelatedItems()));
        final JsonArray segs = new JsonArray();
        for (final StreamSegment s : i.getStreamSegments()) {
            segs.add(obj("title", s.getTitle(), "start", s.getStartTimeSeconds(), "preview", s.getPreviewUrl()));
        }
        o.put("segments", segs);
        final JsonArray subs = new JsonArray();
        final List<SubtitlesStream> all = i.getSubtitles();
        for (final int n : Captions.pick(all)) {
            final SubtitlesStream s = all.get(n);
            subs.add(obj("index", n, "lang", s.getLanguageTag(), "name", s.getDisplayLanguageName(),
                    "auto", s.isAutoGenerated()));
        }
        o.put("subtitles", subs);
        final boolean live = i.getStreamType() == StreamType.LIVE_STREAM
                || i.getStreamType() == StreamType.AUDIO_LIVE_STREAM;
        final JsonObject player = new JsonObject();
        player.put("live", live);
        if (!live && Dash.available(i)) {
            player.put("dash", "api/manifest.mpd?url=" + enc + "&s=" + stamp);
            player.put("dashAudio", "api/manifest.mpd?audio=1&url=" + enc + "&s=" + stamp);
        }
        if (i.getHlsUrl() != null && !i.getHlsUrl().isEmpty()) {
            player.put("hls", "api/hls.m3u8?u=" + URLEncoder.encode(i.getHlsUrl(), StandardCharsets.UTF_8));
        }
        if (i.getDashMpdUrl() != null && !i.getDashMpdUrl().isEmpty()) {
            player.put("dashLive", proxyPath() + URLEncoder.encode(i.getDashMpdUrl(), StandardCharsets.UTF_8));
        }
        final JsonArray progressive = new JsonArray();
        for (final VideoStream v : i.getVideoStreams()) {
            if (v.getContent() != null && v.getFormat() != null) {
                progressive.add(obj("url", Dash.mediaUrl(mediaPrefix(i), v),
                        "quality", v.getResolution(), "mime", v.getFormat().getMimeType()));
            }
        }
        player.put("progressive", progressive);
        if (!i.getStreamSegments().isEmpty()) {
            player.put("chapters", "api/chapters.vtt?url=" + enc);
        }
        final TreeSet<Integer> heights = new TreeSet<>(Collections.reverseOrder());
        for (final VideoStream v : i.getVideoOnlyStreams()) {
            if (Dash.usable(v)) {
                heights.add(v.getHeight());
            }
        }
        player.put("heights", new JsonArray(new ArrayList<>(heights)));
        final JsonArray tracks = new JsonArray();
        final java.util.Set<String> seen = new java.util.HashSet<>();
        for (final AudioStream a : i.getAudioStreams()) {
            if (a.getAudioTrackId() != null && seen.add(a.getAudioTrackId())) {
                tracks.add(obj("id", a.getAudioTrackId(), "name", a.getAudioTrackName(),
                        "lang", a.getAudioLocale() == null ? null : a.getAudioLocale().toLanguageTag(),
                        "type", a.getAudioTrackType() == null ? null : a.getAudioTrackType().name()));
            }
        }
        player.put("audioTracks", tracks);
        o.put("player", player);
        o.put("progressMs", settings.bool("resumePlayback") ? db.progressOf(i.getUrl()) : 0);
        o.put("subscribed", db.isSubscribed(i.getUploaderUrl()));
        o.put("item", Items.stream(toItem(i)));
        o.put("news", downloader.route().news());
        ok(r, o);
    }

    /**
     * A Home Media or Internet Archive video or song: the same page as a YouTube one, with what
     * the Mac's player can play of it ("sources", best first; "audio" for sound only).
     */
    private void otherStream(final Req r) throws Exception {
        final StreamingService svc = Services.forUrl(r.need("url"));
        final Set<String> caps = Set.of((r.p("caps") == null ? "" : r.p("caps")).split(","));
        final boolean quick = r.p("start") != null && !r.b("fresh") && svc == Services.HOME_MEDIA;
        // (what both need to know is one small question to the server)
        final FutureTask<JsonObject> files = quick ? new FutureTask<>(() -> {
            final JsonObject p = home.player(HomeMedia.itemId(r.need("url")), caps);
            final Ahead.Song song = "now".equals(r.p("start")) ? homeSong(p) : null;
            if (song != null && r.start == starts.get() && !ahead.whole(streamUrl(r.need("url")))) {
                starting.begin(song);
            }
            return p;
        }) : null;
        if (quick) {
            final Thread t = new Thread(files, "home-files");
            t.setDaemon(true);
            t.start();
        }
        final StreamInfo i = quick ? playInfo(r.need("url")) : info(r.need("url"), r.b("fresh"));
        final Cached<StreamInfo> whole = streams.get(streamUrl(r.need("url")));
        final String enc = URLEncoder.encode(i.getUrl(), StandardCharsets.UTF_8);
        final JsonObject o = new JsonObject();
        o.put("lean", quick && (whole == null || whole.value() != i));     // "related" is still to come
        o.put("service", Services.name(svc));
        o.put("url", i.getUrl());
        o.put("id", i.getId());
        o.put("title", i.getName());
        o.put("description", Items.description(i.getDescription()));
        o.put("descriptionType", Items.descriptionType(i.getDescription()));
        o.put("duration", i.getDuration());
        o.put("viewCount", i.getViewCount());
        o.put("likeCount", i.getLikeCount());
        o.put("dislikeCount", i.getDislikeCount());
        o.put("uploadDate", Items.millis(i.getUploadDate()));
        o.put("textualUploadDate", i.getTextualUploadDate());
        o.put("uploader", i.getUploaderName());
        o.put("uploaderUrl", i.getUploaderUrl() == null || i.getUploaderUrl().isEmpty() ? null : i.getUploaderUrl());
        o.put("uploaderAvatar", Items.image(i.getUploaderAvatars(), 88));
        o.put("uploaderSubscriberCount", -1);
        o.put("uploaderVerified", false);
        o.put("thumbnail", Items.image(i.getThumbnails(), 720));
        o.put("streamType", i.getStreamType().name());
        o.put("category", i.getCategory());
        o.put("license", i.getLicence());
        o.put("tags", new JsonArray(i.getTags()));
        o.put("ageLimit", i.getAgeLimit());
        o.put("startPosition", i.getStartPosition());
        o.put("related", Items.items(i.getRelatedItems()));
        final JsonArray segs = new JsonArray();
        for (final StreamSegment seg : i.getStreamSegments()) {
            segs.add(obj("title", seg.getTitle(), "start", seg.getStartTimeSeconds(), "preview", seg.getPreviewUrl()));
        }
        o.put("segments", segs);
        final JsonArray subs = new JsonArray();
        final List<SubtitlesStream> all = i.getSubtitles();
        for (final int n : Captions.pick(all)) {
            final SubtitlesStream sub = all.get(n);
            subs.add(obj("index", n, "lang", sub.getLanguageTag(), "name", sub.getDisplayLanguageName(),
                    "auto", sub.isAutoGenerated()));
        }
        o.put("subtitles", subs);
        final JsonObject player = new JsonObject();
        player.put("live", false);
        if (quick) {
            try {
                player.putAll(files.get());
            } catch (final ExecutionException e) {
                throw e.getCause() instanceof Exception x ? x : e;
            }
        } else if (svc == Services.HOME_MEDIA) {
            player.putAll(home.player(i.getId(), caps));
        } else {
            archiveSources(i, caps, player);
        }
        if (!i.getStreamSegments().isEmpty()) {
            player.put("chapters", "api/chapters.vtt?url=" + enc);
        }
        o.put("player", player);
        o.put("progressMs", settings.bool("resumePlayback") ? db.progressOf(i.getUrl()) : 0);
        o.put("subscribed", false);
        o.put("item", Items.stream(toItem(i)));
        ok(r, o);
    }

    /**
     * An Internet Archive film or chapter: archive.org's own files, through this engine ("ia/…"):
     * the Mac's web view doesn't play them straight from archive.org's download servers.
     */
    private static String viaEngine(final String archiveUrl) {
        final String site = "https://archive.org/download/";
        return archiveUrl != null && archiveUrl.startsWith(site) ? "ia/download/" + archiveUrl.substring(site.length())
                : archiveUrl;
    }

    /** An archive.org MP3 as the HLS playlist above (the window's player reads it piece by piece). */
    private static JsonObject archiveMp3Source(final String archiveUrl, final long seconds) {
        final String site = "https://archive.org/";
        return obj("url", "api/mp3.m3u8?p=" + URLEncoder.encode(archiveUrl.substring(site.length()), StandardCharsets.UTF_8)
                + "&d=" + Math.max(seconds, 1), "mime", "application/x-mpegurl", "mse", true, "kind", "original");
    }

    private static void archiveSources(final StreamInfo i, final Set<String> caps, final JsonObject player) {
        final JsonArray list = new JsonArray();
        final List<VideoStream> videos = new ArrayList<>(i.getVideoStreams());
        videos.sort(Comparator.comparingInt((VideoStream v) -> -height(v.getResolution())));
        for (final VideoStream v : videos) {
            final String mime = v.getFormat() == MediaFormat.MPEG_4 ? "video/mp4"
                    : v.getFormat() == MediaFormat.WEBM && caps.contains("webm") ? "video/webm" : null;
            if (mime != null && v.getContent() != null && v.isUrl()) {
                list.add(obj("id", "v" + list.size(), "kind", "original", "label", v.getResolution(),
                        "url", viaEngine(v.getContent()), "mime", mime, "height", height(v.getResolution()), "bps", 0));
            }
        }
        JsonObject audio = null;
        for (final AudioStream a : i.getAudioStreams()) {
            final String mime = a.getFormat() == MediaFormat.MP3 ? "audio/mpeg"
                    : a.getFormat() == MediaFormat.M4A ? "audio/mp4"
                    : a.getFormat() == MediaFormat.FLAC ? "audio/flac"
                    : (a.getFormat() == MediaFormat.OGG || a.getFormat() == MediaFormat.OPUS) && caps.contains("opus")
                    ? "audio/ogg" : null;
            if (mime != null && a.getContent() != null && a.isUrl() && audio == null) {
                audio = "audio/mpeg".equals(mime) && a.getContent().startsWith("https://archive.org/download/")
                        ? archiveMp3Source(a.getContent(), i.getDuration())
                        : obj("url", viaEngine(a.getContent()), "mime", mime, "kind", "original");
            }
        }
        if (list.isEmpty() && audio != null) {
            final JsonObject s = new JsonObject(audio);
            s.put("id", "audio");
            s.put("label", "Sound");
            s.put("bps", 0);
            list.add(s);
        }
        player.put("sources", list);
        if (audio != null) {
            player.put("audio", audio);
        }
        player.put("default", list.isEmpty() ? null : ((JsonObject) list.get(0)).getString("id"));
    }

    private static int height(final String resolution) {
        try {
            return Integer.parseInt(resolution == null ? "0" : resolution.replaceAll("p.*", ""));
        } catch (final NumberFormatException e) {
            return 0;
        }
    }

    /**
     * Home Media's pictures, video and sound for the player, through this engine: it adds the
     * sign-in and sends each request to wherever the server is now. HLS playlists name their
     * pieces relative to themselves, so those come through here too.
     */
    private void homeProxy(final Req r) throws Exception {
        final String path = r.path.substring(3);   // after /hm
        if (!(path.startsWith("/Videos/") || path.startsWith("/Audio/") || path.startsWith("/Items/"))
                || path.contains("..") || !("GET".equals(r.ex.getRequestMethod())
                || "HEAD".equals(r.ex.getRequestMethod()))) {
            send(r.ex, 403, "text/plain", "forbidden".getBytes(StandardCharsets.UTF_8));
            return;
        }
        final HomeFilm.Asked film = HomeFilm.asked(path);
        if (film != null) {
            film(r, film);
            return;
        }
        if (r.b("static") && r.p("MediaSourceId") != null) {
            final String key = homeKey(path, r.p("MediaSourceId"));
            final String range = r.ex.getRequestHeaders().getFirst("Range");
            if (fromAhead(key, r) || "GET".equals(r.ex.getRequestMethod()) && starting.answer(key, range, (part, size, mime) -> {
                final Headers h = r.ex.getResponseHeaders();
                if (mime != null) {
                    h.set("Content-Type", mime);
                }
                h.set("Accept-Ranges", "bytes");
                h.set("Cache-Control", "no-store");
                if (range != null) {
                    h.set("Content-Range", "bytes " + part.from() + "-" + part.to() + "/" + size);
                }
                r.ex.sendResponseHeaders(range == null ? 200 : 206, part.to() - part.from() + 1);
                return r.ex.getResponseBody();
            })) {
                return;
            }
        }
        if ("GET".equals(r.ex.getRequestMethod()) && path.startsWith("/Items/") && path.contains("/Images/")) {
            final PlayFirst.Picture p = first.picture(
                    () -> homeRequest(path, r.ex.getRequestURI().getRawQuery(), null, false), pictures);
            relay(p.answer(), new ByteArrayInputStream(p.data()), null, r);
            return;
        }
        final HttpResponse<InputStream> up = homeMedia(path, r.ex.getRequestURI().getRawQuery(),
                r.ex.getRequestHeaders().getFirst("Range"), "HEAD".equals(r.ex.getRequestMethod()));
        relay(up, films.measure(up.body()), null, r);
    }

    /** A film the server converts while it plays: its lists are made here, its pieces come from there. */
    private void film(final Req r, final HomeFilm.Asked asked) throws Exception {
        final String list = asked.list(r.i("start", 0), r.i("lines", 0));
        if (list != null) {
            send(r.ex, 200, "application/vnd.apple.mpegurl", list.getBytes(StandardCharsets.UTF_8));
            return;
        }
        final HomeFilms.Piece piece;
        try {
            piece = films.piece(asked, home.deviceId());
        } catch (final IOException | ExtractionException e) {
            // no answer, or the server isn't where it was (the window goes on trying: web/film.js)
            send(r.ex, 504, "text/plain", "no answer".getBytes(StandardCharsets.UTF_8));
            return;
        }
        try (piece) {
            relay(((Films.Answer) piece.answer()).http(), piece.body(), "video/mp2t", r);
        }
    }

    private HttpResponse<InputStream> homeMedia(final String path, final String raw, final String range,
                                                final boolean head) throws Exception {
        return askHome(homeRequest(path, raw, range, head));
    }

    private HttpRequest homeRequest(final String path, final String raw, final String range, final boolean head)
            throws Exception {
        final String base = home.address();
        films.goesTo(base);
        final HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path + (raw == null ? "" : "?" + raw)))
                .timeout(Duration.ofSeconds(60))
                .header("Authorization", home.authorization(home.token()));
        if (range != null) {
            b.header("Range", range);
        }
        return b.method(head ? "HEAD" : "GET", HttpRequest.BodyPublishers.noBody()).build();
    }

    /** (What the pictures bring also tells how fast the connection is.) */
    private final PlayFirst.Network pictures = new PlayFirst.Network() {
        @Override
        public HttpResponse<InputStream> ask(final HttpRequest question) throws Exception {
            return askHome(question);
        }

        @Override
        public InputStream body(final HttpResponse<InputStream> answer) {
            return films.measure(answer.body());
        }
    };

    private HttpResponse<InputStream> askHome(final HttpRequest question) throws Exception {
        try {
            return downloader.send(question, HttpResponse.BodyHandlers.ofInputStream());
        } catch (final IOException e) {
            MacHome.forgetAddress();   // the network changed: look for the server again next time
            throw e;
        }
    }

    /**
     * An Internet Archive MP3 as an HLS playlist of 2 MB pieces of the file. WebKit's own player
     * doesn't play archive.org's MP3s (it loads one, then takes it for a fraction of a second
     * long and stops), but WebKit's Media Source plays MP3, so the window's player library reads
     * the file through it, a piece at a time, as it reads YouTube's sound.
     */
    private void archiveMp3(final Req r) throws Exception {
        final String path = r.need("p");
        if (!path.startsWith("download/") || path.contains("..")) {
            throw new IllegalArgumentException("not an archive.org file");
        }
        final double seconds = Math.max(1, Double.parseDouble(r.need("d")));
        long size = ahead.sizeOf("ia" + URI.create("https://archive.org/" + path).getPath());
        if (size <= 0) {
            final HttpResponse<Void> head = downloader.send(HttpRequest.newBuilder(
                            URI.create("https://archive.org/" + path)).timeout(Duration.ofSeconds(20))
                    .header("User-Agent", HttpDownloader.USER_AGENT)
                    .method("HEAD", HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.discarding());
            size = head.headers().firstValueAsLong("content-length").orElse(-1);
            if (head.statusCode() >= 400 || size <= 0) {
                throw new IOException("archive.org didn't say how big the file is (HTTP " + head.statusCode() + ")");
            }
        }
        final long piece = 2L << 20;
        final StringBuilder m = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:4\n#EXT-X-TARGETDURATION:")
                .append((long) Math.ceil(seconds * Math.min(piece, size) / size) + 1)
                .append("\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-MEDIA-SEQUENCE:0\n");
        for (long from = 0; from < size; from += piece) {
            final long len = Math.min(piece, size - from);
            m.append(String.format(Locale.ROOT, "#EXTINF:%.3f,%n", seconds * len / size))
                    .append("#EXT-X-BYTERANGE:").append(len).append('@').append(from).append('\n')
                    .append('/').append(token).append("/ia/").append(path).append('\n');
        }
        m.append("#EXT-X-ENDLIST\n");
        send(r.ex, 200, "application/vnd.apple.mpegurl", m.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** archive.org's files for the player, passed through (only archive.org's /download/ paths). */
    private void archiveProxy(final Req r) throws Exception {
        final String path = r.path.substring(3);   // after /ia
        if (!path.startsWith("/download/") || path.contains("..") || !("GET".equals(r.ex.getRequestMethod())
                || "HEAD".equals(r.ex.getRequestMethod()))) {
            send(r.ex, 403, "text/plain", "forbidden".getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (fromAhead("ia" + path, r)) {
            return;
        }
        final String rawPath = r.ex.getRequestURI().getRawPath();
        relay(archive(rawPath.substring(rawPath.indexOf("/ia/download/") + 3), r.ex.getRequestURI().getRawQuery(),
                r.ex.getRequestHeaders().getFirst("Range"), "HEAD".equals(r.ex.getRequestMethod())), r);
    }

    private HttpResponse<InputStream> archive(final String rawPath, final String raw, final String range,
                                              final boolean head) throws Exception {
        final HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("https://archive.org" + rawPath
                        + (raw == null ? "" : "?" + raw)))
                .timeout(Duration.ofSeconds(60)).header("User-Agent", HttpDownloader.USER_AGENT);
        if (range != null) {
            b.header("Range", range);
        }
        b.method(head ? "HEAD" : "GET", HttpRequest.BodyPublishers.noBody());
        return downloader.send(b.build(), HttpResponse.BodyHandlers.ofInputStream());
    }

    /** A Home Media video as Move to… needs it: what it is now, and the name to file a movie under. */
    private JsonObject homeItem(final String url) throws Exception {
        final String id = HomeLibrary.itemId(url);
        if (id == null) {
            throw new IllegalArgumentException("Only something in Home Media can be moved or added.");
        }
        home.address();
        final HomeLibrary.Item it = HomeLibrary.item(id);
        return obj("id", it.id, "name", it.name, "type", it.type, "year", it.year, "saved", it.saved,
                "isMovie", it.isMovie(), "isEpisode", it.isEpisode(), "isSound", it.isSound(),
                "movieName", HomeLibrary.movieName(it.name, it.year));
    }

    /** What a video can be added to: the playlists, then (for a movie) the movie series. */
    private JsonObject shelves(final String url) throws Exception {
        final JsonObject item = homeItem(url);
        final JsonArray a = new JsonArray();
        for (final HomeLibrary.Shelf sh : HomeLibrary.shelves(item.getBoolean("isMovie"))) {
            a.add(obj("id", sh.id, "name", sh.name, "series", sh.series, "count", sh.count));
        }
        return obj("item", item, "shelves", a);
    }

    private boolean addToShelf(final String url, final String shelfId) throws Exception {
        final String id = HomeLibrary.itemId(url);
        if (id == null || shelfId == null) {
            throw new IllegalArgumentException("Only something in Home Media can be added.");
        }
        home.address();
        final HomeLibrary.Item it = HomeLibrary.item(id);
        for (final HomeLibrary.Shelf sh : HomeLibrary.shelves(it.isMovie())) {
            if (sh.id.equalsIgnoreCase(shelfId)) {
                return HomeLibrary.add(sh, id);
            }
        }
        throw new IllegalArgumentException("That playlist or series isn't there any more.");
    }

    /** A new playlist (or movie series) with this video in it; one of that name already there gets it instead. */
    private JsonObject newShelf(final String url, final boolean series, final String name) throws Exception {
        final String id = HomeLibrary.itemId(url);
        if (id == null) {
            throw new IllegalArgumentException("Only something in Home Media can be added.");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("It needs a name.");
        }
        home.address();
        final HomeLibrary.Item it = HomeLibrary.item(id);
        for (final HomeLibrary.Shelf sh : HomeLibrary.shelves(it.isMovie())) {
            if (sh.series == series && sh.name.equalsIgnoreCase(name.trim())) {
                return obj("name", sh.name, "added", HomeLibrary.add(sh, id), "existing", true);
            }
        }
        final HomeLibrary.Shelf made = HomeLibrary.create(series, name.trim(), it);
        return obj("name", made.name, "added", true, "existing", false);
    }

    /** What can be downloaded of a Home Media or Internet Archive item: [{id, label, size, ext}]. */
    private JsonArray fileChoices(final String url) throws Exception {
        final JsonArray a = new JsonArray();
        if (Services.idOf(url) == Services.HOME) {
            final JsonObject f = home.originalFile(HomeMedia.itemId(url));
            a.add(obj("id", "original", "label", "The original file (" + f.getString("ext").toUpperCase(Locale.ROOT) + ")",
                    "size", f.getLong("size", -1), "ext", f.getString("ext")));
            return a;
        }
        final StreamInfo i = info(url, false);
        final List<VideoStream> videos = i.getVideoStreams();
        for (int n = 0; n < videos.size(); n++) {
            final VideoStream v = videos.get(n);
            if (v.getFormat() != null && v.isUrl() && v.getContent() != null) {
                a.add(obj("id", "v" + n, "label", v.getResolution() + " · " + v.getFormat().getName(), "size", -1,
                        "ext", v.getFormat().getSuffix()));
            }
        }
        final List<AudioStream> audios = i.getAudioStreams();
        for (int n = 0; n < audios.size(); n++) {
            final AudioStream au = audios.get(n);
            if (au.getFormat() != null && au.isUrl() && au.getContent() != null) {
                a.add(obj("id", "a" + n, "label", "Sound · " + au.getFormat().getName()
                        + (au.getAverageBitrate() > 0 ? " · " + au.getAverageBitrate() + " kbps" : ""),
                        "size", -1, "ext", au.getFormat().getSuffix()));
            }
        }
        return a;
    }

    /** Where to download one of those from now: {url, ext, size}. */
    private JsonObject fileResolve(final String url, final String id) throws Exception {
        if (Services.idOf(url) == Services.HOME) {
            return home.originalFile(HomeMedia.itemId(url));
        }
        final StreamInfo i = info(url, false);
        final int n = Integer.parseInt(id.substring(1));
        final org.schabi.newpipe.extractor.stream.Stream s = id.startsWith("v")
                ? i.getVideoStreams().get(n) : i.getAudioStreams().get(n);
        return obj("url", s.getContent(), "ext", s.getFormat() == null ? "bin" : s.getFormat().getSuffix(), "size", -1);
    }

    private static StreamInfoItem toItem(final StreamInfo i) {
        final StreamInfoItem s = new StreamInfoItem(i.getServiceId(), i.getUrl(), i.getName(), i.getStreamType());
        s.setThumbnails(i.getThumbnails());
        s.setDuration(i.getDuration());
        s.setUploaderName(i.getUploaderName());
        s.setUploaderUrl(i.getUploaderUrl());
        s.setUploaderAvatars(i.getUploaderAvatars());
        s.setViewCount(i.getViewCount());
        s.setTextualUploadDate(i.getTextualUploadDate());
        s.setUploadDate(i.getUploadDate());
        return s;
    }

    private String proxyPath() {
        return "/" + token + "/proxy?u=";
    }

    private void manifest(final Req r) throws Exception {
        final StreamInfo i = info(r.need("url"), false);
        // a song that was loaded ahead: only that sound, so the player reads what is here
        final String mine = "yt/" + i.getId() + "/";
        final String here = r.b("audio") ? ahead.wholeKey(mine) : null;
        send(r.ex, 200, "application/dash+xml",
                Dash.build(i, mediaPrefix(i), r.b("audio"), here == null ? null : here.substring(mine.length()))
                        .getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ the next songs, loaded ahead

    /**
     * The queue's next songs (Ahead). POST {playing, next: [urls], like: the itag playing, caps}
     * says what they are; the answer, and GET, how far they are.
     */
    private void ahead(final Req r) throws Exception {
        if (!"POST".equals(r.ex.getRequestMethod())) {
            ok(r, obj("songs", ahead.state(), "here", ahead.here()));
            return;
        }
        final JsonObject j = r.json();
        final List<String> next = new ArrayList<>();
        if (j.getArray("next") != null) {
            for (final Object u : j.getArray("next")) {
                next.add(aheadUrl(String.valueOf(u)));
            }
        }
        final String playing = j.getString("playing", "");
        aheadCaps = Set.copyOf(List.of(j.getString("caps", "").split(",")));
        ok(r, obj("songs", ahead.want(playing.isEmpty() ? "" : aheadUrl(playing), next, j.getString("like")),
                "here", ahead.here()));
    }

    /** One name for a song, however its link was written. */
    private String aheadUrl(final String url) {
        try {
            return streamUrl(url);
        } catch (final Exception e) {
            return url;                // finding it says what is wrong
        }
    }

    /** The file of a Home Media song, of what its player is offered; null: the server converts it. */
    private Ahead.Song homeSong(final JsonObject player) {
        final JsonObject sound = player.getObject("audio");
        final String at = sound == null ? "" : sound.getString("url", "");
        if (!"original".equals(sound == null ? null : sound.getString("kind")) || !at.startsWith("hm/Audio/")) {
            return null;           // converted by the server while it plays
        }
        final int q = at.indexOf('?');
        final java.util.regex.Matcher m = HOME_SOURCE.matcher(at);
        final String path = at.substring(2, q);
        return m.find() ? song(homeKey(path, URLDecoder.decode(m.group(1), StandardCharsets.UTF_8)),
                range -> homeMedia(path, at.substring(q + 1), range, false)) : null;
    }

    private Ahead.Song songAhead(final String url, final String like) throws Exception {
        final StreamingService svc = Services.forUrl(url);
        final StreamInfo i = playInfo(url);
        if (i.getStreamType() == StreamType.LIVE_STREAM || i.getStreamType() == StreamType.AUDIO_LIVE_STREAM) {
            return null;
        }
        if (svc == YT) {
            final AudioStream a = Downloads.soundLike(i, like, settings.str("audioLanguage"));
            return a == null ? null : song("yt/" + i.getId() + "/" + Dash.key(a),
                    range -> youTube(i.getId(), Dash.key(a), range, false));
        }
        if (svc == Services.HOME_MEDIA) {
            return homeSong(home.player(i.getId(), aheadCaps));
        }
        for (final AudioStream a : i.getAudioStreams()) {
            if (a.isUrl() && a.getContent() != null && a.getContent().startsWith("https://archive.org/download/")) {
                final URI u = URI.create(a.getContent());
                return song("ia" + u.getPath(), range -> archive(u.getRawPath(), u.getRawQuery(), range, false));
            }
        }
        return null;
    }

    private static final java.util.regex.Pattern HOME_SOURCE =
            java.util.regex.Pattern.compile("[?&]MediaSourceId=([^&]+)");

    private static String homeKey(final String path, final String source) {
        return "hm" + path.toLowerCase(Locale.ROOT) + "/" + source.toLowerCase(Locale.ROOT);
    }

    private interface Opener {
        HttpResponse<InputStream> open(String range) throws Exception;
    }

    private static Ahead.Song song(final String key, final Opener opener) {
        return new Ahead.Song() {
            @Override
            public String key() {
                return key;
            }

            @Override
            public HttpResponse<InputStream> open(final String range) throws Exception {
                return opener.open(range);
            }
        };
    }

    /** Answers from a song that was loaded ahead; false: this part of it isn't here. */
    private boolean fromAhead(final String key, final Req r) throws IOException {
        final Ahead.Slice s = ahead.slice(key, r.ex.getRequestHeaders().getFirst("Range"));
        if (s == null) {
            return false;
        }
        final Headers h = r.ex.getResponseHeaders();
        if (s.mime() != null) {
            h.set("Content-Type", s.mime());
        }
        h.set("Accept-Ranges", "bytes");
        h.set("Cache-Control", "no-store");
        if (s.ranged()) {
            h.set("Content-Range", "bytes " + s.from() + "-" + s.to() + "/" + s.size());
        }
        final int code = s.ranged() ? 206 : 200;
        if ("HEAD".equals(r.ex.getRequestMethod())) {
            h.set("Content-Length", String.valueOf(s.length()));
            r.ex.sendResponseHeaders(code, -1);
            return true;
        }
        r.ex.sendResponseHeaders(code, s.length());
        try (OutputStream o = r.ex.getResponseBody()) {
            s.copy(o);
        }
        return true;
    }

    private void chaptersVtt(final Req r) throws Exception {
        send(r.ex, 200, "text/vtt; charset=utf-8",
                Dash.chapters(playInfo(r.need("url"))).getBytes(StandardCharsets.UTF_8));
    }

    /** The captions used last, by their addresses (the window fetches a film's before its player does). */
    private final Map<String, String> captions = Collections.synchronizedMap(new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<String, String> eldest) {
            return size() > 8;
        }
    });

    private void subtitle(final Req r) throws Exception {
        final StreamInfo i = playInfo(r.need("url"));
        final int n = Integer.parseInt(r.need("i"));
        if (n < 0 || n >= i.getSubtitles().size()) {
            throw new IllegalArgumentException("no such captions");
        }
        final String from = i.getSubtitles().get(n).getContent();
        String text = captions.get(from);
        if (text == null) {
            final Response a = downloader.get(from);
            if (a.responseCode() >= 400) {
                throw new IOException("HTTP " + a.responseCode());
            }
            text = Captions.toVtt(a.responseBody());
            captions.put(from, text);
        }
        send(r.ex, 200, "text/vtt; charset=utf-8", text.getBytes(StandardCharsets.UTF_8));
    }

    /** Fetch an HLS playlist and point every address in it at the local proxy. */
    private void hls(final Req r) throws Exception {
        final String url = r.need("u");
        checkHost(url);
        final URI base = URI.create(url);
        final Response up = downloader.get(url);
        if (up.responseCode() >= 300) {
            liveRefused(url, up.responseCode());
            send(r.ex, up.responseCode(), "text/plain", new byte[0]);     // the player then starts over
            return;
        }
        final String text = up.responseBody();
        final StringBuilder out = new StringBuilder();
        final java.util.regex.Pattern attr = java.util.regex.Pattern.compile("URI=\"([^\"]+)\"");
        for (final String line : text.split("\n")) {
            final String l = line.strip();
            if (l.startsWith("#")) {
                final var m = attr.matcher(l);
                final StringBuilder sb = new StringBuilder();
                while (m.find()) {
                    final String abs = base.resolve(m.group(1)).toString();
                    m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(
                            "URI=\"" + rewriteHls(abs) + "\""));
                }
                m.appendTail(sb);
                out.append(sb).append('\n');
            } else if (!l.isEmpty()) {
                out.append(rewriteHls(base.resolve(l).toString())).append('\n');
            } else {
                out.append('\n');
            }
        }
        send(r.ex, 200, "application/vnd.apple.mpegurl", out.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static final java.util.regex.Pattern LIVE_ID = java.util.regex.Pattern.compile("/id/([\\w-]{11})");

    /**
     * YouTube refused a piece of a live stream, or the list of them. The page then has the stream looked
     * up again, as its addresses run out after some hours. But one that has only just been looked up is
     * refused for the connection: the same past a VPN, as in {@link #youTube}.
     */
    private void liveRefused(final String url, final int code) {
        final java.util.regex.Matcher m = code == 403 || code == 410 ? LIVE_ID.matcher(url) : null;
        final Cached<StreamInfo> c = m != null && m.find() ? streams.get("https://www.youtube.com/watch?v=" + m.group(1)) : null;
        if (c != null && System.currentTimeMillis() - c.at() < LIVE_FRESH_MS) {
            downloader.route().mediaRefused(url);
        }
    }

    private String rewriteHls(final String abs) {
        final String enc = URLEncoder.encode(abs, StandardCharsets.UTF_8);
        // (a piece of a live stream names its playlist too: …/playlist/index.m3u8/sq/9566/…/file/seg.ts)
        if (abs.split("[?#]", 2)[0].endsWith(".m3u8")) {
            return "/" + token + "/api/hls.m3u8?u=" + enc;
        }
        return proxyPath() + enc;
    }

    private static void checkHost(final String url) {
        final URI u = URI.create(url);
        final String h = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
        if (!"https".equals(u.getScheme()) || !(h.endsWith(".googlevideo.com")
                || h.equals("www.youtube.com") || h.endsWith(".ytimg.com"))) {
            throw new IllegalArgumentException("not a YouTube media address");
        }
    }

    /**
     * Pass bytes from a YouTube address through, with the range the player asked for. YouTube
     * calls the pieces of a live stream "application/octet-stream", the bare AAC of its sound
     * too; the player asks (HEAD) what they are, so this looks at how one starts.
     */
    private void proxy(final Req r) throws Exception {
        final boolean head = "HEAD".equals(r.ex.getRequestMethod());
        final String range = r.ex.getRequestHeaders().getFirst("Range");
        final HttpResponse<InputStream> up = fetchMedia(r.need("u"), range, head);
        liveRefused(r.need("u"), up.statusCode());
        if (up.statusCode() >= 300 || range != null && !range.startsWith("bytes=0-")
                || !"application/octet-stream".equals(up.headers().firstValue("content-type").orElse(""))) {
            relay(up, r);
            return;
        }
        final PushbackInputStream in = new PushbackInputStream(head
                ? fetchMedia(r.need("u"), "bytes=0-15", false).body() : up.body(), 16);
        final byte[] start = Net.start(in, 16);
        in.unread(start);
        relay(up, in, pieceType(start), r);
    }

    /** What a piece of a live stream is, by its first bytes; null: neither of these. */
    static String pieceType(final byte[] b) {
        if (b.length > 0 && b[0] == 'G') {
            return "video/mp2t";
        }
        final boolean id3 = b.length > 2 && b[0] == 'I' && b[1] == 'D' && b[2] == '3';
        return id3 || b.length > 1 && (b[0] & 0xff) == 0xff && (b[1] & 0xf6) == 0xf0 ? "audio/aac" : null;
    }

    /**
     * Video and audio for the player, by stream name. If YouTube refuses the address (it expired,
     * or the session turned out to stop after a minute), look the video up again and retry, so the
     * player never sees the refusal; if it refuses the fresh address too, the same past a VPN.
     */
    private void media(final Req r) throws Exception {
        final String id = r.need("v");
        final String key = r.need("s");
        if (!fromAhead("yt/" + id + "/" + key, r)) {
            relay(youTube(id, key, r.ex.getRequestHeaders().getFirst("Range"),
                    "HEAD".equals(r.ex.getRequestMethod())), r);
        }
    }

    private HttpResponse<InputStream> youTube(final String id, final String key, final String range,
                                              final boolean head) throws Exception {
        String url = mediaAddress(id, key, 0);
        for (int n = 1; ; n++) {
            final long asked = System.currentTimeMillis();
            final HttpResponse<InputStream> up = fetchMedia(url, range, head);
            if (up.statusCode() != 403 && up.statusCode() != 410
                    || n > 1 && (n > 3 || !downloader.route().mediaRefused(url))) {
                return up;
            }
            up.body().close();
            System.err.println("YouTube refused stream " + key + " of " + id + " (HTTP " + up.statusCode()
                    + "); getting fresh addresses");
            url = mediaAddress(id, key, asked);
        }
    }

    private HttpResponse<InputStream> fetchMedia(final String url, final String range, final boolean head)
            throws Exception {
        checkHost(url);
        final HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(40))
                .header("User-Agent", HttpDownloader.USER_AGENT);
        if (range != null) {
            b.header("Range", range);
        }
        b.method(head ? "HEAD" : "GET", HttpRequest.BodyPublishers.noBody());
        final HttpRequest req = b.build();
        HttpResponse<InputStream> up = null;
        // Nothing has gone to the player yet, so a dropped connection can simply be tried again.
        for (int attempt = 1; up == null; attempt++) {
            try {
                up = downloader.send(req, HttpResponse.BodyHandlers.ofInputStream());
            } catch (final IOException e) {
                if (attempt >= 3 || !Net.retryable(e)) {
                    throw e;
                }
                Net.pause(attempt);
            }
        }
        return up;
    }

    private void relay(final HttpResponse<InputStream> up, final Req r) throws IOException {
        relay(up, up.body(), null, r);
    }

    private void relay(final HttpResponse<InputStream> up, final InputStream body, final String type, final Req r)
            throws IOException {
        final boolean head = "HEAD".equals(r.ex.getRequestMethod());
        final Headers h = r.ex.getResponseHeaders();
        for (final String name : new String[]{"content-type", "content-range", "accept-ranges", "last-modified"}) {
            up.headers().firstValue(name).ifPresent(v -> h.set(name, v));
        }
        if (type != null) {
            h.set("content-type", type);
        }
        // archive.org answers a range without saying it takes ranges; Apple's player then won't
        // stream the file (an MP3 sits loading)
        if (!h.containsKey("Accept-Ranges") && (up.statusCode() == 206 || up.headers().firstValue("content-range").isPresent())) {
            h.set("Accept-Ranges", "bytes");
        }
        h.set("Cache-Control", "no-store");
        final long len = up.headers().firstValueAsLong("content-length").orElse(-1);
        try (InputStream in = body) {
            if (head) {
                if (len >= 0) {
                    h.set("Content-Length", String.valueOf(len));
                }
                r.ex.sendResponseHeaders(up.statusCode(), -1);
                return;
            }
            r.ex.sendResponseHeaders(up.statusCode(), len < 0 ? 0 : (len == 0 ? -1 : len));
            if (len != 0) {
                // (a connection that stalls or breaks off ends the answer early; the player then asks
                // again. Closed here only when it is whole: else the player's connection would stay
                // open, and it would go on waiting.)
                final OutputStream o = r.ex.getResponseBody();
                Net.copy(in, o);
                o.close();
            }
        }
    }

    // ------------------------------------------------------------------ comments

    private JsonObject comment(final CommentsInfoItem c) {
        return obj("author", c.getUploaderName(), "authorUrl", c.getUploaderUrl(),
                "avatar", Items.image(c.getUploaderAvatars(), 48),
                "text", Items.description(c.getCommentText()),
                "textType", Items.descriptionType(c.getCommentText()),
                "likes", c.getLikeCount(), "likesText", c.getTextualLikeCount(),
                "date", c.getTextualUploadDate(), "pinned", c.isPinned(),
                "hearted", c.isHeartedByUploader(), "verified", c.isUploaderVerified(),
                "replyCount", c.getReplyCount(),
                "replies", hasPage(c.getReplies()) ? pageToken(new UrlPage("comments", c.getUrl(), c.getReplies())) : null);
    }

    private JsonArray comments(final List<CommentsInfoItem> list) {
        final JsonArray a = new JsonArray();
        for (final CommentsInfoItem c : list) {
            a.add(comment(c));
        }
        return a;
    }

    private void comments(final Req r) throws Exception {
        if (!Services.isYouTube(r.need("url"))) {
            ok(r, obj("items", new JsonArray(), "disabled", true, "count", -1, "next", null));
            return;
        }
        final String url = streamUrl(r.need("url"));
        final CommentsInfo ci = CommentsInfo.getInfo(YT, url);
        ok(r, obj("items", comments(ci.getRelatedItems()), "disabled", ci.isCommentsDisabled(),
                "count", ci.getCommentsCount(),
                "next", hasPage(ci.getNextPage()) ? pageToken(new UrlPage("comments", url, ci.getNextPage())) : null));
    }

    private void commentsMore(final Req r) throws Exception {
        final UrlPage up = (UrlPage) page(r);
        final InfoItemsPage<CommentsInfoItem> pg = CommentsInfo.getMoreItems(YT, up.url(), up.page());
        ok(r, obj("items", comments(pg.getItems()),
                "next", hasPage(pg.getNextPage()) ? pageToken(new UrlPage("comments", up.url(), pg.getNextPage())) : null));
    }

    // ------------------------------------------------------------------ channels, playlists, kiosks

    private ChannelInfo channelInfo(final String url) throws Exception {
        final Cached<ChannelInfo> c = channels.get(url);
        if (c != null && System.currentTimeMillis() - c.at() < 30 * 60_000) {
            return c.value();
        }
        final ChannelInfo i = ChannelInfo.getInfo(YT, url);
        channels.put(url, new Cached<>(i, System.currentTimeMillis()));
        channels.put(i.getUrl(), new Cached<>(i, System.currentTimeMillis()));
        return i;
    }

    private void channel(final Req r) throws Exception {
        final ChannelInfo i = channelInfo(r.need("url"));
        final JsonArray tabs = new JsonArray();
        for (final ListLinkHandler t : i.getTabs()) {
            if (!t.getContentFilters().isEmpty()) {
                tabs.add(t.getContentFilters().get(0));
            }
        }
        ok(r, obj("url", i.getUrl(), "name", i.getName(), "avatar", Items.image(i.getAvatars(), 176),
                "banner", Items.image(i.getBanners(), 300), "subscriberCount", i.getSubscriberCount(),
                "description", i.getDescription(), "verified", i.isVerified(), "tabs", tabs,
                "subscribed", db.isSubscribed(i.getUrl())));
    }

    private void channelTab(final Req r) throws Exception {
        final ChannelInfo i = channelInfo(r.need("url"));
        final String want = r.need("tab");
        for (final ListLinkHandler t : i.getTabs()) {
            if (!t.getContentFilters().isEmpty() && t.getContentFilters().get(0).equals(want)) {
                final ChannelTabInfo ti = ChannelTabInfo.getInfo(YT, t);
                ok(r, obj("items", Items.items(ti.getRelatedItems()),
                        "next", hasPage(ti.getNextPage()) ? pageToken(new TabPage(t, ti.getNextPage())) : null));
                return;
            }
        }
        throw new ContentNotAvailableException("This channel has no " + want + " tab.");
    }

    /** Next page of a channel tab, playlist or kiosk. */
    private void more(final Req r) throws Exception {
        final Object ctx = page(r);
        final InfoItemsPage<? extends InfoItem> pg;
        final Object nextCtx;
        if (ctx instanceof TabPage tp) {
            final InfoItemsPage<InfoItem> x = ChannelTabInfo.getMoreItems(YT, tp.tab(), tp.page());
            pg = x;
            nextCtx = hasPage(x.getNextPage()) ? new TabPage(tp.tab(), x.getNextPage()) : null;
        } else if (ctx instanceof UrlPage up && up.kind().equals("playlist")) {
            final StreamingService svc = Services.forUrl(up.url());
            if (svc == Services.HOME_MEDIA) {
                home.address();
            }
            final InfoItemsPage<StreamInfoItem> x = PlaylistInfo.getMoreItems(svc, up.url(), up.page());
            pg = x;
            nextCtx = hasPage(x.getNextPage()) ? new UrlPage("playlist", up.url(), x.getNextPage()) : null;
        } else if (ctx instanceof UrlPage up && up.kind().equals("kiosk")) {
            final StreamingService svc = Services.forUrl(up.url());
            if (svc == Services.HOME_MEDIA) {
                home.address();
            }
            final InfoItemsPage<StreamInfoItem> x = KioskInfo.getMoreItems(svc, up.url(), up.page());
            pg = x;
            nextCtx = hasPage(x.getNextPage()) ? new UrlPage("kiosk", up.url(), x.getNextPage()) : null;
        } else {
            throw new IllegalArgumentException("unknown list");
        }
        ok(r, obj("items", Items.items(pg.getItems()), "next", pageToken(nextCtx)));
    }

    private void playlist(final Req r) throws Exception {
        final StreamingService svc = Services.forUrl(r.need("url"));
        if (svc == Services.HOME_MEDIA) {
            home.address();
        }
        final PlaylistInfo i = PlaylistInfo.getInfo(svc, r.need("url"));
        failIfEmpty(i.getRelatedItems(), i.getErrors());
        final boolean takeOut = svc == Services.HOME_MEDIA && home.signedIn() && HomeLibrary.canTakeOutOf(i.getUrl());
        ok(r, obj("url", i.getUrl(), "name", i.getName(), "uploader", i.getUploaderName(),
                "service", Services.name(svc), "canTakeOut", takeOut,
                "listKind", takeOut ? HomeLibrary.kindOf(i.getUrl()) : null,
                "uploaderUrl", i.getUploaderUrl(), "uploaderAvatar", Items.image(i.getUploaderAvatars(), 88),
                "thumbnail", Items.image(i.getThumbnails(), 360), "streamCount", i.getStreamCount(),
                "description", Items.description(i.getDescription()),
                "items", Items.items(i.getRelatedItems()), "bookmarked", db.isBookmarked(i.getUrl()),
                "next", hasPage(i.getNextPage()) ? pageToken(new UrlPage("playlist", i.getUrl(), i.getNextPage())) : null));
    }

    private void kiosks(final Req r) throws Exception {
        final JsonArray a = new JsonArray();
        final StreamingService svc = Services.byName(r.p("service"));
        if (svc != YT) {
            final List<String> ids = svc == Services.HOME_MEDIA ? home.kiosks() : MacArchive.categories();
            for (final String id : ids) {
                a.add(obj("id", id, "default", id.equals(ids.get(0))));
            }
            ok(r, a);
            return;
        }
        final var list = YT.getKioskList();
        for (final String id : list.getAvailableKiosks()) {
            a.add(obj("id", id, "default", id.equals(list.getDefaultKioskId())));
        }
        ok(r, a);
    }

    private void kiosk(final Req r) throws Exception {
        final StreamingService svc = Services.byName(r.p("service"));
        if (svc == Services.HOME_MEDIA) {
            home.address();
            home.kiosks();
        }
        final var list = svc.getKioskList();
        final String id = r.p("id") == null || r.p("id").isEmpty() ? list.getDefaultKioskId() : r.p("id");
        final String url = list.getListLinkHandlerFactoryByType(id).fromId(id).getUrl();
        final KioskInfo i = KioskInfo.getInfo(svc, url);
        failIfEmpty(i.getRelatedItems(), i.getErrors());
        ok(r, obj("id", id, "name", i.getName(), "items", Items.items(i.getRelatedItems()),
                "service", Services.name(svc),
                "next", hasPage(i.getNextPage()) ? pageToken(new UrlPage("kiosk", url, i.getNextPage())) : null));
    }

    // ------------------------------------------------------------------ library

    private JsonArray subscriptionsJson() throws Exception {
        final JsonArray a = new JsonArray();
        for (final Map<String, Object> s : db.subscriptions()) {
            a.add(obj("uid", s.get("uid"), "url", s.get("url"), "name", s.get("name"),
                    "avatar", s.get("avatar_url"), "subscriberCount", s.get("subscriber_count"),
                    "description", s.get("description"), "lastUpdated", s.get("last_updated")));
        }
        return a;
    }

    private void subscribe(final Req r) throws Exception {
        final JsonObject j = r.json();
        String url = j.getString("url");
        String name = j.getString("name");
        String avatar = j.getString("avatar");
        Long subs = j.get("subscriberCount") == null ? null : j.getLong("subscriberCount");
        String desc = j.getString("description");
        if (name == null || name.isEmpty() || !url.contains("/channel/")) {
            final ChannelInfo i = channelInfo(url);
            url = i.getUrl();
            name = i.getName();
            avatar = Items.image(i.getAvatars(), 176);
            subs = i.getSubscriberCount();
            desc = i.getDescription();
        }
        db.subscribe(url, name, avatar, subs, desc);
        // fill this channel's feed right away
        try {
            final long uid = Db.asLong(db.one("SELECT uid FROM subscriptions WHERE service_id = 0 AND url = ?",
                    url).get("uid"));
            final var fi = org.schabi.newpipe.extractor.feed.FeedInfo.getInfo(YT, url);
            final List<Db.StreamRow> rows = new ArrayList<>();
            for (final StreamInfoItem it : fi.getRelatedItems()) {
                rows.add(Items.fromItem(it));
            }
            db.addFeedItems(uid, rows);
        } catch (final Exception e) {
            System.err.println("first feed fetch failed for " + url + ": " + e);
        }
        ok(r, obj("ok", true, "url", url));
    }

    private void saveGroup(final Req r) throws Exception {
        final JsonObject j = r.json();
        final List<Long> ids = new ArrayList<>();
        for (final Object o : j.getArray("subscriptions")) {
            ids.add(((Number) o).longValue());
        }
        final long uid = db.saveFeedGroup(j.get("uid") == null ? null : j.getLong("uid"),
                j.getString("name", "Group"), ids);
        ok(r, obj("uid", uid));
    }

    private void feedList(final Req r) throws Exception {
        final String g = r.p("group");
        final Long group = g == null || g.isEmpty() ? null : Long.parseLong(g);
        final boolean hide = r.q.containsKey("hideWatched") ? r.b("hideWatched") : settings.bool("feedHideWatched");
        final boolean shorts = r.q.containsKey("hideShorts") ? r.b("hideShorts") : settings.bool("feedHideShorts");
        ok(r, obj("items", Items.rows(db.feed(group, hide, shorts, r.i("limit", 60), r.i("offset", 0))),
                "status", feed.status()));
    }

    private Db.StreamRow rowFor(final JsonObject j) throws Exception {
        if (j.has("item") && j.getObject("item") != null && !j.getObject("item").isEmpty()) {
            return Items.fromJson(j.getObject("item"));
        }
        return Items.fromInfo(info(j.getString("url"), false));
    }

    /**
     * Smart shuffle, the same order as NewPipe Sync's on the phone (npd.shuffle.SmartOrder): every
     * video once, not played lately first and just played last (this app's watch history), no
     * artist twice in a row when the list allows it. Body: {"items": [{url, title, uploader}],
     * "playing": the video playing before them, optional}. Answer: {"order": indexes into items}.
     */
    private void smartShuffle(final Req r) throws Exception {
        final JsonObject j = r.json();
        final List<JsonObject> items = new ArrayList<>();
        final List<String> urls = new ArrayList<>();
        for (final Object o : j.getArray("items")) {
            final JsonObject it = o instanceof JsonObject jo ? jo : new JsonObject();
            items.add(it);
            urls.add(it.getString("url", ""));
        }
        final JsonObject playing = j.get("playing") instanceof JsonObject po ? po : null;
        final Map<String, Long> played = db.lastPlayed(urls);
        final SmartOrder.Facts<JsonObject> facts = new SmartOrder.Facts<>() {
            @Override
            public String id(final JsonObject song) {
                return song.getString("url", "");
            }

            @Override
            public String uploader(final JsonObject song) {
                return song.getString("uploader", "");
            }

            @Override
            public String title(final JsonObject song) {
                return song.getString("title", "");
            }

            @Override
            public long lastPlayed(final JsonObject song) {
                final Long at = played.get(id(song));
                return at == null ? 0 : at;
            }
        };
        final Map<JsonObject, Integer> index = new IdentityHashMap<>();
        for (int i = 0; i < items.size(); i++) {
            index.put(items.get(i), i);
        }
        final JsonArray order = new JsonArray();
        for (final JsonObject it : SmartOrder.order(items, playing, facts,
                System.currentTimeMillis(), new Random())) {
            order.add(index.get(it));
        }
        ok(r, obj("order", order));
    }

    private void viewed(final Req r) throws Exception {
        final JsonObject j = r.json();
        if (settings.bool("watchHistory")) {
            db.onViewed(rowFor(j));
            // the music player's own log, which its mixes learn from (just looked up: no request)
            final String url = j.getString("url");
            final Cached<StreamInfo> playing = url == null ? null : streams.get(streamUrl(url));
            if (playing != null) {
                music.started(playing.value());
            }
        }
        ok(r, obj("ok", true));
    }

    private void progress(final Req r) throws Exception {
        final JsonObject j = r.json();
        if (settings.bool("watchHistory")) {
            db.saveProgress(rowFor(j), j.getLong("ms"));
        }
        ok(r, obj("ok", true));
    }

    private JsonArray playlistsJson() throws Exception {
        final JsonArray a = new JsonArray();
        for (final Map<String, Object> p : db.playlists()) {
            a.add(obj("uid", p.get("uid"), "name", p.get("name"), "count", p.get("count"),
                    "thumbnail", p.get("thumbnail_url")));
        }
        return a;
    }

    private JsonObject statsJson() throws Exception {
        final JsonObject o = new JsonObject();
        o.putAll(db.stats());
        o.put("dataDir", dataDir.toString());
        o.put("database", db.path().toString());
        o.put("version", VERSION);
        o.put("engine", NewPipe.class.getPackage().getImplementationVersion());
        o.put("java", System.getProperty("java.version"));
        return o;
    }

    private void importBackup(final Req r) throws Exception {
        final String mode = r.p("mode") == null ? "replace" : r.p("mode");
        final byte[] zip = r.bytes();
        feed.cancelAndWait();
        final Map<String, Object> result = phoneSync.exclusive(() -> {
            if ("merge".equals(mode)) {
                return backups.importMerge(new ByteArrayInputStream(zip));
            }
            final Map<String, Object> res = backups.importReplace(new ByteArrayInputStream(zip));
            phoneSync.libraryReplaced(); // playlist numbers now mean other playlists
            return res;
        });
        streams.clear();
        alone.clear();
        ok(r, result);
    }

    private void exportBackup(final Req r) throws Exception {
        final Path folder = downloadsFolder();
        ok(r, obj("path", backups.export(folder).toString()));
    }

    static Path downloadsFolder() {
        final Path home = Path.of(System.getProperty("user.home"));
        try {
            if (Os.WINDOWS) {
                final Path d = Os.windowsDownloads();
                return d == null ? home.resolve("Downloads") : d;
            }
            if (!Os.MAC) {
                final Process p = new ProcessBuilder("xdg-user-dir", "DOWNLOAD").redirectErrorStream(true).start();
                final String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
                if (p.waitFor() == 0 && !out.isEmpty() && !out.equals(home.toString())) {
                    return Path.of(out);
                }
            }
        } catch (final Exception ignored) {
            // fall back below
        }
        return home.resolve("Downloads");
    }

    private void openExternal(final Req r) throws Exception {
        final String url = r.json().getString("url");
        final URI u = URI.create(url);
        if (!"https".equals(u.getScheme()) && !"http".equals(u.getScheme()) && !"mailto".equals(u.getScheme())) {
            throw new IllegalArgumentException("only web links can be opened");
        }
        Os.openUrl(u.toString());
        ok(r, obj("ok", true));
    }

    /** After NPD_READY, so the window knows the engine before it hears about phone sync. */
    void startBackground() {
        phoneSync.startIfEnabled();
        upstream.start();
    }

    void stop() {
        saves.shutdown();
        music.shutdown();
        films.shutdown();
        home.shutdown();
        upstream.stop();
        phoneSync.shutdown();
        downloads.shutdown();
        ahead.shutdown();
        feed.cancelAndWait();
        if (http != null) {
            http.stop(0);
        }
    }
}
