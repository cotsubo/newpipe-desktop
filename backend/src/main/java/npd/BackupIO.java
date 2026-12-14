package npd;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** NewPipe backup files (NewPipeData-*.zip): import (replace or merge) and export. */
public final class BackupIO {
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private final Db db;
    private final Path dataDir;

    public BackupIO(final Db db, final Path dataDir) {
        this.db = db;
        this.dataDir = dataDir;
    }

    /** Pull newpipe.db out of a NewPipe backup zip into a temporary file. */
    private Path extractDb(final InputStream zip) throws IOException {
        final Path tmp = Files.createTempFile(dataDir, "import-", ".db");
        try (ZipInputStream z = new ZipInputStream(zip)) {
            ZipEntry e;
            while ((e = z.getNextEntry()) != null) {
                if (e.getName().equals("newpipe.db")) {
                    Files.copy(z, tmp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    return tmp;
                }
            }
        }
        Files.deleteIfExists(tmp);
        throw new IOException("This file is not a NewPipe backup: it has no newpipe.db inside.");
    }

    /** Bring an imported file to version 9, or refuse it. */
    private static void prepare(final Path file) throws SQLException {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + file);
             Statement s = c.createStatement()) {
            int v;
            try (ResultSet r = s.executeQuery("PRAGMA user_version")) {
                v = r.next() ? r.getInt(1) : 0;
            }
            if (v == 8) {
                migrate8to9(s);
                v = 9;
            }
            if (v != Db.VERSION) {
                throw new SQLException("This backup is from a NewPipe database version " + v
                        + " (version 8 or 9 is needed). Export a fresh backup from NewPipe on the"
                        + " phone and try again.");
            }
            for (final String t : new String[]{"streams", "subscriptions", "stream_history",
                    "stream_state", "playlists", "playlist_stream_join", "remote_playlists",
                    "search_history", "feed_group", "feed_group_subscription_join"}) {
                try (ResultSet r = s.executeQuery("SELECT COUNT(*) FROM sqlite_master WHERE"
                        + " type = 'table' AND name = '" + t + "'")) {
                    if (!r.next() || r.getInt(1) == 0) {
                        throw new SQLException("This backup is missing its " + t + " table.");
                    }
                }
            }
            s.execute("PRAGMA integrity_check");
        }
    }

    /** NewPipe's MIGRATION_8_9 (adds display_index to both playlist tables). */
    private static void migrate8to9(final Statement s) throws SQLException {
        s.execute("CREATE TABLE `playlists_tmp` (`uid` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,"
                + " `name` TEXT, `is_thumbnail_permanent` INTEGER NOT NULL,"
                + " `thumbnail_stream_id` INTEGER NOT NULL, `display_index` INTEGER NOT NULL)");
        s.execute("INSERT INTO `playlists_tmp` (`uid`, `name`, `is_thumbnail_permanent`,"
                + " `thumbnail_stream_id`, `display_index`) SELECT `uid`, `name`,"
                + " `is_thumbnail_permanent`, `thumbnail_stream_id`, -1 FROM `playlists`");
        s.execute("DROP TABLE `playlists`");
        s.execute("ALTER TABLE `playlists_tmp` RENAME TO `playlists`");
        s.execute("CREATE TABLE `remote_playlists_tmp` (`uid` INTEGER PRIMARY KEY AUTOINCREMENT"
                + " NOT NULL, `service_id` INTEGER NOT NULL, `name` TEXT, `url` TEXT,"
                + " `thumbnail_url` TEXT, `uploader` TEXT, `display_index` INTEGER NOT NULL,"
                + "`stream_count` INTEGER)");
        s.execute("INSERT INTO `remote_playlists_tmp` (`uid`, `service_id`, `name`, `url`,"
                + " `thumbnail_url`, `uploader`, `display_index`, `stream_count`) SELECT `uid`,"
                + " `service_id`, `name`, `url`, `thumbnail_url`, `uploader`, -1, `stream_count`"
                + " FROM `remote_playlists`");
        s.execute("DROP TABLE `remote_playlists`");
        s.execute("ALTER TABLE `remote_playlists_tmp` RENAME TO `remote_playlists`");
        s.execute("CREATE UNIQUE INDEX `index_remote_playlists_service_id_url` ON"
                + " `remote_playlists` (`service_id`, `url`)");
        s.execute("PRAGMA user_version=9");
    }

    /** Keep a copy of the current library before an import touches it. */
    public Path safetyCopy(final String why) throws SQLException, IOException {
        final Path dir = dataDir.resolve("backups");
        Files.createDirectories(dir);
        final Path target = dir.resolve(why + "-" + LocalDateTime.now().format(STAMP) + ".db");
        db.copyTo(target);
        // keep the ten newest
        try (var files = Files.list(dir)) {
            final List<Path> all = files.filter(p -> p.toString().endsWith(".db"))
                    .sorted((a, b) -> b.getFileName().compareTo(a.getFileName())).toList();
            for (int i = 10; i < all.size(); i++) {
                Files.deleteIfExists(all.get(i));
            }
        }
        return target;
    }

    /** Replace the whole library with the backup's (what NewPipe itself does on import). */
    public Map<String, Object> importReplace(final InputStream zip) throws Exception {
        final Path tmp = extractDb(zip);
        try {
            prepare(tmp);
            try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + tmp);
                 Statement s = c.createStatement()) {
                s.execute("CREATE TABLE IF NOT EXISTS room_master_table"
                        + " (id INTEGER PRIMARY KEY,identity_hash TEXT)");
                s.execute("INSERT OR REPLACE INTO room_master_table (id, identity_hash)"
                        + " VALUES (42, '" + Db.IDENTITY_HASH + "')");
                s.execute("PRAGMA journal_mode=DELETE");
            }
            final Path before = safetyCopy("before-import");
            db.replaceWith(tmp);
            final Map<String, Object> out = new LinkedHashMap<>(db.stats());
            out.put("mode", "replace");
            out.put("safetyCopy", before.toString());
            return out;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** Add the backup's library to the current one, keeping everything already here. */
    public Map<String, Object> importMerge(final InputStream zip) throws Exception {
        final Path tmp = extractDb(zip);
        try {
            prepare(tmp);
            final Path before = safetyCopy("before-merge");
            final Map<String, Object> out = new LinkedHashMap<>();
            try (Connection src = DriverManager.getConnection("jdbc:sqlite:" + tmp)) {
                db.tx(() -> {
                    merge(src, out);
                    return null;
                });
            }
            out.put("mode", "merge");
            out.put("safetyCopy", before.toString());
            return out;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static List<Map<String, Object>> rows(final Connection c, final String sql)
            throws SQLException {
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) {
            final var m = r.getMetaData();
            final List<Map<String, Object>> out = new java.util.ArrayList<>();
            while (r.next()) {
                final Map<String, Object> row = new HashMap<>();
                for (int i = 1; i <= m.getColumnCount(); i++) {
                    row.put(m.getColumnLabel(i), r.getObject(i));
                }
                out.add(row);
            }
            return out;
        }
    }

    private static Long longOrNull(final Object o) {
        return o == null ? null : ((Number) o).longValue();
    }

    private void merge(final Connection src, final Map<String, Object> out) throws Exception {
        // videos: map the backup's ids to ours by URL
        final Map<Long, Long> streamIds = new HashMap<>();
        for (final Map<String, Object> r : rows(src, "SELECT * FROM streams WHERE service_id = 0")) {
            final Object approx = r.get("is_upload_date_approximation");
            final long id = db.upsertStream(new Db.StreamRow((String) r.get("url"),
                    (String) r.get("title"), (String) r.get("stream_type"),
                    Db.asLong(r.get("duration")), (String) r.get("uploader"),
                    (String) r.get("uploader_url"), (String) r.get("thumbnail_url"),
                    longOrNull(r.get("view_count")), (String) r.get("textual_upload_date"),
                    longOrNull(r.get("upload_date")),
                    approx == null ? null : Db.asLong(approx) != 0));
            streamIds.put(Db.asLong(r.get("uid")), id);
        }
        out.put("streams", streamIds.size());

        final Map<Long, Long> subIds = new HashMap<>();
        int newSubs = 0;
        for (final Map<String, Object> r : rows(src, "SELECT * FROM subscriptions WHERE service_id = 0")) {
            final String url = (String) r.get("url");
            if (!db.isSubscribed(url)) {
                newSubs++;
            }
            db.subscribe(url, (String) r.get("name"), (String) r.get("avatar_url"),
                    longOrNull(r.get("subscriber_count")), (String) r.get("description"));
            subIds.put(Db.asLong(r.get("uid")), Db.asLong(db.one("SELECT uid FROM subscriptions"
                    + " WHERE service_id = 0 AND url = ?", url).get("uid")));
        }
        out.put("newSubscriptions", newSubs);

        int hist = 0;
        for (final Map<String, Object> r : rows(src, "SELECT * FROM stream_history")) {
            final Long id = streamIds.get(Db.asLong(r.get("stream_id")));
            if (id != null) {
                hist += db.exec("INSERT OR IGNORE INTO stream_history (stream_id, access_date,"
                        + " repeat_count) VALUES (?,?,?)", id, r.get("access_date"), r.get("repeat_count"));
            }
        }
        out.put("newHistoryEntries", hist);

        for (final Map<String, Object> r : rows(src, "SELECT * FROM stream_state")) {
            final Long id = streamIds.get(Db.asLong(r.get("stream_id")));
            if (id != null) {
                db.exec("INSERT INTO stream_state (stream_id, progress_time) VALUES (?,?)"
                        + " ON CONFLICT(stream_id) DO UPDATE SET progress_time ="
                        + " MAX(progress_time, excluded.progress_time)", id, r.get("progress_time"));
            }
        }

        // local playlists: same name = same playlist; add the videos it does not have yet
        int newPlaylists = 0;
        for (final Map<String, Object> p : rows(src, "SELECT * FROM playlists")) {
            final String name = (String) p.get("name");
            final Map<String, Object> existing = db.one("SELECT uid FROM playlists WHERE name = ?", name);
            final long uid;
            if (existing == null) {
                uid = db.createPlaylist(name);
                newPlaylists++;
            } else {
                uid = Db.asLong(existing.get("uid"));
            }
            long next = db.scalar("SELECT COALESCE(MAX(join_index), -1) + 1 FROM playlist_stream_join"
                    + " WHERE playlist_id = ?", uid);
            for (final Map<String, Object> j : rows(src, "SELECT stream_id FROM playlist_stream_join"
                    + " WHERE playlist_id = " + Db.asLong(p.get("uid")) + " ORDER BY join_index")) {
                final Long id = streamIds.get(Db.asLong(j.get("stream_id")));
                if (id == null || db.scalar("SELECT COUNT(*) FROM playlist_stream_join WHERE"
                        + " playlist_id = ? AND stream_id = ?", uid, id) > 0) {
                    continue;
                }
                db.exec("INSERT INTO playlist_stream_join (playlist_id, stream_id, join_index)"
                        + " VALUES (?,?,?)", uid, id, next++);
            }
            final Long thumb = streamIds.get(Db.asLong(p.get("thumbnail_stream_id")));
            if (existing == null && thumb != null) {
                db.exec("UPDATE playlists SET thumbnail_stream_id = ?, is_thumbnail_permanent = ?"
                        + " WHERE uid = ?", thumb, p.get("is_thumbnail_permanent"), uid);
            }
        }
        out.put("newPlaylists", newPlaylists);

        for (final Map<String, Object> r : rows(src, "SELECT * FROM remote_playlists WHERE service_id = 0")) {
            if (!db.isBookmarked((String) r.get("url"))) {
                db.bookmark((String) r.get("url"), (String) r.get("name"), (String) r.get("thumbnail_url"),
                        (String) r.get("uploader"), longOrNull(r.get("stream_count")));
            }
        }

        for (final Map<String, Object> g : rows(src, "SELECT * FROM feed_group")) {
            final String name = (String) g.get("name");
            final Map<String, Object> existing = db.one("SELECT uid FROM feed_group WHERE name = ?", name);
            final List<Long> members = new java.util.ArrayList<>();
            if (existing != null) {
                for (final Map<String, Object> m : db.query("SELECT subscription_id FROM"
                        + " feed_group_subscription_join WHERE group_id = ?", existing.get("uid"))) {
                    members.add(Db.asLong(m.get("subscription_id")));
                }
            }
            for (final Map<String, Object> j : rows(src, "SELECT subscription_id FROM"
                    + " feed_group_subscription_join WHERE group_id = " + Db.asLong(g.get("uid")))) {
                final Long id = subIds.get(Db.asLong(j.get("subscription_id")));
                if (id != null && !members.contains(id)) {
                    members.add(id);
                }
            }
            db.saveFeedGroup(existing == null ? null : Db.asLong(existing.get("uid")), name, members);
        }

        for (final Map<String, Object> r : rows(src, "SELECT * FROM search_history")) {
            if (db.scalar("SELECT COUNT(*) FROM search_history WHERE search = ? AND creation_date = ?",
                    r.get("search"), r.get("creation_date")) == 0) {
                db.exec("INSERT INTO search_history (creation_date, service_id, search) VALUES (?,?,?)",
                        r.get("creation_date"), r.get("service_id"), r.get("search"));
            }
        }
        out.putAll(db.stats());
    }

    /** Write a NewPipe-compatible backup zip, named the way NewPipe names its own. */
    public Path export(final Path folder) throws Exception {
        Files.createDirectories(folder);
        final Path zip = folder.resolve("NewPipeData-" + LocalDateTime.now().format(STAMP) + ".zip");
        final Path tmp = Files.createTempFile(dataDir, "export-", ".db");
        Files.delete(tmp); // VACUUM INTO needs a path that does not exist yet
        try {
            db.copyTo(tmp);
            try (OutputStream o = Files.newOutputStream(zip); ZipOutputStream z = new ZipOutputStream(o)) {
                z.putNextEntry(new ZipEntry("newpipe.db"));
                Files.copy(tmp, z);
                z.closeEntry();
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
        return zip;
    }
}
