package org.schabi.newpipe.music;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;

import org.schabi.newpipe.extractor.services.home.HomeMediaConfig;
import org.schabi.newpipe.extractor.services.home.HomeMusic;
import org.schabi.newpipe.sync.NpdDb;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * The music player's library: your songs, from NewPipe's playlists and history on this phone and
 * from Home Media's music libraries, sorted into genres ({@link MusicGenres}), each song once,
 * with your listening patterns ({@link MusicPatterns}: the player's own log, which holds what
 * played on this phone and on the devices it syncs with, and before that NewPipe's history).
 * Read on a thread of its own, kept in memory until something changes.
 */
public final class MusicLibrary {
    private static final String TAG = "MusicLibrary";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** Home Media's service id (ServiceList.HomeMedia). */
    static final int HOME_MEDIA = 5;
    /** A snapshot this old is read again when the music player opens. */
    static final long FRESH_MS = 10 * 60_000L;

    /** The library at one moment. */
    public static final class Snapshot {
        /** Every song (music only), each once. */
        public final List<MusicSong> songs;
        /** Your playlists that are mostly music: name → its songs, in the playlist's order. */
        public final Map<String, List<MusicSong>> playlists;
        public final MusicPatterns patterns;
        /** The songs played lately, newest first. */
        public final List<MusicSong> recent;
        public final long builtAt;
        /** Home Media's songs are in; or why not ("" when it isn't signed in). */
        public final boolean homeMedia;
        public final String homeMediaProblem;
        final Map<String, MusicSong> byId;
        /** Everything in your playlists, history and log, music or not: "serviceId url". */
        final Set<String> ids;

        Snapshot(final List<MusicSong> songs, final Map<String, List<MusicSong>> playlists,
                 final MusicPatterns patterns, final List<MusicSong> recent,
                 final boolean homeMedia, final String homeMediaProblem,
                 final Map<String, MusicSong> byId, final Set<String> ids) {
            this.songs = songs;
            this.playlists = playlists;
            this.patterns = patterns;
            this.recent = recent;
            this.builtAt = System.currentTimeMillis();
            this.homeMedia = homeMedia;
            this.homeMediaProblem = homeMediaProblem;
            this.byId = byId;
            this.ids = ids;
        }

        /** The song with this service and address (or its other upload), or null. */
        public MusicSong find(final int serviceId, final String url) {
            return byId.get(serviceId + " " + url);
        }
    }

    private static volatile Snapshot current;
    private static volatile boolean loading;
    private static final List<Consumer<Snapshot>> WAITING = new ArrayList<>();
    private static final List<Consumer<Throwable>> FAILING = new ArrayList<>();

    private MusicLibrary() {
    }

    /** The last snapshot, or null before the first is read. */
    public static Snapshot current() {
        return current;
    }

    /** The library has changed (a genre chosen): the next {@link #load} reads it again. */
    public static void stale() {
        staleAt = 0;
    }

    private static volatile long staleAt = Long.MAX_VALUE;

    /**
     * Reads the library (or gives the one in memory when it is recent and {@code again} is
     * false). {@code done} and {@code failed} run on the main thread.
     */
    public static void load(@NonNull final Context context, final boolean again,
                            @NonNull final Consumer<Snapshot> done,
                            @NonNull final Consumer<Throwable> failed) {
        final Snapshot s = current;
        if (!again && s != null && staleAt != 0
                && System.currentTimeMillis() - s.builtAt < FRESH_MS) {
            done.accept(s);
            return;
        }
        synchronized (WAITING) {
            WAITING.add(done);
            FAILING.add(failed);
            if (loading) {
                return;
            }
            loading = true;
        }
        final Context app = context.getApplicationContext();
        new Thread(() -> {
            Snapshot built = null;
            Throwable error = null;
            try {
                built = build(app);
            } catch (final Throwable e) {
                Log.e(TAG, "Couldn't read the music library", e);
                error = e;
            }
            final Snapshot result = built;
            final Throwable problem = error;
            MAIN.post(() -> {
                final List<Consumer<Snapshot>> ok;
                final List<Consumer<Throwable>> bad;
                synchronized (WAITING) {
                    ok = new ArrayList<>(WAITING);
                    bad = new ArrayList<>(FAILING);
                    WAITING.clear();
                    FAILING.clear();
                    loading = false;
                }
                if (result != null) {
                    current = result;
                    staleAt = Long.MAX_VALUE;
                    for (final Consumer<Snapshot> c : ok) {
                        c.accept(result);
                    }
                } else {
                    for (final Consumer<Throwable> c : bad) {
                        c.accept(problem);
                    }
                }
            });
        }, "music-library").start();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Reading
    //////////////////////////////////////////////////////////////////////////*/

    private static Snapshot build(final Context app) throws Exception {
        final long t0 = System.currentTimeMillis();
        final List<MusicSong> all = new ArrayList<>();
        final Map<Long, MusicSong> byUid = new HashMap<>();
        // 1. this phone: what is in your playlists, and what you played
        final List<Object[]> rows = NpdDb.perform(app, false, sql -> sql.rows(
                "SELECT s.uid, s.service_id, s.url, s.title, s.uploader, s.duration, "
                        + "s.stream_type, s.thumbnail_url, h.plays, h.last FROM streams s "
                        + "LEFT JOIN (SELECT stream_id, SUM(repeat_count) AS plays, "
                        + "MAX(access_date) AS last FROM stream_history WHERE repeat_count > 0 "
                        + "GROUP BY stream_id) h ON h.stream_id = s.uid "
                        + "WHERE h.stream_id IS NOT NULL "
                        + "OR s.uid IN (SELECT stream_id FROM playlist_stream_join)"));
        for (final Object[] r : rows) {
            final MusicSong s = new MusicSong(num(r[1]).intValue(), str(r[2]), str(r[3]),
                    str(r[4]));
            s.duration = num(r[5]).longValue();
            final String type = str(r[6]);
            s.audioOnly = type.startsWith("AUDIO");
            if (type.contains("LIVE")) {
                continue;                       // a live stream is not a song
            }
            s.thumbnail = str(r[7]);
            s.plays = num(r[8]).intValue();
            s.lastPlayed = num(r[9]).longValue();
            s.order = num(r[0]).longValue();
            all.add(s);
            byUid.put(s.order, s);
        }
        final List<Object[]> joins = NpdDb.perform(app, false, sql -> sql.rows(
                "SELECT p.uid, p.name, j.stream_id FROM playlist_stream_join j "
                        + "JOIN playlists p ON p.uid = j.playlist_id "
                        + "ORDER BY p.display_index, p.uid, j.join_index"));
        final Map<Long, String> playlistNames = new LinkedHashMap<>();
        final Map<Long, List<MusicSong>> playlistSongs = new LinkedHashMap<>();
        for (final Object[] j : joins) {
            final long pid = num(j[0]).longValue();
            final String name = str(j[1]);
            final MusicSong s = byUid.get(num(j[2]).longValue());
            if (s == null) {
                continue;
            }
            playlistNames.put(pid, name);
            playlistSongs.computeIfAbsent(pid, k -> new ArrayList<>()).add(s);
            if (!s.playlists.contains(name)) {
                s.playlists.add(name);
            }
        }

        final long t1 = System.currentTimeMillis();
        // 2. Home Media's music
        boolean home = false;
        String homeProblem = "";
        if (HomeMediaConfig.isSignedIn()) {
            try {
                final long monthAgo = System.currentTimeMillis() - 30L * 86_400_000L;
                for (final HomeMusic.Track t : HomeMusic.songs()) {
                    final MusicSong s = new MusicSong(HOME_MEDIA, t.url, t.name, t.byline);
                    s.duration = t.duration;
                    s.audioOnly = true;
                    s.album = t.album;
                    s.albumArtist = t.artist;
                    s.serverGenres.addAll(t.genres);
                    s.year = t.year;
                    s.plays = t.plays;
                    s.lastPlayed = t.lastPlayed;
                    s.thumbnail = t.thumbnail;
                    // added to the server this month: among Recently added, newest first
                    s.order = t.added > monthAgo ? (1L << 40) + t.added / 1000 : 0;
                    all.add(s);
                }
                home = true;
            } catch (final Exception e) {
                Log.w(TAG, "Home Media's music couldn't be read", e);
                homeProblem = e.getMessage() == null ? e.toString() : e.getMessage();
            }
        }

        final long t2 = System.currentTimeMillis();
        // Home Media's songs from this phone's history and playlists can't play while the
        // server can't be reached (or you aren't signed in): left out until it can
        if (!home) {
            all.removeIf(s -> s.serviceId == HOME_MEDIA);
        }

        // 3. what was learned, your choices, the log's plays and skips
        final Map<String, PlayLog.Learned> learned = PlayLog.learned(app);
        final Map<String, String> choices = PlayLog.choices(app);
        final List<PlayLog.Entry> log = PlayLog.plays(app);
        // of each song: when it last played, its skips, its plays, and its plays elsewhere
        final Map<String, long[]> lastAndSkips = new HashMap<>();
        for (final PlayLog.Entry e : log) {
            final long[] v = lastAndSkips.computeIfAbsent(e.id(), k -> new long[4]);
            v[0] = Math.max(v[0], e.at);
            v[1] += e.skipped ? 1 : 0;
            v[2]++;
            v[3] += e.foreign ? 1 : 0;
        }
        final Map<String, MusicSong> byId = new HashMap<>();
        for (final MusicSong s : all) {
            byId.put(s.id(), s);
        }
        // songs played here but saved nowhere and missing from history (history off), and
        // songs played on the computer or another phone
        for (final PlayLog.Entry e : log) {
            if (!byId.containsKey(e.id())) {
                final MusicSong s = new MusicSong(e.service, e.url, e.title, e.uploader);
                s.duration = e.duration;
                s.order = 0;
                all.add(s);
                byId.put(s.id(), s);
            }
        }
        for (final MusicSong s : all) {
            final PlayLog.Learned l = learned.get(s.id());
            if (l != null) {
                s.tags.addAll(l.tags);
                s.category = l.category;
            }
            final String choice = choices.get(s.id());
            if (choice != null) {
                s.override = choice;
            }
            final long[] v = lastAndSkips.get(s.id());
            if (v != null) {
                s.lastPlayed = Math.max(s.lastPlayed, v[0]);
                s.skips = (int) v[1];
                if (s.serviceId == HOME_MEDIA) {
                    s.plays = Math.max(s.plays, (int) v[2]);
                } else {
                    // what played on the computer or another phone isn't in this phone's history
                    s.plays += (int) v[3];
                }
            }
        }

        // 4. sort into genres, each song once
        final long t3 = System.currentTimeMillis();
        MusicGenres.classify(all);
        final List<MusicSong> distinct = MusicGenres.distinct(all);
        Log.i(TAG, "Library: " + all.size() + " items; this phone " + (t1 - t0) + " ms, Home Media "
                + (t2 - t1) + " ms, sorting " + (System.currentTimeMillis() - t3) + " ms");
        final Map<String, MusicSong> keyToSong = new HashMap<>();
        final List<MusicSong> music = new ArrayList<>();
        for (final MusicSong s : distinct) {
            if (s.music) {
                music.add(s);
                keyToSong.put(MusicGenres.songKey(s), s);
            }
        }
        final Map<String, MusicSong> songById = new HashMap<>();
        for (final MusicSong s : all) {
            if (s.music) {
                final MusicSong rep = keyToSong.get(MusicGenres.songKey(s));
                songById.put(s.id(), rep != null ? rep : s);
            }
        }

        // 5. your playlists that are mostly music
        final Map<String, List<MusicSong>> playlists = new LinkedHashMap<>();
        for (final Map.Entry<Long, List<MusicSong>> e : playlistSongs.entrySet()) {
            final List<MusicSong> songs = new ArrayList<>();
            int musicCount = 0;
            for (final MusicSong s : e.getValue()) {
                final MusicSong rep = songById.get(s.id());
                if (rep != null) {
                    musicCount++;
                    if (!songs.contains(rep)) {
                        songs.add(rep);
                    }
                }
            }
            if (musicCount >= 3 && musicCount * 2 >= e.getValue().size()) {
                String name = playlistNames.get(e.getKey());
                if (playlists.containsKey(name)) {
                    name = name + " (" + e.getKey() + ")";
                }
                playlists.put(name, songs);
            }
        }

        // 6. listening patterns: the log, and NewPipe's history for what came before it
        final List<MusicPatterns.Play> plays = new ArrayList<>();
        // (the log's start is this phone's own first play: another device's log may go back
        // further, to when this phone's history was all there was)
        long logStart = Long.MAX_VALUE;
        for (final PlayLog.Entry e : log) {
            if (!e.foreign) {
                logStart = e.at;
                break;
            }
        }
        for (final PlayLog.Entry e : log) {
            final MusicSong s = songById.get(e.id());
            plays.add(new MusicPatterns.Play(e.at, s == null ? e.id() : s.id(),
                    s == null ? "" : s.flowGroup(), e.skipped));
        }
        for (final MusicSong s : all) {
            if (s.music && s.lastPlayed > 0 && s.lastPlayed < logStart - 60_000) {
                final MusicSong rep = songById.get(s.id());
                plays.add(new MusicPatterns.Play(s.lastPlayed, rep.id(), rep.flowGroup(),
                        false));
            }
        }
        final MusicPatterns patterns = new MusicPatterns(plays, ZoneId.systemDefault());

        // 7. played lately, newest first
        final List<MusicSong> recent = new ArrayList<>();
        final List<MusicSong> byLast = new ArrayList<>(music);
        byLast.sort((a, b) -> Long.compare(b.lastPlayed, a.lastPlayed));
        for (final MusicSong s : byLast) {
            if (s.lastPlayed <= 0 || recent.size() >= 20) {
                break;
            }
            recent.add(s);
        }
        return new Snapshot(music, playlists, patterns, recent, home, homeProblem, songById,
                new HashSet<>(byId.keySet()));
    }

    private static Number num(final Object o) {
        return o instanceof Number ? (Number) o : Long.valueOf(0);
    }

    private static String str(final Object o) {
        return o == null ? "" : o.toString();
    }
}
