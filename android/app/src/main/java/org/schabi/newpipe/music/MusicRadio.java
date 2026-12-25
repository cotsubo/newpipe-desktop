package org.schabi.newpipe.music;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The radio: a song's radio and the mixes made for you also play songs like yours that you don't
 * have, about one after every two of your own. YouTube says which songs are like one
 * ({@link SongsLike}); this decides which songs to ask about, which answers are new to you and fit,
 * and where in the queue each goes. Plain Java, the same on the phone and the computer, checked by
 * android/music-test.
 */
public final class MusicRadio {
    /** So many of your own songs, then a new one. */
    static final int OWN = 2;
    /** With few songs of your own it goes on with new ones until it has this many. */
    static final int LEAST = 30;
    /** The songs asked about for one radio: at least three, one for every ten, at most five. */
    static final int FEWEST_SEEDS = 3;
    static final int SONGS_PER_SEED = 10;
    static final int MOST_SEEDS = 5;
    /** New songs by one artist, and when that leaves too few. */
    private static final int BY_ONE_ARTIST = 2;
    private static final int BY_ONE_ARTIST_AT_MOST = 4;
    /** Shorter is a clip, longer an album or a concert (a symphony may be longer). */
    private static final long SHORTEST = 60;
    private static final long LONGEST = 12 * 60;
    private static final long LONGEST_CLASSICAL = 20 * 60;
    /** How alike two genres must sound for a new song to go with one of yours. */
    private static final double ALIKE = .4;
    private static final double NEXT_TO = .5;

    /** At the end of a title: another version of the same song. */
    private static final Set<String> VERSION_WORDS = Set.of("live", "lyrics", "lyric", "video",
            "audio", "official", "acoustic", "remaster", "remastered", "version", "hd", "hq",
            "4k", "visualizer", "visualiser", "instrumental");

    private static final Pattern OPUS = Pattern.compile("\\bop(?:us)?\\b\\.?\\s*(\\d+)"
            + "(?:\\s*,?\\s*(?:(?:no|nr)\\b\\.?\\s*)?(\\d{1,2})\\b)?", Pattern.CASE_INSENSITIVE);

    private MusicRadio() {
    }

    /**
     * Whether this mix is one the app makes up for you. Not Rediscover and Recently added, which
     * are your own songs by what they say, nor your playlists and albums.
     */
    public static boolean isRadio(final String mixKey) {
        return "now".equals(mixKey) || MusicGenres.isHoliday(mixKey)
                || mixKey.startsWith("genre:");
    }

    /*//////////////////////////////////////////////////////////////////////////
    // What to ask about
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * The songs to ask about: the one playing, then one of every other genre coming up, then more
     * by other artists (at random, so most of the genre there is most of).
     */
    public static List<MusicSong> seeds(final MusicSong playing, final List<MusicSong> coming,
                                        final Random random) {
        final List<MusicSong> out = new ArrayList<>();
        out.add(playing);
        final Map<String, List<MusicSong>> byGroup = new LinkedHashMap<>();
        for (final MusicSong s : coming) {
            if (!s.fresh) {
                byGroup.computeIfAbsent(s.flowGroup(), k -> new ArrayList<>()).add(s);
            }
        }
        final Set<String> artists = new HashSet<>();
        artists.add(artist(playing));
        for (final Map.Entry<String, List<MusicSong>> e : byGroup.entrySet()) {
            if (out.size() < MOST_SEEDS && !e.getKey().equals(playing.flowGroup())) {
                final MusicSong s = e.getValue().get(random.nextInt(e.getValue().size()));
                out.add(s);
                artists.add(artist(s));
            }
        }
        final List<MusicSong> more = new ArrayList<>(coming);
        Collections.shuffle(more, random);
        final int enough = Math.min(MOST_SEEDS, Math.max(FEWEST_SEEDS,
                (coming.size() + SONGS_PER_SEED) / SONGS_PER_SEED));
        for (final MusicSong s : more) {
            if (out.size() >= enough) {
                break;
            }
            if (!s.fresh && !out.contains(s) && artists.add(artist(s))) {
                out.add(s);
            }
        }
        return out;
    }

    /**
     * Whether a song found by a search is this one: Home Media's songs have no YouTube address,
     * so they are looked for by name first.
     */
    static boolean sameSong(final MusicSong s, final String title, final String uploader) {
        final String a = plainName(s.name.isEmpty() ? s.title : s.name);
        final String b = plainName(title);
        if (a.length() < 2 || !(a.equals(b) || a.startsWith(b) && b.length() > 4
                || b.startsWith(a) && a.length() > 4)) {
            return false;
        }
        final String who = artist(s);
        final String other = MusicGenres.compact(MusicGenres.firstArtist(
                MusicGenres.cleanUploader(uploader)));
        return who.length() > 1 && other.length() > 1
                && (who.contains(other) || other.contains(who)
                || MusicGenres.compact(uploader).contains(who));
    }

