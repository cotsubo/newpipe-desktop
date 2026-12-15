package npd;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonWriter;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.nayuki.qrcodegen.QrCode;
import npd.sync.Crypto;
import npd.sync.LibraryDb;
import npd.sync.Merge;
import npd.sync.Model;
import npd.sync.PhoneClient;
import npd.sync.Sql;
import npd.sync.Wire;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * Phone sync, the Mac's side: a small server on the home network that NewPipe Sync on a paired
 * phone talks to. Each sync, the phone sends its subscriptions and playlists; the Mac merges them
 * with its own (see {@link Merge}), saves the result here and sends it back; the phone saves it
 * and confirms, and that result becomes the base for the next merge with that phone.
 *
 * <p>Pairing: "Pair a phone" makes a one-time offer (a key id and a 32-byte key) shown as a QR
 * code. The first phone to use it is paired with that key; nobody else can.</p>
 */
final class PhoneSync {
    static final int DEFAULT_PORT = 47321;
    /** NewPipe Sync's Android package name. */
    static final String ANDROID_PACKAGE = "org.schabi.newpipe.sync";
    static final String APK_URL =
            "https://github.com/cotsubo/newpipe-desktop/releases/download/android-update/NewPipeSync.apk";
    private static final long OFFER_MS = 15 * 60_000L;
    private static final long CLOCK_SKEW_MS = 24 * 3600_000L;

    private final Db db;
    private final Settings settings;
    private final BackupIO backups;
    private final Path file;
    private final Runnable onNewSubscriptions;
    private final String macName = macName();

    private JsonObject store;
    private HttpServer lan;
    private int port;
    private String error;
    private volatile long lastSafetyCopy;
    private final Map<String, Offer> offers = new HashMap<>();

    private record Offer(byte[] secret, long expires) {
    }

    PhoneSync(final Db db, final Settings settings, final Path dataDir, final BackupIO backups,
              final Runnable onNewSubscriptions) {
        this.db = db;
        this.settings = settings;
        this.backups = backups;
        this.file = dataDir.resolve("phone-sync.json");
        this.onNewSubscriptions = onNewSubscriptions;
        this.store = load();
    }

    // ------------------------------------------------------------------ store

    private JsonObject load() {
        try {
            if (Files.exists(file)) {
                return JsonParser.object().from(Files.readString(file));
            }
        } catch (final Exception e) {
            System.err.println("phone sync: could not read " + file + ": " + e);
        }
        final JsonObject o = new JsonObject();
        o.put("macId", Crypto.b64(Crypto.random(12)));
        o.put("port", DEFAULT_PORT);
        o.put("devices", new JsonObject());
        o.put("playlistIds", new JsonObject());
        return o;
    }

