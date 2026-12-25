package org.schabi.newpipe.music;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * The music player's sorting and mixes on a computer (android/music-test/run.sh): genres,
 * what is and isn't music, holidays in their season, mixes that move between genres that sound
 * alike and keep to your listening.
 */
public final class MusicTest {
    private static final ZoneId ZONE = ZoneId.of("America/Chicago");
    private static int failures;
    private static int checks;

    private MusicTest() {
    }

    public static void main(final String[] args) {
        sorting();
        notMusic();
        playlistsAndArtists();
        choices();
        sameSongOnce();
        seasons();
        mixes();
        patterns();
        radioAsks();
        radioTakes();
        radioPlaces();
        radioPlayed();
        if (failures > 0) {
            System.out.println(failures + " of " + checks + " checks FAILED");
            System.exit(1);
        }
        System.out.println("music-test: all " + checks + " checks passed");
    }

    private static void check(final boolean ok, final String what) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAILED: " + what);
        }
    }

    private static MusicSong song(final String title, final String uploader, final long seconds,
                                  final String... playlists) {
        final MusicSong s = new MusicSong(0, "https://www.youtube.com/watch?v="
                + Integer.toHexString((title + uploader).hashCode()), title, uploader);
        s.duration = seconds;
        s.playlists.addAll(List.of(playlists));
        return s;
    }

    private static MusicSong one(final MusicSong s) {
        MusicGenres.classify(new ArrayList<>(List.of(s)));
        return s;
    }

    private static void sorting() {
        final MusicSong cc = one(song("Casting Crowns - Who Am I (Official Lyric Video)",
                "Casting Crowns", 334));
        check(cc.music && "worship".equals(cc.genre), "Casting Crowns is worship: " + cc);
        check("Casting Crowns".equals(cc.artist) && "Who Am I".equals(cc.name),
                "artist and name: " + cc.artist + " / " + cc.name);

        final MusicSong oceans = one(song(
                "Oceans (Where Feet May Fail) Lyric Video - Hillsong UNITED", "Hillsong UNITED",
                540));
        check("worship".equals(oceans.genre) && "Hillsong UNITED".equals(oceans.artist)
                        && "Oceans (Where Feet May Fail)".equals(oceans.name),
                "Song - Artist: " + oceans.artist + " / " + oceans.name);

        final MusicSong fan = one(song("Who Am I - Casting Crowns (w/ lyrics)", "chabel1982",
                338));
        check(fan.music && "worship".equals(fan.genre) && "Casting Crowns".equals(fan.artist)
                && "Who Am I".equals(fan.name), "a fan's upload: " + fan + " " + fan.artist
                + " / " + fan.name);

        final MusicSong vevo = one(song("MercyMe - Greater (Official Lyric Video)",
                "mercymeVEVO", 246));
        check("worship".equals(vevo.genre) && "MercyMe".equals(vevo.artist),
                "a VEVO channel: " + vevo + " " + vevo.artist);

        final MusicSong garden = one(song("In the Garden", "Alan Jackson - Topic", 186));
        check("gospel".equals(garden.genre), "a hymn by a country singer is gospel: " + garden);

        final MusicSong hymn = one(song("It Is Well With My Soul", "Audrey Assad", 290));
        check("hymns".equals(hymn.genre), "a hymn's title: " + hymn);

        final MusicSong oldies = one(song("Billy Joel - Uptown Girl (Official Video)",
                "billyjoelVEVO", 203));
        check("oldies".equals(oldies.genre) && "Billy Joel".equals(oldies.artist),
                "oldies: " + oldies + " " + oldies.artist);

        final MusicSong classical = one(song("Chopin - Nocturne Op. 9 No. 2", "Classical Tunes",
                270));
        check("classical".equals(classical.genre), "classical: " + classical);

        final MusicSong wham = one(song("Last Christmas", "Wham! - Topic", 263));
        check("christmas".equals(wham.genre) && "christmas:popular".equals(wham.flowGroup()),
                "Last Christmas is a Christmas classic: " + wham + " " + wham.flowGroup());

        final MusicSong holy = one(song("O Holy Night (Live)", "Hillsong Worship", 300));
        check("christmas".equals(holy.genre) && "christmas:sacred".equals(holy.flowGroup()),
                "O Holy Night is a carol: " + holy + " " + holy.flowGroup());

        final MusicSong dance = one(song("Sak Noel - Loca People (Official Video)",
                "SakNoelVEVO", 210));
        check(!"christmas".equals(dance.genre), "Sak Noel is not Christmas: " + dance);

        final MusicSong quoted = one(song("Chris Renzema - \"God Be\" (Official Audio)",
                "Chris Renzema", 263));
        check("Chris Renzema".equals(quoted.artist) && "God Be".equals(quoted.name),
                "quotes: " + quoted.artist + " / " + quoted.name);

        final MusicSong byLine = one(song("I'll Fly Away By Alan Jackson", "Goober Sir", 131));
        check("Alan Jackson".equals(byLine.artist) && "I'll Fly Away".equals(byLine.name),
                "Song By Artist: " + byLine.artist + " / " + byLine.name);

        final MusicSong home = new MusicSong(5, "http://home/web/#/details?id=1", "Gravity",
                "John Mayer · Continuum");
        home.audioOnly = true;
        home.albumArtist = "John Mayer";
        home.album = "Continuum";
        home.serverGenres.add("Blues Rock");
        home.serverGenres.add("Pop");
        one(home);
        check(home.music && "John Mayer".equals(home.artist), "a Home Media song: " + home);
    }

    private static void notMusic() {
        final MusicSong sermon = one(song("The Prodigal Son - Sermon by R.C. Sproul",
                "Ligonier Ministries", 2400));
        check(!sermon.music, "a sermon is not music: " + sermon);
        final MusicSong news = one(song("Rare Breed Responds", "John Crump News", 163));
        check(!news.music, "a news clip is not music: " + news);
        final MusicSong police = one(song("Claude AI Filed a Fake Murder Tip to the Police",
                "Tech News Daily", 300));
        check(!police.music && !"The Police".equals(police.artist),
                "a headline ending in a band's name: " + police + " " + police.artist);
        final MusicSong log = one(song(
                "Relaxing Crackling Fireplace 4K ~ Holiday Yule Log Christmas Ambience (No Music)",
                "Relax with TV Backgrounds", 28800));
        check(!log.music, "a yule log is not music: " + log);
        final MusicSong debate = one(song("Who Controls Salvation? - White vs Bryson",
                "Alpha & Omega Ministries", 10064));
        check(!debate.music, "a debate is not music: " + debate);
    }

    private static void playlistsAndArtists() {
        final List<MusicSong> songs = new ArrayList<>();
        // a playlist named for its genre
        final MusicSong named = song("Dirt Road Anthem Cover - Joe Smith", "Joe Smith Music",
                230, "country");
        songs.add(named);
        // a playlist that is mostly worship: its unknown songs become worship
        for (final String t : new String[]{"Chris Tomlin - Good Good Father",
                "Phil Wickham - Living Hope", "MercyMe - I Can Only Imagine",
                "Kari Jobe - Forever", "Hillsong UNITED - So Will I"}) {
            songs.add(song(t + " (Official Lyric Video)", "Fan Lyrics", 300, "**"));
        }
        final MusicSong unknown = song("Grace Upon Grace (Lyric Video)", "Some Church Band",
                280, "**");
        songs.add(unknown);
        // talks in a playlist of talks stay talks
        for (int i = 0; i < 5; i++) {
            songs.add(song("Romans " + (i + 1) + " Bible Study Session", "Grace Church", 3000,
                    "studies"));
        }
        MusicGenres.classify(songs);
        check("country".equals(named.genre), "a song in your 'country' playlist: " + named);
        check(unknown.music && "worship".equals(unknown.genre),
                "an unknown song in a worship playlist: " + unknown);
        check(!songs.get(songs.size() - 1).music, "a Bible study is not music");
    }

    private static void choices() {
        final MusicSong talk = song("Casting Crowns - Who Am I (Official Video)",
                "Casting Crowns", 334);
        talk.override = MusicGenres.NOT_MUSIC;
        one(talk);
        check(!talk.music, "your choice 'not music' wins");
        final MusicSong hymn = song("Casting Crowns - Who Am I (Official Video)",
                "Casting Crowns", 334);
        hymn.override = "hymns";
        one(hymn);
        check("hymns".equals(hymn.genre), "your choice of genre wins");
    }

    private static void sameSongOnce() {
        final List<MusicSong> songs = new ArrayList<>();
        final MusicSong topic = song("All I Want for Christmas Is You", "Mariah Carey - Topic",
                241, "christmas");
        topic.plays = 3;
        final MusicSong lyrics = song("Mariah Carey - All I Want For Christmas Is You (Lyrics)",
                "7clouds", 242);
        lyrics.plays = 2;
        lyrics.lastPlayed = 1000;
        final MusicSong audio = song(
                "Mariah Carey - All I Want for Christmas Is You (Official Audio)", "Some Fan", 241);
        songs.add(topic);
        songs.add(lyrics);
        songs.add(audio);
        MusicGenres.classify(songs);
        final List<MusicSong> distinct = MusicGenres.distinct(songs);
        check(distinct.size() == 1, "one song, uploaded three times: " + distinct);
        check(distinct.get(0) == topic && topic.plays == 5 && topic.lastPlayed == 1000,
                "the version in your playlist stands for all, plays added up");

        // a song on Home Media that has played: in the server's list, and in the history, which
        // knows only "Artist · Album"
        final MusicSong server = new MusicSong(5, "home/1", "Shenandoah", "The Stand-ins · Rivers");
        server.albumArtist = "The Stand-ins";
        server.album = "Rivers";
        server.serverGenres.add("Folk");
        server.audioOnly = true;
        server.plays = 3;
        final MusicSong played = new MusicSong(5, "home/1", "Shenandoah", "The Stand-ins · Rivers");
        played.audioOnly = true;
        played.plays = 2;
        played.lastPlayed = 7;
        played.playlists.add("Rivers and hills");
        final List<MusicSong> both = new ArrayList<>(List.of(played, server));
        MusicGenres.classify(both);
        final List<MusicSong> once = MusicGenres.distinct(both);
        check(once.size() == 1, "a played Home Media song is there once: " + once);
        check(once.get(0).artist.equals("The Stand-ins") && once.get(0).album.equals("Rivers")
                && once.get(0).genre.equals("folk") && once.get(0).playlists.size() == 1
                && once.get(0).lastPlayed == 7, "with what both know of it");
        check(once.get(0).plays == 3, "the same plays aren't counted twice: "
                + once.get(0).plays);
    }

    private static void seasons() {
        final Map<String, Double> dec20 = MusicSeasons.weights(LocalDate.of(2026, 12, 20));
        check(dec20.containsKey("christmas") && dec20.get("christmas") > .5
                && dec20.get("christmas") < 1, "Christmas on Dec 20: " + dec20);
        check(MusicSeasons.weights(LocalDate.of(2026, 12, 25)).get("christmas") == 1.0,
                "Christmas Day counts fully");
        check(!MusicSeasons.weights(LocalDate.of(2027, 7, 15)).containsKey("christmas"),
                "no Christmas in July");
        check(MusicSeasons.weights(LocalDate.of(2027, 7, 4)).get("patriotic") == .6,
                "the Fourth of July");
        check(MusicSeasons.thanksgiving(2026).equals(LocalDate.of(2026, 11, 26)),
                "Thanksgiving 2026 is Nov 26");
        check(!MusicSeasons.weights(LocalDate.of(2026, 11, 20)).containsKey("christmas"),
                "no Christmas before Thanksgiving");
        check(MusicSeasons.weights(LocalDate.of(2026, 11, 27)).get("christmas") == .35,
                "Christmas starts the day after Thanksgiving");
        check(MusicSeasons.easter(2026).equals(LocalDate.of(2026, 4, 5))
                        && MusicSeasons.easter(2027).equals(LocalDate.of(2027, 3, 28)),
                "Easter dates");
        check(MusicSeasons.weights(LocalDate.of(2027, 3, 28)).get("easter") == .8,
                "Easter Sunday");
        check(MusicSeasons.weights(LocalDate.of(2026, 10, 31)).get("halloween") == .6,
                "Halloween");
    }

    /** A library of many genres, each with its songs. */
    private static List<MusicSong> library() {
        final String[][] byGenre = {
                {"Chris Tomlin", "Hillsong UNITED", "Casting Crowns", "MercyMe", "Phil Wickham"},
                {"Selah", "CityAlight", "Sovereign Grace Music", "Fernando Ortega"},
                {"Gaither Vocal Band", "The Isaacs", "Booth Brothers"},
                {"George Strait", "Alan Jackson", "Randy Travis", "Luke Combs"},
                {"Billy Joel", "Bee Gees", "Elton John", "Fleetwood Mac"},
                {"Foo Fighters", "Linkin Park", "Green Day"},
                {"Coldplay", "Adele", "Ed Sheeran", "Taylor Swift"},
                {"Bach", "Mozart", "Beethoven", "Vivaldi"},
        };
        final List<MusicSong> songs = new ArrayList<>();
        int n = 0;
        for (final String[] artists : byGenre) {
            for (final String a : artists) {
                for (int i = 0; i < 6; i++) {
                    final MusicSong s = song(a + " - Song " + (n++) + " (Official Audio)", a,
                            200 + i);
                    s.order = n;
                    songs.add(s);
                }
            }
        }
        final String[] christmas = {"Last Christmas|Wham! - Topic",
                "Jingle Bell Rock|Bobby Helms - Topic", "White Christmas|Bing Crosby - Topic",
                "Feliz Navidad|José Feliciano - Topic",
                "Rockin' Around The Christmas Tree|Brenda Lee - Topic",
                "All I Want for Christmas Is You|Mariah Carey - Topic",
                "It's Beginning To Look A Lot Like Christmas|Michael Bublé - Topic",
                "Silent Night|Selah - Topic", "O Holy Night|Hillsong Worship - Topic",
                "Joy to the World|Chris Tomlin - Topic", "O Come All Ye Faithful|CityAlight - Topic",
                "Hark the Herald Angels Sing|Casting Crowns - Topic",
                "Away in a Manger|Fernando Ortega - Topic",
                "What Child Is This|Selah - Topic", "The First Noel|Phil Wickham - Topic",
                "Silver Bells|Elvis Presley - Topic", "Blue Christmas|Elvis Presley - Topic",
                "Sleigh Ride|The Ronettes - Topic", "Winter Wonderland|Michael Bublé - Topic",
                "Let It Snow|Dean Martin - Topic", "Mary Did You Know|Pentatonix - Topic",
                "Little Drummer Boy|for KING & COUNTRY - Topic"};
        for (final String c : christmas) {
            final String[] p = c.split("\\|");
            songs.add(song(p[0], p[1], 220));
        }
        MusicGenres.classify(songs);
        return MusicGenres.distinct(songs);
    }

    private static long at(final String when) {
        return ZonedDateTime.of(LocalDateTime.parse(when), ZONE).toInstant().toEpochMilli();
    }

    private static void mixes() {
        final List<MusicSong> lib = library();
        final Map<String, Integer> counts = MusicGenres.counts(lib);
        check(counts.getOrDefault("worship", 0) >= 25 && counts.getOrDefault("classical", 0) >= 20
                && counts.getOrDefault("christmas", 0) >= 20, "the library sorted: " + counts);

        // July: no Christmas
        for (final String when : new String[]{"2027-07-15T20:00", "2027-07-16T08:00"}) {
            final long now = at(when);
            for (final MusicMix.Mix m : MusicMix.madeForYou(lib, MusicPatterns.none(), now,
                    ZONE)) {
                for (final MusicSong s : m.songs) {
                    check(!"christmas".equals(s.genre), "no Christmas song in " + m.title
                            + " in July: " + s);
                }
                // Recently added and Rediscover hold what they hold: unlike genres meet once
                checkMix(m, when, "now".equals(m.key) || m.key.startsWith("genre:") ? 0 : 2);
            }
        }
        // a week before Christmas: Christmas takes its share, carols next to hymns and worship
        for (final String when : new String[]{"2026-12-18T19:00", "2026-12-24T19:00",
                "2026-12-21T07:00"}) {
            final long now = at(when);
            final MusicMix.Mix mix = MusicMix.forNow(lib, MusicPatterns.none(), now, ZONE,
                    new Random(when.hashCode()));
            int xmas = 0;
            for (final MusicSong s : mix.songs) {
                if ("christmas".equals(s.genre)) {
                    xmas++;
                }
            }
            check(xmas >= mix.songs.size() * .4, when + ": Christmas songs " + xmas + " of "
                    + mix.songs.size());
            checkMix(mix, when);
        }
        final MusicMix.Mix christmas = MusicMix.holiday("christmas", lib, MusicPatterns.none(),
                at("2026-12-20T20:00"), new Random(1));
        check(christmas.songs.size() >= 20, "the Christmas mix has them all");
        checkMix(christmas, "Christmas mix");

        // a genre's mix: mostly that genre, with its neighbours
        final MusicMix.Mix worship = MusicMix.genre("worship", lib, MusicPatterns.none(),
                at("2027-03-14T09:00"), ZONE, new Random(2));
        int own = 0;
        for (final MusicSong s : worship.songs) {
            own += "worship".equals(s.genre) ? 1 : 0;
            check(MusicGenres.similarity("worship", s.flowGroup()) >= .5,
                    "the worship mix keeps to worship and what sounds like it: " + s);
        }
        check(own >= worship.songs.size() * .6, "the worship mix is mostly worship");
        checkMix(worship, "worship mix");

        // flow: every song once, in runs
        final List<MusicSong> all = new ArrayList<>();
        for (final MusicSong s : lib) {
            if (s.music) {
                all.add(s);
            }
        }
        final List<MusicSong> flowed = MusicMix.flow(all, null, MusicPatterns.none(),
                at("2027-03-14T09:00"), new Random(3));
        check(flowed.size() == all.size() && new HashSet<>(flowed).size() == all.size(),
                "flow plays every song once");
        int runs = 1;
        for (int i = 1; i < flowed.size(); i++) {
            if (!flowed.get(i).flowGroup().equals(flowed.get(i - 1).flowGroup())) {
                runs++;
            }
        }
        check(runs <= 30, "flow plays in runs, not genre by genre: " + runs + " runs");
    }

    private static void checkMix(final MusicMix.Mix m, final String when) {
        checkMix(m, when, 0);
    }

    /**
     * No song twice, at most 50, no more than {@code jumps} jumps between genres unlike each
     * other, no lone song.
     */
    private static void checkMix(final MusicMix.Mix m, final String when, final int jumps) {
        check(m.songs.size() <= MusicMix.LENGTH, m.title + " is at most 50 songs");
        final Set<String> ids = new HashSet<>();
        for (final MusicSong s : m.songs) {
            check(ids.add(s.id()), m.title + " (" + when + ") has a song twice: " + s);
        }
        int jumped = 0;
        final StringBuilder seen = new StringBuilder();
        for (int i = 1; i < m.songs.size(); i++) {
            final String a = m.songs.get(i - 1).flowGroup();
            final String b = m.songs.get(i).flowGroup();
            if (MusicGenres.similarity(a, b) < .3) {
                jumped++;
                seen.append(' ').append(a).append(" → ").append(b);
            }
        }
        check(jumped <= jumps, m.title + " (" + when + ") jumps" + seen);
        // runs are at least two songs long (but the very last may be one)
        int run = 1;
        for (int i = 1; i < m.songs.size(); i++) {
            if (m.songs.get(i).flowGroup().equals(m.songs.get(i - 1).flowGroup())) {
                run++;
            } else {
                check(run >= 2, m.title + " (" + when + ") has a lone "
                        + m.songs.get(i - 1).flowGroup() + " song");
                run = 1;
            }
        }
    }

    private static void patterns() {
        final List<MusicSong> lib = library();
        // every Sunday morning for two months: hymns; weekday evenings: rock
        final List<MusicPatterns.Play> plays = new ArrayList<>();
        final List<MusicSong> hymns = new ArrayList<>();
        final List<MusicSong> rock = new ArrayList<>();
        for (final MusicSong s : lib) {
            if ("hymns".equals(s.genre)) {
                hymns.add(s);
            } else if ("rock".equals(s.genre)) {
                rock.add(s);
            }
        }
        for (int week = 1; week <= 8; week++) {
            final long sunday = at("2027-03-14T09:00") - week * 7L * 86_400_000L;
            for (int i = 0; i < 6; i++) {
                final MusicSong s = hymns.get((week * 6 + i) % hymns.size());
                plays.add(new MusicPatterns.Play(sunday + i * 240_000L, s.id(), "hymns", false));
            }
            for (int d = 1; d <= 5; d++) {
                final long evening = at("2027-03-15T21:00") - week * 7L * 86_400_000L
                        + (d - 1) * 86_400_000L;
                for (int i = 0; i < 6; i++) {
                    final MusicSong s = rock.get((week * 30 + d * 6 + i) % rock.size());
                    plays.add(new MusicPatterns.Play(evening + i * 240_000L, s.id(), "rock",
                            false));
                }
            }
        }
        final MusicPatterns p = new MusicPatterns(plays, ZONE);
        final Map<String, Double> sundayMorning = p.groupWeights(at("2027-03-14T09:30"));
        check(sundayMorning.getOrDefault("hymns", 0.0) > sundayMorning.getOrDefault("rock", 0.0),
                "Sunday mornings are for hymns: " + sundayMorning);
        final Map<String, Double> weekdayNight = p.groupWeights(at("2027-03-17T21:30"));
        check(weekdayNight.getOrDefault("rock", 0.0) > weekdayNight.getOrDefault("hymns", 0.0),
                "weekday evenings are for rock: " + weekdayNight);
        // the mixes follow
        int hymnsFirst = 0;
        int rockFirst = 0;
        for (int i = 0; i < 10; i++) {
            final MusicMix.Mix sun = MusicMix.forNow(lib, p, at("2027-03-14T09:30"), ZONE,
                    new Random(i));
            final MusicMix.Mix wed = MusicMix.forNow(lib, p, at("2027-03-17T21:30"), ZONE,
                    new Random(i));
            hymnsFirst += sun.groups.contains("hymns") && !sun.groups.contains("rock") ? 1 : 0;
            rockFirst += wed.groups.contains("rock") && !wed.groups.contains("hymns") ? 1 : 0;
            checkMix(sun, "Sunday");
            checkMix(wed, "Wednesday");
        }
        check(hymnsFirst >= 8, "Sunday-morning mixes have hymns, not rock: " + hymnsFirst);
        check(rockFirst >= 8, "weekday-night mixes have rock, not hymns: " + rockFirst);
        // what is playing now leads
        final List<MusicPatterns.Play> justNow = new ArrayList<>(plays);
        final MusicSong country = firstOf(lib, "country");
        justNow.add(new MusicPatterns.Play(at("2027-03-17T21:20"), country.id(), "country",
                false));
        final MusicMix.Mix cont = MusicMix.forNow(lib, new MusicPatterns(justNow, ZONE),
                at("2027-03-17T21:30"), ZONE, new Random(5));
        check("country".equals(cont.groups.get(0)), "the mix goes on from what is playing: "
                + cont.groups);
        // the transitions you make are learned
        check(p.transition("hymns", "hymns") > 0 || p.transition("rock", "rock") > 0,
                "what follows what is learned");
    }

    private static void radioAsks() {
        for (final String key : List.of("now", "christmas", "easter", "genre:worship")) {
            check(MusicRadio.isRadio(key), key + " is a mix the app makes up");
        }
        for (final String key : List.of("rediscover", "recent", "")) {
            check(!MusicRadio.isRadio(key), key + " is only your own songs");
        }
        final List<MusicSong> coming = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            coming.add(one(song("Alan Jackson - Song Number " + i, "Alan Jackson", 200)));
        }
        coming.add(one(song("George Strait - Amarillo By Morning", "George Strait", 175)));
        coming.add(one(song("Chris Tomlin - How Great Is Our God", "Chris Tomlin", 260)));
        final MusicSong playing = one(song("Johnny Cash - Ring of Fire", "Johnny Cash", 160));
        for (int i = 0; i < 20; i++) {
            final List<MusicSong> seeds = MusicRadio.seeds(playing, coming, new Random(i));
            check(seeds.get(0) == playing, "the song playing is asked about first");
            check(seeds.contains(coming.get(31)), "and one of every other genre: " + seeds);
            check(seeds.contains(coming.get(30)), "and other artists: " + seeds);
            check(seeds.size() <= MusicRadio.MOST_SEEDS, "but few: " + seeds.size());
            check(new HashSet<>(seeds).size() == seeds.size(), "each once");
        }
        check(MusicRadio.seeds(playing, List.of(), new Random(1)).equals(List.of(playing)),
                "a song alone is asked about alone");

        // Home Media's songs are looked for by name
        final MusicSong home = new MusicSong(5, "https://server.example/1",
                "Drive (For Daddy Gene)", "Alan Jackson");
        home.name = "Drive (For Daddy Gene)";
        home.artist = "Alan Jackson";
        check(MusicRadio.sameSong(home, "Drive (For Daddy Gene) [Live]", "Alan Jackson - Topic"),
                "found by name and artist");
        check(!MusicRadio.sameSong(home, "Drive", "The Cars"), "not another artist's");
        check(!MusicRadio.sameSong(home, "Chattahoochee", "Alan Jackson"), "not another song");
    }

    private static void radioTakes() {
        final MusicSong drive = one(song("Alan Jackson - Drive (Official Music Video)",
                "Alan Jackson", 240));
        final MusicSong tomlin = one(song("Chris Tomlin - How Great Is Our God", "Chris Tomlin",
                260));
        final MusicSong carol = one(song("Nat King Cole - The Christmas Song", "Nat King Cole",
                190));
        final List<MusicSong> queue = List.of(drive, tomlin, carol);
        final MusicRadio.Known known = new MusicRadio.Known();
        for (final MusicSong s : queue) {
            known.add(s);
        }
        known.add(one(song("Randy Travis - Forever And Ever, Amen", "Randy Travis", 210)));
        final MusicSong downloaded = song("Clint Black - Killin' Time", "Clint Black", 170);
        known.add(downloaded.id());

        final MusicSong strait = song("George Strait - Check Yes Or No", "George Strait", 200);
        final Map<MusicSong, List<MusicSong>> found = new java.util.LinkedHashMap<>();
        found.put(drive, List.of(strait,
                song("Randy Travis - Forever And Ever, Amen (Live)", "Randy Travis", 250),
                downloaded,
                song("Alan Jackson - Drive (Lyrics)", "Country Lyrics", 240),
                song("Tim McGraw - Drive (Official Audio)", "Tim McGraw", 240),
                song("George Strait - The Chair", "George Strait", 180),
                song("George Strait - Troubadour", "George Strait", 180),
                song("Brooks & Dunn - Neon Moon", "Brooks & Dunn", 30),
                song("Garth Brooks - The Dance, full concert", "Garth Brooks", 5400),
                song("Dolly Parton - Jolene | Country | Best Of | 2026 | Lyrics", "Dolly Parton",
                        160),
                song("Metallica - Enter Sandman", "Metallica", 330),
                song("Brenda Lee - Rockin' Around The Christmas Tree", "Brenda Lee", 125)));
        found.put(tomlin, List.of(strait,
                song("Matt Redman - 10,000 Reasons (Bless the Lord)", "Matt Redman", 340)));
        found.put(carol, List.of(
                song("Bing Crosby - White Christmas", "Bing Crosby", 180),
                song("Frank Sinatra - My Way", "Frank Sinatra", 275)));
        final List<String> names = new ArrayList<>();
        for (final MusicSong s : MusicRadio.fresh(found, queue, known, Map.of())) {
            check(s.fresh, "marked new: " + s);
            names.add(s.name);
        }
        check(names.contains("Check Yes Or No") && names.contains("White Christmas")
                && names.stream().anyMatch(n -> n.startsWith("10,000 Reasons")),
                "songs that fit are taken: " + names);
        check(names.indexOf("Check Yes Or No") == names.lastIndexOf("Check Yes Or No"),
                "found twice, taken once: " + names);
        for (final String no : List.of("Forever And Ever", "Killin' Time", "Drive", "Neon Moon",
                "The Dance", "Jolene", "Enter Sandman", "Rockin' Around", "My Way")) {
            check(names.stream().noneMatch(n -> n.startsWith(no)), no + " is left out: " + names);
        }

        check("driveforaday".equals(MusicRadio.plainName("Drive For A Day (Live) Remastered 2009")),
                "a song's plain name: " + MusicRadio.plainName("Drive For A Day (Live) Remastered 2009"));
        check("summerof69".equals(MusicRadio.plainName("Summer of '69")), "a year in a name stays");
        // one piece, whoever plays it
        check("op9no2".equals(MusicRadio.opus("Chopin: Nocturne No. 2 in E-Flat, Op. 9 No. 2")),
                "a piece's number");
        check("op27no2".equals(MusicRadio.opus("Nocturne No. 8 in D flat Major, Op. 27,2")),
                "written short");
        check("op72no1".equals(MusicRadio.opus("Nocturne in E Minor, Op. 72 , No. 1")), "with a comma");
        check(MusicRadio.opus("Pop 100 hits").isEmpty() && MusicRadio.opus("Stop 9 times").isEmpty(),
                "not every number");
        final MusicSong nocturne = one(song("Frédéric Chopin - Nocturne in E-flat Major, Op. 9 "
                + "No. 2", "Classical Piano", 270));
        final List<MusicSong> pieces = MusicRadio.fresh(Map.of(nocturne, List.of(
                song("Maria João Pires - Chopin: Nocturne No. 2, Op. 9 No. 2", "Classical", 269),
                song("Claude Debussy - Clair de lune", "Classical Music", 300),
                song("Menahem Pressler - Suite bergamasque: Clair de lune (Piano)",
                        "Classical Music", 370))), List.of(nocturne), new MusicRadio.Known(), Map.of());
        check(pieces.size() == 1 && pieces.get(0).title.startsWith("Claude"),
                "another pianist's of the same piece is not new: " + pieces);

        // two by one artist; more only when there would be too few
        final List<MusicSong> many = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            many.add(song("George Strait - Number " + (char) ('A' + i) + "bout You", "George Strait",
                    200));
        }
        for (int i = 0; i < 40; i++) {
            many.add(song("Country Singer" + (char) ('a' + i % 26) + i + " - Old Truck Song " + i
                    + "th", "Country Singer" + (char) ('a' + i % 26) + i, 200));
        }
        check(byStrait(MusicRadio.fresh(Map.of(drive, many), queue, known, Map.of())) == 2,
                "two by one artist when there are enough others");
        check(byStrait(MusicRadio.fresh(Map.of(drive, many.subList(0, 8)), queue, known,
                Map.of())) == 4, "four when there aren't");
        check(MusicRadio.fresh(Map.of(), queue, known, Map.of()).isEmpty(), "nothing found");

        // your choice of genre counts, and one made while it is in the queue
        final MusicSong chosen = song("George Strait - Blue Clear Sky", "George Strait", 170);
        check(MusicRadio.fresh(Map.of(drive, List.of(chosen)), queue, known,
                Map.of(chosen.id(), MusicGenres.NOT_MUSIC)).isEmpty(), "not music, you said");
        final MusicSong again = MusicRadio.fresh(Map.of(drive, List.of(song("Tracy Byrd - Keeper "
                + "Of The Stars", "Tracy Byrd", 260))), queue, known, Map.of()).get(0);
        MusicRadio.choose(again, "folk");
        check("folk".equals(again.genre), "a new song changes genre: " + again);
    }

    private static int byStrait(final List<MusicSong> songs) {
        int n = 0;
        for (final MusicSong s : songs) {
            n += s.artist.equals("George Strait") ? 1 : 0;
        }
        return n;
    }

    private static MusicSong fresh(final String title, final String who) {
        final MusicSong s = one(song(title, who, 200));
        s.fresh = true;
        return s;
    }

    private static void radioPlaces() {
        final MusicPatterns none = MusicPatterns.none();
        final long now = at("2027-03-17T21:30");
        final List<MusicSong> lib = library();
        for (int seed = 0; seed < 20; seed++) {
            final MusicMix.Mix mix = MusicMix.forNow(lib, none, now, ZONE, new Random(seed));
            final MusicSong playing = mix.songs.get(0);
            final List<MusicSong> coming = mix.songs.subList(1, mix.songs.size());
            final List<MusicSong> fresh = new ArrayList<>();
            for (int i = 0; i < 40; i++) {
                final MusicSong like = coming.get(i % coming.size());
                final MusicSong s = fresh("New Name" + i + " - A New Song " + i + "th",
                        "New Name" + i);
                s.genre = like.genre;
                fresh.add(s);
            }
            final List<MusicSong> out = MusicRadio.weave(playing, coming, fresh, none, now,
                    new Random(seed));
            final List<MusicSong> own = new ArrayList<>();
            int run = 1;
            int added = 0;
            MusicSong last = playing;
            for (final MusicSong s : out) {
                if (s.fresh) {
                    added++;
                    check(!last.fresh && run >= MusicRadio.OWN, "after two of yours: " + run);
                    run = 0;
                } else {
                    own.add(s);
                    run++;
                }
                last = s;
            }
            check(own.equals(coming), "yours keep their order");
            check(added >= coming.size() / 3, "enough new ones: " + added + " to "
                    + coming.size());
            check(new HashSet<>(out).size() == out.size(), "nothing twice");
        }

        // few songs of your own: it goes on with new ones, in a mix's order
        final MusicSong playing = one(song("Alan Jackson - Drive", "Alan Jackson", 240));
        final List<MusicSong> few = new ArrayList<>(List.of(
                one(song("George Strait - Amarillo By Morning", "George Strait", 175))));
        final List<MusicSong> fresh = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            final MusicSong s = fresh("New Name" + i + " - A New Song " + i + "th", "New Name" + i);
            s.genre = "country";
            fresh.add(s);
        }
        final List<MusicSong> out = MusicRadio.weave(playing, few, fresh, none, now,
                new Random(3));
        check(out.size() == MusicRadio.LEAST - 1, "30 songs with the one playing: " + out.size());
        check(out.contains(few.get(0)), "yours are in it");
        check(MusicRadio.weave(playing, few, List.of(), none, now, new Random(3)).equals(few),
                "nothing new: as it was");
        // one that fits nowhere stays out while there are enough of yours
        final List<MusicSong> plenty = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            plenty.add(one(song("Alan Jackson - Song Number " + i, "Alan Jackson", 200)));
        }
        final MusicSong metal = fresh("Metallica - Enter Sandman", "Metallica");
        check(MusicRadio.weave(playing, plenty, List.of(metal), none, now, new Random(3))
                .equals(plenty), "rock doesn't go between country songs");
    }

    /** What the radio played is in your history then: it isn't yours by that. */
    private static void radioPlayed() {
        final MusicSong heard = one(song("Clay Walker - Live Until I Die", "Clay Walker", 200));
        heard.plays = 1;
        heard.lastPlayed = at("2027-03-10T21:30");
        heard.order = 9_999;
        check(!heard.passedOver(), "one that played through stays");
        final List<MusicSong> lib = library();
        final List<MusicSong> with = new ArrayList<>(lib);
        with.add(heard);
        final long now = at("2027-03-17T21:30");
        check(!MusicMix.recentlyAdded(with, MusicPatterns.none(), now, ZONE, new Random(1)).songs
                .contains(heard), "heard once on the radio isn't recently added");
        heard.plays = 2;
        check(MusicMix.recentlyAdded(with, MusicPatterns.none(), now, ZONE, new Random(1)).songs
                .contains(heard), "played again, it is");
        int in = 0;
        for (int i = 0; i < 20; i++) {
            in += MusicMix.genre("country", with, MusicPatterns.none(), now, ZONE,
                    new Random(i)).songs.contains(heard) ? 1 : 0;
        }
        check(in > 0, "and it comes in the country mix: " + in);
        heard.skips = 2;
        check(heard.passedOver(), "one that was skipped every time doesn't come back");
        for (int i = 0; i < 20; i++) {
            check(!MusicMix.genre("country", with, MusicPatterns.none(), now, ZONE, new Random(i))
                    .songs.contains(heard), "nor in a mix");
        }
        final MusicSong saved = one(song("Clay Walker - If I Could Make A Living", "Clay Walker",
                200, "country"));
        saved.skips = 5;
        check(!saved.passedOver(), "a skipped one that you saved does");
    }

    private static MusicSong firstOf(final List<MusicSong> lib, final String genre) {
        for (final MusicSong s : lib) {
            if (genre.equals(s.genre)) {
                return s;
            }
        }
        throw new IllegalStateException("no " + genre);
    }
}
