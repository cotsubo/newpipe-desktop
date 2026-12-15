import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonWriter;
import npd.sync.Crypto;
import npd.sync.LibraryDb;
import npd.sync.Model;
import npd.sync.PhoneClient;
import npd.sync.Sql;
import npd.sync.Wire;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Phone sync, end to end: a test library for the Mac, the Mac's engine on it, and fake phones
 * running the real phone-side code ({@link PhoneClient}) on NewPipe database files.
 *
 *   sync/test/run.sh        (builds what it needs; see there)
 */
public class SyncTest {
    static String base;
    static int failures;
    static List<String[]> here; // the Mac's sync server, on this computer
    static Connection mac;
    static Path schema;

    // ---------------------------------------------------------------- a phone

    static final class Phone implements PhoneClient.Store, PhoneClient.Db {
        final Connection c;
        final PhoneClient.Device dev = new PhoneClient.Device();
        PhoneClient.Pairing pairing;
        long seq;
        Map<Long, String> ids = new LinkedHashMap<>();
        boolean reset;
        String applied;

        Phone(final Path db, final String id, final String name) throws Exception {
            c = DriverManager.getConnection("jdbc:sqlite:" + db);
            try (Statement s = c.createStatement()) {
                s.execute("PRAGMA foreign_keys = ON");
            }
            sql = jdbcSql(() -> c);
            dev.id = id;
            dev.name = name;
            dev.app = "0.29.3-sync.test";
        }

        public PhoneClient.Pairing pairing() { return pairing; }
        public void setPairing(final PhoneClient.Pairing p) { pairing = p; }
        public long nextSeq() { return ++seq; }
        public Map<Long, String> playlistIds() { return new LinkedHashMap<>(ids); }
        public void setPlaylistIds(final Map<Long, String> m) { ids = new LinkedHashMap<>(m); }
        public String appliedToken() { return applied; }
        public void setAppliedToken(final String t) { applied = t; }
        public boolean needsReset() { return reset; }
        public void setNeedsReset(final boolean r) { reset = r; }

        final Sql sql;

        public <T> T read(final PhoneClient.Work<T> w) throws Exception { return w.run(sql); }

        /** Runs once, right before the next write: an edit made while the Mac merges. */
        Runnable meanwhile;

        public <T> T write(final PhoneClient.Work<T> w) throws Exception {
            if (meanwhile != null) {
                final Runnable r = meanwhile;
                meanwhile = null;
                r.run();
            }
            c.setAutoCommit(false);
            try {
                final T t = w.run(sql);
                c.commit();
                return t;
            } catch (final Exception e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }

        PhoneClient.Result sync() throws Exception {
            return PhoneClient.sync(pairing, dev, this, this, here);
        }

        long count(final String q, final Object... a) throws Exception {
            return (Long) sql.rows(q, a).get(0)[0];
        }

        List<String> list(final String q, final Object... a) throws Exception {
            final List<String> out = new ArrayList<>();
            for (final Object[] r : sql.rows(q, a)) {
                out.add(String.valueOf(r[0]));
            }
            return out;
        }

        void exec(final String q, final Object... a) throws Exception {
            sql.exec(q, a);
        }
    }

    interface Conn {
        Connection get();
    }

    static Sql jdbcSql(final Conn conn) {
        return new Sql() {
            public List<Object[]> rows(final String q, final Object... a) throws Exception {
                try (PreparedStatement p = prep(conn.get(), q, a); ResultSet r = p.executeQuery()) {
                    final List<Object[]> out = new ArrayList<>();
                    final int n = r.getMetaData().getColumnCount();
                    while (r.next()) {
                        final Object[] row = new Object[n];
                        for (int i = 0; i < n; i++) {
                            final Object o = r.getObject(i + 1);
                            row[i] = o instanceof Integer ? Long.valueOf((Integer) o) : o;
                        }
                        out.add(row);
                    }
                    return out;
                }
            }

            public int exec(final String q, final Object... a) throws Exception {
                try (PreparedStatement p = prep(conn.get(), q, a)) {
                    return p.executeUpdate();
                }
            }

            public long insert(final String q, final Object... a) throws Exception {
                exec(q, a);
                return (Long) rows("SELECT last_insert_rowid()").get(0)[0];
            }
        };
    }

