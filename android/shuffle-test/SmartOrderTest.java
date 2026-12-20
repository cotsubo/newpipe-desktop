package org.schabi.newpipe.shuffle;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Checks Smart shuffle's order (SmartOrder) on a computer: android/shuffle-test/run.sh.
 * Exits with 1 and says what failed if anything does.
 */
public final class SmartOrderTest {
    private static final long NOW = 1_800_000_000_000L;
    private static final long MINUTE = 60_000L;
    private static final long DAY = 24 * 60 * MINUTE;
    private static int failures;

    /** A song in a test. */
    static final class Song {
        final String url;
        final String uploader;
        final String title;
        final long lastPlayed;

        Song(final String url, final String uploader, final String title, final long lastPlayed) {
            this.url = url;
            this.uploader = uploader;
            this.title = title;
            this.lastPlayed = lastPlayed;
        }

        @Override
        public String toString() {
            return url + " (" + uploader + ")";
        }
    }

    static final SmartOrder.Facts<Song> FACTS = new SmartOrder.Facts<>() {
        @Override
        public String id(final Song s) {
            return s.url;
        }

        @Override
        public String uploader(final Song s) {
            return s.uploader;
        }

        @Override
        public String title(final Song s) {
            return s.title;
        }

        @Override
        public long lastPlayed(final Song s) {
            return s.lastPlayed;
        }
    };

    public static void main(final String[] args) {
        neighboursIsTheFewestPossible();
        sameSongsInANewOrder();
        noArtistTwiceInARowWhenTheListAllowsIt();
        justPlayedLastNotLatelyFirst();
        neverPlayedIsRandom();
        aSongTwicePlaysAgainLast();
        repeatsDontStartWithTheLastArtist();
        theSongBeforeCounts();
        artistNames();
        artistNamesInAList();
        manySongsAreQuick();
        if (failures > 0) {
            System.out.println(failures + " check(s) failed");
            System.exit(1);
        }
        System.out.println("Smart shuffle: all checks passed");
    }

    private static void check(final boolean ok, final String what) {
        if (!ok) {
            failures++;
            System.out.println("FAILED: " + what);
        }
    }

    /** neighbours() against every way of ordering small lists. */
    private static void neighboursIsTheFewestPossible() {
        final Random random = new Random(1);
        for (int t = 0; t < 3000; t++) {
            final int groups = 1 + random.nextInt(4);
            final int[] counts = new int[groups];
            int left = 0;
            for (int g = 0; g < groups; g++) {
                counts[g] = random.nextInt(5);
                left += counts[g];
            }
            for (int prev = -1; prev <= groups; prev++) {   // none, each group, another group
                final int best = fewest(counts.clone(), prev, new HashMap<>());
                int max = 0;
                int atMax = 0;
                for (final int c : counts) {
                    if (c > max) {
                        max = c;
                        atMax = 1;
                    } else if (c == max && c > 0) {
                        atMax++;
                    }
                }
                final boolean alone = prev >= 0 && prev < groups && counts[prev] == max
                        && atMax == 1 && max > 0;
                final int formula = SmartOrder.neighbours(left, max, alone);
                check(formula == best, "neighbours(" + Arrays.toString(counts) + ", prev " + prev
                        + ") = " + formula + ", the fewest possible is " + best);
            }
        }
    }

    private static int fewest(final int[] counts, final int prev, final Map<String, Integer> memo) {
        final String key = Arrays.toString(counts) + prev;
        final Integer known = memo.get(key);
        if (known != null) {
            return known;
        }
        int best = Integer.MAX_VALUE;
        boolean any = false;
        for (int g = 0; g < counts.length; g++) {
            if (counts[g] > 0) {
                any = true;
                counts[g]--;
                best = Math.min(best, (g == prev ? 1 : 0) + fewest(counts, g, memo));
                counts[g]++;
            }
        }
        final int result = any ? best : 0;
        memo.put(key, result);
        return result;
    }