    private void save() {
        try {
            final Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, JsonWriter.indent("  ").string().value(store).done());
            try {
                Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------"));
            } catch (final UnsupportedOperationException ignored) {
                // not a POSIX file system
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (final IOException e) {
            System.err.println("phone sync: could not save " + file + ": " + e);
        }
    }

    private JsonObject devices() {
        JsonObject d = store.getObject("devices");
        if (!store.containsKey("devices")) {
            d = new JsonObject();
            store.put("devices", d);
        }
        return d;
    }

    private Map<Long, String> playlistIds() {
        final Map<Long, String> out = new LinkedHashMap<>();
        for (final Map.Entry<String, Object> e : store.getObject("playlistIds").entrySet()) {
            out.put(Long.parseLong(e.getKey()), String.valueOf(e.getValue()));
        }
        return out;
    }

    private void setPlaylistIds(final Map<Long, String> ids) {
        final JsonObject o = new JsonObject();
        for (final Map.Entry<Long, String> e : ids.entrySet()) {
            o.put(String.valueOf(e.getKey()), e.getValue());
        }
        store.put("playlistIds", o);
    }

    /** After the whole library was replaced from a backup, playlist numbers mean other playlists. */
    synchronized void libraryReplaced() {
        store.put("playlistIds", new JsonObject());
        for (final Object d : devices().values()) {
            ((JsonObject) d).remove("base");
            ((JsonObject) d).remove("pendingBase");
            ((JsonObject) d).remove("pendingToken");
        }
        save();
    }

    // ------------------------------------------------------------------ on / off

    synchronized void startIfEnabled() {
        if (settings.bool("phoneSync")) {
            startLan();
        }
    }

    synchronized void setEnabled(final boolean on) throws Exception {
        settings.update(obj("phoneSync", on));
        if (on) {
            startLan();
        } else {
            stopLan();
            offers.clear();
        }
    }

    private void startLan() {
        if (lan != null) {
            return;
        }
        final int wanted = (int) Wire.num(store, "port", DEFAULT_PORT);
        IOException last = null;
        for (int p = wanted; p < wanted + 20; p++) {
            try {
                lan = HttpServer.create(new InetSocketAddress(p), 16);
                port = p;
                break;
            } catch (final IOException e) {
                last = e;
            }
        }
        if (lan == null) {
            error = "Could not open a network port for phone sync: " + (last == null ? "" : last.getMessage());
            return;
        }
        error = null;
        if (port != wanted) {
            store.put("port", port);
            save();
        }
        lan.createContext(PhoneClient.PATH, this::handle);
        lan.createContext("/pair", this::pairPage);
        // a few threads, so one slow phone doesn't hold up another (syncs still run one at a time)
        lan.setExecutor(Executors.newFixedThreadPool(4, r -> {
            final Thread t = new Thread(r, "phone-sync");
            t.setDaemon(true);
            return t;
        }));
        lan.start();
        // the window advertises the service on the network (Bonjour), so the phone finds the Mac
        // when its address changes
        System.out.println("NPD_SYNC " + port + " " + store.getString("macId") + " " + macName);
        System.out.flush();
    }

    private void stopLan() {
        if (lan != null) {
            lan.stop(0);
            lan = null;
            System.out.println("NPD_SYNC off");
            System.out.flush();
        }
    }

    void shutdown() {
        synchronized (this) {
            stopLan();
        }
    }

    // ------------------------------------------------------------------ for the window

    synchronized JsonObject status() {
        final JsonObject o = new JsonObject();
        o.put("enabled", settings.bool("phoneSync"));
        o.put("running", lan != null);
        o.put("port", port);
        o.put("macName", macName);
        o.put("error", error);
        o.put("addresses", new JsonArray(addresses()));
        o.put("download", APK_URL);
        final JsonArray list = new JsonArray();
        for (final Map.Entry<String, Object> e : devices().entrySet()) {
            final JsonObject d = (JsonObject) e.getValue();
            final JsonObject v = new JsonObject();
            v.put("key", e.getKey());
            v.put("name", d.getString("name", "Phone"));
            v.put("app", d.getString("app"));
            v.put("paired", d.get("paired"));
            v.put("lastSync", d.get("lastSync"));
            v.put("macChanges", d.getString("macChanges"));
            v.put("phoneChanges", d.getString("phoneChanges"));
            list.add(v);
        }
        o.put("devices", list);
        dropExpiredOffers();
        o.put("pairing", !offers.isEmpty());
        return o;
    }

    /** A one-time pairing offer: the link for the phone, and its QR code. */
    synchronized JsonObject pair() throws Exception {
        if (!settings.bool("phoneSync")) {
            setEnabled(true);
        }
        if (lan == null) {
            throw new IOException(error == null ? "Phone sync is not running." : error);
        }
        dropExpiredOffers();
        offers.clear(); // one offer at a time
        final String keyId = Crypto.b64(Crypto.random(9));
        final byte[] secret = Crypto.random(32);
        final long expires = System.currentTimeMillis() + OFFER_MS;
        offers.put(keyId, new Offer(secret, expires));
        final List<String> ips = addresses();
        if (ips.isEmpty()) {
            offers.clear();
            throw new IOException("This Mac is not on a network. Connect it to the same Wi-Fi as the phone.");
        }
        final String query = "v=1&k=" + keyId + "&s=" + Crypto.b64(secret)
                + "&m=" + store.getString("macId") + "&n=" + enc(macName) + "&p=" + port
                + "&h=" + String.join(",", ips);
        // Camera apps open web links, not app links: the code opens a small page this Mac serves,
        // which hands the pairing to NewPipe Sync (or offers to download it). The part after '#'
        // never leaves the phone: browsers don't send it.
        final String url = "http://" + ips.get(0) + ":" + port + "/pair#" + query;
        final JsonObject o = new JsonObject();
        o.put("link", "newpipesync://pair?" + query);
        o.put("url", url);
        o.put("expires", expires);
        o.put("qr", qrSvg(url));
        o.put("download", APK_URL);
        return o;
    }

    synchronized void cancelPairing() {
        offers.clear();
    }

    synchronized void unpair(final String keyId) {
        devices().remove(keyId);
        save();
    }

    private void dropExpiredOffers() {
        final long now = System.currentTimeMillis();
        offers.values().removeIf(o -> o.expires() < now);
    }

    // ------------------------------------------------------------------ the network side

    private void handle(final HttpExchange ex) throws IOException {
        try (ex) {
            final InetAddress from = ex.getRemoteAddress().getAddress();
            if (!fromHomeNetwork(from)) {
                plain(ex, 403, "{\"error\":\"not on the home network\"}");
                return;
            }
            if (!"POST".equals(ex.getRequestMethod())) {
                plain(ex, 405, "{\"error\":\"POST only\"}");
                return;
            }
            final byte[] body;
            try (InputStream in = ex.getRequestBody()) {
                body = in.readNBytes(48 << 20);
            }
            final JsonObject env;
            try {
                env = JsonParser.object().from(new String(body, StandardCharsets.UTF_8));
            } catch (final Exception e) {
                plain(ex, 400, "{\"error\":\"bad request\"}");
                return;
            }
            final String keyId = env.getString("k");
            final byte[] key;
            synchronized (this) {
                final JsonObject dev = keyId == null ? null : devices().getObject(keyId);
                dropExpiredOffers();
                final Offer offer = keyId == null ? null : offers.get(keyId);
                key = devices().containsKey(keyId) ? Crypto.unb64(dev.getString("secret"))
                        : offer != null ? offer.secret() : null;
            }
            if (key == null) {
                plain(ex, 401, "{\"error\":\"unknown phone\"}");
                return;
            }
            final JsonObject req;
            try {
                req = Crypto.openRequest(env, key);
            } catch (final Exception e) {
                plain(ex, 401, "{\"error\":\"could not open the request\"}");
                return;
            }
            JsonObject reply;
            try {
                reply = answer(keyId, key, req);
                reply.put("ok", true);
            } catch (final Refused e) {
                reply = obj("ok", false, "error", e.getMessage());
            } catch (final Exception e) {
                e.printStackTrace();
                reply = obj("ok", false, "error", "The Mac could not do that: " + e);
            }
            final byte[] out = Crypto.sealReply(keyId, env.getString("n"), key, reply)
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, out.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(out);
            }
        } catch (final Exception e) {
            System.err.println("phone sync: " + e);
        }
    }

