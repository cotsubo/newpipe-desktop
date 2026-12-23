package npd.sync;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonParserException;
import com.grack.nanojson.JsonStringWriter;
import com.grack.nanojson.JsonWriter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The music player's memory, the same code on the phone (NewPipe Sync) and on the computer
 * (NewPipe Desktop): what played and when, and what was skipped; what was learned about a song
 * when it played (YouTube's tags and category); and your own choices of genre. It also carries
 * all three between a phone and the computer it is paired with, so the mixes learn from your
 * listening on every device.
 *
 * <p><b>What is kept</b> (each device its own copy, in the same form):</p>
 * <ul>
 * <li>{@link #PLAYS}: a line for each play,
 * <code>{"p":1,"at":…,"s":…,"u":…,"t":…,"a":…,"d":…}</code>, and a line that says a play was
 * skipped, <code>{"k":1,"at":…,"s":…,"u":…,"of":…}</code>. The newest {@link #KEEP_PLAYS} plays
 * count, of all devices together.</li>
 * <li>{@link #LEARNED}: <code>{song: {"t": [tags], "c": category, "at": when}}</code>.</li>
 * <li>{@link #CHOICES}: <code>{song: genre}</code>, as it always was; when each was made, and
 * the ones taken back, are in {@link #NOTES}.</li>
 * </ul>
 *
 * <p><b>How two devices come to hold the same</b>:</p>
 * <ul>
 * <li>A play is the moment it started and what it was. The same play arriving again changes
 * nothing, so a play is never counted twice, however often and in whichever order devices sync;
 * "skipped" only ever goes from no to yes. Nothing is ever removed from another device.</li>
 * <li>A genre choice carries the time it was made, and the newer one wins. Taking a choice back
 * ("let it decide again") is a choice too, so it reaches the other devices. A choice from before
 * choices had times counts as older than any that has one. Two such choices that disagree: the
 * computer keeps the one it has (its own, or the one that reached it first) and the phone takes
 * it. On a phone, a choice with the same time as the computer's gives way to the computer's. A
 * time more than a day ahead (a clock gone wrong) counts as no time.</li>
 * <li>What was learned about a song: the newer wins, as with choices.</li>
 * </ul>
 *
 * <p><b>What travels</b>: each device counts its changes ("rev"). The phone asks for what
 * changed on the computer since the count it last heard, and sends what changed on the phone
 * since the computer last confirmed; the whole log only goes the first time, after an import, or
 * when the computer asks ({@link #outbox}, {@link #answer}, {@link #reply}). A reply that gets
 * lost changes nothing: the same things are sent again and fall into place. The computer hands
 * on what it gets, so a second phone has what the first one played. With every answer the
 * computer says how much it holds: a side that turns out to hold less than the other (a file
 * was lost or damaged) is sent everything once more, at most once a day.</p>
 *
 * <p>Plain Java, no Android and no files of its own ({@link Files}): sync/test checks it on a
 * computer. No regular expressions anywhere near a play (they are slow on a phone).</p>
 */
public final class MusicLog {
    /** Plays that count; the file is cut back to them when it holds twice as many lines. */
    public static final int KEEP_PLAYS = 4000;
    public static final int KEEP_LEARNED = 4000;
    /** Genre choices, with the ones taken back. */
    public static final int KEEP_CHOICES = 4000;
    /** Longer streams are not songs: not logged. */
    public static final long LONGEST_SECONDS = 20 * 60;
    /** What a computer that can do this says in its answer to a sync: "music": 1. */
    public static final int VERSION = 1;

    public static final String PLAYS = "plays.jsonl";
    public static final String LEARNED = "learned.json";
    public static final String CHOICES = "choices";
    /** When each choice was made, and what the exchange has to remember. */
    public static final String NOTES = "sync";

    private static final long DAY = 86_400_000L;
    private static final int LONGEST_TEXT = 500;
    private static final int LONGEST_URL = 2048;
    private static final int MOST_TAGS = 15;
    private static final int MOST_FORGOTTEN = 5000;

    /** Where a device keeps these texts (the phone: two files and two preferences). */
    public interface Files {
        /** The text kept under this name, "" when there is none. */
        String read(String name) throws IOException;

        /** Keeps this text under the name in place of what was there ("" takes it away). */
        void write(String name, String text) throws IOException;

        /** Adds to the end of what is kept under the name. */
        void append(String name, String text) throws IOException;
    }

    /** One stream that started playing. */
    public static final class Play {
        public final long at;
        public final int service;
        public final String url;
        public final String title;
        public final String uploader;
        /** Seconds; -1 when unknown. */
        public final long duration;
        /** Left in its first half, within two minutes. */
        public boolean skipped;
        /** It played on another device, and came here by sync or from an export file. */
        public boolean foreign;
        /** This device's count when it last changed here (0: not since counting began). */
        long rev;

        public Play(final long at, final int service, final String url, final String title,
                    final String uploader, final long duration) {
            this.at = at;
            this.service = service;
            this.url = url == null ? "" : url;
            this.title = title == null ? "" : title;
            this.uploader = uploader == null ? "" : uploader;
            this.duration = duration;
        }

        /** What makes it this play and no other: when it started, and what it was. */
        public String key() {
            return at + " " + service + " " + url;
        }

        /** The song, as the music player names one: its service and address. */
        public String song() {
            return service + " " + url;
        }

        /** As it travels, and as an export file holds it. */
        public JsonObject json() {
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

        /** From {@link #json()}. Null when it isn't a play. */
        public static Play of(final JsonObject o) {
            if (o == null || !o.isNumber("at") || !o.isNumber("s") || !o.isString("u")) {
                return null;
            }
            final String url = o.getString("u");
            if (url.isEmpty() || url.length() > LONGEST_URL) {
                return null;
            }
            final Play p = new Play(o.getLong("at"), o.getInt("s"), url,
                    cut(o.getString("t", ""), LONGEST_TEXT),
                    cut(o.getString("a", ""), LONGEST_TEXT), o.getLong("d", -1));
            p.skipped = o.getBoolean("skipped", false);
            return p;
        }
    }

    /** What was learned about a song when it played. */
    public static final class Learned {
        public final List<String> tags;
        public final String category;
        /** When (0: before this was noted). */
        public final long at;
        long rev;

        public Learned(final List<String> tags, final String category, final long at) {
            this.tags = tags;
            this.category = category == null ? "" : category;
            this.at = at;
        }

        boolean says(final Learned o) {
            return tags.equals(o.tags) && category.equals(o.category);
        }
    }

    /** Your choice of genre for a song. */
    public static final class Choice {
        /** The genre's key, or "" when the choice was taken back. */
        public final String genre;
        /** When it was made (0: before choices had times). */
        public final long at;
        long rev;

        public Choice(final String genre, final long at) {
            this.genre = genre == null ? "" : genre;
            this.at = at;
        }
    }

    /** What an exchange brought. */
    public static final class Took {
        /** New here: plays, genre choices that changed a song's genre, songs learned about. */
        public int plays;
        public int choices;
        public int learned;
        /** What the other side took from here (as it says). */
        public int sentPlays;
        public int sentChoices;
        /** The computer keeps no history just now ("Keep watch history" is off): nothing went. */
        public boolean off;
        /** The computer asks for everything this phone holds (it lost its own, or is new). */
        boolean again;

        public boolean any() {
            return plays > 0 || choices > 0 || learned > 0;
        }

        /** Two rounds of one sync, as one. */
        public Took and(final Took more) {
            final Took sum = new Took();
            sum.plays = plays + more.plays;
            sum.choices = choices + more.choices;
            sum.learned = learned + more.learned;
            sum.sentPlays = sentPlays + more.sentPlays;
            sum.sentChoices = sentChoices + more.sentChoices;
            sum.off = off || more.off;
            return sum;
        }

        /** What a computer's answer says it took and sent, as words for its list of phones. */
        public static String words(final JsonObject answer) {
            final JsonObject took = answer.getObject("took");
            final String in = words(took.getInt("plays", 0), took.getInt("choices", 0));
            final String out = words(answer.getArray("plays").size(),
                    answer.getObject("choices").size());
            return (in.isEmpty() ? "" : in + " from the phone")
                    + (in.isEmpty() || out.isEmpty() ? "" : ", ")
                    + (out.isEmpty() ? "" : out + " to the phone");
        }

        /** "14 plays and 1 genre choice", or "" for nothing. */
        public static String words(final int plays, final int choices) {
            final String p = plays == 0 ? "" : plays == 1 ? "1 play" : plays + " plays";
            final String c = choices == 0 ? "" : choices == 1 ? "1 genre choice"
                    : choices + " genre choices";
            return p.isEmpty() || c.isEmpty() ? p + c : p + " and " + c;
        }
    }

    /** What a phone sends, and what it then knows the computer has. */
    public static final class Outbox {
        public final JsonObject request = new JsonObject();
        long upto;
        long everything;
        long since;
    }

    private final Files files;
    /** The computer: it hands on what it gets, and its own choice stays where times are equal. */
    private final boolean hub;

    private boolean loaded;
    /** Oldest first. */
    private final List<Play> plays = new ArrayList<>();
    private final Map<String, Play> byKey = new HashMap<>();
    private final Map<String, Learned> learned = new LinkedHashMap<>();
    private final Map<String, Choice> choices = new LinkedHashMap<>();
    private JsonObject notes = new JsonObject();
    private long rev;
    /** The last play made on this device: the next one says whether it was skipped. */
    private Play lastHere;
    private int lines;

    /** @param hub true on the computer, false on a phone */
    public MusicLog(final Files files, final boolean hub) {
        this.files = files;
        this.hub = hub;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // What the music player asks
    //////////////////////////////////////////////////////////////////////////*/

    /** Every play that counts, oldest first (a copy; the plays themselves are shared). */
    public synchronized List<Play> plays() throws IOException {
        load();
        return new ArrayList<>(plays);
    }

    /** What was learned, by song (a copy). */
    public synchronized Map<String, Learned> learned() throws IOException {
        load();
        return new LinkedHashMap<>(learned);
    }

    /** Your genre choices, by song: a genre's key (the ones taken back are left out). */
    public synchronized Map<String, String> choices() throws IOException {
        load();
        final Map<String, String> out = new LinkedHashMap<>();
        for (final Map.Entry<String, Choice> e : choices.entrySet()) {
            if (!e.getValue().genre.isEmpty()) {
                out.put(e.getKey(), e.getValue().genre);
            }
        }
        return out;
    }

    /**
     * A stream started playing here. Returns false when it isn't kept: the same song again at
     * once (a reload). The play before it, if it was left early, is marked as skipped.
     */
    public synchronized boolean record(final Play play, final List<String> tags,
                                       final String category) throws IOException {
        load();
        final Play last = lastHere;
        if (last != null && last.song().equals(play.song()) && play.at - last.at < 15_000) {
            return false;
        }
        if (byKey.containsKey(play.key())) {
            return false;
        }
        final StringBuilder out = new StringBuilder();
        if (last != null && !last.skipped && !last.song().equals(play.song())
                && last.duration >= 60) {
            final long heard = play.at - last.at;
            if (heard >= 0 && heard < Math.min(last.duration * 500L, 120_000L)) {
                last.skipped = true;
                last.rev = ++rev;
                out.append(skipLine(last, play.at));
            }
        }
        play.foreign = false;
        play.rev = ++rev;
        insert(play);
        out.append(playLine(play));
        files.append(PLAYS, out.toString());
        lines += count(out, '\n');
        lastHere = play;
        trim();
        if (lines > 2 * KEEP_PLAYS) {
            savePlays();
        }
        if (!tags.isEmpty() || !(category == null || category.isEmpty())) {
            final Learned now = new Learned(new ArrayList<>(tags), category, play.at);
            final Learned before = learned.get(play.song());
            if (before == null || !before.says(now)) {
                final Learned kept = before == null || before.at < now.at ? now
                        : new Learned(now.tags, now.category, before.at + 1);
                kept.rev = ++rev;
                learned.remove(play.song());
                learned.put(play.song(), kept);
                trimLearned();
                saveLearned();
            }
        }
        if (hub) {
            saveNotes();
        }
        return true;
    }

    /**
     * Keeps your choice of genre for a song ("" takes it back and lets the sorting decide
     * again). False when there was nothing to take back.
     */
    public synchronized boolean choose(final String song, final String genre, final long now)
            throws IOException {
        load();
        final Choice before = choices.get(song);
        if (genre.isEmpty() && (before == null || before.genre.isEmpty())) {
            return false;
        }
        // newer than the one it replaces, also when that came from a device whose clock is ahead
        final Choice c = new Choice(genre, Math.max(now, before == null ? 0
                : sane(before.at, now) + 1));
        c.rev = ++rev;
        choices.remove(song);
        choices.put(song, c);
        trimChoices();
        saveChoices();
        return true;
    }

    /**
     * On the computer: a video was removed from the watch history, or all of it was cleared
     * (null). Its plays up to now are forgotten here, and are not taken again from a phone that
     * still has them. Phones keep their own: nothing is ever removed from another device.
     */
    public synchronized void forget(final String url, final long now) throws IOException {
        load();
        final JsonObject forgot = notes.getObject("forgot");
        if (url == null) {
            plays.clear();
            byKey.clear();
            learned.clear();
            lastHere = null;
            lines = 0;
            files.write(PLAYS, "");
            files.write(LEARNED, "");
            forgot.put("all", now);
            forgot.remove("songs");                 // the older marks say nothing more
        } else {
            boolean any = false;
            for (int i = plays.size() - 1; i >= 0; i--) {
                if (plays.get(i).url.equals(url)) {
                    byKey.remove(plays.remove(i).key());
                    any = true;
                }
            }
            if (any) {
                savePlays();
                lastHere = lastMadeHere();
            }
            final JsonObject songs = forgot.getObject("songs");
            songs.put(mark(url), now);
            if (songs.size() > MOST_FORGOTTEN) {
                final List<Map.Entry<String, Object>> oldest = new ArrayList<>(songs.entrySet());
                Collections.sort(oldest, new Comparator<Map.Entry<String, Object>>() {
                    @Override
                    public int compare(final Map.Entry<String, Object> a,
                                       final Map.Entry<String, Object> b) {
                        return Long.compare(number(a.getValue()), number(b.getValue()));
                    }
                });
                for (int i = 0; i < oldest.size() - MOST_FORGOTTEN; i++) {
                    songs.remove(oldest.get(i).getKey());
                }
            }
            forgot.put("songs", songs);
        }
        notes.put("forgot", forgot);
        saveNotes();
    }

    /**
     * The texts were changed from outside (an import put a file's plays and choices in): read
     * them again when they are next needed.
     */
    public synchronized void changedOutside() {
        loaded = false;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The exchange: the phone asks, the computer answers
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * On a phone: what to send the computer it is paired with. {@code pairing} names the
     * pairing; with a new one, everything goes and everything is asked for.
     */
    public synchronized Outbox outbox(final String pairing) throws IOException {
        load();
        if (!pairing.equals(notes.getString("with"))) {
            notes.put("with", pairing);
            notes.remove("feed");
            notes.put("since", -1);
            notes.put("all", notes.getLong("all", 0) + 1);
            saveNotes();
        }
        final Outbox o = new Outbox();
        o.upto = rev;
        o.everything = notes.getLong("all", 0);
        o.since = notes.getLong("since", -1);
        final boolean all = o.everything > 0;
        final long sent = notes.getLong("sent", 0);
        o.request.put("v", VERSION);
        o.request.put("feed", notes.getString("feed"));
        o.request.put("since", o.since);
        o.request.put("all", all);
        final JsonArray p = new JsonArray();
        for (final Play x : plays) {
            if (all || x.rev > sent) {
                p.add(x.json());
            }
        }
        final JsonObject c = new JsonObject();
        for (final Map.Entry<String, Choice> e : choices.entrySet()) {
            if (all || e.getValue().rev > sent) {
                c.put(e.getKey(), json(e.getValue()));
            }
        }
        final JsonObject l = new JsonObject();
        for (final Map.Entry<String, Learned> e : learned.entrySet()) {
            if (all || e.getValue().rev > sent) {
                l.put(e.getKey(), json(e.getValue()));
            }
        }
        o.request.put("plays", p);
        o.request.put("choices", c);
        o.request.put("learned", l);
        return o;
    }

    /**
     * On the computer: takes what a phone sent and answers with what the phone lacks: all that
     * changed here since the count the phone names, and anything of the phone's that is behind
     * what is here.
     */
    public synchronized JsonObject answer(final JsonObject request, final long now)
            throws IOException {
        load();
        String feed = notes.getString("feed");
        if (feed == null || feed.isEmpty()) {
            feed = Crypto.b64(Crypto.random(9));
            notes.put("feed", feed);
        }
        long since = request.getLong("since", -1);
        boolean again = false;
        if (!feed.equals(request.getString("feed")) || since > rev || since < -1) {
            // not this computer's count (it lost its music, or the phone is new here): everything
            // goes to the phone, and everything is asked of it
            since = -1;
            again = !request.getBoolean("all", false);
        }
        final Seen seen = new Seen();
        final Took took = take(request, now, seen);

        final JsonArray p = new JsonArray();
        for (final Play x : plays) {
            final Boolean theirs = seen.plays.get(x.key());
            if ((x.rev > since || theirs != null) && (theirs == null || theirs != x.skipped)) {
                p.add(x.json());
            }
        }
        final JsonObject c = new JsonObject();
        for (final Map.Entry<String, Choice> e : choices.entrySet()) {
            final Choice theirs = seen.choices.get(e.getKey());
            final Choice mine = e.getValue();
            if ((mine.rev > since || theirs != null) && (theirs == null
                    || theirs.at != mine.at || !theirs.genre.equals(mine.genre))) {
                c.put(e.getKey(), json(mine));
            }
        }
        final JsonObject l = new JsonObject();
        for (final Map.Entry<String, Learned> e : learned.entrySet()) {
            final Learned theirs = seen.learned.get(e.getKey());
            final Learned mine = e.getValue();
            if ((mine.rev > since || theirs != null) && (theirs == null
                    || theirs.at != mine.at || !theirs.says(mine))) {
                l.put(e.getKey(), json(mine));
            }
        }
        final JsonObject reply = new JsonObject();
        reply.put("v", VERSION);
        reply.put("feed", feed);
        reply.put("rev", rev);
        reply.put("again", again);
        reply.put("plays", p);
        reply.put("choices", c);
        reply.put("learned", l);
        final JsonObject t = new JsonObject();
        t.put("plays", took.plays);
        t.put("choices", took.choices);
        t.put("learned", took.learned);
        reply.put("took", t);
        // how much is here now, and whether that is all there ever was (nothing was forgotten
        // with the watch history): the phone sees from it when one side has lost something
        final JsonArray n = new JsonArray();
        n.add(plays.size());
        n.add(choices.size());
        n.add(learned.size());
        reply.put("n", n);
        final JsonObject forgot = notes.getObject("forgot");
        reply.put("whole", forgot.getLong("all", 0) == 0 && forgot.getObject("songs").isEmpty());
        return reply;
    }

    /**
     * On a phone: takes the computer's answer to {@code sent}, and notes what the computer now
     * has. Returns what came; {@link #again} then says whether to go round once more.
     */
    public synchronized Took reply(final Outbox sent, final JsonObject reply, final long now)
            throws IOException {
        load();
        if (reply.getBoolean("off", false)) {
            final Took nothing = new Took();
            nothing.off = true;
            return nothing;
        }
        final Took took = take(reply, now, null);
        notes.put("feed", reply.getString("feed"));
        notes.put("since", reply.getLong("rev", -1));
        notes.put("sent", Math.max(notes.getLong("sent", 0), sent.upto));
        if (sent.everything > 0 && notes.getLong("all", 0) == sent.everything) {
            notes.put("all", 0);
        }
        if (reply.getBoolean("again", false) && sent.everything == 0) {
            notes.put("all", notes.getLong("all", 0) + 1);
            took.again = true;
        }
        // After this, both should hold the same. Fewer here than there: something was lost
        // here, so everything is asked for again. More here than a computer that never forgot
        // anything: it lost something, so everything is offered again. At most once a day,
        // and not when this round already was all there is to ask or offer.
        final JsonArray theirs = reply.getArray("n");
        if (theirs.size() == 3 && Math.abs(now - notes.getLong("evened", 0)) > DAY) {
            // (without what was played or chosen here while the answer was on its way)
            final int[] mine = {plays.size(), choices.size(), learned.size()};
            for (final Play x : plays) {
                mine[0] -= x.rev > sent.upto ? 1 : 0;
            }
            for (final Choice x : choices.values()) {
                mine[1] -= x.rev > sent.upto ? 1 : 0;
            }
            for (final Learned x : learned.values()) {
                mine[2] -= x.rev > sent.upto ? 1 : 0;
            }
            boolean fewerHere = false;
            boolean fewerThere = false;
            for (int i = 0; i < mine.length; i++) {
                fewerHere |= mine[i] < theirs.getInt(i, 0);
                fewerThere |= mine[i] > theirs.getInt(i, 0);
            }
            fewerHere &= sent.since >= 0;
            fewerThere &= reply.getBoolean("whole", false) && sent.everything == 0;
            if (fewerHere || fewerThere) {
                notes.put("evened", now);
                if (fewerHere) {
                    notes.put("since", -1);
                }
                if (fewerThere) {
                    notes.put("all", notes.getLong("all", 0) + 1);
                }
                took.again = true;
            }
        }
        final JsonObject taken = reply.getObject("took");
        took.sentPlays = taken.getInt("plays", 0);
        took.sentChoices = taken.getInt("choices", 0);
        saveNotes();
        return took;
    }

    /** Whether the computer asked for everything: go round once more. */
    public static boolean again(final Took took) {
        return took.again;
    }

    /** What the other side sent, as it sent it: what it holds of those needn't go back. */
    private static final class Seen {
        final Map<String, Boolean> plays = new HashMap<>();
        final Map<String, Choice> choices = new HashMap<>();
        final Map<String, Learned> learned = new HashMap<>();
    }

    /** Takes in what another device sent ("plays", "choices", "learned"). */
    private Took take(final JsonObject in, final long now, final Seen seen) throws IOException {
        final Took took = new Took();
        final JsonObject forgot = notes.getObject("forgot");
        final long forgotAll = forgot.getLong("all", 0);
        final JsonObject forgotSongs = forgot.getObject("songs");

        final List<Play> added = new ArrayList<>();
        boolean playsChanged = false;
        for (final Object o : in.getArray("plays")) {
            final Play p = o instanceof JsonObject ? Play.of((JsonObject) o) : null;
            if (p == null || p.at <= 0 || p.at > now + DAY) {
                continue;                           // not a play, or from a clock gone wrong
            }
            if (p.at <= forgotAll || (!forgotSongs.isEmpty()
                    && p.at <= forgotSongs.getLong(mark(p.url), 0))) {
                continue;                           // forgotten here with the watch history
            }
            if (seen != null) {
                seen.plays.put(p.key(), p.skipped);
            }
            final Play mine = byKey.get(p.key());
            if (mine == null) {
                p.foreign = true;
                p.rev = hub ? ++rev : 0;
                insert(p);
                added.add(p);
                playsChanged = true;
            } else if (p.skipped && !mine.skipped) {
                mine.skipped = true;
                if (hub) {
                    mine.rev = ++rev;
                }
                playsChanged = true;
            }
        }
        trim();
        for (final Play p : added) {
            if (byKey.get(p.key()) == p) {
                took.plays++;
            }
        }
        if (playsChanged) {
            savePlays();
        }

        boolean choicesChanged = false;
        for (final Map.Entry<String, Object> e : in.getObject("choices").entrySet()) {
            if (!(e.getValue() instanceof JsonObject) || e.getKey().length() > LONGEST_URL) {
                continue;
            }
            final JsonObject v = (JsonObject) e.getValue();
            if (!v.isString("g") || v.getString("g").length() > 100) {
                continue;
            }
            final Choice theirs = new Choice(v.getString("g"), sane(v.getLong("t", 0), now));
            if (seen != null) {
                seen.choices.put(e.getKey(), theirs);
            }
            final Choice mine = choices.get(e.getKey());
            final long mineAt = mine == null ? -1 : sane(mine.at, now);
            final boolean same = mine != null && mine.genre.equals(theirs.genre);
            if (theirs.at > mineAt || (theirs.at == mineAt && !hub && !same)) {
                theirs.rev = hub ? ++rev : 0;
                choices.remove(e.getKey());
                choices.put(e.getKey(), theirs);
                choicesChanged = true;
                if (!theirs.genre.equals(mine == null ? "" : mine.genre)) {
                    took.choices++;
                }
            }
        }
        if (choicesChanged) {
            trimChoices();
        }

        boolean learnedChanged = false;
        for (final Map.Entry<String, Object> e : in.getObject("learned").entrySet()) {
            if (!(e.getValue() instanceof JsonObject) || e.getKey().length() > LONGEST_URL) {
                continue;
            }
            final JsonObject v = (JsonObject) e.getValue();
            final List<String> tags = new ArrayList<>();
            for (final Object t : v.getArray("t")) {
                if (t instanceof String && tags.size() < MOST_TAGS) {
                    tags.add(cut((String) t, 100));
                }
            }
            final Learned theirs = new Learned(tags, cut(v.getString("c", ""), 100),
                    sane(v.getLong("at", 0), now));
            if (forgotAll > 0 && theirs.at <= forgotAll) {
                continue;                           // forgotten here with the watch history
            }
            if (seen != null) {
                seen.learned.put(e.getKey(), theirs);
            }
            final Learned mine = learned.get(e.getKey());
            final boolean same = mine != null && mine.says(theirs);
            final long mineAt = mine == null ? -1 : sane(mine.at, now);
            if (theirs.at > mineAt || (theirs.at == mineAt && !hub && !same)) {
                theirs.rev = hub ? ++rev : 0;
                learned.remove(e.getKey());
                learned.put(e.getKey(), theirs);
                learnedChanged = true;
                if (!same) {
                    took.learned++;
                }
            }
        }
        if (learnedChanged) {
            trimLearned();
            saveLearned();
        }
        if (choicesChanged) {
            saveChoices();
        } else if (hub && (playsChanged || learnedChanged)) {
            saveNotes();
        }
        return took;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Keeping it
    //////////////////////////////////////////////////////////////////////////*/

    private void load() throws IOException {
        if (loaded) {
            return;
        }
        plays.clear();
        byKey.clear();
        learned.clear();
        choices.clear();
        final String log = files.read(PLAYS);
        lines = count(log, '\n') + (log.isEmpty() || log.endsWith("\n") ? 0 : 1);
        for (final Play p : parsePlays(log)) {
            plays.add(p);
            byKey.put(p.key(), p);
        }
        trim();
        learned.putAll(parseLearned(files.read(LEARNED)));
        notes = object(files.read(NOTES));
        choices.putAll(parseChoices(files.read(CHOICES), notes));
        long most = Math.max(notes.getLong("rev", 0), notes.getLong("sent", 0));
        for (final Play p : plays) {
            most = Math.max(most, p.rev);
        }
        for (final Learned l : learned.values()) {
            most = Math.max(most, l.rev);
        }
        for (final Choice c : choices.values()) {
            most = Math.max(most, c.rev);
        }
        rev = most;
        lastHere = lastMadeHere();
        loaded = true;
    }

    private Play lastMadeHere() {
        for (int i = plays.size() - 1; i >= 0; i--) {
            if (!plays.get(i).foreign) {
                return plays.get(i);
            }
        }
        return null;
    }

    /** Puts a play where it belongs: oldest first, and the same order on every device. */
    private void insert(final Play p) {
        int at = plays.size();
        while (at > 0 && ORDER.compare(plays.get(at - 1), p) > 0) {
            at--;
        }
        plays.add(at, p);
        byKey.put(p.key(), p);
    }

    /** Only the newest {@link #KEEP_PLAYS} count (the file is cut back later). */
    private void trim() {
        final int over = plays.size() - KEEP_PLAYS;
        if (over > 0) {
            for (final Play p : plays.subList(0, over)) {
                byKey.remove(p.key());
            }
            plays.subList(0, over).clear();
        }
    }

    private void trimLearned() {
        if (learned.size() <= KEEP_LEARNED) {
            return;
        }
        final List<Map.Entry<String, Learned>> oldest = new ArrayList<>(learned.entrySet());
        Collections.sort(oldest, new Comparator<Map.Entry<String, Learned>>() {
            @Override
            public int compare(final Map.Entry<String, Learned> a,
                               final Map.Entry<String, Learned> b) {
                return a.getValue().at != b.getValue().at
                        ? Long.compare(a.getValue().at, b.getValue().at)
                        : a.getKey().compareTo(b.getKey());
            }
        });
        for (int i = 0; i < oldest.size() - KEEP_LEARNED; i++) {
            learned.remove(oldest.get(i).getKey());
        }
    }

    /** Too many: the oldest of the ones taken back go first, then the oldest choices. */
    private void trimChoices() {
        if (choices.size() <= KEEP_CHOICES) {
            return;
        }
        final List<Map.Entry<String, Choice>> oldest = new ArrayList<>(choices.entrySet());
        Collections.sort(oldest, new Comparator<Map.Entry<String, Choice>>() {
            @Override
            public int compare(final Map.Entry<String, Choice> a,
                               final Map.Entry<String, Choice> b) {
                final boolean x = a.getValue().genre.isEmpty();
                final boolean y = b.getValue().genre.isEmpty();
                if (x != y) {
                    return x ? -1 : 1;
                }
                return a.getValue().at != b.getValue().at
                        ? Long.compare(a.getValue().at, b.getValue().at)
                        : a.getKey().compareTo(b.getKey());
            }
        });
        for (int i = 0; i < oldest.size() - KEEP_CHOICES; i++) {
            choices.remove(oldest.get(i).getKey());
        }
    }

    private void savePlays() throws IOException {
        final String text = playsText(plays);
        files.write(PLAYS, text);
        lines = count(text, '\n');
    }

    private void saveLearned() throws IOException {
        files.write(LEARNED, learnedText(learned));
    }

    /** The choices as they always were kept, then when each was made. */
    private void saveChoices() throws IOException {
        files.write(CHOICES, choicesText(choices));
        saveNotes();
    }

    private void saveNotes() throws IOException {
        notes.put("choices", choiceNotes(choices));
        if (hub) {
            notes.put("rev", rev);
        }
        files.write(NOTES, JsonWriter.string(notes));
    }

    /**
     * What stands for a video's address among the forgotten: not the address itself, which was
     * to be forgotten, but a mark only this computer can make of it.
     */
    private String mark(final String url) {
        String salt = notes.getString("salt");
        if (salt == null || salt.isEmpty()) {
            salt = Crypto.b64(Crypto.random(12));
            notes.put("salt", salt);
        }
        try {
            final MessageDigest sha = MessageDigest.getInstance("SHA-256");
            sha.update(salt.getBytes(StandardCharsets.UTF_8));
            final byte[] all = sha.digest(url.getBytes(StandardCharsets.UTF_8));
            final byte[] some = new byte[12];
            System.arraycopy(all, 0, some, 0, some.length);
            return Crypto.b64(some);
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The texts (also read and written by the phone's Export and Import database)
    //////////////////////////////////////////////////////////////////////////*/

    /** Oldest first; the same moment: by what played, so every device has one order. */
    private static final Comparator<Play> ORDER = new Comparator<Play>() {
        @Override
        public int compare(final Play a, final Play b) {
            if (a.at != b.at) {
                return Long.compare(a.at, b.at);
            }
            return a.service != b.service ? Integer.compare(a.service, b.service)
                    : a.url.compareTo(b.url);
        }
    };

    /**
     * The plays in a play log, oldest first, each once. A line cut short when the device stopped
     * is skipped. A "k" line says a play was skipped: the one it names ("of"), or as older
     * versions wrote it, the last play of that song before it.
     */
    public static List<Play> parsePlays(final String log) {
        final Map<String, Play> out = new LinkedHashMap<>();
        final Map<String, Play> lastOf = new HashMap<>();
        int from = 0;
        final String text = log == null ? "" : log;
        while (from < text.length()) {
            int to = text.indexOf('\n', from);
            if (to < 0) {
                to = text.length();
            }
            final String line = text.substring(from, to).trim();
            from = to + 1;
            if (line.isEmpty()) {
                continue;
            }
            final JsonObject o = object(line);
            if (!o.isNumber("s") || !o.isString("u")) {
                continue;
            }
            if (o.has("p") && o.isNumber("at")) {
                final Play p = new Play(o.getLong("at"), o.getInt("s"), o.getString("u"),
                        o.getString("t", ""), o.getString("a", ""), o.getLong("d", -1));
                p.foreign = o.has("f");
                p.rev = o.getLong("r", 0);
                final Play before = out.get(p.key());
                if (before == null) {
                    out.put(p.key(), p);
                    lastOf.put(p.song(), p);
                } else {
                    before.rev = Math.max(before.rev, p.rev);
                }
            } else if (o.has("k")) {
                final Play p = o.isNumber("of")
                        ? out.get(o.getLong("of") + " " + o.getInt("s") + " " + o.getString("u"))
                        : lastOf.get(o.getInt("s") + " " + o.getString("u"));
                if (p != null) {
                    p.skipped = true;
                    p.rev = Math.max(p.rev, o.getLong("r", 0));
                }
            }
        }
        final List<Play> sorted = new ArrayList<>(out.values());
        Collections.sort(sorted, ORDER);
        return sorted;
    }

    /** A play log of these plays: each on a line, and a line after it when it was skipped. */
    public static String playsText(final Collection<Play> plays) {
        final StringBuilder sb = new StringBuilder();
        for (final Play p : plays) {
            sb.append(playLine(p));
            if (p.skipped) {
                sb.append(skipLine(p, p.at));
            }
        }
        return sb.toString();
    }

    /**
     * These plays with another device's added: the same play twice counts once, one that either
     * says was skipped stays so. Oldest first, the newest {@link #KEEP_PLAYS}. Null when the
     * others bring nothing new. (For a file's plays, in the phone's Import database.)
     */
    public static List<Play> withPlays(final List<Play> mine, final Collection<Play> theirs) {
        final Map<String, Play> all = new LinkedHashMap<>();
        for (final Play p : mine) {
            all.put(p.key(), p);
        }
        boolean more = false;
        for (final Play p : theirs) {
            final Play own = all.get(p.key());
            if (own == null) {
                p.foreign = true;
                p.rev = 0;
                all.put(p.key(), p);
                more = true;
            } else if (p.skipped && !own.skipped) {
                own.skipped = true;
                more = true;
            }
        }
        if (!more) {
            return null;
        }
        final List<Play> sorted = new ArrayList<>(all.values());
        Collections.sort(sorted, ORDER);
        return new ArrayList<>(sorted.subList(Math.max(0, sorted.size() - KEEP_PLAYS),
                sorted.size()));
    }

    private static String playLine(final Play p) {
        final JsonStringWriter w = JsonWriter.string().object().value("p", 1).value("at", p.at)
                .value("s", p.service).value("u", p.url).value("t", p.title)
                .value("a", p.uploader).value("d", p.duration);
        if (p.foreign) {
            w.value("f", 1);
        }
        if (p.rev > 0) {
            w.value("r", p.rev);
        }
        return w.end().done() + "\n";
    }

    private static String skipLine(final Play p, final long at) {
        final JsonStringWriter w = JsonWriter.string().object().value("k", 1).value("at", at)
                .value("s", p.service).value("u", p.url).value("of", p.at);
        if (p.rev > 0) {
            w.value("r", p.rev);
        }
        return w.end().done() + "\n";
    }

    /** What was learned, from its text: {song: {"t": [tags], "c": category, "at": when}}. */
    public static Map<String, Learned> parseLearned(final String text) {
        final Map<String, Learned> out = new LinkedHashMap<>();
        for (final Map.Entry<String, Object> e : object(text).entrySet()) {
            if (e.getValue() instanceof JsonObject) {
                final Learned l = learned((JsonObject) e.getValue());
                l.rev = ((JsonObject) e.getValue()).getLong("r", 0);
                out.put(e.getKey(), l);
            }
        }
        return out;
    }

    /** From {@link #json(Learned)}, an export file or the kept text: only what fits. */
    public static Learned learned(final JsonObject v) {
        final List<String> tags = new ArrayList<>();
        for (final Object t : v.getArray("t")) {
            if (t instanceof String) {
                tags.add((String) t);
            }
        }
        return new Learned(tags, v.getString("c", ""), Math.max(0, v.getLong("at", 0)));
    }

    public static String learnedText(final Map<String, Learned> learned) {
        final JsonStringWriter w = JsonWriter.string().object();
        for (final Map.Entry<String, Learned> e : learned.entrySet()) {
            final Learned l = e.getValue();
            w.object(e.getKey()).array("t", l.tags).value("c", l.category);
            if (l.at > 0) {
                w.value("at", l.at);
            }
            if (l.rev > 0) {
                w.value("r", l.rev);
            }
            w.end();
        }
        return w.end().done();
    }

    /** As it travels, and as an export file holds it. */
    public static JsonObject json(final Learned l) {
        final JsonObject o = new JsonObject();
        o.put("t", new JsonArray(l.tags));
        o.put("c", l.category);
        if (l.at > 0) {
            o.put("at", l.at);
        }
        return o;
    }

    private static JsonObject json(final Choice c) {
        final JsonObject o = new JsonObject();
        o.put("g", c.genre);
        o.put("t", c.at);
        return o;
    }

    /**
     * Your choices, from the text that always held them ({song: genre}) and the notes beside it
     * ({@link #NOTES}: when each was made, and the ones taken back).
     */
    public static Map<String, Choice> parseChoices(final String text, final JsonObject notes) {
        final Map<String, Choice> out = new LinkedHashMap<>();
        final JsonObject when = notes.getObject("choices");
        for (final Map.Entry<String, Object> e : object(text).entrySet()) {
            if (e.getValue() instanceof String && !((String) e.getValue()).isEmpty()) {
                final JsonObject n = when.getObject(e.getKey());
                // (taken back, yet here: something put it back without a note; newer, then)
                final Choice c = new Choice((String) e.getValue(), Math.max(0, n.getLong("t", 0))
                        + (n.getBoolean("x", false) ? 1 : 0));
                c.rev = n.getLong("r", 0);
                out.put(e.getKey(), c);
            }
        }
        for (final Map.Entry<String, Object> e : when.entrySet()) {
            if (e.getValue() instanceof JsonObject && !out.containsKey(e.getKey())
                    && ((JsonObject) e.getValue()).getBoolean("x", false)) {
                final JsonObject n = (JsonObject) e.getValue();
                final Choice c = new Choice("", Math.max(0, n.getLong("t", 0)));
                c.rev = n.getLong("r", 0);
                out.put(e.getKey(), c);
            }
        }
        return out;
    }

    /** {song: genre}, without the ones taken back. */
    public static String choicesText(final Map<String, Choice> choices) {
        final JsonStringWriter w = JsonWriter.string().object();
        for (final Map.Entry<String, Choice> e : choices.entrySet()) {
            if (!e.getValue().genre.isEmpty()) {
                w.value(e.getKey(), e.getValue().genre);
            }
        }
        return w.end().done();
    }

    /** {song: {"t": when, "r": count, "x": taken back}}, for {@link #NOTES}' "choices". */
    public static JsonObject choiceNotes(final Map<String, Choice> choices) {
        final JsonObject out = new JsonObject();
        for (final Map.Entry<String, Choice> e : choices.entrySet()) {
            final Choice c = e.getValue();
            if (c.at == 0 && c.rev == 0 && !c.genre.isEmpty()) {
                continue;                           // nothing to note
            }
            final JsonObject n = new JsonObject();
            n.put("t", c.at);
            if (c.rev > 0) {
                n.put("r", c.rev);
            }
            if (c.genre.isEmpty()) {
                n.put("x", true);
            }
            out.put(e.getKey(), n);
        }
        return out;
    }

    /**
     * The notes with these choices in them, and with word that everything has to be offered to
     * the computer at the next sync (an import brought plays and choices it may not have).
     */
    public static String notesAfterImport(final String notesText,
                                          final Map<String, Choice> choices) {
        final JsonObject notes = object(notesText);
        notes.put("choices", choiceNotes(choices));
        notes.put("all", notes.getLong("all", 0) + 1);
        return JsonWriter.string(notes);
    }

    /** JSON, forgiving: what isn't an object counts as an empty one. */
    public static JsonObject object(final String text) {
        if (text != null && !text.isEmpty()) {
            try {
                return JsonParser.object().from(text);
            } catch (final JsonParserException | RuntimeException e) {
                // not an object: none, then
            }
        }
        return new JsonObject();
    }

    /**
     * A time as it counts: one from more than a day ahead was noted by a clock gone wrong, and
     * counts as no time at all (0), so that any choice made since wins over it.
     */
    private static long sane(final long at, final long now) {
        return at < 0 || at > now + DAY ? 0 : at;
    }

    private static long number(final Object o) {
        return o instanceof Number ? ((Number) o).longValue() : 0;
    }

    private static String cut(final String s, final int most) {
        return s.length() > most ? s.substring(0, most) : s;
    }

    private static int count(final CharSequence text, final char c) {
        int n = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == c) {
                n++;
            }
        }
        return n;
    }
}
