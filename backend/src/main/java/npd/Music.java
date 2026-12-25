package npd;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;

import npd.sync.MusicLog;

import org.schabi.newpipe.extractor.services.home.HomeMusic;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.music.MacMusic;
import org.schabi.newpipe.music.MusicGenres;
import org.schabi.newpipe.music.MusicMix;
import org.schabi.newpipe.music.MusicRadio;
import org.schabi.newpipe.music.MusicSeasons;
import org.schabi.newpipe.music.MusicSong;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static npd.PhoneSync.obj;

/**
 * The music player, as on the phone (NewPipe Sync's ☰ → Music player): the songs in this app's
 * playlists and watch history and in Home Media's music libraries, sorted into genres, with mixes
 * for now and for the season. The sorting and the mixes are the phone's own code
 * ({@link MusicGenres}, {@link MusicMix}…, put together by {@link MacMusic}); this class reads the
 * songs, keeps this app's own memory of them, and answers the window's pages (api/music…).
 *
 * <p>What it keeps, in the data folder's music/ (nothing is kept while "Keep watch history" is
 * off): plays.jsonl (what played and when, and what was skipped, up to 20 minutes long; the newest
 * 4,000), learned.json (YouTube's tags and category of a song that played), genres.json (your own
 * choices of genre) and sync.json (when each choice was made, and what phone sync remembers). The
 * keeping is {@link MusicLog}, the same code the phone runs; a phone paired with this computer
 * gets all of it and gives its own ({@link #exchange}), so plays and choices made on either
 * count on both. It goes to paired phones only, over the home network, and nowhere else.</p>
 */
final class Music {
    /** A library this old is read again when a page asks. */
    static final long FRESH_MS = 10 * 60_000L;
    /** How long a server that couldn't be reached is left alone before it is asked again. */
    static final long HOME_AGAIN_MS = 60_000L;
    /** How long a page waits for the server's songs; slower ones are added when they come. */
    static final long HOME_WAIT_MS = 1500;
    static final int KEEP_PLAYS = MusicLog.KEEP_PLAYS;

    private static final String[][] SORTS = {{"own", "Its own order"}, {"az", "Title A–Z"},
            {"artist", "Artist"}, {"added", "Recently added"}, {"plays", "Most played"},
            {"lately", "Not played lately"}};

    /** Where Home Media's songs come from (tests: made-up ones). */
    interface HomeSongs {
        boolean signedIn();

        List<MusicSong> songs() throws Exception;
    }

    /** Where the radio's new songs come from (tests: made-up ones). */
    interface NewSongs {
        /** For each song, the ones like it on YouTube, the closest first. */
        Map<MusicSong, List<MusicSong>> like(List<MusicSong> songs) throws Exception;

        /** Looks a song up as it is before it plays, which says whether it can. */
        void lookUp(String url) throws Exception;

        /** The pages of what was downloaded. */
        List<String> downloaded();
    }

    private static final int KEEP_FOUND = 400;
    /** New songs looked up until one can play; when none of them can, none is offered. */
    private static final int TRIES = 3;

    private final Db db;
    private final HomeSongs home;
    private final NewSongs outside;
    private final Path dir;
    private final Clock clock;

    // the library, read when a page asks
    private MacMusic.Library library;
    private long builtAt;
    private String builtFrom = "";
    private boolean stale;
    private boolean homeIn;
    private String homeProblem = "";
    private List<MusicSong> homeSongs;
    private long homeAt;
    private long homeFailedAt;
    /** The server is being asked for its songs right now. */
    private Future<List<MusicSong>> homeAsked;
    private final ExecutorService homeReader = Executors.newSingleThreadExecutor(r -> {
        final Thread t = new Thread(r, "music-home");
        t.setDaemon(true);
        return t;
    });
    /** A song's channel, by its id (a song saved to a playlist keeps its channel link). */
    private Map<String, String> channels = Map.of();
    /** The mixes shown last, by key, and the hour and library they were made for. */
    private final Map<String, MusicMix.Mix> mixes = new LinkedHashMap<>();
    private long mixesHour = -1;
    private MacMusic.Library mixesOf;