    private static final class Refused extends Exception {
        Refused(final String message) {
            super(message);
        }
    }

    private JsonObject answer(final String keyId, final byte[] key, final JsonObject req) throws Exception {
        final String op = req.getString("op", "");
        final JsonObject dev = req.getObject("dev");
        final String devId = dev.getString("id");
        if (devId == null || devId.isEmpty()) {
            throw new Refused("The request has no phone id.");
        }
        final long t = Wire.num(req, "t", 0);
        if (Math.abs(System.currentTimeMillis() - t) > CLOCK_SKEW_MS) {
            throw new Refused("The phone's clock and the Mac's are more than a day apart.");
        }
        final long seq = Wire.num(req, "seq", 0);
        synchronized (this) {
            JsonObject d = devices().getObject(keyId);
            if (!devices().containsKey(keyId)) {
                if (!offers.containsKey(keyId)) {
                    throw new Refused("This pairing code has expired. Pair again.");
                }
                // first use of a pairing offer: this phone is now paired (instead of any earlier
                // pairing of the same phone)
                devices().values().removeIf(x -> devId.equals(((JsonObject) x).getString("device")));
                d = new JsonObject();
                d.put("secret", Crypto.b64(key));
                d.put("device", devId);
                d.put("paired", System.currentTimeMillis());
                d.put("seq", 0);
                devices().put(keyId, d);
                offers.remove(keyId);
            } else if (!devId.equals(d.getString("device"))) {
                throw new Refused("This pairing belongs to another phone.");
            }
            if (seq <= Wire.num(d, "seq", 0)) {
                throw new Refused("Request refused (sent before).");
            }
            d.put("seq", seq);
            d.put("name", dev.getString("name", "Phone"));
            d.put("app", dev.getString("app"));
            save();
        }
        switch (op) {
            case "hello":
                return obj("macName", macName, "macId", store.getString("macId"), "version", Server.VERSION);
            case "sync":
                return sync(keyId, req);
            case "ack":
                return ack(keyId, req);
            case "bye":
                unpair(keyId);
                return new JsonObject();
            default:
                throw new Refused("Unknown request: " + op);
        }
    }

