package npd.sync;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads what sync carries out of a NewPipe database, and writes a sync result back into one.
 * The phone and the Mac both use NewPipe's database layout (version 9), so this runs on both.
 */
public final class LibraryDb {
    private LibraryDb() {
    }

    /** What changed on one side in one sync, for the status line. */
    public static final class Changes {
        public int subsAdded;
        public int subsRemoved;
        public int remotesAdded;
        public int remotesRemoved;
        public int playlistsAdded;
        public int playlistsRemoved;
        public int playlistsChanged;

        public boolean any() {
            return subsAdded + subsRemoved + remotesAdded + remotesRemoved + playlistsAdded
                    + playlistsRemoved + playlistsChanged > 0;
        }

        /** Something was taken away (the Mac makes a safety copy first). */
        public boolean removes() {
            return subsRemoved + remotesRemoved + playlistsRemoved > 0;
        }

        @Override
        public String toString() {
            final List<String> parts = new ArrayList<>();
            part(parts, subsAdded, "subscription", "subscriptions", "added");
            part(parts, subsRemoved, "subscription", "subscriptions", "removed");
            part(parts, playlistsAdded, "playlist", "playlists", "added");
            part(parts, playlistsChanged, "playlist", "playlists", "changed");
            part(parts, playlistsRemoved, "playlist", "playlists", "removed");
            part(parts, remotesAdded, "saved playlist", "saved playlists", "added");
            part(parts, remotesRemoved, "saved playlist", "saved playlists", "removed");
            return parts.isEmpty() ? "no changes" : String.join(", ", parts);
        }

        private static void part(final List<String> parts, final int n, final String one,
                                 final String many, final String what) {
            if (n > 0) {
                parts.add(n + " " + (n == 1 ? one : many) + " " + what);
            }
        }
    }

    // ------------------------------------------------------------------ read

    /**
     * Everything sync carries. {@code ids} maps this device's playlist row numbers to their sync
     * ids; playlists not in it come back with a null id.
     */
    public static Model.State read(final Sql sql, final Map<Long, String> ids) throws Exception {
        final Model.State s = new Model.State();
        for (final Object[] r : sql.rows("SELECT service_id, url, name, avatar_url, subscriber_count,"
                + " description, notification_mode FROM subscriptions WHERE url IS NOT NULL ORDER BY uid")) {
            final Model.Sub v = new Model.Sub();
            v.service = (int) lng(r[0]);
            v.url = str(r[1]);
            v.name = str(r[2]);
            v.avatar = str(r[3]);
            v.subscribers = lngOrNull(r[4]);
            v.description = str(r[5]);
            v.notifyMode = (int) lng(r[6]);
            s.subs.add(v);
        }
        for (final Object[] r : sql.rows("SELECT service_id, url, name, thumbnail_url, uploader,"
                + " stream_count FROM remote_playlists WHERE url IS NOT NULL ORDER BY display_index, uid")) {
            final Model.Remote v = new Model.Remote();
            v.service = (int) lng(r[0]);
            v.url = str(r[1]);
            v.name = str(r[2]);
            v.thumbnail = str(r[3]);
            v.uploader = str(r[4]);
            v.count = lngOrNull(r[5]);
            s.remotes.add(v);
        }
        final Map<Long, Model.Playlist> byUid = new LinkedHashMap<>();
        final Map<Long, Long> permanentThumb = new HashMap<>();
        for (final Object[] r : sql.rows("SELECT uid, name, is_thumbnail_permanent, thumbnail_stream_id"
                + " FROM playlists ORDER BY display_index, uid")) {
            final Model.Playlist p = new Model.Playlist();
            p.local = lng(r[0]);
            p.id = ids.get(p.local);
            p.name = str(r[1]);
            if (lng(r[2]) != 0 && lng(r[3]) >= 0) {
                permanentThumb.put(p.local, lng(r[3]));
            }
            byUid.put(p.local, p);
            s.playlists.add(p);
        }
        final Map<Long, String> keyOfStream = new HashMap<>();
        for (final Object[] r : sql.rows("SELECT j.playlist_id, s.uid, " + STREAM_COLS
                + " FROM playlist_stream_join j JOIN streams s ON s.uid = j.stream_id"
                + " ORDER BY j.playlist_id, j.join_index")) {
            final Model.Playlist p = byUid.get(lng(r[0]));
            if (p == null) {
                continue;
            }
            final Model.Stream st = stream(r, 2);
            keyOfStream.put(lng(r[1]), st.key());
            p.items.add(st);
        }
        for (final Map.Entry<Long, Long> e : permanentThumb.entrySet()) {
            byUid.get(e.getKey()).thumbKey = keyOfStream.get(e.getValue());
        }
        return s;
    }

    private static final String STREAM_COLS = "s.service_id, s.url, s.title, s.stream_type,"
            + " s.duration, s.uploader, s.uploader_url, s.thumbnail_url, s.view_count,"
            + " s.textual_upload_date, s.upload_date, s.is_upload_date_approximation";