    /** The radio's new songs of this run, by id: they are in the queue, not in the library. */
    private final Map<String, MusicSong> found = new LinkedHashMap<>();

    /** What is kept: plays, what was learned, your genre choices. */
    private final MusicLog log;

    Music(final Path dataDir, final Db db, final HomeMedia home, final NewSongs outside) {
        this(dataDir, db, new HomeSongs() {
            @Override
            public boolean signedIn() {
                return home.signedIn();
            }

            @Override
            public List<MusicSong> songs() throws Exception {
                home.address();
                final List<MusicSong> out = new ArrayList<>();
                for (final HomeMusic.Track t : HomeMusic.songs()) {
                    final MusicSong s = new MusicSong(Services.HOME, t.url, t.name, t.byline);
                    s.duration = t.duration;
                    s.audioOnly = true;
                    s.album = t.album;
                    s.albumArtist = t.artist;
                    s.serverGenres.addAll(t.genres);
                    s.year = t.year;
                    s.plays = t.plays;
                    s.lastPlayed = t.lastPlayed;
                    s.thumbnail = t.thumbnail;
                    s.order = MacMusic.addedOrder(t.added, System.currentTimeMillis());
                    out.add(s);
                }
                return out;
            }
        }, outside, Clock.systemDefaultZone());
    }

    Music(final Path dataDir, final Db db, final HomeSongs home, final NewSongs outside,
          final Clock clock) {
        this.dir = dataDir.resolve("music");
        this.db = db;
        this.home = home;
        this.outside = outside;
        this.clock = clock;
        this.log = new MusicLog(new Kept(dir), true);
    }

    // ------------------------------------------------------------------ the pages

    /** The front page: mixes, played lately, genres, playlists, artists, albums. */
    synchronized JsonObject front(final boolean again) throws Exception {
        final MacMusic.Library lib = library(again);
        final long now = clock.millis();
        final Map<String, Double> holidays = MacMusic.holidays(now, clock.getZone());
        makeMixes(lib, now);
        final JsonArray made = new JsonArray();
        for (final MusicMix.Mix m : mixes.values()) {
            made.add(card("mix", m.key, m.title, m.subtitle, m.songs,
                    m.groups.isEmpty() ? MusicGenres.OTHER : m.groups.get(0)));
        }
        final JsonArray genres = new JsonArray();
        final Map<String, Integer> counts = MusicGenres.counts(lib.songs);
        for (final String g : MacMusic.genreOrder(counts, holidays)) {
            genres.add(obj("key", g, "label", MusicGenres.label(g), "count", counts.get(g),
                    "outOfSeason", MusicGenres.isHoliday(g) && !holidays.containsKey(g)));
        }
        final JsonArray playlists = new JsonArray();
        lib.playlists.forEach((name, songs) -> {
            final String group = MacMusic.mainGroup(songs);
            playlists.add(card("playlist", name, name,
                    count(songs.size()) + " · " + MusicGenres.label(group), songs, group));
        });
        final JsonArray artists = new JsonArray();
        for (final MacMusic.Artist a : MacMusic.artists(lib.songs, 20)) {
            artists.add(obj("key", a.key, "name", a.name, "picture", a.picture));
        }
        final JsonArray albums = new JsonArray();
        MacMusic.albums(lib.songs, 24).forEach((key, songs) -> albums.add(card("album", key,
                songs.get(0).album, songs.get(0).albumArtist, songs, songs.get(0).flowGroup())));
        return obj("part", MusicSeasons.partOfDay(Instant.ofEpochMilli(now)
                        .atZone(clock.getZone()).getHour()),
                "mixes", made, "recent", songs(lib.recent), "genres", genres,
                "playlists", playlists, "artists", artists, "albums", albums,
                "count", lib.songs.size(), "homeMedia", homeIn, "homeMediaProblem", homeProblem,
                "homeMediaComing", homeAsked != null);
    }

