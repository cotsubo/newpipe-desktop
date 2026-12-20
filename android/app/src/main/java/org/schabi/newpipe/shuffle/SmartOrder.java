package org.schabi.newpipe.shuffle;

import java.util.ArrayList;
import java.util.Arrays;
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
 * Smart shuffle's order (see {@link SmartShuffle}), in plain Java so that android/shuffle-test
 * can check it on a computer:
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
 * · Album") and the artists of a title like "Artist feat. Other - Song". Songs sharing any of
 * these count as one artist.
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
    /** "Artist - Song", "Artist – Song", "Artist — Song": the artist part. */
    private static final Pattern TITLE_ARTIST =
            Pattern.compile("^\\s*(.{1,60}?)\\s+[-–—]\\s+\\S");
    /** A track number before it: "6. 10cc - I'm Not in Love", "07) Artist - Song". */
    private static final Pattern TRACK_NUMBER = Pattern.compile("^\\s*\\d{1,3}\\s*[.)]\\s+");
    /** Between artists in a title: "A, B & C", "A x B", "A feat. B", "A ft B", "A w/ B". */
    private static final Pattern ARTIST_SPLIT = Pattern.compile(
            "\\s*(?:,|&|\\s+[x×]\\s+|\\s+w/|\\b(?:feat|ft|featuring|vs)\\b\\.?)\\s*",
            Pattern.CASE_INSENSITIVE);
    /** Names that say nothing about who a song is by. */
    private static final Set<String> NOBODY = Set.of("", "various", "variousartists", "va",
            "unknown", "unknownartist", "artist", "music", "lyrics");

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

        // who each song is by: songs sharing an uploader or a title's artist are one group
        final Groups groups = new Groups();
        final int[] node = new int[n];
        for (int i = 0; i < n; i++) {
            node[i] = groups.add(facts.uploader(songs.get(i)), facts.title(songs.get(i)));
        }
        final int beforeNode = before == null ? -1
                : groups.add(facts.uploader(before), facts.title(before));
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

        final List<T> out = new ArrayList<>(n);
        final int last = spread(first, group, beforeGroup, groups.size(), songs, out);
        spread(again, group, last, groups.size(), songs, out);
        return out;
    }

    /**
     * Adds the pending songs to {@code out}, in their order except that a song is passed over
     * (for the next one that keeps the fewest same-group neighbours) when taking it now would
     * mean more of them than the songs need.
     *
     * @return the group of the last song added ({@code prev} if none)
     */
    private static <T> int spread(final List<Integer> pending, final int[] group, final int prev,
                                  final int groupCount, final List<T> songs, final List<T> out) {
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
            out.add(songs.get(i));
        }
        return last;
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

    /** Who a song is by: its uploader's and its title's artists, made comparable. */
    static List<String> artists(final String uploader, final String title) {
        final List<String> out = new ArrayList<>(3);
        String by = uploader == null ? "" : uploader;
        final int dot = by.indexOf(" · ");   // Home Media: "Artist · Album", "Show · S1 E2"
        if (dot > 0) {
            by = by.substring(0, dot);
        }
        addArtist(out, by);
        if (title != null) {
            final Matcher m = TITLE_ARTIST.matcher(TRACK_NUMBER.matcher(title).replaceFirst(""));
            if (m.find()) {
                for (final String name : ARTIST_SPLIT.split(m.group(1))) {
                    addArtist(out, name);
                }
            }
        }
        return out;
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
        int add(final String uploader, final String title) {
            if (size == parent.length) {
                parent = Arrays.copyOf(parent, size * 2);
            }
            final int node = size++;
            parent[node] = node;
            for (final String artist : artists(uploader, title)) {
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