    /*//////////////////////////////////////////////////////////////////////////
    // What is new, and fits
    //////////////////////////////////////////////////////////////////////////*/

    /** The songs you have or have heard already: no upload of one of them is new. */
    public static final class Known {
        private final Set<String> ids = new HashSet<>();
        private final Set<String> songs = new HashSet<>();

        /** Something in your library: this address, and any other upload of the song. */
        public void add(final MusicSong s) {
            ids.add(s.id());
            final String key = MusicGenres.songKey(s);
            if (!key.isEmpty()) {
                songs.add(key);
                songs.add(artist(s) + "|" + plainName(s.name));
            }
        }

        /** Only this address: a download, or something that isn't music. */
        public void add(final String id) {
            ids.add(id);
        }

        boolean has(final MusicSong s) {
            return ids.contains(s.id()) || songs.contains(MusicGenres.songKey(s))
                    || songs.contains(artist(s) + "|" + plainName(s.name));
        }
    }

    /**
     * Of what YouTube found, the songs that are new to you and go with the song they were found
     * for, best first: music of a genre like that song's (a holiday's songs only for that holiday),
     * of a song's length, no song twice nor another version of one in the queue, few by one artist.
     *
     * @param found   for each song asked about, what is like it, the closest first (these objects
     *                are written on)
     * @param queue   the radio's own songs
     * @param choices your choices of genre, by "serviceId url"
     */
    public static List<MusicSong> fresh(final Map<MusicSong, List<MusicSong>> found,
                                        final List<MusicSong> queue, final Known known,
                                        final Map<String, String> choices) {
        // each song's closest first, then each one's second …
        final List<MusicSong> all = new ArrayList<>();
        final Map<MusicSong, MusicSong> seedOf = new IdentityHashMap<>();
        final Set<String> ids = new HashSet<>();
        for (int rank = 0, left = 1; left > 0; rank++) {
            left = 0;
            for (final Map.Entry<MusicSong, List<MusicSong>> e : found.entrySet()) {
                if (rank >= e.getValue().size()) {
                    continue;
                }
                left++;
                final MusicSong s = e.getValue().get(rank);
                if (ids.add(s.id()) && !known.ids.contains(s.id())) {
                    s.category = "Music";           // YouTube puts only music in a song's mix
                    s.override = choices.getOrDefault(s.id(), "");
                    all.add(s);
                    seedOf.put(s, e.getKey());
                }
            }
        }
        if (all.isEmpty()) {
            return all;
        }
        MusicGenres.classify(all);
        final List<String> names = new ArrayList<>();
        final Set<String> pieces = new HashSet<>();
        for (final MusicSong s : queue) {
            names.add(plainName(s.name));
            pieces.add(opus(s.title));
        }
        pieces.remove("");
        final List<MusicSong> fit = new ArrayList<>();
        for (final MusicSong s : all) {
            final String name = plainName(s.name);
            if (goesWith(s, seedOf.get(s)) && !known.has(s) && !stuffed(s.title)
                    && !another(name, names) && !pieces.contains(opus(s.title))) {
                names.add(name);
                if (!opus(s.title).isEmpty()) {
                    pieces.add(opus(s.title));
                }
                s.fresh = true;
                fit.add(s);
            }
        }
        // few by one artist, more only when there would be too few songs
        final int want = wanted(queue.size());
        final Map<String, Integer> byArtist = new HashMap<>();
        final List<MusicSong> out = new ArrayList<>();
        for (int most = BY_ONE_ARTIST; most <= BY_ONE_ARTIST_AT_MOST; most++) {
            for (final MusicSong s : fit) {
                if ((most == BY_ONE_ARTIST || out.size() < want)
                        && byArtist.getOrDefault(artist(s), 0) < most && !out.contains(s)) {
                    byArtist.merge(artist(s), 1, Integer::sum);
                    out.add(s);
                }
            }
        }
        return out;
    }

    /** A new song goes into the genre you choose for it ("" when you leave it to the sorting). */
    public static void choose(final MusicSong s, final String choice) {
        if (choice.equals(s.override)) {
            return;
        }
        s.override = choice;
        final String before = s.genre;
        MusicGenres.classify(new ArrayList<>(List.of(s)));
        if (!s.music || MusicGenres.OTHER.equals(s.genre) && choice.isEmpty()) {
            s.genre = before;
        }
    }

    /** How many new songs a radio of so many of your own has room for. */
    static int wanted(final int own) {
        return Math.max((own + OWN - 1) / OWN, LEAST - own);
    }

    /**
     * Whether one of these names is this song's too, goes on from it ("O Holy Night in …") or has
     * it inside ("Suite bergamasque: Clair de lune").
     */
    private static boolean another(final String name, final List<String> names) {
        for (final String n : names) {
            final String shorter = n.length() < name.length() ? n : name;
            final String longer = n.length() < name.length() ? name : n;
            if (longer.equals(shorter) || shorter.length() >= 8 && longer.startsWith(shorter)
                    || shorter.length() >= 10 && longer.contains(shorter)) {
                return true;
            }
        }
        return false;
    }