    /** Songs of a mix, genre, artist, playlist, album, all of them, or what words find. */
    synchronized JsonObject list(final String kind, final String key, final String sort)
            throws Exception {
        final MacMusic.Library lib = library(false);
        final List<MusicSong> songs = songsOf(lib, kind, key);
        String title = key;
        String note = "";
        String group = MusicGenres.OTHER;
        switch (kind) {
            case "mix" -> {
                final MusicMix.Mix m = mixes.get(key);
                if (m != null) {
                    title = m.title;
                    group = m.groups.isEmpty() ? group : m.groups.get(0);
                    note = path(m.groups);
                }
            }
            case "genre" -> {
                title = MusicGenres.label(key);
                group = key;
                if (MusicGenres.isHoliday(key) && !MacMusic.holidays(clock.millis(),
                        clock.getZone()).containsKey(key)) {
                    note = "Not in season: these stay out of the mixes until their time.";
                }
            }
            case "artist" -> {
                for (final MacMusic.Artist a : MacMusic.artists(songs, 1)) {
                    title = a.name;
                }
                if (title.equals(key) && !songs.isEmpty()) {
                    title = songs.get(0).artist;
                }
                group = MacMusic.mainGroup(songs);
            }
            case "album" -> {
                title = songs.isEmpty() ? key : songs.get(0).album;
                note = songs.isEmpty() ? "" : songs.get(0).albumArtist;
                group = MacMusic.mainGroup(songs);
            }
            case "all" -> title = "All songs";
            case "search" -> title = "“" + key + "”";
            default -> group = MacMusic.mainGroup(songs);
        }
        // a mix keeps its order; the others open in the order that suits them until you pick one
        final String order = "mix".equals(kind) ? "own" : sort != null && !sort.isEmpty() ? sort
                : "genre".equals(kind) ? "artist" : "artist".equals(kind) || "all".equals(kind)
                ? "az" : "own";
        MacMusic.sort(songs, order);
        long seconds = 0;
        for (final MusicSong s : songs) {
            seconds += Math.max(0, s.duration);
        }
        final JsonArray sorts = new JsonArray();
        if (!"mix".equals(kind)) {
            for (final String[] s : SORTS) {
                sorts.add(obj("id", s[0], "label", "search".equals(kind) && "own".equals(s[0]) ? "Best match" : s[1]));
            }
        }
        final JsonObject out = card(kind, key, title, note, songs, group);
        out.put("radio", "mix".equals(kind) && MusicRadio.isRadio(key));
        out.put("seconds", seconds);
        out.put("sort", order);
        out.put("sorts", sorts);
        out.put("songs", songs(songs));
        return out;
    }

    /**
     * What a Play button plays: a list "shuffle"d in runs of genres that sound alike, a genre's
     * "mix" (with the genres like it), or "own", the list as it is. "radio" says whether it is a
     * mix made for you, which songs you don't have go into ({@link #newSongs}).
     */
    synchronized JsonObject play(final String kind, final String key, final String how)
            throws Exception {
        final MacMusic.Library lib = library(false);
        final long now = clock.millis();
        if ("mix".equals(how) && "genre".equals(kind)) {
            final MusicMix.Mix m = MusicMix.genre(key, lib.songs, lib.patterns, now,
                    clock.getZone(), new Random());
            return obj("title", m.title, "songs", songs(m.songs), "radio", true);
        }
        final List<MusicSong> songs = songsOf(lib, kind, key);
        return obj("title", key, "songs", songs("own".equals(how) ? songs
                : MusicMix.flow(songs, null, lib.patterns, now, new Random())),
                "radio", "mix".equals(kind) && MusicRadio.isRadio(key));
    }

    /** This song, then a mix of its genre and the ones like it. */
    synchronized JsonObject radio(final String url) throws Exception {
        final MacMusic.Library lib = library(false);
        final MusicSong s = find(lib, url);
        if (s == null) {
            throw new IllegalArgumentException("That song isn't in your music any more.");
        }
        return obj("title", s.name + " radio", "songs", songs(MacMusic.radio(lib, s,
                clock.millis(), clock.getZone(), new Random())));
    }

