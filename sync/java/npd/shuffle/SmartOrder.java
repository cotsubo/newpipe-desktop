package npd.shuffle;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Smart shuffle's order, the same on the phone (NewPipe Sync's SmartShuffle) and on the Mac
 * (the engine's /api/smart-shuffle), in plain Java so that android/shuffle-test can check it on
 * a computer:
 * <ol>
 * <li>Every song once: the same songs in a new order, none added or left out. A song that is in
 * the list twice plays its second time only after all the others.</li>
 * <li>Songs not played lately first, the ones just played last. Each song's time since it was
 * last played (NewPipe's history) counts on a log scale, with a random nudge: plays an hour, a
 * day and a week ago keep that order, while plays about as old as each other mix at random, and
 * so do songs never played or not for a month.</li>
 * <li>No two songs by one artist or uploader back to back, whenever the list allows it, and as
 * few as can be when it doesn't (most of the list by one artist). Songs are taken in the order
 * above; one is passed over only when taking it now would leave more same-artist neighbours than
 * the list needs.</li>
 * </ol>
 * Who a song is by: its uploader ("Artist", "Artist - Topic", "ArtistVEVO", Home Media's "Artist
 * · Album") and the artists a title names ("Artist feat. Other - Song", or "Song - Artist" when
 * that is how the list writes them: the side of the dash whose names other songs share). An
 * uploader whose songs' titles name different artists (a label, a lyrics channel, a compilation)
 * says nothing about who sings, so only the titles count for its songs. Songs sharing any of
 * these names count as one artist.
 */
public final class SmartOrder {
    /** What Smart shuffle reads about a song. */
    public interface Facts<T> {
        /** The same for the same song (its service and address). */
        String id(T song);

        /** Its uploader or artist, may be null. */
        String uploader(T song);

        /** Its title, may be null. */
        String title(T song);

        /** When it was last played, in epoch milliseconds; 0 if never. */
        long lastPlayed(T song);
    }

    /** Ages count up to 30 days: older plays, and none, are all equally "not lately". */
    static final double CAP_MINUTES = 30.0 * 24 * 60;
    /** The random nudge on the log scale: ages within about 3.3 times each other mix. */
    static final double NUDGE = 1.2;

    private static final Pattern TOPIC = Pattern.compile("\\s+-\\s+topic\\s*$");
    /** Between a title's two sides: "Artist - Song", "Song – Artist", "A — B". */
    private static final Pattern DASH = Pattern.compile("\\s+[-–—]\\s+");
    /** "(Official Video)", "[4K]": not a name. */
    private static final Pattern BRACKETS = Pattern.compile("\\s*[(\\[][^)\\]]*[)\\]]");
    /** A track number before it: "6. 10cc - I'm Not in Love", "07) Artist - Song". */
    private static final Pattern TRACK_NUMBER = Pattern.compile("^\\s*\\d{1,3}\\s*[.)]\\s+");
    /** Between artists in a title: "A, B & C", "A x B", "A feat. B", "A ft B", "A w/ B". */
    private static final Pattern ARTIST_SPLIT = Pattern.compile(
            "\\s*(?:,|&|\\s+[x×]\\s+|\\s+w/|\\b(?:feat|ft|featuring|vs)\\b\\.?)\\s*",
            Pattern.CASE_INSENSITIVE);
    /** Names that say nothing about who a song is by. */
    private static final Set<String> NOBODY = Set.of("", "various", "variousartists", "va",
            "unknown", "unknownartist", "artist", "music", "lyrics");
    /** Words that make the side after a dash a version, not an artist ("Song - Live"). */
    private static final Set<String> VERSION_WORDS = Set.of("live", "remaster", "remastered",
            "official", "video", "audio", "lyric", "lyrics", "version", "edit", "remix", "mix",
            "cover", "acoustic", "instrumental", "karaoke", "hd", "hq", "4k", "original", "mono",
            "stereo", "demo", "single", "explicit", "clean", "album", "visualizer", "extended",
            "bonus", "session", "sessions", "unplugged", "reprise", "soundtrack", "ost", "from",
            "anniversary", "deluxe", "edition", "radio");

    private SmartOrder() {
    }

    /**
     * @param songs  the songs to put in order
     * @param before the song that plays just before them (its artist shouldn't come next), or
     *               null
     * @param facts  what to read about a song
     * @param now    the time now, in epoch milliseconds
     * @param random where the randomness comes from
     * @return the same songs in Smart shuffle's order
     */
    public static <T> List<T> order(final List<T> songs, final T before, final Facts<T> facts,
                                    final long now, final Random random) {
        final int n = songs.size();
        if (n == 0) {
            return new ArrayList<>();
        }

        // who each song is by: songs sharing an artist's name are one group
        final List<String> ids = new ArrayList<>(n + 1);
        final List<String> uploaders = new ArrayList<>(n + 1);
        final List<String> titles = new ArrayList<>(n + 1);
        for (final T song : songs) {
            ids.add(facts.id(song));
            uploaders.add(facts.uploader(song));
            titles.add(facts.title(song));
        }
        if (before != null) {
            ids.add(facts.id(before));
            uploaders.add(facts.uploader(before));
            titles.add(facts.title(before));
        }
        final List<List<String>> artists = artistsOf(ids, uploaders, titles);
        final Groups groups = new Groups();
        final int[] node = new int[n];
        for (int i = 0; i < n; i++) {
            node[i] = groups.add(artists.get(i));
        }
        final int beforeNode = before == null ? -1 : groups.add(artists.get(n));
        final int[] group = new int[n];
        for (int i = 0; i < n; i++) {
            group[i] = groups.find(node[i]);
        }
        final int beforeGroup = beforeNode < 0 ? -1 : groups.find(beforeNode);

        // longest ago first: log(1 + minutes since played), plus a random nudge
        final double[] score = new double[n];
        for (int i = 0; i < n; i++) {
            final long played = facts.lastPlayed(songs.get(i));
            final double minutes = played <= 0 ? CAP_MINUTES
                    : Math.min(CAP_MINUTES, Math.max(0, (now - played) / 60000.0));
            score[i] = Math.log1p(minutes) + random.nextDouble() * NUDGE;
        }
        final Integer[] byAge = new Integer[n];
        for (int i = 0; i < n; i++) {
            byAge[i] = i;
        }
        Arrays.sort(byAge, (a, b) -> Double.compare(score[b], score[a]));

        // a song in the list twice (or the one playing before) plays again only after the rest
        final Set<String> seen = new HashSet<>();
        if (before != null) {
            seen.add(facts.id(before));
        }
        final List<Integer> first = new ArrayList<>(n);
        final List<Integer> again = new ArrayList<>();
        for (final int i : byAge) {
            (seen.add(facts.id(songs.get(i))) ? first : again).add(i);
        }

        final List<Integer> once = spread(first, group, beforeGroup, groups.size());
        final int last = once.isEmpty() ? beforeGroup : group[once.get(once.size() - 1)];
        List<Integer> twice = spread(again, group, last, groups.size());
        if (!twice.isEmpty() && last >= 0 && group[twice.get(0)] == last) {
            // the repeats start with the artist the first time round ended with
            final int moved = endAwayFrom(once, group, beforeGroup, last);
            if (moved != last) {
                twice = spread(again, group, moved, groups.size());
            }
        }
        final List<T> out = new ArrayList<>(n);
        for (final int i : once) {
            out.add(songs.get(i));
        }
        for (final int i : twice) {
            out.add(songs.get(i));
        }
        return out;
    }

    /**
     * The pending songs in their order, except that a song is passed over (for the next one that
     * keeps the fewest same-group neighbours) when taking it now would mean more of them than
     * the songs need.
     *
     * @param prev the group of the song before them, or -1
     */
    private static List<Integer> spread(final List<Integer> pending, final int[] group,
                                        final int prev, final int groupCount) {
        final List<Integer> out = new ArrayList<>(pending.size());
        int last = prev;
        int left = pending.size();
        final int[] count = new int[groupCount];
        for (final int i : pending) {
            count[group[i]]++;
        }
        final int[] groupsWith = new int[left + 1];   // how many groups have each count
        int max = 0;
        for (final int c : count) {
            if (c > 0) {
                groupsWith[c]++;
                max = Math.max(max, c);
            }
        }
        final int[] triedAt = new int[groupCount];
        final List<Integer> rest = new ArrayList<>(pending);
        int step = 0;
        while (!rest.isEmpty()) {
            step++;
            final int fewest = neighbours(left, max,
                    last >= 0 && count[last] == max && groupsWith[max] == 1);
            int best = -1;
            int bestCost = Integer.MAX_VALUE;
            for (int j = 0; j < rest.size(); j++) {
                final int g = group[rest.get(j)];
                if (triedAt[g] == step) {
                    continue;   // the group's earliest song was tried already
                }
                triedAt[g] = step;
                // after taking this song: the most songs one group has, and whether only this
                // song's group has that many
                final int maxAfter;
                final boolean aloneAfter;
                if (count[g] == max && groupsWith[max] == 1) {
                    maxAfter = max - 1;
                    aloneAfter = groupsWith[max - 1] == 0;
                } else {
                    maxAfter = max;
                    aloneAfter = false;
                }
                final int cost = (g == last ? 1 : 0) + neighbours(left - 1, maxAfter, aloneAfter);
                if (cost < bestCost) {
                    bestCost = cost;
                    best = j;
                    if (cost <= fewest) {
                        break;
                    }
                }
            }
            final int i = rest.remove(best);
            final int g = group[i];
            groupsWith[count[g]]--;
            count[g]--;
            if (count[g] > 0) {
                groupsWith[count[g]]++;
            }
            if (groupsWith[max] == 0) {
                max--;
            }
            left--;
            last = g;
            out.add(i);
        }
        return out;
    }

    /**
     * Moves the latest song that can go without leaving two of one group together, and isn't of
     * group {@code avoid} nor of the last song's group, to the end of {@code order}: so that it
     * no longer ends with that group. Returns the group it ends with now.
     */
    private static int endAwayFrom(final List<Integer> order, final int[] group, final int before,
                                   final int avoid) {
        final int n = order.size();
        final int lastGroup = group[order.get(n - 1)];
        for (int j = n - 2; j >= 0; j--) {
            final int g = group[order.get(j)];
            if (g == avoid || g == lastGroup) {
                continue;
            }
            final int left = j == 0 ? before : group[order.get(j - 1)];
            if (left >= 0 && left == group[order.get(j + 1)]) {
                continue;
            }
            order.add(order.remove(j));
            return g;
        }
        return lastGroup;
    }

    /**
     * The fewest back-to-back pairs from one group that {@code left} songs can have, after the
     * song before them, when the biggest group has {@code max} of them.
     *
     * @param alone whether the song before is from the biggest group, and no other group is as
     *              big (then the songs can't start with that group)
     */
    static int neighbours(final int left, final int max, final boolean alone) {
        if (left == 0) {
            return 0;
        }
        return Math.max(0, alone ? 2 * max - left : 2 * max - left - 1);
    }

    /** Who one song is by, on its own (as in a list of one). */
    static List<String> artists(final String uploader, final String title) {
        return artistsOf(List.of(""), Collections.singletonList(uploader),
                Collections.singletonList(title)).get(0);
    }

    /**
     * Who each song of a list is by: the names (made comparable) of its uploader and of the
     * artists its title names. Read with the whole list: which side of a title's dash names the
     * artist is the side whose names other songs share (decided for each uploader's songs, a
     * channel keeps to one way, else for the whole list), and an uploader whose titles name
     * different artists is left out for the songs whose titles name one.
     */
    static List<List<String>> artistsOf(final List<String> ids, final List<String> uploaders,
                                        final List<String> titles) {
        final int n = ids.size();
        final String[] by = new String[n];
        final List<List<String>> front = new ArrayList<>(n);
        final List<List<String>> back = new ArrayList<>(n);
        final Map<String, List<Integer>> songsOf = new HashMap<>();
        final List<Integer> all = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            by[i] = uploaderName(uploaders.get(i));
            final String[] sides = sides(titles.get(i));
            front.add(sides == null ? List.of() : names(sides[0], false));
            back.add(sides == null ? List.of() : names(sides[1], true));
            if (by[i] != null) {
                List<Integer> list = songsOf.get(by[i]);
                if (list == null) {
                    list = new ArrayList<>();
                    songsOf.put(by[i], list);
                }
                list.add(i);
            }
            all.add(i);
        }
        final boolean lastInList = shared(ids, back, all) > shared(ids, front, all);
        final Map<String, Boolean> last = new HashMap<>();
        for (final Map.Entry<String, List<Integer>> e : songsOf.entrySet()) {
            final int f = shared(ids, front, e.getValue());
            final int b = shared(ids, back, e.getValue());
            last.put(e.getKey(), f == b ? lastInList : b > f);
        }
        final List<List<String>> named = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            final Boolean useBack = by[i] == null ? null : last.get(by[i]);
            named.add((useBack == null ? lastInList : useBack) ? back.get(i) : front.get(i));
        }
        // an uploader whose songs' titles name different artists: a label, a lyrics channel
        final Map<String, String> firstNamed = new HashMap<>();
        final Set<String> compilations = new HashSet<>();
        for (int i = 0; i < n; i++) {
            if (by[i] != null && !named.get(i).isEmpty()) {
                final String name = named.get(i).get(0);
                final String earlier = firstNamed.get(by[i]);
                if (earlier == null) {
                    firstNamed.put(by[i], name);
                } else if (!earlier.equals(name)) {
                    compilations.add(by[i]);
                }
            }
        }
        final List<List<String>> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            final List<String> names = new ArrayList<>(3);
            if (by[i] != null && (named.get(i).isEmpty() || !compilations.contains(by[i]))) {
                names.add(by[i]);
            }
            for (final String name : named.get(i)) {
                if (!names.contains(name)) {
                    names.add(name);
                }
            }
            out.add(names);
        }
        return out;
    }

    /** How many of these songs (different ones) have a name on that side that another has. */
    private static int shared(final List<String> ids, final List<List<String>> side,
                              final List<Integer> songs) {
        final Map<String, Set<String>> songsNamed = new HashMap<>();
        for (final int i : songs) {
            for (final String name : side.get(i)) {
                Set<String> set = songsNamed.get(name);
                if (set == null) {
                    set = new HashSet<>();
                    songsNamed.put(name, set);
                }
                set.add(ids.get(i));
            }
        }
        final Set<String> sharing = new HashSet<>();
        for (final Set<String> set : songsNamed.values()) {
            if (set.size() > 1) {
                sharing.addAll(set);
            }
        }
        return sharing.size();
    }

    /** The uploader's name made comparable, or null if it says nothing. */
    private static String uploaderName(final String uploader) {
        String name = uploader == null ? "" : uploader;
        final int dot = name.indexOf(" · ");   // Home Media: "Artist · Album", "Show · S1 E2"
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        final List<String> out = new ArrayList<>(1);
        addArtist(out, name);
        return out.isEmpty() ? null : out.get(0);
    }

    /** A title's text before its first dash and after its last, or null if it has none. */
    private static String[] sides(final String title) {
        if (title == null) {
            return null;
        }
        final String t = TRACK_NUMBER.matcher(title).replaceFirst("");
        final Matcher dash = DASH.matcher(t);
        if (!dash.find()) {
            return null;
        }
        final String front = t.substring(0, dash.start());
        int end = dash.end();
        while (dash.find()) {
            end = dash.end();
        }
        return new String[] {front, t.substring(end)};
    }

    /** The names on one side of a title's dash (none if it says which version it is). */
    private static List<String> names(final String side, final boolean afterDash) {
        final List<String> out = new ArrayList<>(2);
        final String s = BRACKETS.matcher(side).replaceAll("").trim();
        if (s.isEmpty() || s.length() > 60 || afterDash && isVersion(s)) {
            return out;
        }
        for (final String name : ARTIST_SPLIT.split(s)) {
            addArtist(out, name);
        }
        return out;
    }

    private static boolean isVersion(final String s) {
        for (final String word : s.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (VERSION_WORDS.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static void addArtist(final List<String> out, final String name) {
        final String key = normalize(name);
        if (!NOBODY.contains(key) && !onlyDigits(key) && !out.contains(key)) {
            out.add(key);
        }
    }

    /** A year or a track number ("2001", "01 - Intro") says nothing about who it's by. */
    private static boolean onlyDigits(final String s) {
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /** "Taylor Swift - Topic", "TaylorSwiftVEVO", "Taylor Swift Official" → "taylorswift". */
    static String normalize(final String name) {
        String s = TOPIC.matcher(name.toLowerCase(Locale.ROOT)).replaceAll("");
        s = s.replaceAll("[^\\p{L}\\p{N}]+", "");
        for (final String tail : new String[] {"vevo", "official"}) {
            if (s.endsWith(tail) && s.length() > tail.length()) {
                s = s.substring(0, s.length() - tail.length());
            }
        }
        return s;
    }

    /** Songs by the same artist, found through the names they share (union-find). */
    private static final class Groups {
        private final Map<String, Integer> byName = new HashMap<>();
        private int[] parent = new int[16];
        private int size;

        /** A song: its own node, joined to every song that shares an artist with it. */
        int add(final List<String> artists) {
            if (size == parent.length) {
                parent = Arrays.copyOf(parent, size * 2);
            }
            final int node = size++;
            parent[node] = node;
            for (final String artist : artists) {
                final Integer other = byName.putIfAbsent(artist, node);
                if (other != null) {
                    union(node, other);
                }
            }
            return node;
        }

        int find(final int x) {
            int root = x;
            while (parent[root] != root) {
                root = parent[root];
            }
            int at = x;
            while (parent[at] != root) {
                final int next = parent[at];
                parent[at] = root;
                at = next;
            }
            return root;
        }

        private void union(final int a, final int b) {
            final int ra = find(a);
            final int rb = find(b);
            if (ra != rb) {
                parent[ra] = rb;
            }
        }

        int size() {
            return size;
        }
    }
}