    /** A list with the given number of songs by each artist (artist i is "Artist i"). */
    private static List<Song> songs(final int[] byArtist, final Random random) {
        final List<Song> out = new ArrayList<>();
        int n = 0;
        for (int a = 0; a < byArtist.length; a++) {
            for (int k = 0; k < byArtist[a]; k++) {
                final long played = random.nextInt(3) == 0 ? 0
                        : NOW - (long) (random.nextDouble() * 60 * DAY);
                out.add(new Song("https://example.com/" + n++, "Artist " + a, "Song " + n,
                        played));
            }
        }
        java.util.Collections.shuffle(out, random);
        return out;
    }

    private static int backToBack(final List<Song> order) {
        int pairs = 0;
        for (int i = 1; i < order.size(); i++) {
            if (order.get(i).uploader.equals(order.get(i - 1).uploader)) {
                pairs++;
            }
        }
        return pairs;
    }

    private static void sameSongsInANewOrder() {
        final Random random = new Random(2);
        for (int t = 0; t < 500; t++) {
            final List<Song> list = songs(new int[] {random.nextInt(6), random.nextInt(6),
                    random.nextInt(6), random.nextInt(3)}, random);
            final List<Song> order = SmartOrder.order(list, null, FACTS, NOW, random);
            final Map<Song, Integer> seen = new IdentityHashMap<>();
            for (final Song s : order) {
                seen.merge(s, 1, Integer::sum);
            }
            boolean once = order.size() == list.size();
            for (final Song s : list) {
                once &= seen.getOrDefault(s, 0) == 1;
            }
            check(once, "every song exactly once: " + list + " became " + order);
        }
    }

    private static void noArtistTwiceInARowWhenTheListAllowsIt() {
        final Random random = new Random(3);
        for (int t = 0; t < 3000; t++) {
            final int artists = 1 + random.nextInt(6);
            final int[] byArtist = new int[artists];
            int n = 0;
            int max = 0;
            for (int a = 0; a < artists; a++) {
                byArtist[a] = random.nextInt(7);
                n += byArtist[a];
                max = Math.max(max, byArtist[a]);
            }
            final List<Song> list = songs(byArtist, random);
            final List<Song> order = SmartOrder.order(list, null, FACTS, NOW, random);
            final int needed = Math.max(0, 2 * max - n - 1);
            check(backToBack(order) == needed, Arrays.toString(byArtist) + ": " + backToBack(order)
                    + " back to back, the fewest possible is " + needed + ": " + order);
        }
        // the phone test: four songs by one artist (named four ways) among eight by others
        final List<Song> list = new ArrayList<>();
        list.add(new Song("a1", "Adele", "Hello", 0));
        list.add(new Song("a2", "Adele - Topic", "Skyfall", 0));
        list.add(new Song("a3", "AdeleVEVO", "Rolling in the Deep", 0));
        list.add(new Song("a4", "Lyrics Channel", "Adele - Someone Like You", 0));
        for (int k = 0; k < 8; k++) {
            list.add(new Song("o" + k, "Other " + k, "Song " + k, 0));
        }
        for (int t = 0; t < 2000; t++) {
            final List<Song> order = SmartOrder.order(list, null, FACTS, NOW, new Random(t));
            for (int i = 1; i < order.size(); i++) {
                final boolean a = order.get(i).url.startsWith("a");
                final boolean b = order.get(i - 1).url.startsWith("a");
                check(!(a && b), "two Adele songs in a row: " + order);
            }
        }
    }