    static PreparedStatement prep(final Connection c, final String q, final Object[] a) throws Exception {
        final PreparedStatement p = c.prepareStatement(q);
        for (int i = 0; i < a.length; i++) {
            final Object o = a[i];
            p.setObject(i + 1, o instanceof Boolean ? (((Boolean) o) ? 1 : 0) : o);
        }
        return p;
    }

    // ---------------------------------------------------------------- libraries

    static Connection newLibrary(final Path db) throws Exception {
        Files.deleteIfExists(db);
        final Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
        try (Statement s = c.createStatement()) {
            for (final String part : Files.readString(schema).split("\n;\n")) {
                final String t = part.replaceAll("(?m)^--.*$", "").trim();
                if (!t.isEmpty() && !t.equals(";")) {
                    s.execute(t);
                }
            }
            s.execute("PRAGMA user_version=9");
            s.execute("PRAGMA foreign_keys = ON");
        }
        return c;
    }

    static final String YT = "https://www.youtube.com/";

    static void addSub(final Sql s, final String id, final String name) throws Exception {
        s.exec("INSERT INTO subscriptions (service_id,url,name,notification_mode) VALUES (0,?,?,0)",
                YT + "channel/" + id, name);
    }

    static void addPlaylist(final Sql s, final String name, final String... videos) throws Exception {
        final long pid = s.insert("INSERT INTO playlists (name,is_thumbnail_permanent,thumbnail_stream_id,"
                + "display_index) VALUES (?,0,-1,-1)", name);
        for (final String v : videos) {
            addVideo(s, pid, v, Integer.MAX_VALUE);
        }
    }

    /** Puts a video into a playlist (the first of that name) at a position (past the end: last). */
    static void addVideo(final Sql s, final String playlist, final String id, final int at) throws Exception {
        addVideo(s, (Long) s.rows("SELECT uid FROM playlists WHERE name=? ORDER BY uid", playlist).get(0)[0], id, at);
    }

    static void addVideo(final Sql s, final long pid, final String id, final int at) throws Exception {
        final String url = YT + "watch?v=" + id;
        s.exec("INSERT OR IGNORE INTO streams (service_id,url,title,stream_type,duration,uploader)"
                + " VALUES (0,?,?,'VIDEO_STREAM',60,'tester')", url, "Video " + id);
        final long sid = (Long) s.rows("SELECT uid FROM streams WHERE url=?", url).get(0)[0];
        final List<Object[]> rows = s.rows("SELECT stream_id FROM playlist_stream_join WHERE playlist_id=?"
                + " ORDER BY join_index", pid);
        final List<Object> order = new ArrayList<>();
        for (final Object[] r : rows) {
            order.add(r[0]);
        }
        order.add(Math.min(at, order.size()), sid);
        s.exec("DELETE FROM playlist_stream_join WHERE playlist_id=?", pid);
        int i = 0;
        for (final Object o : order) {
            s.exec("INSERT INTO playlist_stream_join (playlist_id,stream_id,join_index) VALUES (?,?,?)",
                    pid, o, i++);
        }
    }

    /** The Mac's test library: 40 channels, a few playlists (one long), a saved playlist. */
    static void seedMac(final Connection c) throws Exception {
        final Sql s = jdbcSql(() -> c);
        for (int i = 0; i < 40; i++) {
            addSub(s, String.format("MAC%03d", i), "Mac channel " + i);
        }
        addPlaylist(s, "reading", "READ000001", "READ000002", "READ000003");
        final String[] many = new String[300];
        for (int i = 0; i < many.length; i++) {
            many[i] = String.format("LATER%05d", i);
        }
        addPlaylist(s, "watch later", many);
        addPlaylist(s, "exercise", "EXER000001", "EXER000002", "EXER000003");
        addPlaylist(s, "christmas", "XMAS000001", "XMAS000002");
        addPlaylist(s, "ACE", "ACE0000001", "ACE0000002", "ACE0000003");
        s.exec("INSERT INTO remote_playlists (service_id,name,url,display_index) VALUES (0,'Mac saved',?,-1)",
                YT + "playlist?list=PLMAC1");
    }