    /**
     * The queue's shuffle: the songs still to come, in runs of genres that sound alike, starting
     * from the one playing. Body: {"items": [{url, title, uploader, duration}], "playing": …}.
     * Answer: {"order": indexes into items}.
     */
    synchronized JsonObject flow(final JsonObject body) throws Exception {
        final MacMusic.Library lib = library(false);
        final List<MusicSong> songs = new ArrayList<>();
        final Map<MusicSong, Deque<Integer>> at = new IdentityHashMap<>();
        final JsonArray items = body.getArray("items");
        for (int i = 0; i < items.size(); i++) {
            final MusicSong s = songFor(lib, items.getObject(i));
            songs.add(s);
            at.computeIfAbsent(s, k -> new ArrayDeque<>()).add(i);
        }
        final MusicSong before = body.get("playing") instanceof JsonObject p
                ? songFor(lib, p) : null;
        final JsonArray order = new JsonArray();
        for (final MusicSong s : MusicMix.flow(songs, before, lib.patterns, clock.millis(),
                new Random())) {
            order.add(at.get(s).poll());
        }
        return obj("order", order);
    }

    /**
     * The radio's new songs: what goes into a queue that a song's radio or a mix made for you just
     * started, songs like yours that you haven't saved, downloaded or heard (chosen and placed by
     * the phone's {@link MusicRadio}). Asks YouTube, which takes a few seconds; the queue plays
     * meanwhile. Body as for {@link #flow}. Answer: {"order": what to play next, where a number is
     * an index into items and an object a new song}, or {} when there is nothing to add.
     */
    JsonObject newSongs(final JsonObject body) throws Exception {
        final long t0 = System.currentTimeMillis();
        final MacMusic.Library lib;
        final MusicSong playing;
        final List<MusicSong> coming = new ArrayList<>();
        synchronized (this) {
            lib = library(false);
            playing = songFor(lib, body.getObject("playing"));
            final JsonArray items = body.getArray("items");
            for (int i = 0; i < items.size(); i++) {
                coming.add(songFor(lib, items.getObject(i)));
            }
        }
        // (without the lock: the pages go on answering while YouTube is asked)
        final MusicRadio.Known known = new MusicRadio.Known();
        lib.songs.forEach(known::add);
        lib.ids.forEach(known::add);
        for (final MusicLog.Play p : log.plays()) {
            known.add(p.service + " " + p.url);             // (since the library was read)
        }
        for (final String url : outside.downloaded()) {
            known.add(Services.idOf(url) + " " + url);
        }
        final List<MusicSong> queue = new ArrayList<>(coming);
        queue.add(playing);
        final Random random = new Random();
        final List<MusicSong> fresh = MusicRadio.fresh(outside.like(
                MusicRadio.seeds(playing, coming, random)), queue, known, log.choices());
        final int all = fresh.size();
        if (!canPlay(fresh)) {
            return new JsonObject();
        }
        final JsonArray order = new JsonArray();
        int own = 0;
        int added = 0;
        synchronized (this) {
            for (final MusicSong s : MusicRadio.weave(playing, coming, fresh, lib.patterns,
                    clock.millis(), random)) {
                // (yours keep their order; one of an earlier radio's new songs may be among them)
                if (own < coming.size() && s == coming.get(own)) {
                    order.add(own++);
                } else {
                    found.remove(s.id());
                    found.put(s.id(), s);
                    order.add(json(s));
                    added++;
                }
            }
            while (found.size() > KEEP_FOUND) {
                found.remove(found.keySet().iterator().next());
            }
        }
        System.err.println("music: " + added + " new songs (of " + all + ") among " + coming.size()
                + " in " + (System.currentTimeMillis() - t0) + " ms");
        return added == 0 ? new JsonObject() : obj("order", order);
    }

    /**
     * Takes out new songs until the first one can play. Where YouTube refuses this computer's
     * address (a VPN's) or can't be reached none would, and the radio stays your own songs.
     */
    private boolean canPlay(final List<MusicSong> fresh) {
        for (int n = 0; n < TRIES && !fresh.isEmpty(); n++) {
            try {
                outside.lookUp(fresh.get(0).url);
                return true;
            } catch (final Exception e) {
                System.err.println("music: a new song can't play: " + e);
                if (Route.refusal(e)) {
                    return false;
                }
                fresh.remove(0);
            }
        }
        return false;
    }