    private static void justPlayedLastNotLatelyFirst() {
        for (int t = 0; t < 2000; t++) {
            final Random random = new Random(t);
            final List<Song> list = new ArrayList<>();
            for (int k = 0; k < 17; k++) {   // never, or more than a month ago
                list.add(new Song("old" + k, "Artist " + k, "Old " + k,
                        k % 2 == 0 ? 0 : NOW - (40 + k) * DAY));
            }
            list.add(new Song("today1", "Artist A", "Played this morning", NOW - 300 * MINUTE));
            list.add(new Song("now1", "Artist B", "Played 9 minutes ago", NOW - 9 * MINUTE));
            list.add(new Song("now2", "Artist C", "Played 5 minutes ago", NOW - 5 * MINUTE));
            list.add(new Song("now3", "Artist D", "Played 2 minutes ago", NOW - 2 * MINUTE));
            java.util.Collections.shuffle(list, random);
            final List<Song> order = SmartOrder.order(list, null, FACTS, NOW, random);
            final int n = order.size();
            boolean lastThree = true;
            for (int i = n - 3; i < n; i++) {
                lastThree &= order.get(i).url.startsWith("now");
            }
            check(lastThree, "the three just played come last: " + order);
            check(order.get(n - 4).url.equals("today1"),
                    "this morning's song comes just before them: " + order);
        }
    }

    private static void neverPlayedIsRandom() {
        final List<Song> list = new ArrayList<>();
        for (int k = 0; k < 30; k++) {
            list.add(new Song("s" + k, "Artist " + k, "Song " + k, 0));
        }
        final int[] firstAt = new int[30];
        for (int t = 0; t < 3000; t++) {
            final List<Song> order = SmartOrder.order(list, null, FACTS, NOW, new Random(t));
            firstAt[Integer.parseInt(order.get(0).url.substring(1))]++;
        }
        int least = Integer.MAX_VALUE;
        int most = 0;
        for (final int c : firstAt) {
            least = Math.min(least, c);
            most = Math.max(most, c);
        }
        // 100 each on average
        check(least > 50 && most < 160, "never-played songs start at random: " + least + ".."
                + most + " " + Arrays.toString(firstAt));
    }

    private static void aSongTwicePlaysAgainLast() {
        for (int t = 0; t < 500; t++) {
            final List<Song> list = new ArrayList<>();
            for (int k = 0; k < 10; k++) {
                list.add(new Song("s" + k, "Artist " + k, "Song " + k, 0));
            }
            list.add(new Song("s3", "Artist 3", "Song 3", 0));   // in the playlist twice
            final List<Song> order = SmartOrder.order(list, null, FACTS, NOW, new Random(t));
            check(order.get(order.size() - 1).url.equals("s3")
                            && order.subList(0, order.size() - 1).stream()
                            .filter(s -> s.url.equals("s3")).count() == 1,
                    "a song twice: the second time comes after all others: " + order);
        }
    }

    /** The repeats start right after the first time round: not with the artist it ended with. */
    private static void repeatsDontStartWithTheLastArtist() {
        for (int t = 0; t < 1000; t++) {
            final List<Song> list = new ArrayList<>();
            list.add(new Song("a1", "Artist A", "A1", 0));
            list.add(new Song("a2", "Artist A", "A2", NOW - 3 * DAY));
            list.add(new Song("a3", "Artist A", "A3", NOW - MINUTE));   // just played: last
            for (int k = 0; k < 6; k++) {
                list.add(new Song("b" + k, "Artist B" + k, "B" + k, 0));
            }
            list.add(new Song("a1", "Artist A", "A1", 0));   // in the list twice
            final List<Song> order = SmartOrder.order(list, null, FACTS, NOW,
                    new Random(t));
            check(backToBack(order) == 0 && order.get(order.size() - 1).url.equals("a1"),
                    "the repeat doesn't follow the same artist: " + order);
        }
    }

