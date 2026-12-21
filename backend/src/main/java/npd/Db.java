package npd;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The app's library, stored in NewPipe's own database layout (version 9), so a NewPipe
 * backup can be used as-is and an export can be restored on the phone.
 */
public final class Db implements AutoCloseable {
    public static final int VERSION = 9;
    public static final String IDENTITY_HASH = "7591e8039faa74d8c0517dc867af9d3e";
    public static final int YOUTUBE = 0;
    /** NewPipe keeps subscription feed items for 13 weeks. */
    public static final long FEED_MAX_AGE_MS = 13L * 7 * 24 * 3600 * 1000;
    /** NewPipe's PLAYBACK_SAVE_THRESHOLD_START_MILLISECONDS and PLAYBACK_FINISHED_END_MILLISECONDS. */
    public static final long SAVE_START_MS = 5000;
    public static final long FINISHED_END_MS = 60000;

    private final Path path;
    private Connection c;

    private Db(final Path path) {
        this.path = path;
    }

    public static Db open(final Path path) throws SQLException, IOException {
        final Db db = new Db(path);
        final boolean fresh = !Files.exists(path);
        db.connect();
        if (fresh) {
            db.createSchema();
        } else {
            final int v = db.userVersion();
            if (v != VERSION) {
                throw new SQLException("The library file is database version " + v
                        + ", expected " + VERSION + ": " + path);
            }
        }
        return db;
    }

    public Path path() {
        return path;
    }

    private void connect() throws SQLException {
        c = DriverManager.getConnection("jdbc:sqlite:" + path);
        try (Statement s = c.createStatement()) {
            s.execute("PRAGMA foreign_keys=ON");
            s.execute("PRAGMA busy_timeout=5000");
            s.execute("PRAGMA journal_mode=WAL");
        }
    }

