package npd;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;

import org.schabi.newpipe.music.MacMusic;
import org.schabi.newpipe.music.MusicSong;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Stream;

/**
 * The desktop's own part of the music player (Music.java, MacMusic.java): your songs out of this
 * app's library and Home Media, what it keeps of your listening, your genre choices, what a paired
 * phone's listening adds to them, and what its pages are given. No network and no server (the
 * sorting and the mixes themselves are the phone's, checked by android/music-test/run.sh; how the
 * log is kept and shared is checked by sync/test/run.sh). Run: bash backend/test/run.sh
 */
public final class MusicLibraryTest {
    private static final ZoneId ZONE = ZoneId.of("America/Chicago");
    private static final String YT = "https://www.youtube.com/watch?v=";
    private static final String HOME = "https://server.example/web/#/details?id=";
    private static int failed;
    private static int passed;
    private static int next;

    private MusicLibraryTest() {
    }

    /** A clock the test sets. */
    private static final class Hands extends Clock {
        private long now;

        Hands(final int year, final int month, final int day, final int hour) {
            now = ZonedDateTime.of(year, month, day, hour, 30, 0, 0, ZONE).toInstant().toEpochMilli();
        }

        @Override
        public ZoneId getZone() {
            return ZONE;
        }

        @Override
        public Clock withZone(final ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(now);
        }
    }

    /** A made-up Home Media: signed in or not, answering or not. */
    private static final class Shelf implements Music.HomeSongs {
        private boolean in;
        private String problem;
        private int asked;
        private CountDownLatch slow;
        private final List<MusicSong> songs = new ArrayList<>();

        @Override
        public boolean signedIn() {
            return in;
        }

        @Override
        public List<MusicSong> songs() throws Exception {
            asked++;
            if (slow != null) {
                slow.await();
            }
            if (problem != null) {
                throw new Exception(problem);
            }
            return songs;
        }
    }