    /** One of your songs, or one the radio found; null when neither. */
    private MusicSong find(final MacMusic.Library lib, final String url) throws IOException {
        final MusicSong own = lib.find(Services.idOf(url), url);
        if (own != null) {
            return own;
        }
        final MusicSong s = found.get(Services.idOf(url) + " " + url);
        if (s != null) {
            MusicRadio.choose(s, log.choices().getOrDefault(s.id(), ""));
        }
        return s;
    }

    private MusicSong songFor(final MacMusic.Library lib, final JsonObject item)
            throws IOException {
        final String url = item.getString("url", "");
        final MusicSong known = find(lib, url);
        return known != null ? known : MacMusic.stranger(Services.idOf(url), url,
                item.getString("title", ""), item.getString("uploader", ""),
                item.getLong("duration", -1));
    }

    /** What the library, or the radio, knows of a song, or nothing when neither does. */
    synchronized JsonObject song(final String url) throws Exception {
        final MusicSong s = find(library(false), url);
        return s == null ? new JsonObject() : json(s);
    }

    /** Every genre a song can be put in, in the phone's order. */
    static JsonArray genres() {
        final JsonArray a = new JsonArray();
        for (final MusicGenres.Genre g : MusicGenres.ALL) {
            a.add(obj("key", g.key, "label", g.label));
        }
        a.add(obj("key", MusicGenres.NOT_MUSIC, "label", "Not music (leave it out)"));
        a.add(obj("key", "", "label", "Let NewPipe decide"));
        return a;
    }

    /** Your choice of genre for a song ("" lets the sorting decide again). */
    void choose(final String url, final String genre) throws Exception {
        if (!genre.isEmpty() && !MusicGenres.NOT_MUSIC.equals(genre)
                && MusicGenres.get(genre) == null) {
            throw new IllegalArgumentException("There is no genre “" + genre + "”.");
        }
        log.choose(Services.idOf(url) + " " + url, genre, clock.millis());
        synchronized (this) {
            stale = true;
        }
    }

    /**
     * A paired phone's music: takes what the phone sends (what played there, its genre choices,
     * what it learned about songs) and answers with what the phone lacks of this computer's.
     */
    JsonObject exchange(final JsonObject request) throws IOException {
        final JsonObject reply = log.answer(request, clock.millis());
        final JsonObject took = reply.getObject("took");
        if (took.getInt("plays", 0) + took.getInt("choices", 0) + took.getInt("learned", 0) > 0) {
            synchronized (this) {
                stale = true;
            }
        }
        return reply;
    }

    private List<MusicSong> songsOf(final MacMusic.Library lib, final String kind,
                                    final String key) {
        final List<MusicSong> out = new ArrayList<>();
        switch (kind) {
            case "mix" -> {
                if (!mixes.containsKey(key)) {
                    makeMixes(lib, clock.millis());
                }
                if (mixes.containsKey(key)) {
                    out.addAll(mixes.get(key).songs);
                }
            }
            case "genre" -> lib.songs.stream().filter(s -> key.equals(s.genre)).forEach(out::add);
            case "artist" -> lib.songs.stream().filter(s -> key.equals(MacMusic.artistKey(s)))
                    .forEach(out::add);
            case "playlist" -> out.addAll(lib.playlists.getOrDefault(key, List.of()));
            case "album" -> lib.songs.stream().filter(s -> key.equals(MacMusic.albumKey(s)))
                    .forEach(out::add);
            case "search" -> out.addAll(MacMusic.search(lib.songs, key));
            case "all" -> out.addAll(lib.songs);
            default -> throw new IllegalArgumentException("unknown list " + kind);
        }
        return out;
    }

    private void makeMixes(final MacMusic.Library lib, final long now) {
        final long hour = now / 3_600_000L;
        if (mixesOf == lib && mixesHour == hour) {
            return;
        }
        mixes.clear();
        if (!lib.songs.isEmpty()) {
            for (final MusicMix.Mix m : MusicMix.madeForYou(lib.songs, lib.patterns, now,
                    clock.getZone())) {
                mixes.put(m.key, m);
            }
        }
        mixesOf = lib;
        mixesHour = hour;
    }