    int userVersion() throws SQLException {
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("PRAGMA user_version")) {
            return r.next() ? r.getInt(1) : 0;
        }
    }

    private void createSchema() throws SQLException, IOException {
        final String sql;
        try (InputStream in = Db.class.getResourceAsStream("/npd/schema.sql")) {
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        c.setAutoCommit(false);
        try (Statement s = c.createStatement()) {
            for (final String part : sql.split("\n;\n")) {
                final String stmt = part.lines().filter(l -> !l.startsWith("--"))
                        .reduce("", (a, b) -> a + b + "\n").trim();
                if (!stmt.isEmpty()) {
                    s.execute(stmt);
                }
            }
            s.execute("INSERT INTO room_master_table (id, identity_hash) VALUES (42, '"
                    + IDENTITY_HASH + "')");
            s.execute("INSERT INTO android_metadata (locale) VALUES ('en_US')");
            s.execute("PRAGMA user_version=" + VERSION);
            c.commit();
        } catch (final SQLException e) {
            c.rollback();
            throw e;
        } finally {
            c.setAutoCommit(true);
        }
    }

    @Override
    public synchronized void close() {
        try {
            if (c != null) {
                c.close();
            }
        } catch (final SQLException ignored) {
            // closing anyway
        }
    }

    /** Swap in another database file (used by a full import). */
    public synchronized void replaceWith(final Path newFile) throws SQLException, IOException {
        close();
        for (final String suffix : new String[]{"-wal", "-shm", "-journal"}) {
            Files.deleteIfExists(Path.of(path + suffix));
        }
        Files.move(newFile, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        connect();
    }

    /** A clean, self-contained copy of the library (for export and safety backups). */
    public synchronized void copyTo(final Path target) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("VACUUM INTO ?")) {
            p.setString(1, target.toString());
            p.execute();
        }
        try (Connection o = DriverManager.getConnection("jdbc:sqlite:" + target);
             Statement s = o.createStatement()) {
            s.execute("PRAGMA journal_mode=DELETE");
            s.execute("PRAGMA user_version=" + VERSION);
        }
    }

    // ------------------------------------------------------------------ helpers

    public interface Tx<T> {
        T run() throws Exception;
    }

    public synchronized <T> T tx(final Tx<T> body) throws Exception {
        final boolean outer = c.getAutoCommit();
        if (!outer) {
            return body.run();
        }
        c.setAutoCommit(false);
        try {
            final T result = body.run();
            c.commit();
            return result;
        } catch (final Exception e) {
            c.rollback();
            throw e;
        } finally {
            c.setAutoCommit(true);
        }
    }

    private PreparedStatement prepare(final String sql, final Object... args) throws SQLException {
        final PreparedStatement p = c.prepareStatement(sql);
        for (int i = 0; i < args.length; i++) {
            final Object a = args[i];
            if (a instanceof Boolean b) {
                p.setInt(i + 1, b ? 1 : 0);
            } else {
                p.setObject(i + 1, a);
            }
        }
        return p;
    }

    public synchronized List<Map<String, Object>> query(final String sql, final Object... args)
            throws SQLException {
        try (PreparedStatement p = prepare(sql, args); ResultSet r = p.executeQuery()) {
            final ResultSetMetaData m = r.getMetaData();
            final List<Map<String, Object>> out = new ArrayList<>();
            while (r.next()) {
                final Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 1; i <= m.getColumnCount(); i++) {
                    row.put(m.getColumnLabel(i), r.getObject(i));
                }
                out.add(row);
            }
            return out;
        }
    }

    public synchronized Map<String, Object> one(final String sql, final Object... args)
            throws SQLException {
        final List<Map<String, Object>> rows = query(sql, args);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public synchronized long scalar(final String sql, final Object... args) throws SQLException {
        try (PreparedStatement p = prepare(sql, args); ResultSet r = p.executeQuery()) {
            return r.next() ? r.getLong(1) : 0;
        }
    }

    public synchronized int exec(final String sql, final Object... args) throws SQLException {
        try (PreparedStatement p = prepare(sql, args)) {
            return p.executeUpdate();
        }
    }

    public synchronized long insert(final String sql, final Object... args) throws SQLException {
        try (PreparedStatement p = prepare(sql, args)) {
            p.executeUpdate();
        }
        return scalar("SELECT last_insert_rowid()");
    }

    static long asLong(final Object o) {
        return o == null ? 0 : ((Number) o).longValue();
    }

    // ------------------------------------------------------------------ streams

    /** One video as NewPipe stores it in the {@code streams} table. */
    public record StreamRow(String url, String title, String streamType, long duration,
                            String uploader, String uploaderUrl, String thumbnailUrl,
                            Long viewCount, String textualUploadDate, Long uploadDate,
                            Boolean uploadDateApprox) {
    }

    private static boolean isLive(final String type) {
        return "LIVE_STREAM".equals(type) || "AUDIO_LIVE_STREAM".equals(type);
    }

    /** Insert or update a video, following NewPipe's StreamDAO.upsert rules. */
    public synchronized long upsertStream(final StreamRow s) throws Exception {
        return tx(() -> {
            final int service = Services.idOf(s.url());
            final Map<String, Object> old = one("SELECT uid, upload_date, textual_upload_date,"
                    + " is_upload_date_approximation, duration FROM streams"
                    + " WHERE service_id = ? AND url = ?", service, s.url());
            Long uploadDate = s.uploadDate();
            String textual = s.textualUploadDate();
            Object approx = s.uploadDateApprox();
            long duration = s.duration();
            if (old == null) {
                return insert("INSERT INTO streams (service_id, url, title, stream_type, duration,"
                                + " uploader, uploader_url, thumbnail_url, view_count,"
                                + " textual_upload_date, upload_date, is_upload_date_approximation)"
                                + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                        service, s.url(), nz(s.title()), nz(s.streamType(), "VIDEO_STREAM"),
                        duration, nz(s.uploader()), s.uploaderUrl(), s.thumbnailUrl(),
                        s.viewCount(), textual, uploadDate, approx);
            }
            final long uid = asLong(old.get("uid"));
            if (!isLive(s.streamType())) {
                final boolean better = uploadDate != null && !Boolean.TRUE.equals(s.uploadDateApprox());
                if (old.get("upload_date") != null && !better) {
                    uploadDate = asLong(old.get("upload_date"));
                    textual = (String) old.get("textual_upload_date");
                    approx = old.get("is_upload_date_approximation");
                }
                if (asLong(old.get("duration")) > 0 && duration < 0) {
                    duration = asLong(old.get("duration"));
                }
            }
            exec("UPDATE streams SET title = ?, stream_type = ?, duration = ?, uploader = ?,"
                            + " uploader_url = ?, thumbnail_url = COALESCE(?, thumbnail_url),"
                            + " view_count = COALESCE(?, view_count), textual_upload_date = ?,"
                            + " upload_date = ?, is_upload_date_approximation = ? WHERE uid = ?",
                    nz(s.title()), nz(s.streamType(), "VIDEO_STREAM"), duration, nz(s.uploader()),
                    s.uploaderUrl(), s.thumbnailUrl(), s.viewCount(), textual, uploadDate, approx, uid);
            return uid;
        });
    }

    private static String nz(final String s) {
        return s == null ? "" : s;
    }

    private static String nz(final String s, final String dflt) {
        return s == null || s.isEmpty() ? dflt : s;
    }

    public synchronized Long streamId(final String url) throws SQLException {
        final Map<String, Object> r = one("SELECT uid FROM streams WHERE service_id = ? AND url = ?",
                Services.idOf(url), url);
        return r == null ? null : asLong(r.get("uid"));
    }

    private static final String STREAM_COLS = "s.uid, s.url, s.title, s.stream_type, s.duration,"
            + " s.uploader, s.uploader_url, s.thumbnail_url, s.view_count, s.textual_upload_date,"
            + " s.upload_date, s.is_upload_date_approximation,"
            + " (SELECT progress_time FROM stream_state st WHERE st.stream_id = s.uid) AS progress_time";

    // ------------------------------------------------------------------ history

    /** NewPipe's HistoryRecordManager.onViewed. */
    public synchronized void onViewed(final StreamRow s) throws Exception {
        tx(() -> {
            final long id = upsertStream(s);
            final long now = System.currentTimeMillis();
            final Map<String, Object> latest = one("SELECT access_date, repeat_count FROM stream_history"
                    + " WHERE stream_id = ? ORDER BY access_date DESC LIMIT 1", id);
            if (latest != null) {
                exec("DELETE FROM stream_history WHERE stream_id = ? AND access_date = ?",
                        id, latest.get("access_date"));
                exec("INSERT INTO stream_history (stream_id, access_date, repeat_count) VALUES (?,?,?)",
                        id, now, asLong(latest.get("repeat_count")) + 1);
            } else {
                exec("INSERT INTO stream_history (stream_id, access_date, repeat_count) VALUES (?,?,1)",
                        id, now);
            }
            return null;
        });
    }

    /** NewPipe's saveStreamState: only kept past 5 s or a quarter of the video. */
    public synchronized void saveProgress(final StreamRow s, final long progressMs) throws Exception {
        tx(() -> {
            final long id = upsertStream(s);
            final long durationMs = Math.max(0, s.duration()) * 1000;
            if (progressMs > SAVE_START_MS || progressMs > durationMs / 4) {
                exec("INSERT OR REPLACE INTO stream_state (stream_id, progress_time) VALUES (?,?)",
                        id, progressMs);
            }
            return null;
        });
    }

    public synchronized long progressOf(final String url) throws SQLException {
        return scalar("SELECT st.progress_time FROM stream_state st JOIN streams s"
                + " ON s.uid = st.stream_id WHERE s.service_id = ? AND s.url = ?", Services.idOf(url), url);
    }

    public synchronized List<Map<String, Object>> history(final int limit, final int offset,
                                                          final String filter) throws SQLException {
        final String like = filter == null || filter.isBlank() ? null : "%" + filter.trim() + "%";
        return query("SELECT " + STREAM_COLS + ", h.access_date, h.repeat_count"
                + " FROM stream_history h JOIN streams s ON s.uid = h.stream_id"
                + (like == null ? "" : " WHERE s.title LIKE ? OR s.uploader LIKE ?")
                + " ORDER BY h.access_date DESC LIMIT ? OFFSET ?",
                like == null ? new Object[]{limit, offset} : new Object[]{like, like, limit, offset});
    }

    /**
     * When each of these videos was last played (watch history; "mark as watched" without a play
     * doesn't count), in epoch milliseconds by address; missing if never. For Smart shuffle.
     */
    public synchronized Map<String, Long> lastPlayed(final List<String> urls) throws SQLException {
        final Map<String, Long> out = new java.util.HashMap<>();
        final List<String> distinct = new ArrayList<>(new java.util.LinkedHashSet<>(urls));
        for (int from = 0; from < distinct.size(); from += 400) {
            final List<String> chunk = distinct.subList(from, Math.min(distinct.size(), from + 400));
            final String marks = String.join(",", java.util.Collections.nCopies(chunk.size(), "?"));
            for (final Map<String, Object> r : query("SELECT s.url, MAX(h.access_date) AS played"
                    + " FROM streams s JOIN stream_history h ON h.stream_id = s.uid"
                    + " WHERE h.repeat_count > 0 AND s.url IN (" + marks + ") GROUP BY s.uid",
                    chunk.toArray())) {
                final long played = asLong(r.get("played"));
                out.merge((String) r.get("url"), played, Math::max);
            }
        }
        return out;
    }

    public synchronized void deleteHistoryFor(final long streamId) throws Exception {
        tx(() -> {
            exec("DELETE FROM stream_state WHERE stream_id = ?", streamId);
            exec("DELETE FROM stream_history WHERE stream_id = ?", streamId);
            return null;
        });
    }

    public synchronized void clearWatchHistory() throws Exception {
        tx(() -> {
            exec("DELETE FROM stream_history");
            exec("DELETE FROM stream_state");
            deleteOrphans();
            return null;
        });
    }

    /** NewPipe's StreamDAO.deleteOrphans. */
    public synchronized int deleteOrphans() throws SQLException {
        return exec("DELETE FROM streams WHERE"
                + " NOT EXISTS (SELECT 1 FROM stream_history sh WHERE sh.stream_id = streams.uid)"
                + " AND NOT EXISTS (SELECT 1 FROM playlist_stream_join ps WHERE ps.stream_id = streams.uid)"
                + " AND NOT EXISTS (SELECT 1 FROM feed f WHERE f.stream_id = streams.uid)"
                + " AND NOT EXISTS (SELECT 1 FROM playlists p WHERE p.thumbnail_stream_id = streams.uid)");
    }

    // ------------------------------------------------------------------ search history

    public synchronized void onSearched(final String search) throws Exception {
        tx(() -> {
            final long now = System.currentTimeMillis();
            final Map<String, Object> latest = one("SELECT id, search FROM search_history"
                    + " ORDER BY creation_date DESC LIMIT 1");
            if (latest != null && search.equals(latest.get("search"))) {
                exec("UPDATE search_history SET creation_date = ? WHERE id = ?", now, latest.get("id"));
            } else {
                exec("INSERT INTO search_history (creation_date, service_id, search) VALUES (?,?,?)",
                        now, YOUTUBE, search);
            }
            return null;
        });
    }

    public synchronized List<String> searchHistory(final String prefix, final int limit)
            throws SQLException {
        final List<String> out = new ArrayList<>();
        for (final Map<String, Object> r : query("SELECT search, MAX(creation_date) AS d"
                + " FROM search_history WHERE search LIKE ? GROUP BY search ORDER BY d DESC LIMIT ?",
                (prefix == null ? "" : prefix) + "%", limit)) {
            out.add((String) r.get("search"));
        }
        return out;
    }

    public synchronized void deleteSearch(final String search) throws SQLException {
        exec("DELETE FROM search_history WHERE search = ?", search);
    }

    public synchronized void clearSearchHistory() throws SQLException {
        exec("DELETE FROM search_history");
    }

    // ------------------------------------------------------------------ subscriptions

    public synchronized List<Map<String, Object>> subscriptions() throws SQLException {
        return query("SELECT s.uid, s.url, s.name, s.avatar_url, s.subscriber_count,"
                + " s.description, s.notification_mode, f.last_updated"
                + " FROM subscriptions s LEFT JOIN feed_last_updated f ON f.subscription_id = s.uid"
                + " WHERE s.service_id = ? ORDER BY s.name COLLATE NOCASE", YOUTUBE);
    }

    public synchronized boolean isSubscribed(final String url) throws SQLException {
        return url != null && scalar("SELECT COUNT(*) FROM subscriptions WHERE service_id = ?"
                + " AND url = ?", YOUTUBE, url) > 0;
    }

    public synchronized void subscribe(final String url, final String name, final String avatar,
                                       final Long subscribers, final String description)
            throws SQLException {
        if (isSubscribed(url)) {
            exec("UPDATE subscriptions SET name = ?, avatar_url = COALESCE(?, avatar_url),"
                            + " subscriber_count = COALESCE(?, subscriber_count),"
                            + " description = COALESCE(?, description) WHERE service_id = ? AND url = ?",
                    name, avatar, subscribers, description, YOUTUBE, url);
            return;
        }
        exec("INSERT INTO subscriptions (service_id, url, name, avatar_url, subscriber_count,"
                + " description, notification_mode) VALUES (?,?,?,?,?,?,0)",
                YOUTUBE, url, name, avatar, subscribers, description);
    }

    public synchronized void unsubscribe(final String url) throws Exception {
        tx(() -> {
            exec("DELETE FROM subscriptions WHERE service_id = ? AND url = ?", YOUTUBE, url);
            deleteOrphans();
            return null;
        });
    }

    // ------------------------------------------------------------------ feed

    public synchronized void addFeedItems(final long subscriptionId, final List<StreamRow> items)
            throws Exception {
        tx(() -> {
            final long cutoff = System.currentTimeMillis() - FEED_MAX_AGE_MS;
            for (final StreamRow s : items) {
                if (s.uploadDate() != null && s.uploadDate() < cutoff) {
                    continue;
                }
                final long id = upsertStream(s);
                exec("INSERT OR IGNORE INTO feed (stream_id, subscription_id) VALUES (?,?)",
                        id, subscriptionId);
            }
            exec("INSERT OR REPLACE INTO feed_last_updated (subscription_id, last_updated)"
                    + " VALUES (?,?)", subscriptionId, System.currentTimeMillis());
            return null;
        });
    }

    /** Drop feed items older than NewPipe's 13 weeks, then videos nothing refers to. */
    public synchronized void pruneFeed() throws Exception {
        tx(() -> {
            exec("DELETE FROM feed WHERE stream_id IN (SELECT uid FROM streams"
                    + " WHERE upload_date IS NOT NULL AND upload_date < ?)",
                    System.currentTimeMillis() - FEED_MAX_AGE_MS);
            deleteOrphans();
            return null;
        });
    }

    /** NewPipe's FeedDAO.getStreams, including its rule for what counts as played. */
    public synchronized List<Map<String, Object>> feed(final Long groupId, final boolean hideWatched,
                                                       final boolean hideShorts, final int limit, final int offset)
            throws SQLException {
        final StringBuilder sql = new StringBuilder("SELECT " + STREAM_COLS
                + " FROM streams s WHERE s.uid IN (SELECT f.stream_id FROM feed f");
        final List<Object> args = new ArrayList<>();
        if (groupId != null) {
            sql.append(" JOIN feed_group_subscription_join g ON g.subscription_id = f.subscription_id"
                    + " AND g.group_id = ?");
            args.add(groupId);
        }
        sql.append(")");
        if (hideWatched) {
            sql.append(" AND NOT (EXISTS (SELECT 1 FROM stream_history sh WHERE sh.stream_id = s.uid)"
                    + " AND EXISTS (SELECT 1 FROM stream_state st WHERE st.stream_id = s.uid"
                    + " AND s.duration > 0"
                    + " AND st.progress_time >= s.duration * 1000 - " + FINISHED_END_MS
                    + " AND st.progress_time >= s.duration * 1000 * 3 / 4))");
        }
        if (hideShorts) {
            // YouTube's channel feeds link Shorts as youtube.com/shorts/…
            sql.append(" AND s.url NOT LIKE '%/shorts/%'");
        }
        sql.append(" ORDER BY s.upload_date IS NULL, s.upload_date DESC, s.uploader LIMIT ? OFFSET ?");
        args.add(limit);
        args.add(offset);
        return query(sql.toString(), args.toArray());
    }

    public synchronized long lastFeedUpdate() throws SQLException {
        return scalar("SELECT MAX(last_updated) FROM feed_last_updated");
    }

    public synchronized List<Map<String, Object>> feedGroups() throws SQLException {
        final List<Map<String, Object>> groups = query("SELECT uid, name, icon_id, sort_order"
                + " FROM feed_group ORDER BY sort_order, uid");
        for (final Map<String, Object> g : groups) {
            final List<Long> ids = new ArrayList<>();
            for (final Map<String, Object> r : query("SELECT subscription_id FROM"
                    + " feed_group_subscription_join WHERE group_id = ?", g.get("uid"))) {
                ids.add(asLong(r.get("subscription_id")));
            }
            g.put("subscriptions", ids);
        }
        return groups;
    }

    public synchronized long saveFeedGroup(final Long uid, final String name,
                                           final List<Long> subscriptionIds) throws Exception {
        return tx(() -> {
            final long id;
            if (uid == null) {
                final long order = scalar("SELECT COALESCE(MAX(sort_order), -1) + 1 FROM feed_group");
                id = insert("INSERT INTO feed_group (name, icon_id, sort_order) VALUES (?, 0, ?)",
                        name, order);
            } else {
                id = uid;
                exec("UPDATE feed_group SET name = ? WHERE uid = ?", name, id);
                exec("DELETE FROM feed_group_subscription_join WHERE group_id = ?", id);
            }
            for (final Long s : subscriptionIds) {
                exec("INSERT OR IGNORE INTO feed_group_subscription_join (group_id, subscription_id)"
                        + " VALUES (?,?)", id, s);
            }
            return id;
        });
    }

    public synchronized void deleteFeedGroup(final long uid) throws SQLException {
        exec("DELETE FROM feed_group WHERE uid = ?", uid);
    }

    // ------------------------------------------------------------------ local playlists

    public synchronized List<Map<String, Object>> playlists() throws SQLException {
        return query("SELECT p.uid, p.name, p.display_index,"
                + " (SELECT COUNT(*) FROM playlist_stream_join j WHERE j.playlist_id = p.uid) AS count,"
                + " COALESCE((SELECT thumbnail_url FROM streams WHERE uid = p.thumbnail_stream_id),"
                + "   (SELECT s.thumbnail_url FROM playlist_stream_join j JOIN streams s"
                + "    ON s.uid = j.stream_id WHERE j.playlist_id = p.uid ORDER BY j.join_index LIMIT 1))"
                + " AS thumbnail_url"
                + " FROM playlists p ORDER BY p.display_index, p.name COLLATE NOCASE");
    }

    public synchronized Map<String, Object> playlist(final long uid) throws SQLException {
        return one("SELECT uid, name, is_thumbnail_permanent, thumbnail_stream_id FROM playlists"
                + " WHERE uid = ?", uid);
    }

    public synchronized List<Map<String, Object>> playlistItems(final long uid) throws SQLException {
        return query("SELECT " + STREAM_COLS + ", j.join_index FROM playlist_stream_join j"
                + " JOIN streams s ON s.uid = j.stream_id WHERE j.playlist_id = ?"
                + " ORDER BY j.join_index", uid);
    }

    public synchronized long createPlaylist(final String name) throws SQLException {
        return insert("INSERT INTO playlists (name, is_thumbnail_permanent, thumbnail_stream_id,"
                + " display_index) VALUES (?, 0, -1, -1)", name);
    }

    public synchronized void renamePlaylist(final long uid, final String name) throws SQLException {
        exec("UPDATE playlists SET name = ? WHERE uid = ?", name, uid);
    }

    public synchronized void deletePlaylist(final long uid) throws Exception {
        tx(() -> {
            exec("DELETE FROM playlists WHERE uid = ?", uid);
            deleteOrphans();
            return null;
        });
    }

    public synchronized void addToPlaylist(final long uid, final StreamRow s) throws Exception {
        tx(() -> {
            final long id = upsertStream(s);
            final long next = scalar("SELECT COALESCE(MAX(join_index), -1) + 1 FROM"
                    + " playlist_stream_join WHERE playlist_id = ?", uid);
            exec("INSERT INTO playlist_stream_join (playlist_id, stream_id, join_index) VALUES (?,?,?)",
                    uid, id, next);
            exec("UPDATE playlists SET thumbnail_stream_id = ? WHERE uid = ?"
                    + " AND is_thumbnail_permanent = 0 AND thumbnail_stream_id = -1", id, uid);
            return null;
        });
    }

    /** Rewrite a playlist's order (list of stream ids, as now shown). */
    public synchronized void setPlaylistOrder(final long uid, final List<Long> streamIds)
            throws Exception {
        tx(() -> {
            exec("DELETE FROM playlist_stream_join WHERE playlist_id = ?", uid);
            int i = 0;
            for (final Long s : streamIds) {
                exec("INSERT INTO playlist_stream_join (playlist_id, stream_id, join_index)"
                        + " VALUES (?,?,?)", uid, s, i++);
            }
            final Map<String, Object> p = playlist(uid);
            // keep a picture chosen by hand unless its video left the playlist (as NewPipe does)
            if (p != null && (asLong(p.get("is_thumbnail_permanent")) == 0
                    || !streamIds.contains(asLong(p.get("thumbnail_stream_id"))))) {
                exec("UPDATE playlists SET thumbnail_stream_id = ?, is_thumbnail_permanent = 0 WHERE uid = ?",
                        streamIds.isEmpty() ? -1L : streamIds.get(0), uid);
            }
            deleteOrphans();
            return null;
        });
    }

    /** NewPipe's "Set as playlist thumbnail": this video's picture stays until changed. */
    public synchronized void setPlaylistThumbnail(final long uid, final long streamId) throws SQLException {
        if (scalar("SELECT COUNT(*) FROM playlist_stream_join WHERE playlist_id = ? AND stream_id = ?",
                uid, streamId) == 0) {
            throw new IllegalArgumentException("That video is not in this playlist.");
        }
        exec("UPDATE playlists SET thumbnail_stream_id = ?, is_thumbnail_permanent = 1 WHERE uid = ?",
                streamId, uid);
    }

    public synchronized String playlistThumbnail(final long uid) throws SQLException {
        final Map<String, Object> r = one("SELECT s.thumbnail_url FROM playlists p JOIN streams s"
                + " ON s.uid = p.thumbnail_stream_id WHERE p.uid = ?", uid);
        return r == null ? null : (String) r.get("thumbnail_url");
    }

    // ------------------------------------------------------------------ remote playlists

    public synchronized List<Map<String, Object>> remotePlaylists() throws SQLException {
        // every service's (Home Media and Internet Archive ones come from the phone, or from here)
        return query("SELECT uid, service_id, name, url, thumbnail_url, uploader, stream_count, display_index"
                + " FROM remote_playlists ORDER BY display_index, name COLLATE NOCASE");
    }

    public synchronized boolean isBookmarked(final String url) throws SQLException {
        return scalar("SELECT COUNT(*) FROM remote_playlists WHERE service_id = ? AND url = ?",
                Services.idOf(url), url) > 0;
    }

    public synchronized void bookmark(final String url, final String name, final String thumb,
                                      final String uploader, final Long count) throws SQLException {
        exec("INSERT INTO remote_playlists (service_id, name, url, thumbnail_url, uploader,"
                + " display_index, stream_count) VALUES (?,?,?,?,?,-1,?)"
                + " ON CONFLICT(service_id, url) DO UPDATE SET name = excluded.name,"
                + " thumbnail_url = excluded.thumbnail_url, uploader = excluded.uploader,"
                + " stream_count = excluded.stream_count", Services.idOf(url), name, url, thumb, uploader, count);
    }

    public synchronized void unbookmark(final String url) throws SQLException {
        exec("DELETE FROM remote_playlists WHERE service_id = ? AND url = ?", Services.idOf(url), url);
    }

    // ------------------------------------------------------------------ stats

    public synchronized Map<String, Object> stats() throws SQLException {
        final Map<String, Object> m = new LinkedHashMap<>();
        for (final String t : new String[]{"subscriptions", "streams", "stream_history", "playlists",
                "playlist_stream_join", "remote_playlists", "feed", "feed_group", "search_history"}) {
            m.put(t, scalar("SELECT COUNT(*) FROM " + t));
        }
        return m;
    }
}
