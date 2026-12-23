package npd;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonWriter;

import org.schabi.newpipe.extractor.services.home.HomeMusic;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.music.MacMusic;
import org.schabi.newpipe.music.MusicGenres;
import org.schabi.newpipe.music.MusicMix;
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
 * <p>What it keeps, in the data folder's music/ (nothing is sent anywhere, and nothing is kept
 * while "Keep watch history" is off): plays.jsonl (what played and when, and what was skipped, up
 * to 20 minutes long; the newest 4,000), learned.json (YouTube's tags and category of a song that
 * played) and genres.json (your own choices of genre). The first two are written like the phone's
 * files of the same names.</p>
 */
final class Music {
    /** A library this old is read again when a page asks. */
    static final long FRESH_MS = 10 * 60_000L;
    /** How long a server that couldn't be reached is left alone before it is asked again. */
    static final long HOME_AGAIN_MS = 60_000L;
    /** How long a page waits for the server's songs; slower ones are added when they come. */
    static final long HOME_WAIT_MS = 1500;
    static final int KEEP_PLAYS = 4000;
    static final int KEEP_LEARNED = 4000;
    /** Longer streams are not songs: not logged. */
    static final long LONGEST_SECONDS = 20 * 60;

    private static final String[][] SORTS = {{"own", "Its own order"}, {"az", "Title A–Z"},
            {"artist", "Artist"}, {"added", "Recently added"}, {"plays", "Most played"},
            {"lately", "Not played lately"}};

    /** Where Home Media's songs come from (tests: made-up ones). */
    interface HomeSongs {
        boolean signedIn();

        List<MusicSong> songs() throws Exception;
    }

    private final Db db;
    private final HomeSongs home;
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

    // what is kept, read once
    private final Object log = new Object();
    private List<MacMusic.Play> plays;
    private Map<String, MacMusic.Learned> learned;
    private Map<String, String> choices;
    private int lines;

