package org.schabi.newpipe.backup;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonWriter;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import npd.sync.MusicLog;

/**
 * Checks PrefTypes and BackupData without Android: android/backup-test/run.sh. Everything here
 * is made up: no real server, name or title.
 */
public final class BackupTest {
    private static int failures;
    private static int checks;

    private static final String TOKEN = "TOKEN-0f2c4d6e8a";
    private static final String USER_ID = "USERID-77aa77aa77aa";
    private static final String OLD_DEVICE = "newpipe-sync-old-phone";
    private static final String NEW_DEVICE = "newpipe-sync-new-phone";
    private static final String SERVER = "https://media.example.invalid";
    private static final String SERVER_ID = "0123456789abcdef0123456789abcdef";
    private static final List<String> ALL = BackupData.GROUPS;

    private BackupTest() {
    }

    public static void main(final String[] args) throws Exception {
        newPipeLosesDecimals();
        kindsFromTheFile();
        kindsWithoutTheFile();
        settingsReadWrong();
        whatGoesIntoTheFile();
        onlyWhatIsChosen();
        nothingToPutIn();
        ontoANewPhone();
        twiceChangesNothing();
        ontoAPhoneInUse();
        musicThatSyncs();
        listsStayShort();
        signIn();
        aFileMadeByHand();
        filesItCannotRead();
        theZip();
        System.out.println(checks + " checks, " + failures + " failed");
        if (failures > 0) {
            System.exit(1);
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Settings: the kinds of number
    //////////////////////////////////////////////////////////////////////////*/

    /** A phone's settings, of every kind Android keeps. */
    private static Map<String, Object> settings() {
        final Map<String, Object> s = new LinkedHashMap<>();
        s.put("playback_speed_key", 2.0f);
        s.put("playback_pitch_key", 1.05f);
        s.put("adjustment_step_key", 0.05f);
        s.put("screen_brightness_key", 0.37f);
        s.put("popup_saved_width", 842.5f);
        s.put("update_expiry_key", 1798012345L);              // seconds: fits an Int
        s.put("kao_last_checked", 0L);
        s.put("screen_brightness_timestamp_key", 1798012345678L);
        s.put("npd_update_asked_at", 1798012000000L);
        s.put("last_used_preferences_version", 10);
        s.put("popup_saved_x", -3);
        s.put("npsync_smart_shuffle", true);
        s.put("service", "YouTube");
        s.put("show_channel_tabs", new HashSet<>(Arrays.asList("show_channel_tabs_videos",
                "show_channel_tabs_about")));
        return s;
    }

    /** As NewPipe writes its settings into the export (ImportExportManager.exportDatabase). */
    private static String written(final Map<String, Object> settings) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        JsonWriter.indent("").on(out).object(settings).done();
        return new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }

    /**
     * As NewPipe 0.29.3 reads them back (ImportExportManager.loadJsonPrefs): the kind it keeps a
     * value as, or null where it has no case for the value and drops the setting.
     */
    private static Object keptByNewPipe(final Object value) {
        if (value instanceof Boolean || value instanceof Float || value instanceof Integer
                || value instanceof Long || value instanceof String) {
            return value;
        } else if (value instanceof JsonArray) {
            return new HashSet<>((JsonArray) value);
        }
        return null;
    }

    /** A whole settings import, with every number through {@code kinds} first (or not: null). */
    private static Map<String, Object> imported(final String json, final PrefTypes kinds)
            throws Exception {
        final Map<String, Object> out = new LinkedHashMap<>();
        for (final Map.Entry<String, Object> e : JsonParser.object().from(json).entrySet()) {
            final Object kept = keptByNewPipe(kinds == null ? e.getValue()
                    : kinds.typed(e.getKey(), e.getValue()));
            if (kept != null) {
                out.put(e.getKey(), kept);
            }
        }
        return out;
    }

    /** The bug, with NewPipe's own JSON library, and that PrefTypes puts it right. */
    private static void newPipeLosesDecimals() throws Exception {
        final Map<String, Object> phone = settings();
        final String json = written(phone);

        final Map<String, Object> asNewPipe = imported(json, null);
        check("NewPipe drops the playback speed", !asNewPipe.containsKey("playback_speed_key"));
        check("NewPipe drops the pitch", !asNewPipe.containsKey("playback_pitch_key"));
        check("NewPipe drops the brightness", !asNewPipe.containsKey("screen_brightness_key"));
        check("NewPipe keeps the update check's time as an Int",
                asNewPipe.get("update_expiry_key") instanceof Integer);

        // an export from official NewPipe (it says no kinds), onto a phone just set up
        final Map<String, Object> fixed = imported(json, new PrefTypes(null, new HashMap<>()));
        same("playback speed", 2.0f, fixed.get("playback_speed_key"));
        same("pitch", 1.05f, fixed.get("playback_pitch_key"));
        same("speed step", 0.05f, fixed.get("adjustment_step_key"));
        same("brightness", 0.37f, fixed.get("screen_brightness_key"));
        same("popup width", 842.5f, fixed.get("popup_saved_width"));
        same("update check's time is a Long", 1798012345L, fixed.get("update_expiry_key"));
        same("Keep Android Open's time is a Long", 0L, fixed.get("kao_last_checked"));
        same("brightness time", 1798012345678L, fixed.get("screen_brightness_timestamp_key"));
        same("the whole phone, each setting of its own kind", phone, fixed);
    }

    /** NewPipe Sync's export says the kinds: any setting comes back as it was. */
    private static void kindsFromTheFile() throws Exception {
        final Map<String, Object> phone = settings();
        phone.put("a_long_newpipe_adds_one_day", 5L);
        phone.put("a_float_newpipe_adds_one_day", 3.0E10f);
        phone.put("a_tiny_float", 1.0E-5f);
        phone.put("a_big_int", 2_100_000_000);               // the JSON reader gives a Long
        phone.put("a_small_int", Integer.MIN_VALUE);
        final Map<String, String> kinds = PrefTypes.record(phone);
        same("floats are recorded", PrefTypes.FLOAT, kinds.get("playback_speed_key"));
        same("longs are recorded", PrefTypes.LONG, kinds.get("update_expiry_key"));
        check("nothing else is recorded", !kinds.containsKey("last_used_preferences_version")
                && !kinds.containsKey("service") && !kinds.containsKey("npsync_smart_shuffle"));

        final Map<String, Object> back = imported(written(phone), new PrefTypes(kinds,
                new HashMap<>()));
        same("with its kinds, the whole phone comes back", phone, back);

        // a float someone wrote as a whole number by hand
        same("2 for a float is 2.0", 2.0f, new PrefTypes(kinds, null)
                .typed("playback_speed_key", 2));
        same("a word that isn't a kind is ignored", 7, new PrefTypes(
                Collections.singletonMap("x", "double"), null).typed("x", 7));
    }

    /** Without kinds in the file, the phone's own settings help. */
    private static void kindsWithoutTheFile() {
        final Map<String, Object> here = new HashMap<>();
        here.put("some_long", 12L);
        here.put("some_float", 1.5f);
        here.put("some_int", 3);
        final PrefTypes kinds = new PrefTypes(null, here);
        same("a Long on this phone stays one", 40L, kinds.typed("some_long", 40));
        same("a Float on this phone stays one", 2.0f, kinds.typed("some_float", 2));
        same("an Int on this phone stays one", 2_100_000_000,
                kinds.typed("some_int", 2_100_000_000L));
        same("an Int that doesn't fit is a Long", 3_000_000_000L,
                kinds.typed("some_int", 3_000_000_000L));
        same("unknown and small: an Int", 9, kinds.typed("unknown", 9));
        same("unknown and big: a Long", 9_000_000_000L, kinds.typed("unknown", 9_000_000_000L));
        same("a decimal is always a Float", 0.5f, kinds.typed("unknown", 0.5));
        same("text stays text", "2.0", kinds.typed("playback_speed_key", "2.0"));
        same("a switch stays a switch", true, kinds.typed("x", true));
    }

    /** A phone that imported before the fix: the Longs kept as Ints are found. */
    private static void settingsReadWrong() throws Exception {
        final Map<String, Object> broken = imported(written(settings()), null);
        final Map<String, Long> wrong = PrefTypes.misread(broken);
        same("the update check's time is put right", 1798012345L, wrong.get("update_expiry_key"));
        same("Keep Android Open's time too", 0L, wrong.get("kao_last_checked"));
        same("only those two were wrong", 2, wrong.size());
        check("a phone that is right has nothing to put right",
                PrefTypes.misread(settings()).isEmpty());
        check("neither has a new phone", PrefTypes.misread(new HashMap<>()).isEmpty());
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Phones
    //////////////////////////////////////////////////////////////////////////*/

    /** A phone in use: signed in to Home Media, with torrent sources and a play log. */
    private static BackupData.Phone oldPhone() {
        final BackupData.Phone p = new BackupData.Phone();
        p.model = "Old Phone 9";
        p.app = "0.29.3-sync.22";
        p.paired = true;
        p.defaultServer = SERVER;
        p.defaultServerId = SERVER_ID;
        p.settings = settings();

        final Map<String, Object> home = new LinkedHashMap<>();
        home.put("server", SERVER);
        home.put("lan", "");
        home.put("server_id", SERVER_ID);
        home.put("token", TOKEN);
        home.put("user_id", USER_ID);
        home.put("user_name", "pat");
        home.put("device_id", OLD_DEVICE);
        home.put("kiosks", "Movies\nShows\nMusic");
        home.put("found_lan", "http://192.0.2.44:8096");
        home.put("smart_play", false);
        home.put("movies_category", "Kids & family");
        home.put("movies_sort", "year");
        home.put("speed_bps", 31_000_000L);
        home.put("speed_at", 1798000000000L);
        home.put("service_before_outage", 0);
        home.put("save_pending", "[{\"id\":\"PENDING-1\",\"url\":\"https://example.invalid/v\","
                + "\"kind\":\"video\",\"title\":\"A waiting save\",\"at\":1798000100}]");
        home.put("save_recent", "[{\"id\":\"RECENT-1\",\"title\":\"A recent save\"}]");
        home.put("save_commands", "[{\"id\":\"COMMAND-1\",\"action\":\"stop\"}]");
        home.put("save_commands_pending", "[{\"id\":\"COMMAND-2\",\"action\":\"delete\"}]");
        home.put("save_hidden", "[\"hidden-1\",\"hidden-2\"]");
        p.home = home;

        final Map<String, Object> torrents = new LinkedHashMap<>();
        torrents.put("sources", "[{\"id\":\"archive\",\"name\":\"Internet Archive\","
                + "\"type\":\"archive\",\"enabled\":false,\"mediatype\":\"movies\"},"
                + "{\"id\":\"ab12cd34\",\"name\":\"My indexer\",\"type\":\"torznab\","
                + "\"enabled\":true,\"url\":\"http://indexer.example.invalid:9117/api?apikey=K1"
                + "&q={query}\",\"pages\":2,\"follow\":\"\"}]");
        torrents.put("history", "[{\"item\":\"night of the test\",\"title\":\"Night.of.the.Test"
                + ".1968\",\"infohash\":\"aaaa\",\"source\":\"Internet Archive\",\"page_url\":"
                + "\"https://example.invalid/1\",\"kind\":\"movie\",\"time\":1797000000},"
                + "{\"item\":\"a made-up film\",\"title\":\"A.Made.Up.Film\",\"infohash\":"
                + "\"bbbb\",\"source\":\"My indexer\",\"page_url\":\"\",\"kind\":\"movie\","
                + "\"time\":1797500000}]");
        torrents.put("tf_min_match", "0.75");
        torrents.put("tf_min_seeders", "5");
        torrents.put("tf_prefer_words", "1080p, remastered");
        torrents.put("tf_skip_downloaded", false);
        p.torrents = torrents;

        final Map<String, Object> music = new LinkedHashMap<>();
        music.put("choices", "{\"0 https://example.invalid/watch?v=one\":\"hymns\","
                + "\"0 https://example.invalid/watch?v=two\":\"not_music\"}");
        music.put("sort_playlist", "artist");
        music.put("sort_genre", "added");
        p.music = music;
        // as PlayLog writes them (org.json: any order of the names), a skip marker after the
        // next play, and a line cut short when the phone stopped
        p.plays = "{\"p\":1,\"at\":1797000000000,\"s\":0,\"u\":\"https://example.invalid/watch"
                + "?v=one\",\"t\":\"Song \\\"One\\\"\",\"a\":\"An Artist - Topic\",\"d\":215}\n"
                + "{\"d\":180,\"a\":\"Another Artist\",\"t\":\"Song Two\",\"u\":\"https://example"
                + ".invalid/watch?v=two\",\"s\":0,\"at\":1797000060000,\"p\":1}\n"
                + "{\"k\":1,\"at\":1797000060000,\"s\":0,\"u\":\"https://example.invalid/watch"
                + "?v=one\"}\n"
                + "{\"p\":1,\"at\":1797000300000,\"s\":5,\"u\":\"https://media.example.invalid/"
                + "web/#/details?id=song3\",\"t\":\"Song Three\",\"a\":\"\",\"d\":-1}\n"
                + "{\"p\":1,\"at\":17970003";
        p.learned = "{\"0 https://example.invalid/watch?v=one\":{\"t\":[\"hymn\",\"choir\"],"
                + "\"c\":\"Music\"},\"0 https://example.invalid/watch?v=two\":{\"t\":[],"
                + "\"c\":\"Education\"}}";
        return p;
    }

    /** A phone just set up: NewPipe Sync installed and opened once. */
    private static BackupData.Phone newPhone() {
        final BackupData.Phone p = new BackupData.Phone();
        p.model = "New Phone 10";
        p.app = "0.29.3-sync.22";
        p.defaultServer = SERVER;
        p.defaultServerId = SERVER_ID;
        final Map<String, Object> home = new LinkedHashMap<>();
        home.put("device_id", NEW_DEVICE);
        p.home = home;
        p.torrents = new LinkedHashMap<>();
        p.music = new LinkedHashMap<>();
        return p;
    }

    /** What the Android side does with the changes (Backup.bring). */
    private static void apply(final BackupData.Phone phone, final BackupData.Changes c) {
        final Map<String, Object> home = new LinkedHashMap<>(phone.home);
        home.putAll(c.home);
        home.keySet().removeAll(c.homeRemoved);
        phone.home = home;
        final Map<String, Object> torrents = new LinkedHashMap<>(phone.torrents);
        torrents.putAll(c.torrents);
        phone.torrents = torrents;
        final Map<String, Object> music = new LinkedHashMap<>(phone.music);
        music.putAll(c.music);
        phone.music = music;
        if (c.plays != null) {
            phone.plays = c.plays;
        }
        if (c.learned != null) {
            phone.learned = c.learned;
        }
    }

    private static BackupData.Doc file(final BackupData.Phone from) {
        return BackupData.read(BackupData.export(from, ALL, 1798020000L));
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Into the file
    //////////////////////////////////////////////////////////////////////////*/

    private static void whatGoesIntoTheFile() throws Exception {
        final String text = BackupData.export(oldPhone(), ALL, 1798020000L);
        final JsonObject json = JsonParser.object().from(text);
        same("format", 1, json.getInt("format"));
        same("made on", "Old Phone 9", json.getString("phone"));
        same("made at", 1798020000L, json.getLong("made"));
        same("was paired", true, json.getBoolean("paired"));
        same("kinds of the settings", PrefTypes.FLOAT,
                json.getObject("kinds").getString("playback_speed_key"));

        for (final String secret : new String[]{TOKEN, USER_ID, OLD_DEVICE, "192.0.2.44",
                "PENDING-1", "A waiting save", "RECENT-1", "COMMAND-1", "COMMAND-2", "token",
                "user_id", "device_id", "found_lan", "kiosks", "speed_bps",
                "service_before_outage", "save_pending", "save_recent", "save_commands"}) {
            check("not in the file: " + secret, !text.contains(secret));
        }
        // the settings themselves aren't repeated either (NewPipe's own entry has them)
        check("NewPipe's settings aren't in it", !text.contains("show_channel_tabs_videos"));

        final JsonObject home = json.getObject(BackupData.HOME);
        same("who was signed in", "pat", home.getString("signed_in_as"));
        same("server", SERVER, home.getObject("settings").getString("server"));
        same("server id", SERVER_ID, home.getObject("settings").getString("server_id"));
        same("Smart Play", false, home.getObject("settings").getBoolean("smart_play", true));
        same("Movies' category", "Kids & family",
                home.getObject("settings").getString("movies_category"));
        same("rows taken off the list", 2, home.getArray("hidden").size());

        final JsonObject torrents = json.getObject(BackupData.TORRENTS);
        same("sources", 2, torrents.getArray("sources").size());
        check("a source's address goes as it was typed, key and all", JsonWriter.string(
                torrents.getArray("sources")).contains("apikey=K1&q={query}"));
        same("saved torrents", 2, torrents.getArray("saved").size());
        same("a rule", "5", torrents.getObject("settings").getString("tf_min_seeders"));
        same("a switch", false,
                torrents.getObject("settings").getBoolean("tf_skip_downloaded", true));

        final JsonObject music = json.getObject(BackupData.MUSIC);
        same("genre choices", 2, music.getObject("choices").size());
        same("how lists are sorted", "artist", music.getObject("sorts").getString("playlist"));
        same("plays (the cut line left out)", 3, music.getArray("plays").size());
        same("a skip is kept with its play", true,
                music.getArray("plays").getObject(0).getBoolean("skipped", false));
        same("the others weren't skipped", false,
                music.getArray("plays").getObject(1).getBoolean("skipped", false));
        same("a title with quotes", "Song \"One\"",
                music.getArray("plays").getObject(0).getString("t"));
        same("what was learned", 2, music.getObject("learned").size());

        final BackupData.Doc doc = BackupData.read(text);
        same("the file's groups", ALL, doc.groups());
        same("counted: sources", 2, doc.count("sources"));
        same("counted: saved", 2, doc.count("saved"));
        same("counted: plays", 3, doc.count("plays"));
        same("counted: choices", 2, doc.count("choices"));
        same("read back: who", "pat", doc.signedInAs());
        same("read back: the phone", "Old Phone 9", doc.phone());
        same("read back: paired", true, doc.paired());
        same("read back: kinds", PrefTypes.LONG, doc.kinds().get("update_expiry_key"));
    }

    private static void onlyWhatIsChosen() {
        final BackupData.Doc music = BackupData.read(BackupData.export(oldPhone(),
                Collections.singletonList(BackupData.MUSIC), 1));
        same("only the music player", Collections.singletonList(BackupData.MUSIC),
                music.groups());
        same("then nobody is named", "", music.signedInAs());

        final String none = BackupData.export(oldPhone(), Collections.emptyList(), 1);
        final BackupData.Doc doc = BackupData.read(none);
        check("nothing chosen: no group", doc.groups().isEmpty());
        check("but the kinds of the settings, always", doc.kinds().size() >= 9);
        check("no source in it", !none.contains("indexer"));
        check("no server in it", !none.contains("media.example"));

        // importing only some of a full file
        final BackupData.Phone phone = newPhone();
        final BackupData.Changes c = BackupData.changes(file(oldPhone()),
                Collections.singletonList(BackupData.TORRENTS), phone);
        check("only Find torrents is brought", c.home.isEmpty() && c.music.isEmpty()
                && c.plays == null && c.learned == null && !c.torrents.isEmpty());
        same("and said so", Collections.singletonList(BackupData.TORRENTS), c.brought);
        same("nobody to sign in as", "", c.signInAgainAs);
    }

    private static void nothingToPutIn() {
        final BackupData.Phone fresh = newPhone();
        for (final String group : ALL) {
            check("a new phone has no " + group + " to put in", !BackupData.has(fresh, group));
        }
        check("so its file has no group", file(fresh).groups().isEmpty());
        check("an old phone has all three", BackupData.has(oldPhone(), BackupData.HOME)
                && BackupData.has(oldPhone(), BackupData.TORRENTS)
                && BackupData.has(oldPhone(), BackupData.MUSIC));
        check("a group nobody knows", !BackupData.has(oldPhone(), "pairing"));

        // every source removed is a list to carry; a list that can't be read isn't
        final BackupData.Phone none = newPhone();
        none.torrents = Collections.singletonMap("sources", "[]");
        check("no sources left: carried as that", file(none).has(BackupData.TORRENTS));
        final BackupData.Phone onto = newPhone();
        apply(onto, BackupData.changes(file(none), ALL, onto));
        same("and the new phone has none either", "[]", onto.torrents.get("sources"));
        final BackupData.Phone broken = newPhone();
        broken.torrents = Collections.singletonMap("sources", "[{\"id\":");
        check("sources that can't be read: not carried",
                !BackupData.has(broken, BackupData.TORRENTS));
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Onto a phone
    //////////////////////////////////////////////////////////////////////////*/

    private static void ontoANewPhone() throws Exception {
        final BackupData.Phone old = oldPhone();
        final BackupData.Phone phone = newPhone();
        final BackupData.Changes c = BackupData.changes(file(old), ALL, phone);
        same("all three brought", ALL, c.brought);
        apply(phone, c);

        // Home Media: the settings, not the sign-in
        same("server", SERVER, phone.home.get("server"));
        same("server id", SERVER_ID, phone.home.get("server_id"));
        same("Smart Play", false, phone.home.get("smart_play"));
        same("Movies' category", "Kids & family", phone.home.get("movies_category"));
        same("Movies' order", "year", phone.home.get("movies_sort"));
        same("rows taken off the list", "[\"hidden-1\",\"hidden-2\"]",
                phone.home.get("save_hidden"));
        same("the phone keeps its own device id", NEW_DEVICE, phone.home.get("device_id"));
        for (final String key : new String[]{"token", "user_id", "user_name", "kiosks",
                "found_lan", "speed_bps", "save_pending", "save_recent", "save_commands",
                "save_commands_pending", "service_before_outage"}) {
            check("not brought: " + key, !phone.home.containsKey(key));
        }
        same("sign in again as", "pat", c.signInAgainAs);
        same("and Home Media's settings say so", "pat",
                phone.home.get(BackupData.HOME_SIGN_IN_AGAIN));
        check("nothing was signed out", !c.signedOut && c.homeRemoved.isEmpty());

        // Find torrents
        same("sources, as they were", JsonParser.array().from((String) old.torrents
                .get("sources")), JsonParser.array().from((String) phone.torrents.get("sources")));
        same("saved torrents", JsonParser.array().from((String) old.torrents.get("history")),
                JsonParser.array().from((String) phone.torrents.get("history")));
        for (final String key : new String[]{"tf_min_match", "tf_min_seeders", "tf_prefer_words",
                "tf_skip_downloaded"}) {
            same("rule " + key, old.torrents.get(key), phone.torrents.get(key));
        }
        check("a rule the old phone never set isn't made up",
                !phone.torrents.containsKey("tf_max_follow"));

        // the music player
        same("genre choices", JsonParser.object().from((String) old.music.get("choices")),
                JsonParser.object().from((String) phone.music.get("choices")));
        same("how playlists are sorted", "artist", phone.music.get("sort_playlist"));
        same("how genres are sorted", "added", phone.music.get("sort_genre"));
        same("what was learned", JsonParser.object().from(old.learned),
                JsonParser.object().from(phone.learned));
        final List<MusicLog.Play> plays = MusicLog.parsePlays(phone.plays);
        same("plays", 3, plays.size());
        same("first play: when", 1797000000000L, plays.get(0).at);
        same("first play: name", "Song \"One\"", plays.get(0).title);
        same("first play: channel", "An Artist - Topic", plays.get(0).uploader);
        same("first play: length", 215L, plays.get(0).duration);
        same("first play: skipped", true, plays.get(0).skipped);
        same("second play: not skipped", false, plays.get(1).skipped);
        same("third play: a Home Media song", 5, plays.get(2).service);
        // the lines PlayLog reads: {"p":1,"at","s","u","t","a","d"} and {"k":1,"at","s","u"}
        final String[] lines = phone.plays.split("\n");
        same("lines: three plays and a skip", 4, lines.length);
        final JsonObject play = JsonParser.object().from(lines[0]);
        check("a play's line", play.has("p") && play.isNumber("at") && play.isNumber("s")
                && play.isString("u") && play.isString("t") && play.isString("a")
                && play.isNumber("d"));
        final JsonObject skip = JsonParser.object().from(lines[1]);
        check("a skip's line, right after its play", skip.has("k") && !skip.has("p")
                && skip.getString("u").equals(play.getString("u"))
                && skip.getInt("s") == play.getInt("s"));
        check("the log ends with a line break", phone.plays.endsWith("\n"));
    }

    private static void twiceChangesNothing() {
        final BackupData.Phone phone = newPhone();
        apply(phone, BackupData.changes(file(oldPhone()), ALL, phone));
        final BackupData.Changes again = BackupData.changes(file(oldPhone()), ALL, phone);
        check("the same file again changes nothing", again.isEmpty());
        same("but still says who to sign in as", "pat", again.signInAgainAs);

        // and a phone's own file changes nothing on it (it stays signed in)
        final BackupData.Phone old = oldPhone();
        final BackupData.Changes own = BackupData.changes(file(old), ALL, old);
        check("a phone's own file changes nothing on it", own.isEmpty());
        check("it stays signed in", !own.signedOut && own.signInAgainAs.isEmpty());
    }

    /** The new phone was used before the old one's file arrived: nothing of its own is lost. */
    private static void ontoAPhoneInUse() throws Exception {
        final BackupData.Phone phone = newPhone();
        final Map<String, Object> torrents = new LinkedHashMap<>();
        torrents.put("sources", "[{\"id\":\"archive\",\"name\":\"Internet Archive\",\"type\":"
                + "\"archive\",\"enabled\":true,\"mediatype\":\"\"},"
                + "{\"id\":\"ffff0000\",\"name\":\"The same indexer, typed again\",\"type\":"
                + "\"torznab\",\"enabled\":true,\"url\":\"http://indexer.example.invalid:9117/"
                + "api?apikey=K1&q={query}\",\"pages\":1,\"follow\":\"\"},"
                + "{\"id\":\"99990000\",\"name\":\"A new site\",\"type\":\"web\",\"enabled\":true,"
                + "\"url\":\"https://new.example.invalid/?q={query}\",\"pages\":1,\"follow\":\"\"}]");
        torrents.put("history", "[{\"item\":\"saved since\",\"title\":\"Saved.Since\","
                + "\"infohash\":\"cccc\",\"source\":\"A new site\",\"page_url\":\"\",\"kind\":"
                + "\"movie\",\"time\":1797900000},{\"item\":\"night of the test\",\"title\":"
                + "\"Night.of.the.Test.1968\",\"infohash\":\"aaaa\",\"source\":\"Internet Archive"
                + "\",\"page_url\":\"https://example.invalid/1\",\"kind\":\"movie\",\"time\":"
                + "1797000000}]");
        torrents.put("tf_min_seeders", "2");
        phone.torrents = torrents;
        final Map<String, Object> music = new LinkedHashMap<>();
        music.put("choices", "{\"0 https://example.invalid/watch?v=one\":\"gospel\","
                + "\"0 https://example.invalid/watch?v=nine\":\"jazz\"}");
        music.put("sort_playlist", "az");
        phone.music = music;
        phone.plays = "{\"p\":1,\"at\":1797000060000,\"s\":0,\"u\":\"https://example.invalid/"
                + "watch?v=two\",\"t\":\"Song Two\",\"a\":\"Another Artist\",\"d\":180}\n"
                + "{\"p\":1,\"at\":1797900000000,\"s\":0,\"u\":\"https://example.invalid/watch"
                + "?v=nine\",\"t\":\"Song Nine\",\"a\":\"A Band\",\"d\":200}\n"
                + "{\"p\":1,\"at\":1797900100000,\"s\":0,\"u\":\"https://example.invalid/watch"
                + "?v=ten\",\"t\":\"Song Ten\",\"a\":\"A Band\",\"d\":200}\n"
                + "{\"k\":1,\"at\":1797900100000,\"s\":0,\"u\":\"https://example.invalid/watch"
                + "?v=nine\"}\n";
        phone.learned = "{\"0 https://example.invalid/watch?v=one\":{\"t\":[\"newer\"],"
                + "\"c\":\"Music\"},\"0 https://example.invalid/watch?v=nine\":{\"t\":[\"jazz\"],"
                + "\"c\":\"Music\"}}";
        final Map<String, Object> home = new LinkedHashMap<>(phone.home);
        home.put("save_hidden", "[\"hidden-2\",\"hidden-9\"]");
        home.put("movies_sort", "rating");
        phone.home = home;

        apply(phone, BackupData.changes(file(oldPhone()), ALL, phone));

        final JsonArray sources = JsonParser.array().from((String) phone.torrents.get("sources"));
        final List<String> names = new ArrayList<>();
        for (final Object s : sources) {
            names.add(((JsonObject) s).getString("name"));
        }
        same("sources: the phone's own, the same one not twice", Arrays.asList("Internet Archive",
                "The same indexer, typed again", "A new site"), names);
        same("the phone's own Internet Archive setting stays", true,
                sources.getObject(0).getBoolean("enabled"));
        final JsonArray saved = JsonParser.array().from((String) phone.torrents.get("history"));
        final List<String> hashes = new ArrayList<>();
        for (final Object s : saved) {
            hashes.add(((JsonObject) s).getString("infohash"));
        }
        same("saved torrents: both phones', none twice, oldest first",
                Arrays.asList("aaaa", "bbbb", "cccc"), hashes);
        same("a rule takes the file's value", "5", phone.torrents.get("tf_min_seeders"));

        final JsonObject choices = JsonParser.object().from((String) phone.music.get("choices"));
        same("a choice made on both: this phone's stays", "gospel",
                choices.getString("0 https://example.invalid/watch?v=one"));
        same("a choice only in the file comes", "not_music",
                choices.getString("0 https://example.invalid/watch?v=two"));
        same("a choice only on the phone stays", "jazz",
                choices.getString("0 https://example.invalid/watch?v=nine"));
        same("a list's order takes the file's value", "artist", phone.music.get("sort_playlist"));

        final List<MusicLog.Play> plays = MusicLog.parsePlays(phone.plays);
        final List<Long> times = new ArrayList<>();
        for (final MusicLog.Play p : plays) {
            times.add(p.at);
        }
        same("plays: both phones', in the order they happened, none twice",
                Arrays.asList(1797000000000L, 1797000060000L, 1797000300000L, 1797900000000L,
                        1797900100000L), times);
        same("a skip from the file", true, plays.get(0).skipped);
        same("a skip on the phone", true, plays.get(3).skipped);
        same("not skipped", false, plays.get(4).skipped);

        final JsonObject learned = JsonParser.object().from(phone.learned);
        same("learned: all three songs", 3, learned.size());
        same("learned on both: this phone's stays", "newer", learned.getObject(
                "0 https://example.invalid/watch?v=one").getArray("t").getString(0));
        same("the file's come first (they are older)",
                "0 https://example.invalid/watch?v=two", learned.keySet().iterator().next());

        same("rows taken off the list on either phone", "[\"hidden-2\",\"hidden-9\",\"hidden-1\"]",
                phone.home.get("save_hidden"));
        same("Movies' order takes the file's value", "year", phone.home.get("movies_sort"));
    }

    /**
     * From sync.23 the music player's log is also shared with a paired computer (MusicLog):
     * genre choices carry the time they were made, the log says which plays were made on this
     * phone, and a note says how far phone and computer have heard each other.
     */
    private static void musicThatSyncs() throws Exception {
        final String one = "0 https://example.invalid/watch?v=one";
        final String two = "0 https://example.invalid/watch?v=two";
        final String three = "0 https://example.invalid/watch?v=three";
        final String four = "0 https://example.invalid/watch?v=four";
        // the old phone: two choices with a time, one from before they had times, one taken back
        final BackupData.Phone old = oldPhone();
        final Map<String, Object> music = new LinkedHashMap<>(old.music);
        music.put("choices", "{\"" + one + "\":\"hymns\",\"" + two + "\":\"not_music\",\""
                + three + "\":\"jazz\"}");
        music.put("sync", "{\"choices\":{\"" + one + "\":{\"t\":1797000500000,\"r\":7},\""
                + three + "\":{\"t\":1797000700000,\"r\":8},\"" + four
                + "\":{\"t\":1797000600000,\"r\":9,\"x\":true}},\"with\":\"a-pairing\","
                + "\"feed\":\"f\",\"since\":41,\"sent\":9}");
        old.music = music;
        final JsonObject put = JsonParser.object().from(BackupData.export(old, ALL, 0))
                .getObject(BackupData.MUSIC);
        same("the file: the three choices that stand", 3, put.getObject("choices").size());
        same("with when each was made", 1797000500000L,
                put.getObject("choice_times").getLong(one));
        check("none for the one from before choices had times",
                !put.getObject("choice_times").has(two));
        check("nothing of how far phone and computer have heard each other",
                !put.toString().contains("a-pairing") && !put.has("sync"));

        // a phone in use: it took back its choice for "one" after the file's was made, and
        // for "three" before; it has a play of its own that its computer has heard of
        final BackupData.Phone phone = newPhone();
        final Map<String, Object> mine = new LinkedHashMap<>();
        mine.put("choices", "{}");
        mine.put("sync", "{\"choices\":{\"" + one + "\":{\"t\":1797000900000,\"r\":3,"
                + "\"x\":true},\"" + three + "\":{\"t\":1797000100000,\"r\":2,\"x\":true}},"
                + "\"with\":\"another-pairing\",\"feed\":\"g\",\"since\":12,\"sent\":5}");
        phone.music = mine;
        phone.plays = "{\"p\":1,\"at\":1797900000000,\"s\":0,\"u\":\"https://example.invalid/"
                + "watch?v=nine\",\"t\":\"Song Nine\",\"a\":\"A Band\",\"d\":200,\"r\":5}\n";
        final BackupData.Changes c = BackupData.changes(file(old), ALL, phone);
        apply(phone, c);
        final JsonObject choices = JsonParser.object().from((String) phone.music.get("choices"));
        check("taken back here after the file's choice was made: stays taken back",
                !choices.has(one));
        same("taken back here before it: the file's choice comes", "jazz",
                choices.getString(three));
        same("one from before choices had times comes", "not_music", choices.getString(two));
        final JsonObject notes = JsonParser.object().from((String) phone.music.get("sync"));
        same("the time it was made comes along", 1797000700000L,
                notes.getObject("choices").getObject(three).getLong("t"));
        check("what was taken back stays noted", notes.getObject("choices").getObject(one)
                .getBoolean("x"));
        check("the note says to offer the paired computer everything at the next sync",
                notes.getLong("all") > 0);
        same("and still knows its own pairing", "another-pairing 12",
                notes.getString("with") + " " + notes.getLong("since"));
        final String[] lines = phone.plays.split("\n");
        check("the file's plays are marked as played elsewhere", JsonParser.object()
                .from(lines[0]).has("f") && !JsonParser.object().from(lines[0]).has("r"));
        final JsonObject own = JsonParser.object().from(lines[lines.length - 1]);
        check("the phone's own play is as it was", !own.has("f") && own.getInt("r") == 5
                && own.getString("u").endsWith("v=nine"));
        check("the same file again changes nothing",
                BackupData.changes(file(old), ALL, phone).isEmpty());
    }

    private static void listsStayShort() throws Exception {
        final BackupData.Phone old = newPhone();
        final StringBuilder history = new StringBuilder("[");
        final StringBuilder plays = new StringBuilder();
        final StringBuilder learned = new StringBuilder("{");
        final StringBuilder hidden = new StringBuilder("[");
        for (int i = 0; i < 4500; i++) {
            if (i < 2500) {
                history.append(i == 0 ? "" : ",").append("{\"item\":\"i").append(i)
                        .append("\",\"title\":\"t\",\"infohash\":\"h").append(i)
                        .append("\",\"time\":").append(1000 + i).append('}');
            }
            plays.append("{\"p\":1,\"at\":").append(5000 + i).append(",\"s\":0,\"u\":\"u")
                    .append(i).append("\",\"t\":\"t\",\"a\":\"a\",\"d\":100}\n");
            learned.append(i == 0 ? "" : ",").append("\"0 u").append(i)
                    .append("\":{\"t\":[],\"c\":\"Music\"}");
            if (i < 350) {
                hidden.append(i == 0 ? "" : ",").append("\"old").append(i).append('"');
            }
        }
        final Map<String, Object> torrents = new LinkedHashMap<>();
        torrents.put("history", history.append(']').toString());
        old.torrents = torrents;
        old.plays = plays.toString();
        old.learned = learned.append('}').toString();
        final Map<String, Object> home = new LinkedHashMap<>(old.home);
        home.put("save_hidden", hidden.append(']').toString());
        old.home = home;

        final BackupData.Phone phone = newPhone();
        final Map<String, Object> mine = new LinkedHashMap<>();
        mine.put("history", "[{\"item\":\"newest\",\"title\":\"t\",\"infohash\":\"hn\","
                + "\"time\":9000}]");
        phone.torrents = mine;
        phone.plays = "{\"p\":1,\"at\":99999,\"s\":0,\"u\":\"newest\",\"t\":\"t\",\"a\":\"a\","
                + "\"d\":100}\n";
        phone.learned = "{\"0 newest\":{\"t\":[],\"c\":\"Music\"}}";
        final Map<String, Object> myHome = new LinkedHashMap<>(phone.home);
        myHome.put("save_hidden", "[\"mine\"]");
        phone.home = myHome;

        apply(phone, BackupData.changes(file(old), ALL, phone));

        final JsonArray saved = JsonParser.array().from((String) phone.torrents.get("history"));
        same("saved torrents: the newest 2000", 2000, saved.size());
        same("the newest is the phone's own", "hn", saved.getObject(1999).getString("infohash"));
        same("the oldest kept", "h501", saved.getObject(0).getString("infohash"));
        final List<MusicLog.Play> log = MusicLog.parsePlays(phone.plays);
        same("plays: the newest 4000", 4000, log.size());
        same("the newest play is the phone's own", "newest", log.get(3999).url);
        same("the oldest play kept", "u501", log.get(0).url);
        final JsonObject known = JsonParser.object().from(phone.learned);
        same("learned: 4000 songs", 4000, known.size());
        check("the phone's own is among them", known.containsKey("0 newest"));
        check("the file's oldest made room", !known.containsKey("0 u0"));
        final JsonArray rows = JsonParser.array().from((String) phone.home.get("save_hidden"));
        same("rows taken off: the last 300", 300, rows.size());
        same("the last row is the file's newest", "old349", rows.getString(299));
    }

    private static void signIn() {
        // signed in on this phone to the same server (the built-in one): it stays signed in
        final BackupData.Phone same = newPhone();
        final Map<String, Object> home = new LinkedHashMap<>(same.home);
        home.put("token", "MY-OWN-TOKEN");
        home.put("user_id", "MY-OWN-ID");
        home.put("user_name", "pat");
        home.put("kiosks", "Movies");
        home.put("found_lan", "http://192.0.2.9:8096");
        same.home = home;
        BackupData.Changes c = BackupData.changes(file(oldPhone()), ALL, same);
        check("the same server: stays signed in", !c.signedOut && c.homeRemoved.isEmpty());
        same("then there is nobody to sign in as again", "", c.signInAgainAs);
        check("and no note to", !c.home.containsKey(BackupData.HOME_SIGN_IN_AGAIN));
        apply(same, c);
        same("its own token is still there", "MY-OWN-TOKEN", same.home.get("token"));
        same("where it found the server too", "http://192.0.2.9:8096",
                same.home.get("found_lan"));

        // the file names another server: this phone's sign-in must not go there
        for (final String[] other : new String[][]{
                {"server", "https://elsewhere.example.invalid"},
                {"lan", "http://198.51.100.7:8096"},
                {"server_id", "ffffffffffffffffffffffffffffffff"}}) {
            final BackupData.Phone old = oldPhone();
            final Map<String, Object> theirs = new LinkedHashMap<>(old.home);
            theirs.put(other[0], other[1]);
            old.home = theirs;
            final BackupData.Phone phone = newPhone();
            phone.home = new LinkedHashMap<>(home);
            c = BackupData.changes(file(old), ALL, phone);
            check("another " + other[0] + ": signed out", c.signedOut);
            apply(phone, c);
            for (final String key : new String[]{"token", "user_id", "user_name", "kiosks",
                    "found_lan"}) {
                check("another " + other[0] + ": " + key + " is gone",
                        !phone.home.containsKey(key));
            }
            same("another " + other[0] + ": it is set", other[1], phone.home.get(other[0]));
            same("another " + other[0] + ": sign in again", "pat", c.signInAgainAs);
            same("another " + other[0] + ": the device id stays", NEW_DEVICE,
                    phone.home.get("device_id"));
        }

        // the same address written another way isn't another server
        final BackupData.Phone old = oldPhone();
        final Map<String, Object> theirs = new LinkedHashMap<>(old.home);
        theirs.put("server", "HTTPS://Media.Example.Invalid/ ");
        old.home = theirs;
        final BackupData.Phone phone = newPhone();
        phone.home = new LinkedHashMap<>(home);
        check("the same address with a slash and capitals: stays signed in",
                !BackupData.changes(file(old), ALL, phone).signedOut);

        // nobody was signed in on the old phone: nothing to say
        final BackupData.Phone quiet = oldPhone();
        final Map<String, Object> out = new LinkedHashMap<>(quiet.home);
        out.remove("token");
        quiet.home = out;
        same("nobody was signed in: nobody to sign in as", "",
                BackupData.changes(file(quiet), ALL, newPhone()).signInAgainAs);
        // Home Media left out when bringing: no sign-in note either
        same("Home Media left out: no note", "", BackupData.changes(file(oldPhone()),
                Arrays.asList(BackupData.TORRENTS, BackupData.MUSIC), newPhone()).signInAgainAs);
    }

    /** A file someone wrote by hand to get more onto a phone than travels. */
    private static void aFileMadeByHand() {
        final String text = "{\"format\":1,\"phone\":\"x\",\"home_media\":{\"signed_in_as\":7,"
                + "\"settings\":{\"token\":\"PLANTED\",\"user_id\":\"PLANTED\",\"device_id\":"
                + "\"PLANTED\",\"user_name\":\"mallory\",\"kiosks\":\"x\",\"save_pending\":\"[]\","
                + "\"smart_play\":\"yes\",\"movies_sort\":5,\"movies_category\":\"Action\","
                + "\"sign_in_again\":\"mallory\"},\"token\":\"PLANTED\",\"hidden\":[1,\"ok\","
                + "{\"a\":1}]},\"torrents\":{\"settings\":{\"tf_min_seeders\":5,"
                + "\"tf_skip_downloaded\":\"no\",\"tf_prefer_words\":\"fine\",\"sources\":\"x\"},"
                + "\"sources\":[\"not a source\",{\"id\":\"s1\",\"type\":\"web\",\"url\":"
                + "\"https://a.example.invalid\"}],\"saved\":\"nope\"},\"music\":{\"choices\":"
                + "{\"a\":1,\"b\":\"rock\"},\"sorts\":{\"playlist\":3},\"plays\":[1,{\"at\":"
                + "\"x\"},{\"at\":5,\"s\":0,\"u\":\"ok\"}],\"learned\":[1]},\"pairing\":{\"k\":"
                + "\"PLANTED\"},\"settings\":{\"x\":1}}";
        final BackupData.Doc doc = BackupData.read(text);
        check("it reads", doc != null && !doc.tooNew());
        same("a name that isn't text is no name", "", doc.signedInAs());
        final BackupData.Phone phone = newPhone();
        final BackupData.Changes c = BackupData.changes(doc, ALL, phone);
        final Set<String> homeKeys = new HashSet<>(c.home.keySet());
        same("Home Media: only what travels, each of its own kind",
                new HashSet<>(Arrays.asList("movies_category", "save_hidden")), homeKeys);
        same("the row that is text", "[\"ok\"]", c.home.get("save_hidden"));
        same("Find torrents: only what travels",
                new HashSet<>(Arrays.asList("tf_prefer_words", "sources")),
                c.torrents.keySet());
        same("only the source that is one", "[{\"id\":\"s1\",\"type\":\"web\",\"url\":"
                + "\"https://a.example.invalid\"}]", c.torrents.get("sources"));
        same("music: only the choice that is one", "{\"b\":\"rock\"}", c.music.get("choices"));
        same("music: nothing else but the note to offer it to a paired computer",
                new HashSet<>(Arrays.asList("choices", "sync")), c.music.keySet());
        same("music: the play that is one", 1, MusicLog.parsePlays(c.plays).size());
        check("music: nothing learned from a list", c.learned == null);
        check("nothing is removed", c.homeRemoved.isEmpty() && !c.signedOut);
        apply(phone, c);
        check("no token got onto the phone", !phone.home.containsKey("token")
                && !phone.home.containsKey("user_id"));
        same("the phone's device id is its own", NEW_DEVICE, phone.home.get("device_id"));
    }

    private static void filesItCannotRead() {
        check("no JSON", BackupData.read("PK\u0003\u0004") == null);
        check("a list", BackupData.read("[1,2]") == null);
        check("JSON of something else", BackupData.read("{\"such pref\":\"much wow\"}") == null);
        check("format 0", BackupData.read("{\"format\":0}") == null);
        check("format as text", BackupData.read("{\"format\":\"1\"}") == null);
        check("nothing", BackupData.read("") == null);

        final BackupData.Doc bare = BackupData.read("{\"format\":1}");
        check("only a format: it reads, and holds nothing", bare != null
                && bare.groups().isEmpty() && bare.kinds() == null && !bare.paired()
                && bare.made() == 0 && bare.phone().isEmpty());
        check("and changes nothing", BackupData.changes(bare, ALL, newPhone()).isEmpty());
        check("no file changes nothing", BackupData.changes(null, ALL, newPhone()).isEmpty());

        // a later NewPipe Sync that still writes what this one reads
        final BackupData.Doc later = BackupData.read(BackupData.export(oldPhone(), ALL, 1)
                .replace("\"format\":1", "\"format\":3"));
        check("a newer format that this one can still read", later != null && !later.tooNew()
                && later.groups().equals(ALL));
        // one that says this reader is too old
        final BackupData.Doc tooNew = BackupData.read(BackupData.export(oldPhone(), ALL, 1)
                .replace("\"reader\":1", "\"reader\":2"));
        check("too new to read: said", tooNew != null && tooNew.tooNew());
        check("too new to read: nothing is brought",
                BackupData.changes(tooNew, ALL, newPhone()).isEmpty());
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The zip
    //////////////////////////////////////////////////////////////////////////*/

    /** NewPipe's own way to find an entry (ZipHelper.extractFileFromZip): by name, first hit. */
    private static String entry(final byte[] zip, final String name) throws Exception {
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                if (e.getName().equals(name)) {
                    return BackupData.text(in);
                }
            }
        }
        return null;
    }

    private static void theZip() throws Exception {
        final String settings = written(settings());
        final String ours = BackupData.export(oldPhone(), ALL, 1798020000L);
        // as ImportExportManager.exportDatabase writes it, then our entry
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("newpipe.db"));
            zip.write("SQLite format 3\u0000 (a stand-in)".getBytes("UTF-8"));
            zip.putNextEntry(new ZipEntry("newpipe.settings"));
            zip.write(new byte[]{(byte) 0xAC, (byte) 0xED, 0, 5});
            zip.putNextEntry(new ZipEntry("preferences.json"));
            zip.write(settings.getBytes("UTF-8"));
            BackupData.write(zip, ours);
        }
        final byte[] file = bytes.toByteArray();
        final List<String> names = new ArrayList<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(file))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                names.add(e.getName());
            }
        }
        same("NewPipe's three entries first, then ours", Arrays.asList("newpipe.db",
                "newpipe.settings", "preferences.json", BackupData.ENTRY), names);
        // official NewPipe takes what it knows by name: it finds all it needs, as before
        same("official NewPipe still finds its settings", settings,
                entry(file, "preferences.json"));
        check("and its database", entry(file, "newpipe.db").startsWith("SQLite format 3"));
        same("NewPipe Sync finds its own", ours, entry(file, BackupData.ENTRY));
        same("and reads it", ALL, BackupData.read(entry(file, BackupData.ENTRY)).groups());

        // an export from before this, or from official NewPipe: three entries
        final ByteArrayOutputStream old = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(old)) {
            zip.putNextEntry(new ZipEntry("newpipe.db"));
            zip.putNextEntry(new ZipEntry("newpipe.settings"));
            zip.putNextEntry(new ZipEntry("preferences.json"));
            zip.write(settings.getBytes("UTF-8"));
        }
        check("an older export has no entry of ours",
                entry(old.toByteArray(), BackupData.ENTRY) == null);
        same("its settings still come back whole", settings(), imported(
                entry(old.toByteArray(), "preferences.json"),
                new PrefTypes(null, new HashMap<>())));

        // an entry far too big isn't read into memory
        final byte[] big = new byte[BackupData.LARGEST + 1];
        check("an entry that is too big isn't read",
                BackupData.text(new ByteArrayInputStream(big)) == null);
        same("one that fits is", BackupData.LARGEST, BackupData.text(new ByteArrayInputStream(
                new byte[BackupData.LARGEST])).length());
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Checking
    //////////////////////////////////////////////////////////////////////////*/

    private static void check(final String what, final boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAILED: " + what);
        }
    }

    /** Equal, and of the same kind: 2.0f is not 2.0, and 5 is not 5L. */
    private static void same(final String what, final Object expected, final Object actual) {
        checks++;
        if (expected == null ? actual != null : !expected.equals(actual)) {
            failures++;
            System.out.println("FAILED: " + what + "\n    expected: " + describe(expected)
                    + "\n    but was:  " + describe(actual));
        }
    }

    private static String describe(final Object o) {
        if (o instanceof Map) {         // each value with its kind: 5 and 5L print the same
            final StringBuilder sb = new StringBuilder("{");
            for (final Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet()) {
                sb.append(sb.length() > 1 ? ", " : "").append(e.getKey()).append('=')
                        .append(describe(e.getValue()));
            }
            return sb.append('}').toString();
        }
        return o == null ? "nothing" : o + " (" + o.getClass().getSimpleName() + ")";
    }
}