    // ------------------------------------------------------------------ as JSON

    /** A cover, its words and how many songs: a mix, playlist or album on a shelf. */
    private static JsonObject card(final String kind, final String key, final String title,
                                   final String subtitle, final List<MusicSong> songs,
                                   final String group) {
        final JsonArray covers = new JsonArray();
        for (final MusicSong s : songs) {
            if (!s.thumbnail.isEmpty() && !covers.contains(s.thumbnail)) {
                covers.add(s.thumbnail);
                if (covers.size() == 4) {
                    break;
                }
            }
        }
        return obj("kind", kind, "key", key, "title", title, "subtitle", subtitle,
                "group", group, "covers", covers, "count", songs.size());
    }

    private JsonArray songs(final List<MusicSong> songs) {
        final JsonArray a = new JsonArray();
        for (final MusicSong s : songs) {
            a.add(json(s));
        }
        return a;
    }

    /** A song as the window's lists and queue take a video, with what the sorting says of it. */
    private JsonObject json(final MusicSong s) {
        final JsonObject song = obj("name", s.name, "artist", s.artist,
                "artistKey", MacMusic.artistKey(s), "album", s.album,
                "albumKey", MacMusic.albumKey(s), "genre", s.genre,
                "genreLabel", MusicGenres.label(s.genre), "group", s.flowGroup(),
                "groupLabel", MusicGenres.label(s.flowGroup()), "chosen", s.override);
        if (s.fresh) {
            song.put("fresh", true);
            if (library == null || !library.hasArtist(MacMusic.artistKey(s))) {
                song.remove("artistKey");       // you have nothing by them: no page to go to
            }
        }
        return obj("type", "stream", "url", s.url, "title", s.title.isEmpty() ? s.name : s.title,
                "uploader", s.uploader, "uploaderUrl", channels.get(s.id()),
                "thumbnail", s.thumbnail.isEmpty() ? null : s.thumbnail, "duration", s.duration,
                "streamType", s.audioOnly ? "AUDIO_STREAM" : "VIDEO_STREAM",
                "song", song);
    }

    private static String count(final int songs) {
        return songs + (songs == 1 ? " song" : " songs");
    }

    /** "Worship → Hymns → Gospel": the genres a mix moves through. */
    private static String path(final List<String> groups) {
        final List<String> labels = new ArrayList<>();
        for (final String g : groups) {
            final String label = MusicGenres.label(g);
            if (labels.isEmpty() || !labels.get(labels.size() - 1).equals(label)) {
                labels.add(label);
            }
        }
        return String.join(" → ", labels.subList(0, Math.min(8, labels.size())));
    }

    // ------------------------------------------------------------------ reading the library