    Music(final Path dataDir, final Db db, final HomeMedia home) {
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
        }, Clock.systemDefaultZone());
    }

    Music(final Path dataDir, final Db db, final HomeSongs home, final Clock clock) {
        this.dir = dataDir.resolve("music");
        this.db = db;
        this.home = home;
        this.clock = clock;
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
        out.put("seconds", seconds);
        out.put("sort", order);
        out.put("sorts", sorts);
        out.put("songs", songs(songs));
        return out;
    }

    /**
     * What a Play button plays: a list "shuffle"d in runs of genres that sound alike, a genre's
     * "mix" (with the genres like it), or "own", the list as it is.
     */
    synchronized JsonObject play(final String kind, final String key, final String how)
            throws Exception {
        final MacMusic.Library lib = library(false);
        final long now = clock.millis();
        if ("mix".equals(how) && "genre".equals(kind)) {
            final MusicMix.Mix m = MusicMix.genre(key, lib.songs, lib.patterns, now,
                    clock.getZone(), new Random());
            return obj("title", m.title, "songs", songs(m.songs));
        }
        final List<MusicSong> songs = songsOf(lib, kind, key);
        return obj("title", key, "songs", songs("own".equals(how) ? songs
                : MusicMix.flow(songs, null, lib.patterns, now, new Random())));
    }

    /** This song, then a mix of its genre and the ones like it. */
    synchronized JsonObject radio(final String url) throws Exception {
        final MacMusic.Library lib = library(false);
        final MusicSong s = lib.find(Services.idOf(url), url);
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

    private static MusicSong songFor(final MacMusic.Library lib, final JsonObject item) {
        final String url = item.getString("url", "");
        final MusicSong known = lib.find(Services.idOf(url), url);
        return known != null ? known : MacMusic.stranger(Services.idOf(url), url,
                item.getString("title", ""), item.getString("uploader", ""),
                item.getLong("duration", -1));
    }

    /** What the library knows of a song, or nothing when it isn't in it. */
    synchronized JsonObject song(final String url) throws Exception {
        final MusicSong s = library(false).find(Services.idOf(url), url);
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
        synchronized (log) {
            read();
            final String id = Services.idOf(url) + " " + url;
            if (genre.isEmpty()) {
                choices.remove(id);
            } else {
                choices.put(id, genre);
            }
            final JsonObject o = new JsonObject();
            o.putAll(choices);
            replace("genres.json", JsonWriter.string(o));
        }
        synchronized (this) {
            stale = true;
        }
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
        return obj("type", "stream", "url", s.url, "title", s.title.isEmpty() ? s.name : s.title,
                "uploader", s.uploader, "uploaderUrl", channels.get(s.id()),
                "thumbnail", s.thumbnail.isEmpty() ? null : s.thumbnail, "duration", s.duration,
                "streamType", s.audioOnly ? "AUDIO_STREAM" : "VIDEO_STREAM",
                "song", obj("name", s.name, "artist", s.artist, "artistKey", MacMusic.artistKey(s),
                        "album", s.album, "albumKey", MacMusic.albumKey(s), "genre", s.genre,
                        "genreLabel", MusicGenres.label(s.genre), "group", s.flowGroup(),
                        "groupLabel", MusicGenres.label(s.flowGroup()), "chosen", s.override));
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
        final List<MacMusic.Play> played;
        final Map<String, MacMusic.Learned> known;
        final Map<String, String> chosen;
        synchronized (log) {
            read();
            played = new ArrayList<>(plays);
            known = new HashMap<>(learned);
            chosen = new HashMap<>(choices);
        }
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
                || info.getDuration() > LONGEST_SECONDS) {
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
        synchronized (log) {
            read();
            final MacMusic.Play last = plays.isEmpty() ? null : plays.get(plays.size() - 1);
            if (last != null && last.id().equals(play.id()) && play.at - last.at < 15_000) {
                return;                           // the same song again at once (a reload)
            }
            final StringBuilder out = new StringBuilder();
            if (last != null && !last.id().equals(play.id()) && last.duration >= 60) {
                final long heard = play.at - last.at;
                if (heard >= 0 && heard < Math.min(last.duration * 500L, 120_000L)) {
                    last.skipped = true;
                    out.append(skipLine(last, play.at));
                }
            }
            plays.add(play);
            out.append(playLine(play));
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("plays.jsonl"), out, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            lines += (int) out.chars().filter(c -> c == '\n').count();
            if (lines > 2 * KEEP_PLAYS) {
                shorten();
            }
            final MacMusic.Learned before = learned.get(play.id());
            if ((!tags.isEmpty() || !category.isEmpty()) && (before == null
                    || !before.tags.equals(tags) || !before.category.equals(category))) {
                learned.remove(play.id());
                learned.put(play.id(), new MacMusic.Learned(tags, category));
                while (learned.size() > KEEP_LEARNED) {
                    learned.remove(learned.keySet().iterator().next());
                }
                final JsonObject o = new JsonObject();
                learned.forEach((id, l) -> o.put(id, obj("t", new JsonArray(l.tags),
                        "c", l.category)));
                replace("learned.json", JsonWriter.string(o));
            }
        }
    }

    /** Removed from the watch history, or all of it (null): forgotten here too. */
    void forget(final String url) throws IOException {
        synchronized (log) {
            read();
            if (url == null) {
                plays.clear();
                learned.clear();
                Files.deleteIfExists(dir.resolve("plays.jsonl"));
                Files.deleteIfExists(dir.resolve("learned.json"));
                lines = 0;
            } else if (plays.removeIf(p -> p.url.equals(url))) {
                shorten();
            }
        }
        synchronized (this) {
            stale = true;
        }
    }

    private static String playLine(final MacMusic.Play p) {
        return JsonWriter.string(obj("p", 1, "at", p.at, "s", p.service, "u", p.url,
                "t", p.title, "a", p.uploader, "d", p.duration)) + "\n";
    }

    private static String skipLine(final MacMusic.Play p, final long at) {
        return JsonWriter.string(obj("k", 1, "at", at, "s", p.service, "u", p.url)) + "\n";
    }

    /** Writes the log anew with its newest {@link #KEEP_PLAYS} plays. */
    private void shorten() throws IOException {
        plays = new ArrayList<>(plays.subList(Math.max(0, plays.size() - KEEP_PLAYS),
                plays.size()));
        final StringBuilder sb = new StringBuilder();
        lines = 0;
        for (final MacMusic.Play p : plays) {
            sb.append(playLine(p));
            lines++;
            if (p.skipped) {
                sb.append(skipLine(p, p.at));
                lines++;
            }
        }
        replace("plays.jsonl", sb.toString());
    }

    private void replace(final String name, final String text) throws IOException {
        Files.createDirectories(dir);
        final Path tmp = dir.resolve(name + ".tmp");
        Files.writeString(tmp, text, StandardCharsets.UTF_8);
        Os.replace(tmp, dir.resolve(name));
    }

    private void read() {
        if (plays != null) {
            return;
        }
        plays = new ArrayList<>();
        learned = new LinkedHashMap<>();
        choices = new LinkedHashMap<>();
        lines = 0;
        final Path file = dir.resolve("plays.jsonl");
        if (Files.exists(file)) {
            final Map<String, MacMusic.Play> lastOf = new HashMap<>();
            for (final String line : text(file).split("\n")) {
                if (line.isBlank()) {
                    continue;
                }
                lines++;
                try {
                    final JsonObject o = JsonParser.object().from(line);
                    if (o.has("p")) {
                        final MacMusic.Play p = new MacMusic.Play(o.getLong("at"), o.getInt("s"),
                                o.getString("u", ""), o.getString("t", ""), o.getString("a", ""),
                                o.getLong("d", -1));
                        plays.add(p);
                        lastOf.put(p.id(), p);
                    } else if (o.has("k")) {
                        final MacMusic.Play p = lastOf.get(o.getInt("s") + " "
                                + o.getString("u", ""));
                        if (p != null) {
                            p.skipped = true;
                        }
                    }
                } catch (final Exception e) {
                    // a line cut short when the computer stopped: skip it
                }
            }
        }
        for (final Map.Entry<String, Object> e : object("learned.json").entrySet()) {
            if (e.getValue() instanceof JsonObject v) {
                final List<String> tags = new ArrayList<>();
                for (final Object t : v.getArray("t")) {
                    tags.add(String.valueOf(t));
                }
                learned.put(e.getKey(), new MacMusic.Learned(tags, v.getString("c", "")));
            }
        }
        for (final Map.Entry<String, Object> e : object("genres.json").entrySet()) {
            choices.put(e.getKey(), String.valueOf(e.getValue()));
        }
    }

    private JsonObject object(final String name) {
        final Path file = dir.resolve(name);
        try {
            return Files.exists(file) ? JsonParser.object().from(text(file)) : new JsonObject();
        } catch (final Exception e) {
            System.err.println("music: " + name + " couldn't be read: " + e);
            return new JsonObject();
        }
    }

    private static String text(final Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (final IOException e) {
            System.err.println("music: " + file.getFileName() + " couldn't be read: " + e);
            return "";
        }
    }
}
