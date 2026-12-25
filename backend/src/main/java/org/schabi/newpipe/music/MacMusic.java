package org.schabi.newpipe.music;

import java.text.Collator;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * NewPipe Desktop's door into the music player (NewPipe Sync's genres, holidays, patterns and
 * mixes, shared as they are): puts your songs together the way the phone's MusicLibrary does, and
 * answers what its screens ask (a genre's songs, an artist's, a song's radio). Only in the desktop
 * engine (backend/), in the music player's package for its package-private helpers. No files, no
 * network: npd.Music reads those.
 */
public final class MacMusic {
    /** One stream that started playing here. */
    public static final class Play {
        public final long at;
        public final int service;
        public final String url;
        public final String title;
        public final String uploader;
        public final long duration;
        /** Left in its first half, within two minutes. */
        public boolean skipped;
        /** It played on a phone, and came here by sync. */
        public boolean foreign;

        public Play(final long at, final int service, final String url, final String title,
                    final String uploader, final long duration) {
            this.at = at;
            this.service = service;
            this.url = url;
            this.title = title;
            this.uploader = uploader;
            this.duration = duration;
        }

        public String id() {
            return service + " " + url;
        }
    }

    /** What YouTube said about a song when it played. */
    public static final class Learned {
        public final List<String> tags;
        public final String category;

        public Learned(final List<String> tags, final String category) {
            this.tags = tags;
            this.category = category;
        }
    }

    /** One of your playlists, with everything in it (songs or not). */
    public static final class Playlist {
        public final long uid;
        public final String name;
        public final List<MusicSong> items = new ArrayList<>();

        public Playlist(final long uid, final String name) {
            this.uid = uid;
            this.name = name;
        }
    }

    /** An artist you have several songs by. */
    public static final class Artist {
        public final String key;
        public final String name;
        public String picture = "";
        private int plays;
        private int songs;
        private int most = -1;

        Artist(final String key, final String name) {
            this.key = key;
            this.name = name;
        }
    }

    /** The library at one moment. */
    public static final class Library {
        /** Every song (music only), each once. */
        public final List<MusicSong> songs = new ArrayList<>();
        /** Your playlists that are mostly music: its name, its songs in its order. */
        public final Map<String, List<MusicSong>> playlists = new LinkedHashMap<>();
        /** The songs played lately, newest first. */
        public final List<MusicSong> recent = new ArrayList<>();
        public MusicPatterns patterns = MusicPatterns.none();
        /** Everything in your playlists, history and log, music or not: "service url". */
        public final Set<String> ids = new HashSet<>();
        private final Map<String, MusicSong> byId = new HashMap<>();

        /** The song with this service and address (or its other upload), or null. */
        public MusicSong find(final int service, final String url) {
            return byId.get(service + " " + url);
        }

        /** Whether there is a song by them ({@link #artistKey}). */
        public boolean hasArtist(final String key) {
            for (final MusicSong s : songs) {
                if (artistKey(s).equals(key)) {
                    return true;
                }
            }
            return false;
        }
    }

    private MacMusic() {
    }

    /**
     * Puts the library together, as on the phone: what was learned, your choices and the log's
     * plays go onto the songs, everything is sorted into genres, each song is kept once, and
     * playlists that are mostly music and the listening patterns come out of it.
     *
     * @param all what is in your playlists and history, and Home Media's songs
     * @param log every play in this app's log, oldest first: what played here, and what played
     *            on the phones that sync with this computer
     */
    public static Library build(final List<MusicSong> all, final List<Playlist> playlists,
                                final Map<String, Learned> learned,
                                final Map<String, String> choices, final List<Play> log,
                                final int homeMedia, final ZoneId zone) {
        final Library lib = new Library();
        final Map<String, long[]> lastSkipsPlays = new HashMap<>();
        for (final Play e : log) {
            final long[] v = lastSkipsPlays.computeIfAbsent(e.id(), k -> new long[4]);
            v[0] = Math.max(v[0], e.at);
            v[1] += e.skipped ? 1 : 0;
            v[2]++;
            v[3] += e.foreign ? 1 : 0;
        }
        final Map<String, MusicSong> known = new HashMap<>();
        for (final MusicSong s : all) {
            known.put(s.id(), s);
        }
        // songs played here but saved nowhere and since removed from the history, and songs
        // played on a phone
        final List<MusicSong> songs = new ArrayList<>(all);
        for (final Play e : log) {
            if (!known.containsKey(e.id())) {
                final MusicSong s = new MusicSong(e.service, e.url, e.title, e.uploader);
                s.duration = e.duration;
                songs.add(s);
                known.put(s.id(), s);
            }
        }
        for (final MusicSong s : songs) {
            final Learned l = learned.get(s.id());
            if (l != null) {
                s.tags.addAll(l.tags);
                s.category = l.category;
            }
            final String choice = choices.get(s.id());
            if (choice != null) {
                s.override = choice;
            }
            final long[] v = lastSkipsPlays.get(s.id());
            if (v != null) {
                s.lastPlayed = Math.max(s.lastPlayed, v[0]);
                s.skips = (int) v[1];
                if (s.serviceId == homeMedia) {
                    s.plays = Math.max(s.plays, (int) v[2]);
                } else {
                    // what played on a phone isn't in this computer's watch history
                    s.plays += (int) v[3];
                }
            }
        }

        lib.ids.addAll(known.keySet());

        MusicGenres.classify(songs);
        final Map<String, MusicSong> keyToSong = new HashMap<>();
        for (final MusicSong s : MusicGenres.distinct(songs)) {
            if (s.music) {
                lib.songs.add(s);
                keyToSong.put(MusicGenres.songKey(s), s);
            }
        }
        for (final MusicSong s : songs) {
            if (s.music) {
                final MusicSong rep = keyToSong.get(MusicGenres.songKey(s));
                lib.byId.put(s.id(), rep != null ? rep : s);
            }
        }

        for (final Playlist p : playlists) {
            final Map<MusicSong, Boolean> in = new IdentityHashMap<>();
            final List<MusicSong> list = new ArrayList<>();
            int music = 0;
            for (final MusicSong s : p.items) {
                final MusicSong rep = lib.byId.get(s.id());
                if (rep != null) {
                    music++;
                    if (in.put(rep, true) == null) {
                        list.add(rep);
                    }
                }
            }
            if (music >= 3 && music * 2 >= p.items.size()) {
                lib.playlists.put(lib.playlists.containsKey(p.name)
                        ? p.name + " (" + p.uid + ")" : p.name, list);
            }
        }

        // the log, and the watch history's last play of each song for what came before it
        final List<MusicPatterns.Play> plays = new ArrayList<>();
        // (the log's start is this computer's own first play: a phone's log may go back further)
        long logStart = Long.MAX_VALUE;
        for (final Play e : log) {
            if (!e.foreign) {
                logStart = e.at;
                break;
            }
        }
        for (final Play e : log) {
            final MusicSong s = lib.byId.get(e.id());
            plays.add(new MusicPatterns.Play(e.at, s == null ? e.id() : s.id(),
                    s == null ? "" : s.flowGroup(), e.skipped));
        }
        for (final MusicSong s : songs) {
            if (s.music && s.lastPlayed > 0 && s.lastPlayed < logStart - 60_000) {
                final MusicSong rep = lib.byId.get(s.id());
                plays.add(new MusicPatterns.Play(s.lastPlayed, rep.id(), rep.flowGroup(), false));
            }
        }
        lib.patterns = new MusicPatterns(plays, zone);

        final List<MusicSong> byLast = new ArrayList<>(lib.songs);
        byLast.sort((a, b) -> Long.compare(b.lastPlayed, a.lastPlayed));
        for (final MusicSong s : byLast) {
            if (s.lastPlayed <= 0 || lib.recent.size() >= 20) {
                break;
            }
            lib.recent.add(s);
        }
        return lib;
    }

    // ------------------------------------------------------------------ what the pages show

    /** Holidays in season now. */
    public static Map<String, Double> holidays(final long now, final ZoneId zone) {
        return MusicSeasons.weights(Instant.ofEpochMilli(now).atZone(zone).toLocalDate());
    }

    /** The genres in the phone's order: in season first, then by songs, out of season last. */
    public static List<String> genreOrder(final Map<String, Integer> counts,
                                          final Map<String, Double> holidays) {
        final List<String> inSeason = new ArrayList<>();
        final List<String> rest = new ArrayList<>();
        final List<String> outOfSeason = new ArrayList<>();
        for (final String g : counts.keySet()) {
            if (MusicGenres.isHoliday(g)) {
                (holidays.containsKey(g) ? inSeason : outOfSeason).add(g);
            } else {
                rest.add(g);
            }
        }
        rest.sort(Comparator.comparing((String g) -> MusicGenres.OTHER.equals(g))
                .thenComparing(g -> -counts.get(g)));
        final List<String> out = new ArrayList<>(inSeason);
        out.addAll(rest);
        out.addAll(outOfSeason);
        return out;
    }

    /** An artist's key: the same for "Alan Jackson" and "Alan Jackson feat. …". */
    public static String artistKey(final MusicSong s) {
        return MusicGenres.compact(MusicGenres.firstArtist(s.artist));
    }

    /** The artists you play most that you have at least three songs by. */
    public static List<Artist> artists(final List<MusicSong> songs, final int most) {
        final Map<String, Artist> byKey = new LinkedHashMap<>();
        for (final MusicSong s : songs) {
            final String name = MusicGenres.firstArtist(s.artist).trim();
            final String key = MusicGenres.compact(name);
            if (key.length() < 2) {
                continue;
            }
            final Artist a = byKey.computeIfAbsent(key, k -> new Artist(k, name));
            a.plays += 1 + Math.max(0, s.plays);
            a.songs++;
            if (!s.thumbnail.isEmpty() && s.plays > a.most) {
                a.most = s.plays;
                a.picture = s.thumbnail;
            }
        }
        final List<Artist> out = new ArrayList<>(byKey.values());
        out.removeIf(a -> a.songs < 3);
        out.sort((a, b) -> b.plays - a.plays);
        return out.subList(0, Math.min(most, out.size()));
    }

    /** An album's key: its name and artist (Home Media's songs), "" for none. */
    public static String albumKey(final MusicSong s) {
        return s.album.isEmpty() ? "" : s.album + "\u001f" + s.albumArtist;
    }

    /** Home Media's albums by key, the ones played or added lately first. */
    public static Map<String, List<MusicSong>> albums(final List<MusicSong> songs,
                                                      final int most) {
        final Map<String, List<MusicSong>> byKey = new LinkedHashMap<>();
        for (final MusicSong s : songs) {
            final String key = albumKey(s);
            if (!key.isEmpty()) {
                byKey.computeIfAbsent(key, k -> new ArrayList<>()).add(s);
            }
        }
        final List<String> keys = new ArrayList<>(byKey.keySet());
        keys.sort((x, y) -> Long.compare(latest(byKey.get(y)), latest(byKey.get(x))));
        final Map<String, List<MusicSong>> out = new LinkedHashMap<>();
        for (final String key : keys.subList(0, Math.min(most, keys.size()))) {
            out.put(key, byKey.get(key));
        }
        return out;
    }

    /** A server's song as it was read: the sorting writes on the songs it is given. */
    public static MusicSong unsorted(final MusicSong s) {
        final MusicSong out = new MusicSong(s.serviceId, s.url, s.title, s.uploader);
        out.duration = s.duration;
        out.thumbnail = s.thumbnail;
        out.audioOnly = s.audioOnly;
        out.album = s.album;
        out.albumArtist = s.albumArtist;
        out.serverGenres.addAll(s.serverGenres);
        out.year = s.year;
        out.order = s.order;
        out.plays = s.plays;
        out.lastPlayed = s.lastPlayed;
        return out;
    }

    /** The order a song added to the server this month gets: among Recently added, newest first. */
    public static long addedOrder(final long added, final long now) {
        return added > now - 30L * 86_400_000L ? (1L << 40) + added / 1000 : 0;
    }

    private static long latest(final List<MusicSong> songs) {
        long best = 0;
        for (final MusicSong s : songs) {
            best = Math.max(best, Math.max(s.lastPlayed, s.order > (1L << 40)
                    ? (s.order - (1L << 40)) * 1000 : 0));
        }
        return best;
    }

    /** The flow group most of these songs are in. */
    public static String mainGroup(final List<MusicSong> songs) {
        final Map<String, Integer> counts = new HashMap<>();
        for (final MusicSong s : songs) {
            counts.merge(s.flowGroup(), 1, Integer::sum);
        }
        String top = MusicGenres.OTHER;
        for (final Map.Entry<String, Integer> e : counts.entrySet()) {
            if (!counts.containsKey(top) || e.getValue() > counts.get(top)) {
                top = e.getKey();
            }
        }
        return top;
    }

    /** Songs whose name, artist, album or genre holds these words. */
    public static List<MusicSong> search(final List<MusicSong> songs, final String words) {
        final String q = MusicGenres.norm(words);
        final List<MusicSong> out = new ArrayList<>();
        for (final MusicSong s : songs) {
            if (MusicGenres.norm(s.name + " " + s.artist + " " + s.album + " "
                    + MusicGenres.label(s.genre)).contains(q)) {
                out.add(s);
            }
        }
        return out;
    }

    /** A song's radio: the song, then a mix of its genre and the ones like it. */
    public static List<MusicSong> radio(final Library lib, final MusicSong song, final long now,
                                        final ZoneId zone, final Random random) {
        final String flow = song.flowGroup();
        final String group = MusicGenres.isHoliday(flow) ? MusicGenres.holidayOf(flow) : flow;
        final List<MusicSong> out = new ArrayList<>();
        out.add(song);
        for (final MusicSong s : MusicMix.genre(group, lib.songs, lib.patterns, now, zone,
                random).songs) {
            if (s != song) {
                out.add(s);
            }
        }
        return out;
    }

    /** A song the library doesn't know (queued from another page), sorted by what it says. */
    public static MusicSong stranger(final int service, final String url, final String title,
                                     final String uploader, final long duration) {
        final MusicSong s = new MusicSong(service, url, title, uploader);
        s.duration = duration;
        MusicGenres.classify(List.of(s));
        if (!s.music) {
            s.genre = MusicGenres.OTHER;
        }
        return s;
    }

    /** The phone's Sort: az, artist, added, plays, lately; anything else keeps the order. */
    public static void sort(final List<MusicSong> songs, final String how) {
        final Collator collator = Collator.getInstance(Locale.getDefault());
        collator.setStrength(Collator.PRIMARY);
        final Comparator<MusicSong> byName = (a, b) -> collator.compare(a.name, b.name);
        switch (how) {
            case "az" -> songs.sort(byName);
            case "artist" -> songs.sort(((Comparator<MusicSong>) (a, b) ->
                    collator.compare(a.artist, b.artist)).thenComparing(byName));
            case "added" -> songs.sort((a, b) -> Long.compare(b.order, a.order));
            case "plays" -> songs.sort((a, b) -> b.plays != a.plays ? b.plays - a.plays
                    : Long.compare(b.lastPlayed, a.lastPlayed));
            case "lately" -> songs.sort(Comparator.comparingLong((MusicSong s) -> s.lastPlayed));
            default -> {
                // its own order
            }
        }
    }
}