    private MacMusic.Library library(final boolean again) throws Exception {
        final long now = clock.millis();
        // your playlists as they are now: a song added to one shows up at once
        final Map<String, Object> mark = db.one("SELECT COUNT(*) AS n,"
                + " TOTAL(playlist_id * 31 + stream_id) AS t, TOTAL(join_index * stream_id) AS o,"
                + " (SELECT GROUP_CONCAT(uid || name) FROM playlists) AS names"
                + " FROM playlist_stream_join");
        final String from = mark + " " + home.signedIn();
        if (library != null && !again && !stale && from.equals(builtFrom)
                && now - builtAt < FRESH_MS && (homeAsked == null || !homeAsked.isDone())) {
            return library;
        }
        final long t0 = System.currentTimeMillis();
        final Map<String, String> channelOf = new HashMap<>();
        final Map<Long, MusicSong> byUid = new HashMap<>();
        final List<MusicSong> all = new ArrayList<>();
        for (final Map<String, Object> r : db.query("SELECT s.uid, s.service_id, s.url, s.title,"
                + " s.uploader, s.uploader_url, s.duration, s.stream_type, s.thumbnail_url,"
                + " h.plays, h.last FROM streams s"
                + " LEFT JOIN (SELECT stream_id, SUM(repeat_count) AS plays,"
                + " MAX(access_date) AS last FROM stream_history WHERE repeat_count > 0"
                + " GROUP BY stream_id) h ON h.stream_id = s.uid"
                + " WHERE h.stream_id IS NOT NULL"
                + " OR s.uid IN (SELECT stream_id FROM playlist_stream_join)")) {
            final String url = str(r.get("url"));
            final int service = (int) Db.asLong(r.get("service_id"));
            final String type = str(r.get("stream_type"));
            // not a live stream; and nothing from a service only the phone plays (SoundCloud…)
            if (type.contains("LIVE") || service != Services.idOf(url)) {
                continue;
            }
            final MusicSong s = new MusicSong(service, url, str(r.get("title")),
                    str(r.get("uploader")));
            s.duration = Db.asLong(r.get("duration"));
            s.audioOnly = type.startsWith("AUDIO");
            s.thumbnail = str(r.get("thumbnail_url"));
            s.plays = (int) Db.asLong(r.get("plays"));
            s.lastPlayed = Db.asLong(r.get("last"));
            s.order = Db.asLong(r.get("uid"));
            all.add(s);
            byUid.put(s.order, s);
            if (r.get("uploader_url") != null) {
                channelOf.put(s.id(), str(r.get("uploader_url")));
            }
        }
        final Map<Long, MacMusic.Playlist> lists = new LinkedHashMap<>();
        for (final Map<String, Object> j : db.query("SELECT p.uid, p.name, j.stream_id"
                + " FROM playlist_stream_join j JOIN playlists p ON p.uid = j.playlist_id"
                + " ORDER BY p.display_index, p.name COLLATE NOCASE, p.uid, j.join_index")) {
            final MusicSong s = byUid.get(Db.asLong(j.get("stream_id")));
            if (s == null) {
                continue;
            }
            final String name = str(j.get("name"));
            lists.computeIfAbsent(Db.asLong(j.get("uid")), k -> new MacMusic.Playlist(k, name))
                    .items.add(s);
            if (!s.playlists.contains(name)) {
                s.playlists.add(name);
            }
        }
        final long t1 = System.currentTimeMillis();
        readHome(again, now);
        final long t2 = System.currentTimeMillis();
        final List<MacMusic.Play> played = new ArrayList<>();
        for (final MusicLog.Play p : log.plays()) {
            // (a phone also plays SoundCloud and the like, which can't play here: those stay in
            // the log, for the other phones, and out of this library)
            if (p.service == Services.idOf(p.url)) {
                final MacMusic.Play q = new MacMusic.Play(p.at, p.service, p.url, p.title,
                        p.uploader, p.duration);
                q.skipped = p.skipped;
                q.foreign = p.foreign;
                played.add(q);
            }
        }
        final Map<String, MacMusic.Learned> known = new HashMap<>();
        log.learned().forEach((song, l) -> known.put(song,
                new MacMusic.Learned(l.tags, l.category)));
        final Map<String, String> chosen = log.choices();
        if (homeIn) {
            for (final MusicSong s : homeSongs) {
                all.add(MacMusic.unsorted(s));
            }
        } else {
            // Home Media's songs in your playlists and history can't play while the server can't be
            // reached (or you aren't signed in): left out until it can
            all.removeIf(s -> s.serviceId == Services.HOME);
            played.removeIf(p -> p.service == Services.HOME);
        }
        library = MacMusic.build(all, new ArrayList<>(lists.values()), known, chosen, played,
                Services.HOME, clock.getZone());
        channels = channelOf;
        builtAt = now;
        builtFrom = from;
        stale = false;
        System.err.println("music: " + library.songs.size() + " songs of " + all.size()
                + " items; library " + (t1 - t0) + " ms, Home Media " + (t2 - t1) + " ms, sorting "
                + (System.currentTimeMillis() - t2) + " ms");
        return library;
    }