    private static void theSongBeforeCounts() {
        final Song playing = new Song("p", "Artist A", "Playing now", NOW);
        for (int t = 0; t < 500; t++) {
            final List<Song> list = new ArrayList<>();
            list.add(new Song("a1", "Artist A", "A1", 0));
            list.add(new Song("a2", "Artist A", "A2", 0));
            list.add(new Song("b1", "Artist B", "B1", 0));
            list.add(new Song("c1", "Artist C", "C1", 0));
            list.add(new Song("p", "Artist A", "Playing now", NOW));   // its own second copy
            final List<Song> order = SmartOrder.order(list, playing, FACTS, NOW, new Random(t));
            check(!order.get(0).uploader.equals("Artist A"),
                    "the artist playing now doesn't come next: " + order);
            check(order.get(order.size() - 1).url.equals("p"),
                    "the song playing now plays again last: " + order);
        }
    }

    private static void artistNames() {
        check(SmartOrder.normalize("Taylor Swift - Topic").equals("taylorswift"), "- Topic");
        check(SmartOrder.normalize("TaylorSwiftVEVO").equals("taylorswift"), "VEVO");
        check(SmartOrder.normalize("Queen Official").equals("queen"), "Official");
        check(SmartOrder.normalize("Beyoncé").equals("beyoncé"), "accents kept");
        check(SmartOrder.artists("Queen · A Night at the Opera", "Bohemian Rhapsody")
                .equals(List.of("queen")), "Home Media's Artist · Album");
        check(SmartOrder.artists("Trap Nation", "Marshmello & Anne-Marie - FRIENDS")
                        .equals(List.of("trapnation", "marshmello", "annemarie")),
                "a title's artists: " + SmartOrder.artists("Trap Nation",
                        "Marshmello & Anne-Marie - FRIENDS"));
        check(SmartOrder.artists("Lyrics", "Calvin Harris feat. Dua Lipa – One Kiss")
                        .equals(List.of("calvinharris", "dualipa")),
                "feat. and an en dash: " + SmartOrder.artists("Lyrics",
                        "Calvin Harris feat. Dua Lipa – One Kiss"));
        check(SmartOrder.artists("Various Artists · Now 50", "01 - Intro").isEmpty(),
                "Various Artists and track numbers say nothing: "
                        + SmartOrder.artists("Various Artists · Now 50", "01 - Intro"));
        check(SmartOrder.artists("2001 · PG-13", "A Movie").isEmpty(), "a year");
        check(SmartOrder.artists(null, null).isEmpty(), "nothing known");
        check(SmartOrder.artists("AC/DC", "Back In Black").equals(List.of("acdc")), "AC/DC");
        check(SmartOrder.artists("Joel Gustafsson", "6. 10CC - I'm Not in Love")
                        .equals(List.of("joelgustafsson", "10cc")),
                "a track number first: " + SmartOrder.artists("Joel Gustafsson",
                        "6. 10CC - I'm Not in Love"));
        check(SmartOrder.artists("Christopher Selby", "Walter Egan w/ Stevie Nicks - Magnet")
                        .equals(List.of("christopherselby", "walteregan", "stevienicks")),
                "w/: " + SmartOrder.artists("Christopher Selby",
                        "Walter Egan w/ Stevie Nicks - Magnet"));
        check(SmartOrder.artists("a-ha", "a-ha - Take On Me (Official Video)")
                .equals(List.of("aha")), "a hyphen inside a name");
        check(SmartOrder.artists("billyjoelVEVO", "Billy Joel - Piano Man (Official Audio)")
                .equals(List.of("billyjoel")), "VEVO and the title agree");
    }

    private static List<List<String>> read(final List<Song> list) {
        final List<String> ids = new ArrayList<>();
        final List<String> uploaders = new ArrayList<>();
        final List<String> titles = new ArrayList<>();
        for (final Song s : list) {
            ids.add(s.url);
            uploaders.add(s.uploader);
            titles.add(s.title);
        }
        return SmartOrder.artistsOf(ids, uploaders, titles);
    }