    public static void main(final String[] args) throws Exception {
        final Path dir = Files.createTempDirectory("npd-music-test");
        try (Db db = Db.open(dir.resolve("newpipe.db"))) {
            run(dir, db);
        } finally {
            try (Stream<Path> files = Files.walk(dir)) {
                files.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
        System.out.println("Music: " + passed + " passed, " + failed + " failed");
        if (failed > 0) {
            System.exit(1);
        }
    }

    /** A made-up YouTube: what is like a song, and whether it lets this computer play. */
    private static final class Outside implements Music.NewSongs {
        private final List<String> like = new ArrayList<>();
        private final List<String> down = new ArrayList<>();
        private final Set<String> broken = new HashSet<>();
        private final List<String> lookedUp = new ArrayList<>();
        private Exception problem;
        private Exception refusal;
        private List<MusicSong> askedAbout = List.of();

        @Override
        public Map<MusicSong, List<MusicSong>> like(final List<MusicSong> songs) throws Exception {
            askedAbout = songs;
            if (problem != null) {
                throw problem;
            }
            final Map<MusicSong, List<MusicSong>> out = new LinkedHashMap<>();
            for (final MusicSong s : songs) {
                final List<MusicSong> list = new ArrayList<>();
                for (final String title : like) {
                    final MusicSong f = new MusicSong(Services.YOUTUBE, page(title), title,
                            title.substring(0, title.indexOf(" - ")));
                    f.duration = 200;
                    list.add(f);
                }
                out.put(s, list);
            }
            return out;
        }

        @Override
        public void lookUp(final String url) throws Exception {
            lookedUp.add(url);
            if (refusal != null) {
                throw refusal;
            }
            if (broken.contains(url)) {
                throw new Exception("This video is not available");
            }
        }

        @Override
        public List<String> downloaded() {
            return down;
        }

        private static String page(final String title) {
            return YT + String.format("new%08x", title.hashCode());
        }
    }

    private static final Outside outside = new Outside();

    /** The radio's new songs: among yours, never one you have, and none where YouTube refuses. */
    private static void newSongs(final Music m, final String playing, final List<String> yours) throws Exception {
        for (int i = 0; i < 12; i++) {
            outside.like.add("Country Singer" + (char) ('A' + i) + " - Dusty Road " + (char) ('A' + i) + "way");
        }
        outside.like.add("Randy Travis - Forever And Ever, Amen (Live)");         // another upload of yours
        outside.like.add("Clint Black - Killin' Time");
        outside.down.add(Outside.page("Clint Black - Killin' Time"));                // downloaded
        outside.broken.add(Outside.page(outside.like.get(0)));
        final JsonArray items = new JsonArray();
        for (final String u : yours) {
            items.add(PhoneSync.obj("url", u));
        }
        final JsonObject body = PhoneSync.obj("items", items, "playing", PhoneSync.obj("url", playing));
        final JsonArray order = m.newSongs(body).getArray("order");
        final List<Integer> own = new ArrayList<>();
        final List<JsonObject> fresh = new ArrayList<>();
        for (final Object o : order) {
            if (o instanceof JsonObject song) {
                fresh.add(song);
            } else {
                own.add((Integer) o);
            }
        }
        check("the song playing is asked about", outside.askedAbout.get(0).url, playing);
        check("yours stay, in their order", own.toString(),
                java.util.stream.IntStream.range(0, yours.size()).boxed().toList().toString());
        check("two of yours first, then a new one", order.get(1) instanceof JsonObject, true);
        check("a small library goes on with new ones", fresh.size(), 11);
        final List<String> titles = fresh.stream().map(s -> s.getString("title")).toList();
        check("one that can't play is left out", titles.contains(outside.like.get(0)), false);
        check("and the next one looked up", outside.lookedUp.size(), 2);
        check("another upload of yours is not new", titles.contains("Randy Travis - Forever And Ever, Amen (Live)"), false);
        check("nor a download", titles.contains("Clint Black - Killin' Time"), false);
        final JsonObject one = fresh.get(0);
        check("marked new", one.getObject("song").getBoolean("fresh"), true);
        check("in the genre it was found for", one.getObject("song").getString("genre"), "country");
        check("no page of an artist you have nothing by", one.getObject("song").has("artistKey"), false);

        // it plays: not new to you any more, though the library isn't read again for minutes
        final String heard = fresh.get(1).getString("url");
        m.record(play(1_797_000_000_000L, heard, fresh.get(1).getString("title"), 200), List.of(), "Music");
        check("heard once: not new again", m.newSongs(body).getArray("order").stream()
                .noneMatch(o -> o instanceof JsonObject s && heard.equals(s.getString("url"))), true);
        m.forget(heard);                                   // (the rest of this test counts plays)

        // it is in the queue now, though not in the library: its menu and the queue's shuffle know it
        final String url = one.getString("url");
        check("its own radio", urls(m.radio(url)).get(0), url);
        check("known", m.song(url).getObject("song").getString("name"), one.getObject("song").getString("name"));
        m.choose(url, "folk");
        check("its genre can be changed", m.song(url).getObject("song").getString("genre"), "folk");
        m.choose(url, "");
        check("not in your music for that", m.list("search", "dusty road", null).getInt("count"), 0);

        // YouTube refuses this address, or says nothing: only yours
        outside.refusal = new org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException("Sign in to confirm that you're not a bot");
        outside.lookedUp.clear();
        check("refused: nothing new", m.newSongs(body).isEmpty(), true);
        check("and not asked again and again", outside.lookedUp.size(), 1);
        outside.refusal = null;
        outside.like.clear();
        check("nothing found: nothing new", m.newSongs(body).isEmpty(), true);
        outside.problem = new java.io.IOException("no internet");
        check("no answer: said", refuses(() -> m.newSongs(body)), "no internet");
        outside.problem = null;
    }

    private static void run(final Path dir, final Db db) throws Exception {
        final Hands clock = new Hands(2026, 12, 22, 19);
        final Shelf shelf = new Shelf();
        Music m = new Music(dir, db, shelf, outside, clock);

        // nothing yet
        check("empty library", m.front(false).getInt("count"), 0);
        check("empty: no mixes", m.front(false).getArray("mixes").size(), 0);

        final long worship = db.createPlaylist("worship");
        final String[] worshipSongs = {"Chris Tomlin - How Great Is Our God (Official Video)",
                "Hillsong UNITED - Oceans (Where Feet May Fail)", "Matt Redman - 10,000 Reasons (Lyrics)",
                "Casting Crowns - Who Am I (Official Music Video)", "MercyMe - I Can Only Imagine",
                "Phil Wickham - Living Hope (Official Lyric Video)", "Lauren Daigle - You Say (Official Music Video)",
                "Elevation Worship - Do It Again (Lyrics)", "Bethel Music - Goodness of God (Lyrics)"};
        for (final String t : worshipSongs) {
            add(db, worship, t, 280);
        }
        final long country = db.createPlaylist("country");
        for (final String t : new String[]{"Alan Jackson - Remember When (Official Music Video)",
                "George Strait - Amarillo By Morning", "Johnny Cash - Ring of Fire (Official Audio)",
                "Dolly Parton - Jolene (Audio)", "Randy Travis - Forever And Ever, Amen (Official Music Video)",
                "Alan Jackson - Drive (Official Music Video)", "Alan Jackson - Chattahoochee (Official Music Video)",
                "Garth Brooks - The River (Lyrics)", "Willie Nelson - On the Road Again (Official Audio)"}) {
            add(db, country, t, 200);
        }
        final long christmas = db.createPlaylist("christmas");
        for (final String t : new String[]{"Bing Crosby - White Christmas (Official Video)",
                "Nat King Cole - The Christmas Song (Official Video)", "Brenda Lee - Rockin' Around The Christmas Tree",
                "Bobby Helms - Jingle Bell Rock", "O Holy Night - Josh Groban", "Silent Night (Lyrics)",
                "Andy Williams - It's the Most Wonderful Time of the Year"}) {
            add(db, christmas, t, 170);
        }
        final long talks = db.createPlaylist("sermons");
        add(db, talks, "Sunday sermon: The Good Shepherd", 2700);
        add(db, talks, "A lecture on church history, part 1", 3600);
        final String shared = add(db, talks, "Johnny Cash - Hurt (Official Music Video)", 230);

        clock.now += Music.FRESH_MS + 1;
        final JsonObject front = m.front(false);
        check("songs, talks left out", front.getInt("count"), 26);
        check("evening", front.getString("part"), "evening");
        check("a mix for now", keys(front.getArray("mixes")).contains("now"), true);
        check("a Christmas mix in December", keys(front.getArray("mixes")).contains("christmas"), true);
        check("playlists that are mostly music", keys(front.getArray("playlists")).toString(), "[christmas, country, worship]");
        check("Christmas first among the genres", front.getArray("genres").getObject(0).getString("key"), "christmas");
        check("in season", front.getArray("genres").getObject(0).getBoolean("outOfSeason"), false);
        check("artists with three songs", keys(front.getArray("artists")).toString(), "[alanjackson]");
        check("not signed in: nothing said about it", front.getString("homeMediaProblem"), "");
        check("Home Media not asked", shelf.asked, 0);

        // lists
        final JsonObject jackson = m.list("artist", "alanjackson", null);
        check("an artist's songs, A–Z", names(jackson), "Chattahoochee, Drive, Remember When");
        check("an artist's name", jackson.getString("title"), "Alan Jackson");
        check("how long", jackson.getInt("seconds"), 600);
        check("a playlist's own order", first(m.list("playlist", "worship", null)), "How Great Is Our God");
        check("a playlist A–Z", first(m.list("playlist", "worship", "az")), "10,000 Reasons");
        check("search by artist", m.list("search", "alan jackson", null).getInt("count"), 3);
        check("search by genre", m.list("search", "christmas", null).getInt("count") >= 7, true);
        check("all songs", m.list("all", "", null).getInt("count"), 26);
        final JsonObject now = m.list("mix", "now", null);
        check("a mix has no song twice", new HashSet<>(urls(now)).size(), urls(now).size());
        check("a mix can't be sorted", now.getArray("sorts").size(), 0);
        check("a mix says where it goes", now.getString("subtitle").contains("Christmas"), true);
        check("the same mix through the hour", urls(m.list("mix", "now", null)).equals(urls(now)), true);
        check("unknown list refused", refuses(() -> m0(dir, db, shelf, clock).list("x", "", null)), "unknown list x");

        // playing them
        final JsonObject shuffled = m.play("playlist", "worship", "shuffle");
        check("shuffle keeps every song", new HashSet<>(urls(shuffled)).size(), worshipSongs.length);
        check("a genre's mix", m.play("genre", "country", "mix").getString("title"), "Country mix");
        final String drive = urls(m.list("artist", "alanjackson", null)).get(1);
        final JsonObject radio = m.radio(drive);
        check("radio starts with its song", urls(radio).get(0), drive);
        check("radio plays on", urls(radio).size() > 5, true);
        check("radio has it once", urls(radio).stream().filter(drive::equals).count(), 1L);
        check("radio of an unknown song", refuses(() -> m0(dir, db, shelf, clock).radio(YT + "nothere0000")),
                "That song isn't in your music any more.");
        check("radio is one", m.play("mix", "now", "own").getBoolean("radio"), true);
        check("a genre's mix is one", m.play("genre", "country", "mix").getBoolean("radio"), true);
        check("a mix's page is one", m.list("mix", "now", null).getBoolean("radio"), true);
        check("a playlist isn't", m.play("playlist", "worship", "shuffle").getBoolean("radio"), false);
        check("a genre's songs aren't", m.list("genre", "country", null).getBoolean("radio"), false);
        newSongs(m, drive, urls(m.list("genre", "country", null)).stream().filter(u -> !u.equals(drive)).toList());
        final JsonObject queue = new JsonObject();
        final JsonArray items = new JsonArray();
        for (final String u : urls(m.list("all", "", null))) {
            items.add(PhoneSync.obj("url", u));
        }
        items.add(PhoneSync.obj("url", YT + "elsewhere00", "title", "Something from another page", "uploader", "Someone"));
        items.add(PhoneSync.obj("url", drive));           // queued twice
        queue.put("items", items);
        queue.put("playing", PhoneSync.obj("url", drive));
        final Set<Object> order = new HashSet<>(m.flow(queue).getArray("order"));
        check("the queue's shuffle keeps everything", order.size(), 28);

        // a song saved to a playlist from here keeps its channel's link
        final JsonObject song = m.list("artist", "alanjackson", null).getArray("songs").getObject(1);
        check("a song knows its channel", song.getString("uploaderUrl"), "https://www.youtube.com/channel/x");
        final long mine = db.createPlaylist("mine");
        db.addToPlaylist(mine, Items.fromJson(song));
        check("channel kept", db.one("SELECT uploader_url FROM streams WHERE url = ?", drive).get("uploader_url"),
                "https://www.youtube.com/channel/x");

        // a playlist changed: seen at once, without waiting ten minutes
        db.addToPlaylist(mine, Items.fromJson(m.list("artist", "alanjackson", null).getArray("songs").getObject(0)));
        db.addToPlaylist(mine, Items.fromJson(m.list("artist", "alanjackson", null).getArray("songs").getObject(2)));
        check("a new playlist shows up", keys(m.front(false).getArray("playlists")).contains("mine"), true);

        // one song, uploaded twice
        add(db, country, "Alan Jackson - Drive (Lyrics)", 201);
        check("the same song once", m.list("artist", "alanjackson", null).getInt("count"), 3);
        // the phone's SoundCloud songs can't play here
        db.exec("INSERT INTO streams (service_id, url, title, stream_type, duration, uploader) VALUES"
                + " (1, 'https://soundcloud.com/a/b', 'Someone - A Song', 'AUDIO_STREAM', 200, 'Someone')");
        db.exec("INSERT INTO playlist_stream_join (playlist_id, stream_id, join_index) VALUES (?, last_insert_rowid(), 99)", mine);
        check("no SoundCloud", m.list("search", "a song", null).getInt("count"), 0);

        // your choice of genre
        m.choose(drive, "gospel");
        check("moved to gospel", names(m.list("genre", "gospel", null)).contains("Drive"), true);
        m = new Music(dir, db, shelf, outside, clock);
        check("kept after a restart", m.song(drive).getObject("song").getString("genre"), "gospel");
        check("and shown as yours", m.song(drive).getObject("song").getString("chosen"), "gospel");
        m.choose(drive, "none");
        check("not music: left out", m.list("artist", "alanjackson", null).getInt("count") < 3
                || !urls(m.list("artist", "alanjackson", null)).contains(drive), true);
        m.choose(drive, "");
        check("the sorting decides again", m.song(drive).getObject("song").getString("genre"), "country");
        final Music chooser = m;
        check("no such genre", refuses(() -> chooser.choose(drive, "polka")), "There is no genre “polka”.");
        check("genres to choose from", Music.genres().size(), 26);

        // what played here
        final long t = clock.now;
        m.record(play(t, drive, "Alan Jackson - Drive (Official Music Video)", 200), List.of("country"), "Music");
        m.record(play(t + 5_000, drive, "Alan Jackson - Drive (Official Music Video)", 200), List.of("country"), "Music");
        m.record(play(t + 30_000, shared, "Johnny Cash - Hurt (Official Music Video)", 230), List.of(), "");
        m.record(play(t + 260_000, YT + "played00000", "Hank Williams - Your Cheatin Heart", 180), List.of("hank"), "Music");
        clock.now = t + 300_000;
        final Path log = dir.resolve("music/plays.jsonl");
        check("a reload counts once, a skip is noted", Files.readAllLines(log).size(), 4);
        Files.writeString(log, Files.readString(log) + "{\"p\":1,\"at\":17");
        m = new Music(dir, db, shelf, outside, clock);
        final JsonArray recent = m.front(true).getArray("recent");
        check("played lately, newest first", recent.getObject(0).getObject("song").getString("name"), "Your Cheatin Heart");
        check("then the one before", recent.getObject(1).getObject("song").getString("name"), "Hurt");
        m.forget(shared);
        check("removed from the history: forgotten", Files.readString(log).contains(shared), false);
        check("the others stay", Files.readAllLines(log).size(), 3);
        for (int i = 0; i < 2 * Music.KEEP_PLAYS + 10; i++) {
            m.record(play(t + 400_000 + i * 60_000L, YT + (i % 2 == 0 ? "a" : "b"), "Song", 100), List.of(), "");
        }
        final long kept = Files.readAllLines(log).stream().filter(l -> l.contains("\"p\"")).count();
        check("the log is kept short", kept >= Music.KEEP_PLAYS && kept <= 2L * Music.KEEP_PLAYS, true);
        m.forget(null);
        check("history cleared: nothing kept", Files.exists(log) || Files.exists(dir.resolve("music/learned.json")), false);

        // Home Media
        final MusicSong hymn = new MusicSong(Services.HOME, HOME + "1", "Amazing Grace", "A Choir · Hymns");
        hymn.album = "Hymns";
        hymn.albumArtist = "A Choir";
        hymn.audioOnly = true;
        hymn.duration = 200;
        hymn.serverGenres.add("Hymns");
        shelf.songs.add(hymn);
        shelf.in = true;
        JsonObject f = m.front(false);
        check("signed in: Home Media's songs at once", f.getBoolean("homeMedia"), true);
        check("albums", keys(f.getArray("albums")).size(), 1);
        final String album = f.getArray("albums").getObject(0).getString("key");
        check("an album", m.list("album", album, null).getString("title") + " / "
                + m.list("album", album, null).getString("subtitle"), "Hymns / A Choir");
        check("asked once", shelf.asked, 1);
        check("a sound-only song", m.song(HOME + "1").getString("streamType"), "AUDIO_STREAM");
        db.addToPlaylist(mine, Items.fromJson(m.song(HOME + "1")));
        shelf.problem = "Your home media server can't be reached";
        f = m.front(true);
        check("server away: said", f.getString("homeMediaProblem"), "Your home media server can't be reached");
        check("server away: its songs left out", m.song(HOME + "1").isEmpty(), true);
        final int asked = shelf.asked;
        m.choose(drive, "country");
        m.front(false);
        check("not asked again at once", shelf.asked, asked);
        shelf.problem = null;
        clock.now += Music.HOME_AGAIN_MS + 1;
        m.choose(drive, "");
        settle(m);
        check("back when it answers", m.front(false).getBoolean("homeMedia"), true);

        // a genre choice never waits for a slow server
        shelf.slow = new CountDownLatch(1);
        clock.now += Music.FRESH_MS + 1;
        final long began = System.nanoTime();
        m.choose(drive, "folk");
        check("a genre choice is quick", (System.nanoTime() - began) / 1_000_000 < Music.HOME_WAIT_MS, true);
        check("its songs stay meanwhile", m.front(false).getBoolean("homeMedia"), true);
        shelf.slow.countDown();
        settle(m);
        m.choose(drive, "");

        // a slow server: the page doesn't wait for it, and its songs come later
        shelf.slow = new CountDownLatch(1);
        m = new Music(dir, db, shelf, outside, clock);
        f = m.front(false);
        check("a slow server: the page is there", f.getInt("count") > 20, true);
        check("and says more is coming", f.getBoolean("homeMediaComing"), true);
        check("without its songs so far", f.getBoolean("homeMedia"), false);
        shelf.slow.countDown();
        settle(m);
        check("then they are in", m.front(false).getBoolean("homeMedia"), true);

        // summer: no Christmas
        final Hands july = new Hands(2027, 7, 14, 9);
        m = new Music(dir, db, shelf, outside, july);
        f = m.front(false);
        check("morning", f.getString("part"), "morning");
        check("no Christmas mix in July", keys(f.getArray("mixes")).contains("christmas"), false);
        final JsonArray genres = f.getArray("genres");
        check("Christmas last, out of season", genres.getObject(genres.size() - 1).getString("key") + " "
                + genres.getObject(genres.size() - 1).getBoolean("outOfSeason"), "christmas true");
        check("its page says so", m.list("genre", "christmas", null).getString("subtitle").startsWith("Not in season"), true);
        boolean carols = false;
        for (final Object o : f.getArray("mixes")) {
            for (final Object s : m.list("mix", ((JsonObject) o).getString("key"), null).getArray("songs")) {
                carols |= "christmas".equals(((JsonObject) s).getObject("song").getString("genre"));
            }
        }
        check("no Christmas song in any mix", carols, false);

        // what a paired phone played and chose (phone sync hands it to the music player)
        final Hands dec = new Hands(2026, 12, 22, 20);
        final Path withPhone = dir.resolve("with-a-phone");
        final Music both = new Music(withPhone, db, shelf, outside, dec);
        final int songs = both.front(false).getInt("count");
        final long at = dec.now - 3_600_000;
        final String onlyPhone = YT + "fromphone01";
        final JsonArray sent = new JsonArray();
        for (int i = 0; i < 3; i++) {
            sent.add(PhoneSync.obj("at", at + i * 600_000L, "s", 0, "u", drive, "t",
                    "Alan Jackson - Drive (Official Music Video)", "a", "x", "d", 200));
        }
        sent.add(PhoneSync.obj("at", at + 2_000_000L, "s", 0, "u", onlyPhone, "t",
                "Someone New - A Song Only The Phone Played (Official Audio)", "a", "Someone New - Topic", "d", 210));
        sent.add(PhoneSync.obj("at", at + 2_300_000L, "s", 1, "u", "https://soundcloud.com/a/c", "t",
                "Someone - A Cloud Song", "a", "Someone", "d", 200));
        final JsonObject taken = both.exchange(PhoneSync.obj("v", 1, "since", -1, "all", true, "plays", sent,
                "choices", PhoneSync.obj("0 " + drive, PhoneSync.obj("g", "gospel", "t", at)),
                "learned", PhoneSync.obj("0 " + onlyPhone, PhoneSync.obj("t", new JsonArray(List.of("someone new")),
                        "c", "Music", "at", at + 2_000_000L)))).getObject("took");
        check("a phone's plays and choice are taken", taken.getInt("plays") + " " + taken.getInt("choices"), "5 1");
        check("a song only the phone played is in the music here", both.front(false).getInt("count"), songs + 1);
        check("and leads what was played lately", both.front(false).getArray("recent").getObject(0)
                .getString("url"), onlyPhone);
        check("the phone's plays count here: most played", first(both.list("all", "", "plays")), "Drive");
        check("the phone's genre choice shows here", both.song(drive).getObject("song").getString("chosen"), "gospel");
        check("a SoundCloud play is no song here", both.list("search", "cloud song", null).getInt("count"), 0);
        check("but it is kept, for the other phones", Files.readString(withPhone.resolve("music/plays.jsonl"))
                .contains("soundcloud.com/a/c"), true);
        check("which get all five plays", both.exchange(PhoneSync.obj("v", 1, "since", -1, "all", true))
                .getArray("plays").size(), 5);
        // a song that starts here right after a phone's play says nothing about that play
        both.record(play(at + 2_310_000L, shared, "Johnny Cash - Hurt (Official Music Video)", 230), List.of(), "");
        boolean skipped = false;
        for (final Object o : both.exchange(PhoneSync.obj("v", 1, "since", -1, "all", true)).getArray("plays")) {
            skipped |= ((JsonObject) o).getBoolean("skipped", false);
        }
        check("a play here doesn't mark a phone's play as skipped", skipped, false);
        both.forget(drive);
        check("removed from the history here: the phone's plays of it are forgotten here too",
                Files.readString(withPhone.resolve("music/plays.jsonl")).contains(drive), false);
        check("and not taken again", both.exchange(PhoneSync.obj("v", 1, "since", -1, "all", true, "plays", sent))
                .getObject("took").getInt("plays"), 0);
        check("the genre choice stays", both.song(drive).getObject("song").getString("chosen"), "gospel");
    }

    /** Until the server has answered. */
    private static void settle(final Music m) throws Exception {
        for (int i = 0; i < 100 && m.front(false).getBoolean("homeMediaComing"); i++) {
            Thread.sleep(20);
        }
    }

    private static Music m0(final Path dir, final Db db, final Shelf shelf, final Hands clock) {
        return new Music(dir, db, shelf, outside, clock);
    }

    private static MacMusic.Play play(final long at, final String url, final String title, final long seconds) {
        return new MacMusic.Play(at, Services.YOUTUBE, url, title, "x", seconds);
    }

    private static String add(final Db db, final long playlist, final String title, final long seconds) throws Exception {
        final String url = YT + String.format("song%07d", next++);
        final String who = title.contains(" - ") ? title.substring(0, title.indexOf(" - ")) : "A channel";
        db.addToPlaylist(playlist, new Db.StreamRow(url, title, "VIDEO_STREAM", seconds, who,
                "https://www.youtube.com/channel/x", "https://i.ytimg.com/vi/" + next + "/hqdefault.jpg",
                null, null, null, null));
        return url;
    }

    private static List<String> keys(final JsonArray cards) {
        final List<String> out = new ArrayList<>();
        for (final Object o : cards) {
            out.add(((JsonObject) o).getString("key"));
        }
        return out;
    }

    private static List<String> urls(final JsonObject list) {
        final List<String> out = new ArrayList<>();
        for (final Object o : list.getArray("songs")) {
            out.add(((JsonObject) o).getString("url"));
        }
        return out;
    }

    private static String names(final JsonObject list) {
        final List<String> out = new ArrayList<>();
        for (final Object o : list.getArray("songs")) {
            out.add(((JsonObject) o).getObject("song").getString("name"));
        }
        return String.join(", ", out);
    }

    private static String first(final JsonObject list) {
        return list.getArray("songs").getObject(0).getObject("song").getString("name");
    }

    private interface Body {
        void run() throws Exception;
    }

    private static String refuses(final Body b) {
        try {
            b.run();
            return "(not refused)";
        } catch (final Exception e) {
            return e.getMessage();
        }
    }

    private static void check(final String what, final Object got, final Object wanted) {
        if (wanted.equals(got)) {
            passed++;
        } else {
            failed++;
            System.out.println("FAILED " + what + ": got " + got + ", wanted " + wanted);
        }
    }
}