    /** The page the pairing code opens on the phone. */
    private void pairPage(final HttpExchange ex) throws IOException {
        try (ex) {
            final boolean active;
            synchronized (this) {
                dropExpiredOffers();
                active = !offers.isEmpty();
            }
            if (!fromHomeNetwork(ex.getRemoteAddress().getAddress()) || !"GET".equals(ex.getRequestMethod())
                    || !"/pair".equals(ex.getRequestURI().getPath())) {
                plain(ex, 404, "{}");
                return;
            }
            final String name = html(macName);
            final String page = "<!doctype html><html><head><meta charset=utf-8>"
                    + "<meta name=viewport content='width=device-width,initial-scale=1'>"
                    + "<title>Pair with " + name + "</title><style>"
                    + "body{font:17px/1.45 system-ui,sans-serif;margin:0;padding:28px 22px;background:#111;color:#eee}"
                    + "h1{font-size:22px;margin:0 0 6px}p{color:#bbb;margin:0 0 18px}"
                    + "a.b{display:block;text-align:center;padding:15px;border-radius:12px;font-weight:600;"
                    + "text-decoration:none;margin:0 0 12px}a.open{background:#e53935;color:#fff}"
                    + "a.dl{background:#2a2a2a;color:#eee}small{color:#888;display:block;margin-top:18px}"
                    + "</style></head><body><h1>Sync with " + name + "</h1>"
                    + (active ? "" : "<p>This pairing code has expired. On the Mac, click Pair a phone again.</p>")
                    + "<p id=t>Tap <b>Open in NewPipe Sync</b>. No NewPipe Sync on this phone yet? Tap "
                    + "<b>Download</b>, install it (Android asks once to allow installs from the browser), "
                    + "then come back here and tap Open.</p>"
                    + "<a class='b open' id=open href='#'>Open in NewPipe Sync</a>"
                    + "<a class='b dl' href='" + APK_URL + "'>Download NewPipe Sync</a>"
                    + "<small>The pairing code works once, for 15 minutes.</small>"
                    + "<script>var q=location.hash.slice(1);var a=document.getElementById('open');"
                    + "if(!q){document.getElementById('t').textContent='Scan the code on the Mac again.';a.style.display='none'}"
                    + "else if(/Android/i.test(navigator.userAgent)){a.href='intent://pair?'+q+'#Intent;scheme=newpipesync;package="
                    + ANDROID_PACKAGE + ";S.browser_fallback_url='+encodeURIComponent('" + APK_URL + "')+';end'}"
                    + "else{a.href='newpipesync://pair?'+q}</script></body></html>";
            final byte[] b = page.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            ex.getResponseHeaders().set("Referrer-Policy", "no-referrer");
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(b);
            }
        }
    }

    private static String html(final String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "&#39;").replace("\"", "&quot;");
    }

    // ------------------------------------------------------------------ sync

    /** A phone sync and a backup import never run at the same time. */
    private final Object library = new Object();

    /** Runs {@code work} (a backup import) when no phone is syncing, and holds syncs off meanwhile. */
    <T> T exclusive(final java.util.concurrent.Callable<T> work) throws Exception {
        synchronized (library) {
            return work.call();
        }
    }

    private JsonObject sync(final String keyId, final JsonObject req) throws Exception {
        synchronized (library) {
            return syncLocked(keyId, req);
        }
    }

    private JsonObject syncLocked(final String keyId, final JsonObject req) throws Exception {
        final boolean reset = req.getBoolean("reset", false);
        final JsonObject baseJson;
        synchronized (this) {
            final JsonObject d = devices().getObject(keyId);
            // the phone names the last result it saved: if that is the one it never confirmed,
            // it becomes the base now
            final String applied = req.getString("applied");
            if (applied != null && applied.equals(d.getString("pendingToken"))) {
                promote(d);
            }
            baseJson = reset || !d.containsKey("base") ? null : d.getObject("base");
        }
        // something will be taken away on this Mac: keep a copy of the library first (at most
        // one every ten minutes; the backups folder keeps the ten newest of all kinds)
        if (System.currentTimeMillis() - lastSafetyCopy > 10 * 60_000L
                && dryRun(baseJson, req.getObject("state")).removes()) {
            try {
                backups.safetyCopy("before-phone-sync");
                lastSafetyCopy = System.currentTimeMillis();
            } catch (final Exception e) {
                System.err.println("phone sync: could not copy the library first: " + e);
            }
        }
        final Map<Long, String> phoneIds = new LinkedHashMap<>();
        final Model.State[] result = new Model.State[1];
        final LibraryDb.Changes changes = db.tx(() -> {
            final Model.State base = baseJson == null ? null : Wire.state(baseJson);
            final Model.State phone = Wire.state(req.getObject("state"));
            final Map<Long, String> macIds;
            synchronized (this) {
                macIds = playlistIds();
            }
            final Model.State mac = readMac(macIds);
            phoneIds.putAll(Merge.assignIds(base, phone, mac));
            result[0] = Merge.merge(base, phone, mac);
            final LibraryDb.Changes ch = LibraryDb.apply(sql, mac, result[0], macIds);
            if (ch.removes()) {
                db.deleteOrphans();
            }
            synchronized (this) {
                macIds.keySet().retainAll(existingPlaylists());
                setPlaylistIds(macIds);
            }
            return ch;
        });
        final String token = Crypto.b64(Crypto.random(12));
        synchronized (this) {
            final long now = System.currentTimeMillis();
            final JsonObject d = devices().getObject(keyId);
            d.put("pendingToken", token);
            d.put("pendingBase", slim(result[0]));
            d.put("lastSync", now);
            d.put("macChanges", changes.toString());
            save();
        }
        if (changes.subsAdded > 0 && onNewSubscriptions != null) {
            onNewSubscriptions.run();
        }
        final Model.State forPhone = result[0];
        for (final Model.Playlist p : forPhone.playlists) {
            p.local = null; // the Mac's row numbers mean nothing on the phone
        }
        final JsonObject ids = new JsonObject();
        for (final Map.Entry<Long, String> e : phoneIds.entrySet()) {
            ids.put(String.valueOf(e.getKey()), e.getValue());
        }
        return obj("token", token, "state", Wire.state(forPhone), "ids", ids, "macName", macName,
                "macChanges", changes.toString());
    }

    /** What a sync would change on this Mac, without changing anything. */
    private LibraryDb.Changes dryRun(final JsonObject baseJson, final JsonObject phoneJson) throws Exception {
        final Map<Long, String> macIds;
        synchronized (this) {
            macIds = playlistIds();
        }
        final Model.State base = baseJson == null ? null : Wire.state(baseJson);
        final Model.State phone = Wire.state(phoneJson);
        final Model.State mac = readMac(macIds);
        Merge.assignIds(base, phone, mac);
        final Model.State r = Merge.merge(base, phone, mac);
        final LibraryDb.Changes ch = new LibraryDb.Changes();
        final java.util.Set<String> keep = new java.util.HashSet<>();
        for (final Model.Sub s : r.subs) {
            keep.add(s.key());
        }
        for (final Model.Sub s : mac.subs) {
            if (!keep.contains(s.key())) {
                ch.subsRemoved++;
            }
        }
        keep.clear();
        for (final Model.Remote s : r.remotes) {
            keep.add(s.key());
        }
        for (final Model.Remote s : mac.remotes) {
            if (!keep.contains(s.key())) {
                ch.remotesRemoved++;
            }
        }
        for (final Model.Playlist p : mac.playlists) {
            if (r.playlist(p.id) == null) {
                ch.playlistsRemoved++;
            }
        }
        return ch;
    }

    /** The Mac's library; playlists without a sync id yet get one. */
    private Model.State readMac(final Map<Long, String> macIds) throws Exception {
        final Model.State mac = LibraryDb.read(sql, macIds);
        for (final Model.Playlist p : mac.playlists) {
            if (p.id == null) {
                p.id = Merge.newId();
                macIds.put(p.local, p.id);
            }
        }
        return mac;
    }

    private List<Long> existingPlaylists() throws Exception {
        final List<Long> out = new ArrayList<>();
        for (final Object[] r : sql.rows("SELECT uid FROM playlists")) {
            out.add(((Number) r[0]).longValue());
        }
        return out;
    }

    private JsonObject ack(final String keyId, final JsonObject req) {
        synchronized (this) {
            final JsonObject d = devices().getObject(keyId);
            if (req.getString("token", "").equals(d.getString("pendingToken"))) {
                promote(d);
                d.put("phoneChanges", req.getString("phoneChanges"));
                save();
            }
        }
        return new JsonObject();
    }

    /** The phone saved the last result: it is what both sides now have. */
    private static void promote(final JsonObject d) {
        d.put("base", d.getObject("pendingBase"));
        d.put("baseToken", d.getString("pendingToken"));
        d.remove("pendingBase");
        d.remove("pendingToken");
    }

    /** The base keeps only what the merge compares: no video titles, pictures and so on. */
    private static JsonObject slim(final Model.State s) {
        final Model.State v = new Model.State();
        for (final Model.Sub x : s.subs) {
            final Model.Sub c = new Model.Sub();
            c.service = x.service;
            c.url = x.url;
            c.notifyMode = x.notifyMode;
            v.subs.add(c);
        }
        for (final Model.Remote x : s.remotes) {
            final Model.Remote c = new Model.Remote();
            c.service = x.service;
            c.url = x.url;
            v.remotes.add(c);
        }
        for (final Model.Playlist x : s.playlists) {
            final Model.Playlist c = new Model.Playlist();
            c.id = x.id;
            c.name = x.name;
            c.thumbKey = x.thumbKey;
            for (final Model.Stream i : x.items) {
                final Model.Stream st = new Model.Stream();
                st.service = i.service;
                st.url = i.url;
                c.items.add(st);
            }
            v.playlists.add(c);
        }
        return Wire.state(v);
    }

    /** NewPipe's database on this Mac, for the shared sync code. */
    private final Sql sql = new Sql() {
        @Override
        public List<Object[]> rows(final String q, final Object... args) throws Exception {
            final List<Object[]> out = new ArrayList<>();
            for (final Map<String, Object> r : db.query(q, args)) {
                out.add(r.values().stream().map(PhoneSync::norm).toArray());
            }
            return out;
        }

        @Override
        public int exec(final String q, final Object... args) throws Exception {
            return db.exec(q, args);
        }

        @Override
        public long insert(final String q, final Object... args) throws Exception {
            return db.insert(q, args);
        }
    };

    private static Object norm(final Object o) {
        if (o instanceof Integer || o instanceof Short || o instanceof Byte) {
            return ((Number) o).longValue();
        }
        if (o instanceof Float) {
            return ((Float) o).doubleValue();
        }
        return o;
    }

    // ------------------------------------------------------------------ helpers

    /** Only phones on the home network: private, link-local or loopback addresses. */
    static boolean fromHomeNetwork(final InetAddress a) {
        if (a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress()) {
            return true;
        }
        final byte[] b = a.getAddress();
        // IPv6 unique local (fc00::/7) and IPv4 shared address space used by some routers (100.64/10)
        return (b.length == 16 && (b[0] & 0xfe) == 0xfc)
                || (b.length == 4 && (b[0] & 0xff) == 100 && (b[1] & 0xc0) == 64);
    }

    /** This Mac's addresses on the home network, for the pairing code. */
    static List<String> addresses() {
        final List<String> out = new ArrayList<>();
        try {
            final List<NetworkInterface> all = Collections.list(NetworkInterface.getNetworkInterfaces());
            // Wi-Fi and Ethernet (en0, en1…) before virtual machines' bridges and the like
            all.sort(java.util.Comparator.comparing((NetworkInterface ni) -> ni.getName().startsWith("en") ? 0 : 1)
                    .thenComparing(NetworkInterface::getName));
            for (final NetworkInterface ni : all) {
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual() || ni.isPointToPoint()) {
                    continue;
                }
                for (final InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && fromHomeNetwork(a) && !a.isLinkLocalAddress()) {
                        out.add(a.getHostAddress());
                    }
                }
            }
        } catch (final Exception ignored) {
            // no addresses: the phone looks for the Mac by name (Bonjour)
        }
        return out.size() > 4 ? out.subList(0, 4) : out;
    }

    private static String macName() {
        try {
            if (System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("mac")) {
                final Process p = new ProcessBuilder("scutil", "--get", "ComputerName").redirectErrorStream(true).start();
                final String s = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
                if (p.waitFor() == 0 && !s.isEmpty()) {
                    return s;
                }
            }
            final String h = InetAddress.getLocalHost().getHostName();
            return h.endsWith(".local") ? h.substring(0, h.length() - 6) : h;
        } catch (final Exception e) {
            return "Computer";
        }
    }

    static String qrSvg(final String text) {
        final QrCode qr = QrCode.encodeText(text, QrCode.Ecc.MEDIUM);
        final int border = 3;
        final int size = qr.size + border * 2;
        final StringBuilder path = new StringBuilder();
        for (int y = 0; y < qr.size; y++) {
            for (int x = 0; x < qr.size; x++) {
                if (qr.getModule(x, y)) {
                    path.append('M').append(x + border).append(',').append(y + border).append("h1v1h-1z");
                }
            }
        }
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 " + size + " " + size
                + "\" shape-rendering=\"crispEdges\"><rect width=\"100%\" height=\"100%\" fill=\"#fff\"/>"
                + "<path d=\"" + path + "\" fill=\"#000\"/></svg>";
    }

    private static String enc(final String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static void plain(final HttpExchange ex, final int code, final String body) throws IOException {
        final byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
    }

    static JsonObject obj(final Object... kv) {
        final JsonObject o = new JsonObject();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            o.put((String) kv[i], kv[i + 1]);
        }
        return o;
    }
}