    // ---------------------------------------------------------------- the Mac

    static long macCount(final String q, final Object... a) throws Exception {
        return (Long) jdbcSql(() -> mac).rows(q, a).get(0)[0];
    }

    static List<String> macList(final String q, final Object... a) throws Exception {
        final List<String> out = new ArrayList<>();
        for (final Object[] r : jdbcSql(() -> mac).rows(q, a)) {
            out.add(String.valueOf(r[0]));
        }
        return out;
    }

    static JsonObject api(final String path, final String body) throws Exception {
        final HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + "api/" + path));
        if (body != null) {
            b.POST(HttpRequest.BodyPublishers.ofString(body)).header("Content-Type", "application/json");
        }
        final HttpResponse<String> r = HttpClient.newHttpClient().send(b.build(), HttpResponse.BodyHandlers.ofString());
        return JsonParser.object().from(r.body());
    }

    static void check(final boolean ok, final String what) {
        System.out.println((ok ? "  ok    " : "  FAIL  ") + what);
        if (!ok) {
            failures++;
        }
    }

    static final String ITEMS = "SELECT s.url FROM playlist_stream_join j JOIN streams s ON s.uid=j.stream_id"
            + " JOIN playlists p ON p.uid=j.playlist_id WHERE p.name=? ORDER BY j.join_index";

    static String items(final Phone ph, final String playlist) throws Exception {
        return String.join(",", ph.list(ITEMS, playlist)).replace(YT + "watch?v=", "");
    }

    static String macItems(final String playlist) throws Exception {
        return String.join(",", macList(ITEMS, playlist)).replace(YT + "watch?v=", "");
    }

    // ---------------------------------------------------------------- the tests

    public static void main(final String[] args) throws Exception {
        if (args.length == 3 && "seed".equals(args[0])) {
            // only make the Mac's test library (for android/e2e.sh)
            schema = Path.of(args[2]);
            Files.createDirectories(Path.of(args[1]));
            try (Connection c = newLibrary(Path.of(args[1], "newpipe.db"))) {
                seedMac(c);
            }
            return;
        }
        final Path jar = Path.of(args[0]);
        final Path work = Path.of(args[1]);
        schema = Path.of(args[2]);
        Files.createDirectories(work.resolve("mac"));
        try (Connection c = newLibrary(work.resolve("mac/newpipe.db"))) {
            seedMac(c);
        }
        final Process engine = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", jar.toString(), "--no-stdin-watch", "--data-dir", work.resolve("mac").toString())
                .redirectError(work.resolve("engine.err").toFile()).start();
        try {
            final BufferedReader out = new BufferedReader(new InputStreamReader(engine.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = out.readLine()) != null && !line.startsWith("NPD_READY ")) {
                // wait for the engine
            }
            if (line == null) {
                throw new IllegalStateException("the engine did not start; see " + work.resolve("engine.err"));
            }
            base = line.substring("NPD_READY ".length()).trim();
            new Thread(() -> {
                try {
                    while (out.readLine() != null) {
                        // keep its output flowing
                    }
                } catch (final Exception ignored) {
                    // engine stopped
                }
            }).start();
            mac = DriverManager.getConnection("jdbc:sqlite:" + work.resolve("mac/newpipe.db"));
            tests(work);
        } finally {
            engine.destroy();
            engine.waitFor(10, TimeUnit.SECONDS);
        }
        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    static void tests(final Path work) throws Exception {
        System.out.println("== pairing");
        final JsonObject on = api("sync/enable", "{\"on\":true}");
        here = Collections.singletonList(new String[]{"127.0.0.1", String.valueOf(on.getInt("port"))});
        final JsonObject pair = api("sync/pair", "{}");
        final String link = pair.getString("link");
        check(link != null && link.startsWith("newpipesync://pair?"), "pairing link made");
        check(pair.getString("qr", "").startsWith("<svg") && pair.getString("url", "").startsWith("https://cotsubo.github.io/newpipe-desktop/pair/#v=1&"),
                "QR code of the pairing page's address");
        final java.net.HttpURLConnection page = (java.net.HttpURLConnection)
                new java.net.URL("http://127.0.0.1:" + on.getInt("port") + "/pair").openConnection();
        check(page.getResponseCode() == 404, "no pairing page of its own on the home network (it's on GitHub)");
        page.disconnect();

        newLibrary(work.resolve("phone1.db")).close();
        final Phone ph = new Phone(work.resolve("phone1.db"), "phone-1", "Test Phone");
        final String shared = macList("SELECT url FROM subscriptions ORDER BY uid LIMIT 1").get(0);
        addSub(ph.sql, "PHONEONLY1", "Phone only");
        ph.exec("INSERT INTO subscriptions (service_id,url,name,notification_mode) VALUES (0,?,'Shared',0)", shared);
        addPlaylist(ph.sql, "phone list", "PHVID00001", "PHVID00002");
        addPlaylist(ph.sql, "reading", "READPHONE1");
        ph.exec("INSERT INTO remote_playlists (service_id,name,url,display_index) VALUES (0,'Phone saved',?,-1)",
                YT + "playlist?list=PLPHONE1");

        ph.pairing = PhoneClient.parseLink(link);
        final PhoneClient.Pairing samePairing = PhoneClient.parseLink(link);
        final JsonObject hello = PhoneClient.call(ph.pairing, ph.dev, ph, here, "hello", null);
        check(hello.getString("macName") != null, "hello: paired with " + hello.getString("macName"));

        final long macSubs = macCount("SELECT COUNT(*) FROM subscriptions");
        final long macPlaylists = macCount("SELECT COUNT(*) FROM playlists");
        final String macReading = macItems("reading");

        System.out.println("== first sync: both sides get everything, nothing is removed");
        final long t0 = System.currentTimeMillis();
        final PhoneClient.Result r1 = ph.sync();
        System.out.println("   " + (System.currentTimeMillis() - t0) + " ms; phone: " + r1.phone + "; mac: " + r1.mac);
        check(macCount("SELECT COUNT(*) FROM subscriptions") == macSubs + 1, "the Mac got the phone-only channel");
        check(ph.count("SELECT COUNT(*) FROM subscriptions") == macSubs + 1, "the phone has all " + (macSubs + 1) + " channels");
        check(macItems("phone list").equals("PHVID00001,PHVID00002"), "the Mac got 'phone list', in order");
        check(macCount("SELECT COUNT(*) FROM playlists") == macPlaylists + 1, "same-named 'reading' merged, not doubled");
        check(macItems("reading").equals(macReading + ",READPHONE1"), "'reading': the phone's video after the Mac's");
        check(items(ph, "reading").equals(macItems("reading")), "'reading' the same on both");
        check(items(ph, "watch later").equals(macItems("watch later")), "'watch later' (300 videos) the same on both");
        check(macCount("SELECT COUNT(*) FROM remote_playlists WHERE url LIKE '%PLPHONE1'") == 1
                && ph.count("SELECT COUNT(*) FROM remote_playlists WHERE url LIKE '%PLMAC1'") == 1, "saved playlists both ways");
        check(ph.ids.size() == ph.count("SELECT COUNT(*) FROM playlists"), "the phone knows every playlist's sync id");

        System.out.println("== a sync with no changes");
        final PhoneClient.Result r2 = ph.sync();
        check(!r2.phone.any() && "no changes".equals(r2.mac), "nothing changes: phone " + r2.phone + ", mac " + r2.mac);

        System.out.println("== changes on both sides");
        ph.exec("DELETE FROM subscriptions WHERE url=?", shared);
        ph.exec("UPDATE playlists SET name='phone list renamed' WHERE name='phone list'");
        addVideo(ph.sql, "exercise", "PHONEADD01", 0);
        final String otherSub = macList("SELECT url FROM subscriptions ORDER BY uid LIMIT 1 OFFSET 5").get(0);
        api("unsubscribe", JsonWriter.string(JsonObject.builder().value("url", otherSub).done()));
        api("playlists/delete", "{\"uid\":" + macCount("SELECT uid FROM playlists WHERE name='christmas'") + "}");
        final long ace = macCount("SELECT uid FROM playlists WHERE name='ACE'");
        final List<String> reversed = macList("SELECT stream_id FROM playlist_stream_join WHERE playlist_id=? ORDER BY join_index DESC", ace);
        api("playlists/order", "{\"uid\":" + ace + ",\"streams\":[" + String.join(",", reversed) + "]}");
        final PhoneClient.Result r3 = ph.sync();
        System.out.println("   phone: " + r3.phone + "; mac: " + r3.mac);
        check(macCount("SELECT COUNT(*) FROM subscriptions WHERE url=?", shared) == 0, "unsubscribed on the phone → gone on the Mac");
        check(ph.count("SELECT COUNT(*) FROM subscriptions WHERE url=?", otherSub) == 0, "unsubscribed on the Mac → gone on the phone");
        check(macCount("SELECT COUNT(*) FROM playlists WHERE name='phone list renamed'") == 1
                && macCount("SELECT COUNT(*) FROM playlists WHERE name='phone list'") == 0, "renamed on the phone → renamed on the Mac");
        check(ph.count("SELECT COUNT(*) FROM playlists WHERE name='christmas'") == 0, "deleted on the Mac → gone from the phone");
        check(macItems("exercise").startsWith("PHONEADD01,"), "added at the top on the phone → at the top on the Mac");
        check(items(ph, "ACE").equals("ACE0000003,ACE0000002,ACE0000001"), "reordered on the Mac → same order on the phone");
        check(ph.count("SELECT COUNT(*) FROM subscriptions") == macCount("SELECT COUNT(*) FROM subscriptions"), "same channels on both");
        check(macCount("SELECT COUNT(*) FROM feed_group_subscription_join WHERE subscription_id NOT IN (SELECT uid FROM subscriptions)") == 0,
                "no leftovers of removed channels");

        System.out.println("== both sides add to the same playlist");
        addVideo(ph.sql, "ACE", "BOTHPHONE1", 1);
        api("playlists/add", "{\"uid\":" + ace + ",\"item\":{\"url\":\"" + YT + "watch?v=BOTHMAC001\",\"title\":\"From the Mac\",\"duration\":30,\"uploader\":\"tester\"}}");
        ph.sync();
        check(items(ph, "ACE").equals(macItems("ACE")) && macItems("ACE").contains("BOTHPHONE1")
                && macItems("ACE").contains("BOTHMAC001"), "both kept, same order on both: " + macItems("ACE"));

        System.out.println("== a sync whose confirmation never reaches the Mac");
        addSub(ph.sql, "NOACK1", "No ack");
        final Map<Long, String> ids0 = new LinkedHashMap<>(ph.ids);
        final Model.State sent = LibraryDb.read(ph.sql, ids0);
        final JsonObject req = new JsonObject();
        req.put("reset", false);
        req.put("applied", ph.applied);
        req.put("state", Wire.state(sent));
        final JsonObject reply = PhoneClient.call(ph.pairing, ph.dev, ph, here, "sync", req);
        final Model.State res = Wire.state(reply.getObject("state"));
        ph.write(sql -> LibraryDb.apply(sql, sent, res, ids0));
        ph.ids = ids0;
        ph.applied = reply.getString("token"); // saved, but no "ack"
        ph.exec("DELETE FROM subscriptions WHERE url LIKE '%NOACK1'");
        ph.sync();
        check(macCount("SELECT COUNT(*) FROM subscriptions WHERE url LIKE '%NOACK1'") == 0
                && ph.count("SELECT COUNT(*) FROM subscriptions WHERE url LIKE '%NOACK1'") == 0,
                "the next sync still comes out right");

        System.out.println("== refusals");
        final long seq = ph.seq;
        ph.seq = 1;
        try {
            PhoneClient.call(ph.pairing, ph.dev, ph, here, "hello", null);
            check(false, "a replayed request is refused");
        } catch (final PhoneClient.SyncException e) {
            check(e.kind == PhoneClient.SyncException.Kind.REFUSED, "a replayed request is refused (" + e.getMessage() + ")");
        }
        ph.seq = seq;
        newLibrary(work.resolve("phone2.db")).close();
        final Phone other = new Phone(work.resolve("phone2.db"), "phone-2", "Other Phone");
        try {
            PhoneClient.call(samePairing, other.dev, other, here, "hello", null);
            check(false, "another phone can't use a used pairing code");
        } catch (final PhoneClient.SyncException e) {
            check(e.kind == PhoneClient.SyncException.Kind.REFUSED, "another phone can't use a used pairing code (" + e.getMessage() + ")");
        }
        final PhoneClient.Pairing wrong = PhoneClient.parseLink(link.replaceAll("s=[^&]+", "s=" + Crypto.b64(Crypto.random(32))));
        try {
            PhoneClient.call(wrong, ph.dev, ph, here, "hello", null);
            check(false, "a wrong key is refused");
        } catch (final PhoneClient.SyncException e) {
            check(e.kind == PhoneClient.SyncException.Kind.NOT_PAIRED, "a wrong key is refused");
        }

        System.out.println("== after \"Import database\" on the phone (sync afresh)");
        ph.ids.clear();
        ph.reset = true;
        final long before = macCount("SELECT COUNT(*) FROM playlists");
        ph.sync();
        check(macCount("SELECT COUNT(*) FROM playlists") == before, "no doubled playlists");
        check(ph.count("SELECT COUNT(*) FROM playlists") == before && !ph.reset, "the phone matched up again");

        System.out.println("== a second phone");
        other.pairing = PhoneClient.parseLink(api("sync/pair", "{}").getString("link"));
        addSub(other.sql, "PHONE2ONLY", "Phone 2");
        other.sync();
        ph.sync();
        check(ph.count("SELECT COUNT(*) FROM subscriptions WHERE url LIKE '%PHONE2ONLY'") == 1, "phone 2's channel reached phone 1 through the Mac");
        check(other.count("SELECT COUNT(*) FROM playlists") == macCount("SELECT COUNT(*) FROM playlists"), "phone 2 has every playlist");

        System.out.println("== re-pairing the same phone replaces its old pairing");
        final long devicesBefore = api("sync", null).getArray("devices").size();
        final PhoneClient.Pairing again = PhoneClient.parseLink(api("sync/pair", "{}").getString("link"));
        PhoneClient.call(again, ph.dev, ph, here, "hello", null);
        check(api("sync", null).getArray("devices").size() == devicesBefore, "still " + devicesBefore + " phones listed");
        ph.pairing = again;
        ph.applied = null;
        ph.sync();
        check(ph.count("SELECT COUNT(*) FROM playlists") == macCount("SELECT COUNT(*) FROM playlists"), "and it syncs without doubling anything");

        System.out.println("== an edit on the phone while the Mac merges is kept");
        api("playlists/add", "{\"uid\":" + ace + ",\"item\":{\"url\":\"" + YT + "watch?v=MACDURING1\",\"title\":\"t\",\"duration\":3,\"uploader\":\"u\"}}");
        ph.meanwhile = () -> {
            try {
                addSub(ph.sql, "DURING0001", "Added during the sync");
                addVideo(ph.sql, "ACE", "PHDURING01", 0);
            } catch (final Exception e) {
                throw new IllegalStateException(e);
            }
        };
        ph.sync();
        check(macCount("SELECT COUNT(*) FROM subscriptions WHERE url LIKE '%DURING0001'") == 1,
                "the channel added meanwhile reached the Mac");
        check(items(ph, "ACE").equals(macItems("ACE")) && macItems("ACE").startsWith("PHDURING01,")
                && macItems("ACE").contains("MACDURING1"), "both edits of 'ACE' kept: " + macItems("ACE"));

        System.out.println("== same-named playlists are matched by their videos");
        addPlaylist(jdbcSql(() -> mac), "Mix", "MIXA000001", "MIXA000002");
        addPlaylist(jdbcSql(() -> mac), "Mix", "MIXB000001", "MIXB000002");
        newLibrary(work.resolve("phone3.db")).close();
        final Phone third = new Phone(work.resolve("phone3.db"), "phone-3", "Third Phone");
        addPlaylist(third.sql, "Mix", "MIXB000001", "MIXB000002", "MIXB000003");
        addPlaylist(third.sql, "Mix", "MIXA000001");
        third.pairing = PhoneClient.parseLink(api("sync/pair", "{}").getString("link"));
        third.sync();
        final List<String> mixes = macList("SELECT GROUP_CONCAT(s.url, ',') FROM playlists p JOIN playlist_stream_join j"
                + " ON j.playlist_id=p.uid JOIN streams s ON s.uid=j.stream_id WHERE p.name='Mix' GROUP BY p.uid ORDER BY p.uid");
        check(mixes.size() == 2 && !mixes.get(0).contains("MIXB") && !mixes.get(1).contains("MIXA")
                && mixes.get(1).contains("MIXB000003"), "two 'Mix' playlists, not blended: " + mixes);

        System.out.println("== after \"Replace everything\" from a backup on the Mac");
        final Path copy = work.resolve("copy.db");
        try (Statement st = mac.createStatement()) {
            st.execute("VACUUM INTO '" + copy + "'");
        }
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + copy); Statement st = c.createStatement()) {
            // a backup made elsewhere: the same playlists under other row numbers
            st.execute("PRAGMA foreign_keys = OFF");
            st.execute("UPDATE playlist_stream_join SET playlist_id = playlist_id + 1000");
            st.execute("UPDATE playlists SET uid = uid + 1000");
        }
        final Path zip = work.resolve("backup.zip");
        try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(Files.newOutputStream(zip))) {
            z.putNextEntry(new java.util.zip.ZipEntry("newpipe.db"));
            z.write(Files.readAllBytes(copy));
            z.closeEntry();
        }
        final HttpResponse<String> imported = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                URI.create(base + "api/import?mode=replace")).POST(HttpRequest.BodyPublishers.ofFile(zip)).build(),
                HttpResponse.BodyHandlers.ofString());
        check(imported.statusCode() == 200, "imported (" + imported.statusCode() + ")");
        mac.close();
        mac = DriverManager.getConnection("jdbc:sqlite:" + work.resolve("mac/newpipe.db"));
        final long lists = macCount("SELECT COUNT(*) FROM playlists");
        ph.sync();
        third.sync();
        check(macCount("SELECT COUNT(*) FROM playlists") == lists, "no doubled playlists on the Mac (" + lists + ")");
        check(ph.count("SELECT COUNT(*) FROM playlists") == lists && third.count("SELECT COUNT(*) FROM playlists") == lists,
                "nor on the phones");
        check(items(ph, "watch later").equals(macItems("watch later")), "'watch later' still the same on both");

        System.out.println("== a broken pairing link is refused, not crashed on");
        for (final String bad : new String[]{"newpipesync://pair?v=1&k=x&s=" + Crypto.b64(Crypto.random(32)) + "&p=1&h=1.1.1.1",
                "newpipesync://pair?v=1&k=x&s=" + Crypto.b64(Crypto.random(32)) + "&m=y&p=99999&h=1.1.1.1",
                "newpipesync://pair?v=1&k=x&s=!!&m=y&p=1&h=1.1.1.1"}) {
            try {
                PhoneClient.parseLink(bad);
                check(false, "refused: " + bad);
            } catch (final IllegalArgumentException e) {
                check(true, "refused (" + e.getMessage() + ")");
            }
        }

        System.out.println("== unpair on the Mac");
        for (final Object d : api("sync", null).getArray("devices")) {
            final JsonObject dj = (JsonObject) d;
            if ("Other Phone".equals(dj.getString("name"))) {
                api("sync/unpair", "{\"key\":\"" + dj.getString("key") + "\"}");
            }
        }
        try {
            other.sync();
            check(false, "an unpaired phone is told to pair again");
        } catch (final PhoneClient.SyncException e) {
            check(e.kind == PhoneClient.SyncException.Kind.NOT_PAIRED, "an unpaired phone is told to pair again");
        }
        check(Files.list(work.resolve("mac/backups")).anyMatch(p -> p.getFileName().toString().startsWith("before-phone-sync")),
                "the Mac kept a copy of its library before a sync removed things");
    }
}
