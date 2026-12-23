package org.schabi.newpipe.backup;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonParserException;
import com.grack.nanojson.JsonWriter;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * NewPipe Sync's own data in NewPipe's export file, so that one file moves a whole phone: what
 * goes into the file, and what importing it changes on a phone. NewPipe's own export holds its
 * database and its settings; everything NewPipe Sync keeps elsewhere goes into one more entry of
 * that zip ({@link #ENTRY}), which official NewPipe never looks at.
 *
 * <p>Three groups, each put in and brought back only if chosen:</p>
 * <ul>
 * <li>{@link #HOME}: Home Media's server addresses and settings, and the rows taken off the
 * Saving to Home Media list. <b>Never the sign-in</b>: the token lets its holder use the family's
 * server as you, it doesn't run out, and an export file is a plain zip that gets kept, copied and
 * handed to other phones. The file only says who was signed in, so the new phone can ask you to
 * sign in again (a code, a few seconds). The phone's own device id stays too, as do what it found
 * on its network and the saves and commands still waiting to be sent (the old phone sends
 * those).</li>
 * <li>{@link #TORRENTS}: Find torrents' sources (with the addresses, and any keys in them, as
 * you typed them), its rules and the list of what was saved.</li>
 * <li>{@link #MUSIC}: the music player's play log, what it learned about songs, your genre
 * choices and how each kind of list is sorted.</li>
 * </ul>
 * <p>Never in the file: the pairing with the Mac (each phone has its own key).</p>
 *
 * <p>Bringing a group to a phone: its settings take the file's values; its lists are added to,
 * and nothing on the phone is removed (the same item on both: the phone's stays). So importing
 * into a phone that has been used since loses nothing. If the file changes which server Home
 * Media uses, the phone's own sign-in is dropped: a token is never sent to a server it wasn't
 * made for.</p>
 *
 * <p>Plain Java (no Android): android/backup-test checks it on a computer. The Android side is
 * {@link Backup}.</p>
 */
public final class BackupData {
    /** The entry's name in the export zip. */
    public static final String ENTRY = "newpipe-sync.json";
    /** What this code writes. */
    public static final int FORMAT = 1;

    public static final String HOME = "home_media";
    public static final String TORRENTS = "torrents";
    public static final String MUSIC = "music";
    public static final List<String> GROUPS =
            Collections.unmodifiableList(Arrays.asList(HOME, TORRENTS, MUSIC));

    /** Home Media's preference that says who to sign in as again (homemedia/HomeMedia). */
    public static final String HOME_SIGN_IN_AGAIN = "sign_in_again";

    // as the code that owns each list keeps them
    static final int HIDDEN_KEPT = 300;         // homemedia/SaveToHome
    static final int HISTORY_KEPT = 2000;       // torrents/TorrentStore
    static final int PLAYS_KEPT = 4000;         // music/PlayLog
    static final int LEARNED_KEPT = 4000;       // music/PlayLog

    private static final String[] HOME_TEXT =
            {"server", "lan", "server_id", "movies_category", "movies_sort"};
    private static final String[] HOME_SWITCHES = {"smart_play"};
    private static final String HOME_HIDDEN = "save_hidden";
    /** Which server Home Media uses: the sign-in belongs to it. */
    private static final String[] HOME_SERVER = {"server", "lan", "server_id"};
    /** The sign-in, and what the phone learned about that server. */
    private static final String[] HOME_SIGN_IN =
            {"token", "user_id", "user_name", "kiosks", "found_lan"};

    private static final String[] TORRENT_TEXT = {"tf_min_match", "tf_min_seeders",
            "tf_max_size_gb", "tf_prefer_words", "tf_exclude_words", "tf_request_delay",
            "tf_max_follow"};
    private static final String[] TORRENT_SWITCHES = {"tf_skip_downloaded"};
    private static final String TORRENT_SOURCES = "sources";
    private static final String TORRENT_HISTORY = "history";

    private static final String MUSIC_CHOICES = "choices";
    private static final String MUSIC_SORT = "sort_";

    private BackupData() {
    }

    /*//////////////////////////////////////////////////////////////////////////
    // A phone
    //////////////////////////////////////////////////////////////////////////*/

    /** What a phone holds, as far as this is about. {@link Backup} reads it; tests make it up. */
    public static final class Phone {
        /** NewPipe's own settings (the default preferences), for their kinds of number. */
        public Map<String, ?> settings = new HashMap<>();
        /** The preferences "home_media", "torrent_finder" and "npsync_music", whole. */
        public Map<String, ?> home = new HashMap<>();
        public Map<String, ?> torrents = new HashMap<>();
        public Map<String, ?> music = new HashMap<>();
        /** music/plays.jsonl and music/learned.json ("" when there is none). */
        public String plays = "";
        public String learned = "";
        /** The phone's model, NewPipe Sync's version, and whether it is paired with a Mac. */
        public String model = "";
        public String app = "";
        public boolean paired;
        /** The server built into this NewPipe Sync, used where the phone sets none of its own. */
        public String defaultServer = "";
        public String defaultLan = "";
        public String defaultServerId = "";
    }

    /** Whether the phone has anything of this group to put into a file. */
    public static boolean has(final Phone phone, final String group) {
        if (HOME.equals(group)) {
            return !homeOut(phone).isEmpty();
        } else if (TORRENTS.equals(group)) {
            return !torrentsOut(phone).isEmpty();
        } else if (MUSIC.equals(group)) {
            return !musicOut(phone).isEmpty();
        }
        return false;
    }

    private static boolean signedIn(final Map<String, ?> home) {
        return !text(home, "token").isEmpty() && !text(home, "user_id").isEmpty();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Into the file
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * The entry for the export file: the kinds of number NewPipe's settings are (always, see
     * {@link PrefTypes}), and the chosen groups that have something in them.
     */
    public static String export(final Phone phone, final Collection<String> groups,
                                final long nowSeconds) {
        final JsonObject doc = new JsonObject();
        doc.put("format", FORMAT);
        doc.put("reader", 1);               // the oldest format a reader must know to read this
        doc.put("app", phone.app);
        doc.put("made", nowSeconds);
        doc.put("phone", phone.model);
        doc.put("paired", phone.paired);
        doc.put("kinds", new JsonObject(PrefTypes.record(phone.settings)));
        if (groups.contains(HOME) && has(phone, HOME)) {
            doc.put(HOME, homeOut(phone));
        }
        if (groups.contains(TORRENTS) && has(phone, TORRENTS)) {
            doc.put(TORRENTS, torrentsOut(phone));
        }
        if (groups.contains(MUSIC) && has(phone, MUSIC)) {
            doc.put(MUSIC, musicOut(phone));
        }
        return JsonWriter.indent(" ").string().object(doc).done();
    }

    private static JsonObject homeOut(final Phone phone) {
        final JsonObject out = new JsonObject();
        final JsonObject settings = settingsOut(phone.home, HOME_TEXT, HOME_SWITCHES);
        if (!settings.isEmpty()) {
            out.put("settings", settings);
        }
        final JsonArray hidden = strings(array(phone.home.get(HOME_HIDDEN)));
        if (!hidden.isEmpty()) {
            out.put("hidden", hidden);
        }
        if (signedIn(phone.home)) {
            out.put("signed_in_as", text(phone.home, "user_name"));     // a name, not the sign-in
        }
        return out;
    }

    private static JsonObject torrentsOut(final Phone phone) {
        final JsonObject out = new JsonObject();
        final JsonObject settings = settingsOut(phone.torrents, TORRENT_TEXT, TORRENT_SWITCHES);
        if (!settings.isEmpty()) {
            out.put("settings", settings);
        }
        // the list as it is, also when it is empty (every source removed); not when the phone
        // has none of its own, or one that can't be read (Find torrents then starts afresh)
        if (isList(phone.torrents.get(TORRENT_SOURCES))) {
            out.put("sources", objects(array(phone.torrents.get(TORRENT_SOURCES))));
        }
        final JsonArray saved = objects(array(phone.torrents.get(TORRENT_HISTORY)));
        if (!saved.isEmpty()) {
            out.put("saved", saved);
        }
        return out;
    }

    private static JsonObject musicOut(final Phone phone) {
        final JsonObject out = new JsonObject();
        final JsonObject choices = stringValues(object(phone.music.get(MUSIC_CHOICES)));
        if (!choices.isEmpty()) {
            out.put("choices", choices);
        }
        final JsonObject sorts = new JsonObject();
        for (final Map.Entry<String, ?> e : sorted(phone.music)) {
            if (e.getKey().startsWith(MUSIC_SORT) && e.getValue() instanceof String) {
                sorts.put(e.getKey().substring(MUSIC_SORT.length()), e.getValue());
            }
        }
        if (!sorts.isEmpty()) {
            out.put("sorts", sorts);
        }
        final JsonArray plays = new JsonArray();
        for (final Play p : playsOf(phone.plays).values()) {
            plays.add(p.json());
        }
        if (!plays.isEmpty()) {
            out.put("plays", plays);
        }
        final JsonObject learned = learnedOf(parseObject(phone.learned));
        if (!learned.isEmpty()) {
            out.put("learned", learned);
        }
        return out;
    }

    private static JsonObject settingsOut(final Map<String, ?> prefs, final String[] texts,
                                          final String[] switches) {
        final JsonObject out = new JsonObject();
        for (final String key : texts) {
            if (prefs.get(key) instanceof String) {
                out.put(key, prefs.get(key));
            }
        }
        for (final String key : switches) {
            if (prefs.get(key) instanceof Boolean) {
                out.put(key, prefs.get(key));
            }
        }
        return out;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Out of a file
    //////////////////////////////////////////////////////////////////////////*/

    /** NewPipe Sync's entry of an export file, read. */
    public static final class Doc {
        private final JsonObject json;

        private Doc(final JsonObject json) {
            this.json = json;
        }

        /** Made by a NewPipe Sync so much newer that this one can't read it: update first. */
        public boolean tooNew() {
            return json.getInt("reader", 1) > FORMAT;
        }

        /** The phone it was made on (its model), "" when not said. */
        public String phone() {
            return json.getString("phone", "");
        }

        /** When it was made (unix seconds), 0 when not said. */
        public long made() {
            return json.getLong("made", 0);
        }

        /** Whether the phone it was made on was paired with a Mac. */
        public boolean paired() {
            return json.getBoolean("paired", false);
        }

        /** Who was signed in to Home Media on that phone, "" when nobody was (or not put in). */
        public String signedInAs() {
            return group(HOME).getString("signed_in_as", "");
        }

        /** The kinds of number NewPipe's settings are in this file, or null when not said. */
        public Map<String, String> kinds() {
            if (!(json.get("kinds") instanceof JsonObject)) {
                return null;
            }
            final Map<String, String> out = new HashMap<>();
            for (final Map.Entry<String, Object> e : json.getObject("kinds").entrySet()) {
                if (e.getValue() instanceof String) {
                    out.put(e.getKey(), (String) e.getValue());
                }
            }
            return out;
        }

        /** Whether the file holds this group. */
        public boolean has(final String group) {
            return GROUPS.contains(group) && !group(group).isEmpty();
        }

        /** The groups the file holds, in the order they are shown. */
        public List<String> groups() {
            final List<String> out = new ArrayList<>();
            for (final String g : GROUPS) {
                if (has(g)) {
                    out.add(g);
                }
            }
            return out;
        }

        /** How many of something: "sources", "saved", "plays", "choices", "hidden". */
        public int count(final String what) {
            switch (what) {
                case "sources":
                    return objects(list(group(TORRENTS), "sources")).size();
                case "saved":
                    return objects(list(group(TORRENTS), "saved")).size();
                case "plays":
                    return objects(list(group(MUSIC), "plays")).size();
                case "choices":
                    return stringValues(group(MUSIC).getObject("choices")).size();
                case "hidden":
                    return strings(list(group(HOME), "hidden")).size();
                default:
                    return 0;
            }
        }

        private JsonObject group(final String name) {
            final Object g = json.get(name);
            return g instanceof JsonObject ? (JsonObject) g : new JsonObject();
        }
    }

    /** Reads the entry. Null when it isn't NewPipe Sync's (or is broken). */
    public static Doc read(final String text) {
        try {
            final JsonObject json = JsonParser.object().from(text);
            if (!json.isNumber("format") || json.getInt("format") < 1) {
                return null;
            }
            return new Doc(json);
        } catch (final JsonParserException | RuntimeException e) {
            return null;
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Onto a phone
    //////////////////////////////////////////////////////////////////////////*/

    /** What bringing a file's groups changes on a phone. */
    public static final class Changes {
        /** Preferences to set ("home_media", "torrent_finder", "npsync_music"): text or a switch. */
        public final Map<String, Object> home = new LinkedHashMap<>();
        public final Map<String, Object> torrents = new LinkedHashMap<>();
        public final Map<String, Object> music = new LinkedHashMap<>();
        /** "home_media" preferences to remove. */
        public final Set<String> homeRemoved = new LinkedHashSet<>();
        /** music/plays.jsonl and music/learned.json, whole; null: left as they are. */
        public String plays;
        public String learned;
        /** The file names another Home Media server, so this phone's sign-in was dropped. */
        public boolean signedOut;
        /** Who to sign in to Home Media as again on this phone; "" when there is no need. */
        public String signInAgainAs = "";
        /** The groups that were brought. */
        public final List<String> brought = new ArrayList<>();

        public boolean isEmpty() {
            return home.isEmpty() && torrents.isEmpty() && music.isEmpty()
                    && homeRemoved.isEmpty() && plays == null && learned == null;
        }
    }

    /**
     * What bringing these groups of the file to this phone changes. Only what is named here
     * travels: a file that holds more (a token someone put in by hand, say) changes nothing else.
     */
    public static Changes changes(final Doc doc, final Collection<String> groups,
                                  final Phone here) {
        final Changes c = new Changes();
        if (doc == null || doc.tooNew()) {
            return c;
        }
        if (groups.contains(HOME) && doc.has(HOME)) {
            homeIn(doc.group(HOME), here, c);
            c.brought.add(HOME);
        }
        if (groups.contains(TORRENTS) && doc.has(TORRENTS)) {
            torrentsIn(doc.group(TORRENTS), here, c);
            c.brought.add(TORRENTS);
        }
        if (groups.contains(MUSIC) && doc.has(MUSIC)) {
            musicIn(doc.group(MUSIC), here, c);
            c.brought.add(MUSIC);
        }
        return c;
    }

    private static void homeIn(final JsonObject g, final Phone here, final Changes c) {
        final Map<String, Object> after = new HashMap<>(here.home);
        settingsIn(g.getObject("settings"), HOME_TEXT, HOME_SWITCHES, here.home, c.home);
        after.putAll(c.home);
        final Map<String, String> defaults = new HashMap<>();
        defaults.put("server", here.defaultServer);
        defaults.put("lan", here.defaultLan);
        defaults.put("server_id", here.defaultServerId);
        boolean otherServer = false;
        for (final String key : HOME_SERVER) {
            otherServer |= !address(here.home, key, defaults).equals(address(after, key, defaults));
        }
        boolean signedIn = signedIn(here.home);
        if (otherServer) {
            // the sign-in was made for the server this phone used: it doesn't go to another one
            for (final String key : HOME_SIGN_IN) {
                if (here.home.containsKey(key)) {
                    c.homeRemoved.add(key);
                }
            }
            c.signedOut = signedIn;
            signedIn = false;
        }
        final String who = g.getString("signed_in_as", "");
        if (!signedIn && !who.isEmpty()) {
            c.signInAgainAs = who;
            if (!who.equals(here.home.get(HOME_SIGN_IN_AGAIN))) {
                c.home.put(HOME_SIGN_IN_AGAIN, who);
            }
        }

        final JsonArray hidden = strings(array(here.home.get(HOME_HIDDEN)));
        final Set<String> seen = new HashSet<>();
        for (final Object id : hidden) {
            seen.add((String) id);
        }
        boolean added = false;
        for (final Object id : strings(list(g, "hidden"))) {
            if (seen.add((String) id)) {
                hidden.add(id);
                added = true;
            }
        }
        if (added) {
            while (hidden.size() > HIDDEN_KEPT) {
                hidden.remove(0);
            }
            c.home.put(HOME_HIDDEN, JsonWriter.string(hidden));
        }
    }

    /** A server address or id as it counts: the phone's own, else the built-in one. */
    private static String address(final Map<String, ?> home, final String key,
                                  final Map<String, String> defaults) {
        String v = home.get(key) instanceof String ? (String) home.get(key) : defaults.get(key);
        v = v == null ? "" : v.trim().toLowerCase(java.util.Locale.ROOT);
        while (v.endsWith("/")) {
            v = v.substring(0, v.length() - 1);
        }
        return v;
    }

    private static void torrentsIn(final JsonObject g, final Phone here, final Changes c) {
        settingsIn(g.getObject("settings"), TORRENT_TEXT, TORRENT_SWITCHES, here.torrents,
                c.torrents);

        if (g.get("sources") instanceof JsonArray) {
            final JsonArray theirs = objects(g.getArray("sources"));
            if (!(here.torrents.get(TORRENT_SOURCES) instanceof String)) {
                // this phone has set up none of its own: the file's list, as it is
                c.torrents.put(TORRENT_SOURCES, JsonWriter.string(theirs));
            } else {
                final JsonArray mine = objects(array(here.torrents.get(TORRENT_SOURCES)));
                final Set<String> have = new HashSet<>();
                for (final Object s : mine) {
                    have.addAll(sourceNames((JsonObject) s));
                }
                boolean added = false;
                for (final Object s : theirs) {
                    final Set<String> names = sourceNames((JsonObject) s);
                    if (Collections.disjoint(have, names)) {
                        mine.add(s);
                        have.addAll(names);
                        added = true;
                    }
                }
                if (added) {
                    c.torrents.put(TORRENT_SOURCES, JsonWriter.string(mine));
                }
            }
        }

        final JsonArray saved = objects(list(g, "saved"));
        if (!saved.isEmpty()) {
            final JsonArray mine = objects(array(here.torrents.get(TORRENT_HISTORY)));
            final Set<String> have = new HashSet<>();
            for (final Object o : mine) {
                have.add(savedName((JsonObject) o));
            }
            boolean added = false;
            for (final Object o : saved) {
                if (have.add(savedName((JsonObject) o))) {
                    mine.add(o);
                    added = true;
                }
            }
            if (added) {
                // newest last, as Find torrents keeps it (a stable sort: ties stay in order)
                final List<Object> ordered = new ArrayList<>(mine);
                ordered.sort(Comparator.comparingLong(o -> ((JsonObject) o).getLong("time", 0)));
                final JsonArray kept = new JsonArray(ordered.subList(
                        Math.max(0, ordered.size() - HISTORY_KEPT), ordered.size()));
                c.torrents.put(TORRENT_HISTORY, JsonWriter.string(kept));
            }
        }
    }

    /** What makes two sources the same one: the id, or the kind and address. */
    private static Set<String> sourceNames(final JsonObject s) {
        final Set<String> out = new HashSet<>();
        final String id = s.getString("id", "");
        if (!id.isEmpty()) {
            out.add("id " + id);
        }
        final String type = s.getString("type", "web");
        final String url = s.getString("url", "").trim();
        if (!url.isEmpty()) {
            out.add(type + " " + url);
        } else if ("archive".equals(type)) {
            out.add(type + " " + s.getString("mediatype", ""));
        }
        return out;
    }

    private static String savedName(final JsonObject o) {
        return o.getString("item", "") + "\n" + o.getString("title", "") + "\n"
                + o.getString("infohash", "") + "\n" + o.getLong("time", 0);
    }

    private static void musicIn(final JsonObject g, final Phone here, final Changes c) {
        final JsonObject sorts = g.getObject("sorts");
        for (final Map.Entry<String, Object> e : sorted(sorts)) {
            final String key = MUSIC_SORT + e.getKey();
            if (e.getValue() instanceof String && !e.getValue().equals(here.music.get(key))) {
                c.music.put(key, e.getValue());
            }
        }

        final JsonObject choices = stringValues(object(here.music.get(MUSIC_CHOICES)));
        boolean added = false;
        for (final Map.Entry<String, Object> e : stringValues(g.getObject("choices")).entrySet()) {
            if (!choices.containsKey(e.getKey())) {
                choices.put(e.getKey(), e.getValue());
                added = true;
            }
        }
        if (added) {
            c.music.put(MUSIC_CHOICES, JsonWriter.string(choices));
        }

        final JsonArray theirPlays = objects(list(g, "plays"));
        if (!theirPlays.isEmpty()) {
            final Map<String, Play> plays = playsOf(here.plays);
            final int before = plays.size();
            boolean changed = false;
            for (final Object o : theirPlays) {
                final Play p = Play.of((JsonObject) o);
                if (p == null) {
                    continue;
                }
                final Play mine = plays.get(p.name());
                if (mine == null) {
                    plays.put(p.name(), p);
                } else if (p.skipped && !mine.skipped) {
                    mine.skipped = true;
                    changed = true;
                }
            }
            if (changed || plays.size() != before) {
                final List<Play> ordered = new ArrayList<>(plays.values());
                ordered.sort(Comparator.comparingLong(p -> p.at));
                final StringBuilder lines = new StringBuilder();
                for (final Play p : ordered.subList(Math.max(0, ordered.size() - PLAYS_KEPT),
                        ordered.size())) {
                    p.line(lines);
                }
                c.plays = lines.toString();
            }
        }

        final JsonObject theirs = learnedOf(g.getObject("learned"));
        if (!theirs.isEmpty()) {
            final JsonObject mine = learnedOf(parseObject(here.learned));
            boolean more = false;
            for (final String song : theirs.keySet()) {
                more |= !mine.containsKey(song);
            }
            if (more) {
                // the oldest go first when the list is full: the file's are the older ones
                final JsonObject all = new JsonObject();
                for (final Map.Entry<String, Object> e : theirs.entrySet()) {
                    if (!mine.containsKey(e.getKey())) {
                        all.put(e.getKey(), e.getValue());
                    }
                }
                all.putAll(mine);
                final List<String> songs = new ArrayList<>(all.keySet());
                for (int i = 0; i < songs.size() - LEARNED_KEPT; i++) {
                    all.remove(songs.get(i));
                }
                c.learned = JsonWriter.string(all);
            }
        }
    }

    /** A group's settings take the file's values (only the named ones, each of its own kind). */
    private static void settingsIn(final JsonObject theirs, final String[] texts,
                                   final String[] switches, final Map<String, ?> mine,
                                   final Map<String, Object> put) {
        for (final String key : texts) {
            if (theirs.get(key) instanceof String && !theirs.get(key).equals(mine.get(key))) {
                put.put(key, theirs.get(key));
            }
        }
        for (final String key : switches) {
            if (theirs.get(key) instanceof Boolean && !theirs.get(key).equals(mine.get(key))) {
                put.put(key, theirs.get(key));
            }
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The music player's play log (music/PlayLog keeps and reads the same lines)
    //////////////////////////////////////////////////////////////////////////*/

    /** One play: when, which stream (service and address), its name, channel and length. */
    static final class Play {
        final long at;
        final int service;
        final String url;
        final String title;
        final String uploader;
        final long duration;
        boolean skipped;

        Play(final long at, final int service, final String url, final String title,
             final String uploader, final long duration) {
            this.at = at;
            this.service = service;
            this.url = url;
            this.title = title;
            this.uploader = uploader;
            this.duration = duration;
        }

        /** From the export file. Null when it isn't a play. */
        static Play of(final JsonObject o) {
            if (!o.isNumber("at") || !o.isNumber("s") || !o.isString("u")) {
                return null;
            }
            final Play p = new Play(o.getLong("at"), o.getInt("s"), o.getString("u"),
                    o.getString("t", ""), o.getString("a", ""), o.getLong("d", -1));
            p.skipped = o.getBoolean("skipped", false);
            return p;
        }

        String name() {
            return at + " " + song();
        }

        String song() {
            return service + " " + url;
        }

        JsonObject json() {
            final JsonObject o = new JsonObject();
            o.put("at", at);
            o.put("s", service);
            o.put("u", url);
            o.put("t", title);
            o.put("a", uploader);
            o.put("d", duration);
            if (skipped) {
                o.put("skipped", true);
            }
            return o;
        }

        /** As PlayLog writes it: the play, then a line that says it was skipped. */
        void line(final StringBuilder out) {
            final JsonObject p = new JsonObject();
            p.put("p", 1);
            p.put("at", at);
            p.put("s", service);
            p.put("u", url);
            p.put("t", title);
            p.put("a", uploader);
            p.put("d", duration);
            out.append(JsonWriter.string(p)).append('\n');
            if (skipped) {
                final JsonObject k = new JsonObject();
                k.put("k", 1);
                k.put("at", at);
                k.put("s", service);
                k.put("u", url);
                out.append(JsonWriter.string(k)).append('\n');
            }
        }
    }

    /** The plays in a play log, oldest first, as PlayLog reads it (a "k" line: skipped). */
    static Map<String, Play> playsOf(final String log) {
        final Map<String, Play> out = new LinkedHashMap<>();
        final Map<String, Play> lastOf = new HashMap<>();
        for (final String line : (log == null ? "" : log).split("\n")) {
            if (line.trim().isEmpty()) {
                continue;
            }
            final JsonObject o = parseObject(line);
            if (!o.isNumber("s") || !o.isString("u")) {
                continue;                           // a line cut short: PlayLog skips it too
            }
            if (o.has("p") && o.isNumber("at")) {
                final Play p = new Play(o.getLong("at"), o.getInt("s"), o.getString("u"),
                        o.getString("t", ""), o.getString("a", ""), o.getLong("d", -1));
                out.put(p.name(), p);
                lastOf.put(p.song(), p);
            } else if (o.has("k")) {
                final Play p = lastOf.get(o.getInt("s") + " " + o.getString("u"));
                if (p != null) {
                    p.skipped = true;
                }
            }
        }
        return out;
    }

    /** What was learned about songs: {song: {"t": [tags], "c": category}}, only what fits. */
    private static JsonObject learnedOf(final JsonObject raw) {
        final JsonObject out = new JsonObject();
        for (final Map.Entry<String, Object> e : raw.entrySet()) {
            if (e.getValue() instanceof JsonObject) {
                final JsonObject v = (JsonObject) e.getValue();
                final JsonObject kept = new JsonObject();
                kept.put("t", strings(list(v, "t")));
                kept.put("c", v.getString("c", ""));
                out.put(e.getKey(), kept);
            }
        }
        return out;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The entry in the zip
    //////////////////////////////////////////////////////////////////////////*/

    /** More than a play log, saved list and sources can come to; a bigger entry isn't read. */
    static final int LARGEST = 32 * 1024 * 1024;

    /**
     * Adds the entry to an export zip. After NewPipe's own entries, which a reader takes by
     * name: official NewPipe (and NewPipe Sync before this) never gets to it.
     */
    public static void write(final java.util.zip.ZipOutputStream zip, final String text)
            throws java.io.IOException {
        zip.putNextEntry(new java.util.zip.ZipEntry(ENTRY));
        zip.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    /** The entry's text, from a stream that stands at its start. Null when it is too big. */
    public static String text(final java.io.InputStream in) throws java.io.IOException {
        final java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        final byte[] buffer = new byte[16 * 1024];
        int n;
        while ((n = in.read(buffer)) > 0) {
            if (bytes.size() + n > LARGEST) {
                return null;
            }
            bytes.write(buffer, 0, n);
        }
        return new String(bytes.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // JSON, forgiving: what isn't what it should be counts as not there
    //////////////////////////////////////////////////////////////////////////*/

    private static String text(final Map<String, ?> prefs, final String key) {
        return prefs.get(key) instanceof String ? (String) prefs.get(key) : "";
    }

    /** A preference that holds a list as JSON text. */
    private static JsonArray array(final Object pref) {
        if (pref instanceof String) {
            try {
                return JsonParser.array().from((String) pref);
            } catch (final JsonParserException | RuntimeException e) {
                // not a list: none, then
            }
        }
        return new JsonArray();
    }

    private static boolean isList(final Object pref) {
        if (pref instanceof String) {
            try {
                JsonParser.array().from((String) pref);
                return true;
            } catch (final JsonParserException | RuntimeException e) {
                // not a list
            }
        }
        return false;
    }

    /** A preference that holds an object as JSON text. */
    private static JsonObject object(final Object pref) {
        return pref instanceof String ? parseObject((String) pref) : new JsonObject();
    }

    private static JsonObject parseObject(final String text) {
        if (text != null && !text.trim().isEmpty()) {
            try {
                return JsonParser.object().from(text);
            } catch (final JsonParserException | RuntimeException e) {
                // not an object: none, then
            }
        }
        return new JsonObject();
    }

    private static JsonArray list(final JsonObject o, final String key) {
        return o.get(key) instanceof JsonArray ? (JsonArray) o.get(key) : new JsonArray();
    }

    private static JsonArray objects(final JsonArray a) {
        final JsonArray out = new JsonArray();
        for (final Object o : a) {
            if (o instanceof JsonObject) {
                out.add(o);
            }
        }
        return out;
    }

    private static JsonArray strings(final JsonArray a) {
        final JsonArray out = new JsonArray();
        for (final Object o : a) {
            if (o instanceof String) {
                out.add(o);
            }
        }
        return out;
    }

    private static JsonObject stringValues(final JsonObject o) {
        final JsonObject out = new JsonObject();
        if (o != null) {
            for (final Map.Entry<String, Object> e : o.entrySet()) {
                if (e.getValue() instanceof String) {
                    out.put(e.getKey(), e.getValue());
                }
            }
        }
        return out;
    }

    private static <V> List<Map.Entry<String, V>> sorted(final Map<String, V> map) {
        final List<Map.Entry<String, V>> out = new ArrayList<>(map.entrySet());
        out.sort(Map.Entry.comparingByKey());
        return out;
    }
}