    private static void artistNamesInAList() {
        // a compilation channel that writes "Song - Artist": the artists come after the dash,
        // and the channel's own name says nothing
        final String[] singers = {"Don Moen", "Praise Band", "The Maranatha Singers",
                "Paul Baloche", "Darlene Zschech", "Brian Doerksen", "Matt Redman", "Ron Kenoly"};
        final List<Song> worship = new ArrayList<>();
        for (int k = 0; k < 40; k++) {
            worship.add(new Song("w" + k, "Worship Hits Channel", "Song Number " + k + " - "
                    + singers[k % singers.length] + (k == 7 ? " feat. Someone Else" : ""), 0));
        }
        final List<List<String>> names = read(worship);
        check(names.get(0).equals(List.of("donmoen")) && names.get(7).get(0).equals("ronkenoly"),
                "Song - Artist, from a compilation channel: " + names.get(0) + " " + names.get(7));
        for (int t = 0; t < 500; t++) {
            final List<Song> order = SmartOrder.order(worship, null, FACTS, NOW, new Random(t));
            for (int i = 1; i < order.size(); i++) {
                final String a = order.get(i - 1).title.replaceAll(".* - | feat.*", "");
                final String b = order.get(i).title.replaceAll(".* - | feat.*", "");
                check(!a.equals(b), "two songs by " + a + " in a row: " + order);
            }
        }
        // a lyrics channel's songs by different artists aren't one artist; an artist's songs on
        // their own channel and on the lyrics channel are
        final List<Song> mixed = List.of(
                new Song("m1", "Lyric Vibes", "Adele - Hello", 0),
                new Song("m2", "Lyric Vibes", "Sia - Chandelier", 0),
                new Song("m3", "AdeleVEVO", "Adele - Skyfall (Official Video)", 0),
                new Song("m4", "Sia - Topic", "Elastic Heart", 0));
        final List<List<String>> m = read(mixed);
        check(m.get(0).equals(List.of("adele")) && m.get(1).equals(List.of("sia"))
                        && m.get(2).equals(List.of("adele")) && m.get(3).equals(List.of("sia")),
                "a lyrics channel: " + m);
        // "- Live", "- Remastered 2011" after the dash is a version, not an artist
        final List<Song> live = new ArrayList<>();
        for (int k = 0; k < 9; k++) {
            live.add(new Song("l" + k, "Concerts", "Band " + (k % 3) + " - Song " + k + " - Live",
                    0));
            live.add(new Song("r" + k, "Oldies Vault", "Singer " + (k % 3) + " - Tune " + k
                    + " - Remastered 2011", 0));
        }
        final List<List<String>> l = read(live);
        check(l.get(0).equals(List.of("band0")) && l.get(1).equals(List.of("singer0")),
                "a version after the dash: " + l.get(0) + " " + l.get(1));
        // two channels that write titles the opposite ways, in one list
        final List<Song> both = new ArrayList<>();
        for (int k = 0; k < 6; k++) {
            both.add(new Song("a" + k, "Hymn Uploads", "Hymn " + k + " - Choir " + (k % 2), 0));
            both.add(new Song("b" + k, "Rock Lyrics", "Rocker " + (k % 2) + " - Riff " + k, 0));
        }
        final List<List<String>> two = read(both);
        check(two.get(0).equals(List.of("choir0")) && two.get(1).equals(List.of("rocker0")),
                "each channel's own way: " + two.get(0) + " " + two.get(1));
    }

    private static void manySongsAreQuick() {
        final Random random = new Random(4);
        final int[] byArtist = new int[40];
        Arrays.fill(byArtist, 50);
        byArtist[0] = 900;   // one artist with almost half of 2850 songs
        final List<Song> list = songs(byArtist, random);
        final long start = System.nanoTime();
        final List<Song> order = SmartOrder.order(list, null, FACTS, NOW, random);
        final long millis = (System.nanoTime() - start) / 1_000_000;
        check(order.size() == list.size() && backToBack(order) == 0,
                "2850 songs, 900 by one artist: none back to back (" + backToBack(order) + ")");
        check(millis < 2000, "2850 songs take " + millis + " ms");
        System.out.println("2850 songs in " + millis + " ms");
    }
}