    private static Model.Stream stream(final Object[] r, final int at) {
        final Model.Stream s = new Model.Stream();
        s.service = (int) lng(r[at]);
        s.url = str(r[at + 1]);
        s.title = str(r[at + 2]);
        s.type = str(r[at + 3]);
        s.duration = lng(r[at + 4]);
        s.uploader = str(r[at + 5]);
        s.uploaderUrl = str(r[at + 6]);
        s.thumbnail = str(r[at + 7]);
        s.views = lngOrNull(r[at + 8]);
        s.textualDate = str(r[at + 9]);
        s.uploadDate = lngOrNull(r[at + 10]);
        s.dateApprox = r[at + 11] == null ? null : lng(r[at + 11]) != 0;
        return s;
    }

    // ------------------------------------------------------------------ apply

    /** Whether a library still is as it was read: everything a sync reads and writes, same. */
    public static boolean same(final Model.State a, final Model.State b) {
        if (a.subs.size() != b.subs.size() || a.remotes.size() != b.remotes.size()
                || a.playlists.size() != b.playlists.size()) {
            return false;
        }
        final Map<String, Integer> subs = new HashMap<>();
        for (final Model.Sub x : a.subs) {
            subs.put(x.key(), x.notifyMode);
        }
        for (final Model.Sub x : b.subs) {
            if (!Integer.valueOf(x.notifyMode).equals(subs.get(x.key()))) {
                return false;
            }
        }
        final Set<String> remotes = new HashSet<>();
        for (final Model.Remote x : a.remotes) {
            remotes.add(x.key());
        }
        for (final Model.Remote x : b.remotes) {
            if (!remotes.contains(x.key())) {
                return false;
            }
        }
        final Map<Long, Model.Playlist> lists = new HashMap<>();
        for (final Model.Playlist x : a.playlists) {
            lists.put(x.local, x);
        }
        for (final Model.Playlist x : b.playlists) {
            if (!x.sameContent(lists.get(x.local))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Brings this database from {@code sent} (what was read before syncing, playlists with their
     * ids) to {@code result}, touching only what differs between the two, so changes made here
     * while the sync was under way stay. {@code ids} (row number → sync id) is kept up to date.
     * Run it inside one transaction.
     */
    public static Changes apply(final Sql sql, final Model.State sent, final Model.State result,
                                final Map<Long, String> ids) throws Exception {
        final Changes ch = new Changes();

        final Map<String, Model.Sub> subsBefore = new HashMap<>();
        for (final Model.Sub x : sent.subs) {
            subsBefore.put(x.key(), x);
        }
        final Map<String, Model.Sub> subsAfter = new HashMap<>();
        for (final Model.Sub x : result.subs) {
            subsAfter.put(x.key(), x);
            final Model.Sub was = subsBefore.get(x.key());
            if (was == null) {
                ch.subsAdded += sql.exec("INSERT OR IGNORE INTO subscriptions (service_id, url, name,"
                                + " avatar_url, subscriber_count, description, notification_mode)"
                                + " VALUES (?,?,?,?,?,?,?)", x.service, x.url, x.name, x.avatar,
                        x.subscribers, x.description, x.notifyMode);
            } else if (was.notifyMode != x.notifyMode) {
                sql.exec("UPDATE subscriptions SET notification_mode = ? WHERE service_id = ? AND url = ?",
                        x.notifyMode, x.service, x.url);
            }
        }
        for (final Model.Sub x : sent.subs) {
            if (!subsAfter.containsKey(x.key())) {
                // what NewPipe's own unsubscribe takes along (normally by its foreign keys)
                final String which = "(SELECT uid FROM subscriptions WHERE service_id = ? AND url = ?)";
                for (final String t : new String[]{"feed", "feed_group_subscription_join", "feed_last_updated"}) {
                    sql.exec("DELETE FROM " + t + " WHERE subscription_id IN " + which, x.service, x.url);
                }
                ch.subsRemoved += sql.exec("DELETE FROM subscriptions WHERE service_id = ? AND url = ?",
                        x.service, x.url);
            }
        }

        final Map<String, Model.Remote> remotesBefore = new HashMap<>();
        for (final Model.Remote x : sent.remotes) {
            remotesBefore.put(x.key(), x);
        }
        final Map<String, Model.Remote> remotesAfter = new HashMap<>();
        for (final Model.Remote x : result.remotes) {
            remotesAfter.put(x.key(), x);
            if (!remotesBefore.containsKey(x.key())) {
                ch.remotesAdded += sql.exec("INSERT OR IGNORE INTO remote_playlists (service_id, name, url,"
                                + " thumbnail_url, uploader, display_index, stream_count)"
                                + " VALUES (?,?,?,?,?,-1,?)", x.service, x.name, x.url, x.thumbnail,
                        x.uploader, x.count);
            }
        }
        for (final Model.Remote x : sent.remotes) {
            if (!remotesAfter.containsKey(x.key())) {
                ch.remotesRemoved += sql.exec("DELETE FROM remote_playlists WHERE service_id = ? AND url = ?",
                        x.service, x.url);
            }
        }

        final Map<String, Model.Playlist> sentById = new HashMap<>();
        for (final Model.Playlist p : sent.playlists) {
            if (p.id != null) {
                sentById.put(p.id, p);
            }
        }
        final Map<String, Long> localById = new HashMap<>();
        for (final Map.Entry<Long, String> e : ids.entrySet()) {
            localById.put(e.getValue(), e.getKey());
        }
        final Map<String, Long> streamIds = new HashMap<>();
        for (final Model.Playlist r : result.playlists) {
            final Model.Playlist was = sentById.get(r.id);
            Long local = was != null && was.local != null ? was.local : localById.get(r.id);
            if (local != null && sql.rows("SELECT uid FROM playlists WHERE uid = ?", local).isEmpty()) {
                local = null;
            }
            if (local == null) {
                local = sql.insert("INSERT INTO playlists (name, is_thumbnail_permanent,"
                        + " thumbnail_stream_id, display_index) VALUES (?, 0, -1, -1)", nz(r.name));
                writeItems(sql, local, r.items, streamIds);
                writeThumb(sql, local, r, streamIds);
                ids.put(local, r.id);
                ch.playlistsAdded++;
                continue;
            }
            ids.put(local, r.id);
            if (was != null && r.sameContent(was)) {
                continue;
            }
            if (was == null || !java.util.Objects.equals(was.name, r.name)) {
                sql.exec("UPDATE playlists SET name = ? WHERE uid = ?", nz(r.name), local);
            }
            if (was == null || !was.itemKeys().equals(r.itemKeys())) {
                writeItems(sql, local, r.items, streamIds);
            }
            writeThumb(sql, local, r, streamIds);
            ch.playlistsChanged++;
        }
        for (final Model.Playlist p : sent.playlists) {
            if (p.id != null && p.local != null && result.playlist(p.id) == null) {
                sql.exec("DELETE FROM playlist_stream_join WHERE playlist_id = ?", p.local);
                ch.playlistsRemoved += sql.exec("DELETE FROM playlists WHERE uid = ?", p.local);
                ids.remove(p.local);
            }
        }
        return ch;
    }

    private static void writeItems(final Sql sql, final long playlist, final List<Model.Stream> items,
                                   final Map<String, Long> streamIds) throws Exception {
        sql.exec("DELETE FROM playlist_stream_join WHERE playlist_id = ?", playlist);
        int i = 0;
        for (final Model.Stream s : items) {
            sql.exec("INSERT INTO playlist_stream_join (playlist_id, stream_id, join_index) VALUES (?,?,?)",
                    playlist, streamId(sql, s, streamIds), i++);
        }
    }

    /** A picture chosen by hand stays while its video is in the playlist; else the first video's. */
    private static void writeThumb(final Sql sql, final long playlist, final Model.Playlist r,
                                   final Map<String, Long> streamIds) throws Exception {
        Model.Stream chosen = null;
        if (r.thumbKey != null) {
            for (final Model.Stream s : r.items) {
                if (r.thumbKey.equals(s.key())) {
                    chosen = s;
                    break;
                }
            }
        }
        if (chosen != null) {
            sql.exec("UPDATE playlists SET thumbnail_stream_id = ?, is_thumbnail_permanent = 1 WHERE uid = ?",
                    streamId(sql, chosen, streamIds), playlist);
        } else {
            final long first = r.items.isEmpty() ? -1 : streamId(sql, r.items.get(0), streamIds);
            sql.exec("UPDATE playlists SET thumbnail_stream_id = ?, is_thumbnail_permanent = 0 WHERE uid = ?",
                    first, playlist);
        }
    }

    /** The video's row, added if this database does not have it yet (an existing row is kept). */
    private static long streamId(final Sql sql, final Model.Stream s, final Map<String, Long> cache)
            throws Exception {
        final Long known = cache.get(s.key());
        if (known != null) {
            return known;
        }
        final List<Object[]> r = sql.rows("SELECT uid FROM streams WHERE service_id = ? AND url = ?",
                s.service, s.url);
        final long id = !r.isEmpty() ? lng(r.get(0)[0])
                : sql.insert("INSERT INTO streams (service_id, url, title, stream_type, duration, uploader,"
                        + " uploader_url, thumbnail_url, view_count, textual_upload_date, upload_date,"
                        + " is_upload_date_approximation) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                s.service, s.url, nz(s.title), s.type == null || s.type.isEmpty() ? "VIDEO_STREAM" : s.type,
                s.duration, nz(s.uploader), s.uploaderUrl, s.thumbnail, s.views, s.textualDate,
                s.uploadDate, s.dateApprox);
        cache.put(s.key(), id);
        return id;
    }

    // ------------------------------------------------------------------ values

    static String nz(final String s) {
        return s == null ? "" : s;
    }

    static String str(final Object o) {
        return o == null ? null : o.toString();
    }

    static long lng(final Object o) {
        return o instanceof Number ? ((Number) o).longValue() : 0;
    }

    static Long lngOrNull(final Object o) {
        return o instanceof Number ? ((Number) o).longValue() : null;
    }
}