    /** "op9no2" for "Nocturne No. 2 in E-Flat, Op. 9 No. 2": one piece, whoever plays it. */
    static String opus(final String title) {
        final Matcher m = OPUS.matcher(title);
        return !m.find() ? "" : "op" + m.group(1) + (m.group(2) == null ? "" : "no" + m.group(2));
    }

    /** A title stuffed with words to be found by: "Song | Relaxing Carols | 2026 | For Sleep". */
    static boolean stuffed(final String title) {
        int bars = 0;
        int tags = 0;
        for (int i = 0; i < title.length(); i++) {
            bars += title.charAt(i) == '|' ? 1 : 0;
            tags += title.charAt(i) == '#' ? 1 : 0;
        }
        return bars > 2 || tags > 1;
    }

    /** Whether it is a song that goes with the one it was found for; takes its genre if unknown. */
    private static boolean goesWith(final MusicSong s, final MusicSong seed) {
        final long longest = MusicGenres.CLASSICAL.equals(seed.genre) ? LONGEST_CLASSICAL
                : LONGEST;
        if (!s.music || s.duration < SHORTEST || s.duration > longest) {
            return false;
        }
        final String holiday = MusicGenres.isHoliday(seed.genre) ? seed.genre : "";
        if (!holiday.isEmpty() || MusicGenres.isHoliday(s.genre)) {
            return s.genre.equals(holiday);
        }
        if (MusicGenres.OTHER.equals(s.genre)) {
            s.genre = seed.genre.isEmpty() ? MusicGenres.OTHER : seed.genre;
            return true;
        }
        return seed.genre.isEmpty() || MusicGenres.OTHER.equals(seed.genre)
                || MusicGenres.similarity(s.genre, seed.genre) >= ALIKE;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Where each goes
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * What to play after the song playing now: your songs in the order they had, and after every
     * second one a new song that sounds like the ones around it and isn't by the same artist. With
     * few songs of your own, more new ones after them, in a mix's order ({@link MusicMix#flow}).
     */
    public static List<MusicSong> weave(final MusicSong playing, final List<MusicSong> coming,
                                        final List<MusicSong> fresh, final MusicPatterns patterns,
                                        final long now, final Random random) {
        final List<MusicSong> left = new ArrayList<>(fresh);
        final List<MusicSong> out = new ArrayList<>(coming.size() + fresh.size());
        MusicSong last = playing;
        int own = playing.fresh ? 0 : 1;
        for (final MusicSong next : coming) {
            if (own >= OWN && !next.fresh) {
                final MusicSong s = best(left, last, next);
                if (s != null) {
                    left.remove(s);
                    out.add(s);
                    last = s;
                    own = 0;
                }
            }
            out.add(next);
            last = next;
            own = next.fresh ? 0 : own + 1;
        }
        final int more = Math.min(left.size(), LEAST - 1 - out.size());
        if (more > 0) {
            out.addAll(MusicMix.flow(left.subList(0, more), last, patterns, now, random));
        }
        return out;
    }

    /** The new song that fits best between these two, or null when none does. */
    private static MusicSong best(final List<MusicSong> left, final MusicSong last,
                                  final MusicSong next) {
        MusicSong best = null;
        double bestScore = 0;
        for (int i = 0; i < left.size(); i++) {
            final MusicSong s = left.get(i);
            final double before = MusicGenres.similarity(s.flowGroup(), last.flowGroup());
            final double after = MusicGenres.similarity(s.flowGroup(), next.flowGroup());
            if (Math.max(before, after) < NEXT_TO || artist(s).equals(artist(last))
                    || artist(s).equals(artist(next))) {
                continue;
            }
            final double score = before + after + .2 / (1 + i);
            if (score > bestScore) {
                bestScore = score;
                best = s;
            }
        }
        return best;
    }

    private static String artist(final MusicSong s) {
        return MusicGenres.compact(MusicGenres.firstArtist(s.artist.isEmpty() ? s.uploader
                : s.artist));
    }

    /** (No pattern: this is asked of every song you have, and patterns are slow on phones.) */
    private static boolean isYear(final String word) {
        return word.length() == 4 && (word.startsWith("19") || word.startsWith("20"))
                && Character.isDigit(word.charAt(2)) && Character.isDigit(word.charAt(3));
    }

    /** A song's name without brackets and "Live", "Lyrics", "Remastered 2009" at its end. */
    static String plainName(final String name) {
        final String[] words = MusicGenres.norm(MusicGenres.withoutBrackets(name)).split(" ");
        int n = words.length;
        while (n > 1 && (VERSION_WORDS.contains(words[n - 1]) || isYear(words[n - 1]))) {
            n--;
        }
        return String.join("", Arrays.asList(words).subList(0, n));
    }
}