    /**
     * Home Media's songs: asked for at most every ten minutes, or when you ask again. The first
     * page waits for them a moment only (looking for a server that is away takes several seconds),
     * the later ones not at all; when they come the library is put together again.
     */
    private void readHome(final boolean again, final long now) {
        if (!home.signedIn()) {
            homeIn = false;
            homeSongs = null;
            homeAsked = null;
            homeProblem = "";
            return;
        }
        boolean wait = again;
        if (homeAsked == null) {
            wait |= homeSongs == null && homeFailedAt == 0;      // the first time
            if (!again && (homeSongs != null ? now - homeAt < FRESH_MS
                    : homeFailedAt > 0 && now - homeFailedAt < HOME_AGAIN_MS)) {
                return;
            }
            homeAsked = homeReader.submit(home::songs);
        }
        try {
            homeSongs = homeAsked.get(wait ? HOME_WAIT_MS : 0, TimeUnit.MILLISECONDS);
            homeAt = now;
            homeFailedAt = 0;
            homeIn = true;
            homeProblem = "";
        } catch (final TimeoutException e) {
            return;                               // still coming: what was there before stays
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        } catch (final ExecutionException e) {
            final Throwable why = e.getCause();
            homeSongs = null;
            homeFailedAt = now;
            homeIn = false;
            homeProblem = why.getMessage() == null ? why.toString() : why.getMessage();
            System.err.println("music: Home Media's songs couldn't be read: " + homeProblem);
        }
        homeAsked = null;
    }

    private static String str(final Object o) {
        return o == null ? "" : o.toString();
    }

    void shutdown() {
        homeReader.shutdownNow();
    }

    // ------------------------------------------------------------------ what played

    /** A stream started here (only called while "Keep watch history" is on). */
    void started(final StreamInfo info) {
        final StreamType type = info.getStreamType();
        if (type == StreamType.LIVE_STREAM || type == StreamType.AUDIO_LIVE_STREAM
                || type == StreamType.POST_LIVE_STREAM || type == StreamType.POST_LIVE_AUDIO_STREAM
                || info.getDuration() > MusicLog.LONGEST_SECONDS) {
            return;
        }
        final List<String> tags = new ArrayList<>();
        for (final String tag : info.getTags()) {
            if (tag != null && !tag.isBlank() && tags.size() < 15) {
                tags.add(tag.trim());
            }
        }
        try {
            record(new MacMusic.Play(clock.millis(), info.getServiceId(), info.getUrl(),
                    info.getName(), info.getUploaderName(), info.getDuration()), tags,
                    info.getCategory() == null ? "" : info.getCategory());
        } catch (final Exception e) {
            System.err.println("music: a play couldn't be kept: " + e);
        }
    }

    void record(final MacMusic.Play play, final List<String> tags, final String category)
            throws IOException {
        log.record(new MusicLog.Play(play.at, play.service, play.url, play.title, play.uploader,
                play.duration), tags, category);
    }

    /**
     * Removed from the watch history, or all of it (null): forgotten here too, and not taken
     * again from a phone that still has it. Phones keep their own.
     */
    void forget(final String url) throws IOException {
        log.forget(url, clock.millis());
        synchronized (this) {
            stale = true;
        }
    }

    /** The data folder's music/: plays.jsonl, learned.json, genres.json and sync.json. */
    private static final class Kept implements MusicLog.Files {
        private final Path dir;

        Kept(final Path dir) {
            this.dir = dir;
        }

        private Path file(final String name) {
            return dir.resolve(MusicLog.CHOICES.equals(name) ? "genres.json"
                    : MusicLog.NOTES.equals(name) ? "sync.json" : name);
        }

        @Override
        public String read(final String name) throws IOException {
            final Path file = file(name);
            // (bytes, so that a file cut short in the middle of a letter still reads)
            return Files.exists(file) ? new String(Files.readAllBytes(file), StandardCharsets.UTF_8)
                    : "";
        }

        @Override
        public void write(final String name, final String text) throws IOException {
            if (text.isEmpty()) {
                Files.deleteIfExists(file(name));
                return;
            }
            Files.createDirectories(dir);
            final Path tmp = dir.resolve(file(name).getFileName() + ".tmp");
            Files.writeString(tmp, text, StandardCharsets.UTF_8);
            Os.replace(tmp, file(name));
        }

        @Override
        public void append(final String name, final String text) throws IOException {
            Files.createDirectories(dir);
            Files.writeString(file(name), text, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        }
    }
}
