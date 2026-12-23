import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonWriter;
import npd.sync.MusicLog;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The music player's log ({@link MusicLog}) on made-up devices: what it keeps, and how phones
 * and a computer come to hold the same plays and genre choices, in both directions, however
 * often and in whichever order they sync. No network: a "sync" here is the same three calls the
 * phone's sync makes (PhoneClient.music), with the messages turned to text and back in between.
 *
 *   sync/test/run.sh        (runs this, then the end-to-end test)
 */
public class MusicLogTest {
    static int failures;
    static int checks;
    static final String YT = "https://www.youtube.com/watch?v=";
    /** A Tuesday evening in December 2026. */
    static final long T = 1797990000000L;
    static final long MIN = 60_000L;

    /** A device's texts, in memory. */
    static final class Shelf implements MusicLog.Files {
        final Map<String, String> texts = new HashMap<>();

        public String read(final String name) {
            final String t = texts.get(name);
            return t == null ? "" : t;
        }

        public void write(final String name, final String text) {
            if (text.isEmpty()) {
                texts.remove(name);
            } else {
                texts.put(name, text);
            }
        }

        public void append(final String name, final String text) {
            texts.put(name, read(name) + text);
        }
    }

    static final class Device {
        final String name;
        final boolean hub;
        Shelf shelf = new Shelf();
        MusicLog log;
        /** What it last sent, and got: how much travelled. */
        int sentPlays;
        int gotPlays;
        int rounds;

        Device(final String name, final boolean hub) {
            this.name = name;
            this.hub = hub;
            restart();
        }

        /** The app was closed and opened: everything is read from its texts again. */
        void restart() {
            log = new MusicLog(shelf, hub);
        }

        void play(final long at, final String id, final long seconds, final String... tags)
                throws IOException {
            log.record(new MusicLog.Play(at, 0, YT + id, "Song " + id, "A Band", seconds),
                    Arrays.asList(tags), tags.length == 0 ? "" : "Music");
        }

        /** Everything it holds, as one text: two devices that hold the same give the same. */
        String holds() throws IOException {
            final StringBuilder sb = new StringBuilder();
            for (final MusicLog.Play p : log.plays()) {
                sb.append(p.key()).append(p.skipped ? " skipped" : "").append('|')
                        .append(p.title).append('\n');
            }
            sb.append(new TreeMap<>(log.choices())).append('\n');
            for (final Map.Entry<String, MusicLog.Learned> e
                    : new TreeMap<>(log.learned()).entrySet()) {
                sb.append(e.getKey()).append(e.getValue().tags).append(e.getValue().category)
                        .append('\n');
            }
            return sb.toString();
        }
    }

    static JsonObject overTheWire(final JsonObject o) throws Exception {
        return JsonParser.object().from(JsonWriter.string(o));
    }

    /** One sync of a phone with the computer, as PhoneClient.music does it. */
    static MusicLog.Took sync(final Device phone, final Device mac, final long now)
            throws Exception {
        return sync(phone, "pairing-of-" + phone.name, mac, now);
    }

    static MusicLog.Took sync(final Device phone, final String pairing, final Device mac,
                              final long now) throws Exception {
        MusicLog.Took all = null;
        phone.sentPlays = 0;
        phone.gotPlays = 0;
        phone.rounds = 0;
        for (int round = 1; round <= 2; round++) {
            final MusicLog.Outbox out = phone.log.outbox(pairing);
            final JsonObject request = overTheWire(out.request);
            final JsonObject reply = overTheWire(mac.log.answer(request, now));
            phone.sentPlays += request.getArray("plays").size();
            phone.gotPlays += reply.getArray("plays").size();
            phone.rounds++;
            final MusicLog.Took took = phone.log.reply(out, reply, now);
            all = all == null ? took : all.and(took);
            if (!MusicLog.again(took)) {
                break;
            }
        }
        return all;
    }

    static void check(final boolean ok, final String what) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("  FAIL  " + what);
        }
    }

    static void same(final String what, final Object want, final Object got) {
        check(want.equals(got), what + ": wanted " + want + ", got " + got);
    }

    static void section(final String name) {
        System.out.println("== " + name);
    }

    public static void main(final String[] args) throws Exception {
        keeping();
        olderFiles();
        bothWays();
        neverTwice();
        anyOrder();
        choices();
        choicesWithoutATime();
        learned();
        theNewestCount();
        forgetting();
        aComputerThatLostItsMusic();
        pairingAgain();
        anImport();
        aPhonePutBack();
        aLostFile();
        clocksGoneWrong();
        whatIsNotAPlay();
        aBigLog();
        System.out.println("Music log: " + (checks - failures) + " passed, " + failures + " failed");
        if (failures > 0) {
            System.exit(1);
        }
    }

    // ------------------------------------------------------------------ what one device keeps

    static void keeping() throws Exception {
        section("what a device keeps");
        final Device d = new Device("phone", false);
        d.play(T, "aaa", 200, "worship", "live");
        d.play(T + 5_000, "aaa", 200, "worship", "live");       // a reload
        d.play(T + 30_000, "bbb", 230);                          // aaa was left after 30 s
        d.play(T + 5 * MIN, "ccc", 180, "hymn");                 // bbb played through
        same("a reload counts once", 3, d.log.plays().size());
        same("left early: skipped", true, d.log.plays().get(0).skipped);
        same("played through: not skipped", false, d.log.plays().get(1).skipped);
        same("lines: three plays and a skip", 4, d.shelf.read(MusicLog.PLAYS).split("\n").length);
        same("what was learned", "[worship, live]",
                d.log.learned().get("0 " + YT + "aaa").tags.toString());
        d.log.choose("0 " + YT + "aaa", "hymns", T + 6 * MIN);
        d.log.choose("0 " + YT + "bbb", "none", T + 6 * MIN);
        final String before = d.holds();
        d.shelf.append(MusicLog.PLAYS, "{\"p\":1,\"at\":17");   // the phone stopped mid-line
        d.restart();
        same("all of it after a restart, the cut line left out", before, d.holds());
        same("the choices as they always were kept", JsonParser.object().from(
                "{\"0 " + YT + "aaa\":\"hymns\",\"0 " + YT + "bbb\":\"none\"}"),
                JsonParser.object().from(d.shelf.read(MusicLog.CHOICES)));
        check(!d.log.choose("0 " + YT + "zzz", "", T + 7 * MIN), "nothing to take back: nothing noted");
        d.log.choose("0 " + YT + "bbb", "", T + 7 * MIN);
        same("a choice taken back", "{0 " + YT + "aaa=hymns}", d.log.choices().toString());
        d.restart();
        same("still taken back after a restart", 1, d.log.choices().size());
        // a play of the same song right after a restart is still a reload
        d.play(T + 5 * MIN + 3_000, "ccc", 180);
        same("a reload after a restart", 3, d.log.plays().size());
    }

    /** The files NewPipe Sync 0.29.3-sync.22 and NewPipe Desktop 1.5.0 wrote. */
    static void olderFiles() throws Exception {
        section("files from before this");
        final Device d = new Device("phone", false);
        d.shelf.write(MusicLog.PLAYS, "{\"p\":1,\"at\":" + T + ",\"s\":0,\"u\":\"" + YT + "aaa\","
                + "\"t\":\"Song aaa\",\"a\":\"A Band\",\"d\":200}\n"
                + "{\"d\":230,\"a\":\"A Band\",\"t\":\"Song bbb\",\"u\":\"" + YT + "bbb\",\"s\":0,"
                + "\"at\":" + (T + 30_000) + ",\"p\":1}\n"
                + "{\"k\":1,\"at\":" + (T + 30_000) + ",\"s\":0,\"u\":\"" + YT + "aaa\"}\n");
        d.shelf.write(MusicLog.LEARNED, "{\"0 " + YT + "aaa\":{\"t\":[\"worship\"],\"c\":\"Music\"}}");
        d.shelf.write(MusicLog.CHOICES, "{\"0 " + YT + "aaa\":\"hymns\"}");
        d.restart();
        same("its plays", 2, d.log.plays().size());
        same("its skip (the last play of that song before the line)", true, d.log.plays().get(0).skipped);
        same("its choice", "hymns", d.log.choices().get("0 " + YT + "aaa"));
        final Device mac = new Device("mac", true);
        sync(d, mac, T + MIN);
        same("all of it reaches the computer at the first sync", d.holds(), mac.holds());
        d.play(T + 10 * MIN, "ccc", 180);
        sync(d, mac, T + 11 * MIN);
        same("then only what is new travels", 1, d.sentPlays);
        same("and both hold the same", d.holds(), mac.holds());
    }

    // ------------------------------------------------------------------ two devices

    static void bothWays() throws Exception {
        section("a phone and a computer");
        final Device phone = new Device("phone", false);
        final Device mac = new Device("mac", true);
        phone.play(T, "p1", 200, "worship");
        phone.play(T + 4 * MIN, "p2", 200);
        mac.play(T + MIN, "m1", 300, "country");
        mac.play(T + 9 * MIN, "m2", 300);
        final MusicLog.Took first = sync(phone, mac, T + 10 * MIN);
        same("the phone got the computer's plays", 2, first.plays);
        same("the computer says it took the phone's", 2, first.sentPlays);
        same("both hold the same", phone.holds(), mac.holds());
        same("four plays, by time", "[p1, m1, p2, m2]", ids(phone));
        check(phone.log.plays().get(1).foreign && !phone.log.plays().get(0).foreign,
                "the phone knows which played elsewhere");
        check(mac.log.plays().get(0).foreign && !mac.log.plays().get(1).foreign,
                "and so does the computer");
        same("what was learned went along", "[country]",
                phone.log.learned().get("0 " + YT + "m1").tags.toString());

        final MusicLog.Took again = sync(phone, mac, T + 11 * MIN);
        check(!again.any() && again.sentPlays == 0, "a sync with nothing new brings nothing");
        same("and sends no plays", 0, phone.sentPlays + phone.gotPlays);
        same("in one round", 1, phone.rounds);

        phone.play(T + 20 * MIN, "p3", 200);
        mac.play(T + 21 * MIN, "m3", 300);
        mac.play(T + 21 * MIN + 20_000, "m4", 300);      // m3 was left early on the computer
        sync(phone, mac, T + 22 * MIN);
        same("only the new play goes up", 1, phone.sentPlays);
        same("only the new plays come down", 2, phone.gotPlays);
        same("both hold the same again", phone.holds(), mac.holds());
        same("a skip on the computer is a skip on the phone", true, play(phone, "m3").skipped);

        // a play is marked as skipped only when the next one starts: after it was sent
        phone.play(T + 30 * MIN, "p4", 200);
        sync(phone, mac, T + 30 * MIN + 5_000);
        same("sent before it was skipped", false, play(mac, "p4").skipped);
        phone.play(T + 30 * MIN + 20_000, "p5", 200);
        sync(phone, mac, T + 31 * MIN);
        same("the skip follows", true, play(mac, "p4").skipped);
        same("the same on both", phone.holds(), mac.holds());

        // what plays on the other device is no reason to call a play here skipped
        mac.play(T + 40 * MIN, "m5", 300);
        sync(phone, mac, T + 40 * MIN + 5_000);
        phone.play(T + 40 * MIN + 10_000, "p6", 200);
        sync(phone, mac, T + 41 * MIN);
        same("a play elsewhere isn't skipped by a play here", false, play(phone, "m5").skipped);
        same("nor on the computer", false, play(mac, "m5").skipped);

        // a play made while a sync is under way isn't lost
        final MusicLog.Outbox out = phone.log.outbox("pairing-of-phone");
        phone.play(T + 50 * MIN, "p7", 200);
        phone.log.reply(out, overTheWire(mac.log.answer(overTheWire(out.request), T + 50 * MIN)),
                T + 50 * MIN);
        check(play(mac, "p7") == null, "(not sent with the sync that was under way)");
        sync(phone, mac, T + 51 * MIN);
        check(play(mac, "p7") != null, "a play made during a sync goes with the next");
        same("alone", "1 1", phone.rounds + " " + phone.sentPlays);

        // after a restart of both
        phone.restart();
        mac.restart();
        same("the same after both were restarted", phone.holds(), mac.holds());
        sync(phone, mac, T + 52 * MIN);
        same("and nothing travels again", 0, phone.sentPlays + phone.gotPlays);
    }

    static void neverTwice() throws Exception {
        section("an answer that never arrives");
        final Device phone = new Device("phone", false);
        final Device mac = new Device("mac", true);
        phone.play(T, "p1", 200);
        mac.play(T + MIN, "m1", 300);
        // the computer takes the phone's plays, and its answer is lost
        final MusicLog.Outbox lost = phone.log.outbox("pairing-of-phone");
        mac.log.answer(overTheWire(lost.request), T + 2 * MIN);
        same("the computer has it", 2, mac.log.plays().size());
        same("the phone doesn't know yet", 1, phone.log.plays().size());
        for (int i = 0; i < 3; i++) {
            sync(phone, mac, T + (3 + i) * MIN);
        }
        same("sent again, counted once", 2, mac.log.plays().size());
        same("and the phone has the computer's", 2, phone.log.plays().size());
        same("both hold the same", phone.holds(), mac.holds());
        // the same answer taken twice
        phone.play(T + 10 * MIN, "p2", 200);
        final MusicLog.Outbox out = phone.log.outbox("pairing-of-phone");
        final JsonObject answer = overTheWire(mac.log.answer(overTheWire(out.request), T + 11 * MIN));
        phone.log.reply(out, answer, T + 11 * MIN);
        phone.log.reply(out, answer, T + 11 * MIN);
        same("an answer taken twice changes nothing", 3, phone.log.plays().size());
        same("the same on both", phone.holds(), mac.holds());
    }

    static void anyOrder() throws Exception {
        section("two phones and a computer, in any order");
        final List<String> results = new ArrayList<>();
        final int[][] orders = {{0, 1, 0, 1}, {1, 0, 1, 0}, {0, 0, 1, 1, 0}, {1, 1, 1, 0, 1, 0}};
        for (final int[] order : orders) {
            final Device mac = new Device("mac", true);
            final Device[] phones = {new Device("one", false), new Device("two", false)};
            phones[0].play(T, "a1", 200, "worship");
            phones[0].play(T + 20_000, "a2", 200);           // a1 skipped
            phones[1].play(T + MIN, "b1", 240, "jazz");
            mac.play(T + 2 * MIN, "m1", 300);
            phones[0].log.choose("0 " + YT + "a1", "hymns", T + 3 * MIN);
            phones[1].log.choose("0 " + YT + "a1", "gospel", T + 4 * MIN);    // newer
            phones[1].log.choose("0 " + YT + "b1", "jazz", T + 4 * MIN);
            mac.log.choose("0 " + YT + "m1", "none", T + 5 * MIN);
            long now = T + 6 * MIN;
            for (final int which : order) {
                sync(phones[which], mac, now += MIN);
            }
            check(phones[0].holds().equals(mac.holds()) && phones[1].holds().equals(mac.holds()),
                    "all three hold the same after " + Arrays.toString(order));
            same("four plays", 4, mac.log.plays().size());
            same("the newer choice", "gospel", mac.log.choices().get("0 " + YT + "a1"));
            check(play(phones[1], "a1").skipped && play(phones[1], "a1").foreign,
                    "phone two has what phone one played, through the computer");
            results.add(mac.holds());
            // and more syncs change nothing
            final String before = mac.holds();
            for (int i = 0; i < 4; i++) {
                final MusicLog.Took t = sync(phones[i % 2], mac, now += MIN);
                check(!t.any() && t.sentPlays == 0 && t.sentChoices == 0, "nothing more to bring");
            }
            same("still the same", before, mac.holds());
        }
        check(Collections.frequency(results, results.get(0)) == results.size(),
                "whichever order: the same in the end");
    }

    // ------------------------------------------------------------------ genre choices

    static void choices() throws Exception {
        section("genre choices");
        final Device phone = new Device("phone", false);
        final Device mac = new Device("mac", true);
        final String a = "0 " + YT + "aaa";
        final String b = "0 " + YT + "bbb";
        final String c = "0 " + YT + "ccc";
        phone.log.choose(a, "hymns", T);
        mac.log.choose(b, "country", T + MIN);
        final MusicLog.Took took = sync(phone, mac, T + 2 * MIN);
        same("a choice made on the phone shows on the computer", "hymns", mac.log.choices().get(a));
        same("a choice made on the computer shows on the phone", "country", phone.log.choices().get(b));
        same("one came", 1, took.choices);
        same("one went", 1, took.sentChoices);

        // they disagree: the newer wins, whichever side made it
        phone.log.choose(a, "gospel", T + 10 * MIN);
        mac.log.choose(a, "folk", T + 11 * MIN);
        mac.log.choose(b, "oldies", T + 10 * MIN);
        phone.log.choose(b, "pop", T + 11 * MIN);
        sync(phone, mac, T + 12 * MIN);
        same("newer on the computer", "folk", phone.log.choices().get(a));
        same("newer on the phone", "pop", mac.log.choices().get(b));
        same("both hold the same", phone.holds(), mac.holds());

        // taking a choice back is a choice too
        phone.log.choose(a, "", T + 20 * MIN);
        sync(phone, mac, T + 21 * MIN);
        check(!mac.log.choices().containsKey(a), "taken back on the phone: gone on the computer");
        mac.log.choose(b, "", T + 22 * MIN);
        sync(phone, mac, T + 23 * MIN);
        check(!phone.log.choices().containsKey(b), "taken back on the computer: gone on the phone");
        // ... but an older taking back doesn't undo a newer choice
        phone.log.choose(c, "jazz", T + 30 * MIN);
        sync(phone, mac, T + 31 * MIN);
        mac.log.choose(c, "", T + 40 * MIN);
        phone.log.choose(c, "blues", T + 41 * MIN);
        sync(phone, mac, T + 42 * MIN);
        same("chosen again after it was taken back elsewhere", "blues", mac.log.choices().get(c));
        same("on both", "blues", phone.log.choices().get(c));

        // a third device with an old choice doesn't bring back what was taken back since
        final Device other = new Device("other", false);
        other.log.choose(a, "rock", T + 5 * MIN);            // older than the taking back
        sync(other, mac, T + 50 * MIN);
        check(!mac.log.choices().containsKey(a) && !other.log.choices().containsKey(a),
                "an older choice from another phone doesn't undo the taking back");
        same("and that phone has the rest", mac.log.choices(), other.log.choices());

        // choosing the same genre again says so anew
        final Device one = new Device("one", false);
        final Device hub = new Device("hub", true);
        one.log.choose(a, "hymns", T);
        hub.log.choose(a, "gospel", T + MIN);
        one.log.choose(a, "hymns", T + 2 * MIN);
        sync(one, hub, T + 3 * MIN);
        same("the same genre chosen again is the newer choice", "hymns", hub.log.choices().get(a));

        // nothing is ever left with less: every song chosen somewhere is chosen everywhere
        final Device p1 = new Device("p1", false);
        final Device p2 = new Device("p2", false);
        final Device m = new Device("m", true);
        for (int i = 0; i < 30; i++) {
            (i % 3 == 0 ? p1 : i % 3 == 1 ? p2 : m).log.choose("0 " + YT + "s" + i,
                    i % 2 == 0 ? "hymns" : "jazz", T + i * 1000);
        }
        sync(p1, m, T + MIN);
        sync(p2, m, T + 2 * MIN);
        sync(p1, m, T + 3 * MIN);
        same("thirty choices on the computer", 30, m.log.choices().size());
        same("on phone one", 30, p1.log.choices().size());
        same("on phone two", 30, p2.log.choices().size());
    }

    static void choicesWithoutATime() throws Exception {
        section("choices from before they had times");
        final String a = "0 " + YT + "aaa";
        final String b = "0 " + YT + "bbb";
        final String c = "0 " + YT + "ccc";
        final Device phone = new Device("phone", false);
        final Device mac = new Device("mac", true);
        phone.shelf.write(MusicLog.CHOICES, "{\"" + a + "\":\"hymns\",\"" + b + "\":\"jazz\",\""
                + c + "\":\"rock\"}");
        mac.shelf.write(MusicLog.CHOICES, "{\"" + a + "\":\"gospel\"}");
        phone.restart();
        mac.restart();
        mac.log.choose(b, "blues", T);                       // one with a time
        final MusicLog.Took took = sync(phone, mac, T + MIN);
        same("both without a time: the computer's stays, and the phone takes it", "gospel",
                phone.log.choices().get(a));
        same("on the computer too", "gospel", mac.log.choices().get(a));
        same("one with a time beats one without", "blues", phone.log.choices().get(b));
        same("one only the phone has reaches the computer", "rock", mac.log.choices().get(c));
        same("the phone was told of two changes", 2, took.choices);
        same("both hold the same", phone.holds(), mac.holds());
        same("neither has fewer than it had", 3, phone.log.choices().size());

        // two phones, neither with a time: the one that reached the computer first
        final Device first = new Device("first", false);
        final Device second = new Device("second", false);
        final Device hub = new Device("hub", true);
        first.shelf.write(MusicLog.CHOICES, "{\"" + a + "\":\"hymns\"}");
        second.shelf.write(MusicLog.CHOICES, "{\"" + a + "\":\"rock\"}");
        first.restart();
        second.restart();
        sync(first, hub, T);
        sync(second, hub, T + MIN);
        sync(first, hub, T + 2 * MIN);
        sync(second, hub, T + 3 * MIN);
        same("the first phone's stays on the computer", "hymns", hub.log.choices().get(a));
        same("and the second takes it", "hymns", second.log.choices().get(a));
        same("it doesn't flip back and forth", "hymns", first.log.choices().get(a));
        // choosing again on the second phone settles it for all
        second.log.choose(a, "rock", T + 10 * MIN);
        sync(second, hub, T + 11 * MIN);
        sync(first, hub, T + 12 * MIN);
        same("a new choice wins over both", "rock", first.log.choices().get(a));
    }

    static void learned() throws Exception {
        section("what was learned about songs");
        final Device phone = new Device("phone", false);
        final Device mac = new Device("mac", true);
        phone.play(T, "aaa", 200, "worship", "live");
        mac.play(T + MIN, "aaa", 200, "worship", "official");        // the tags changed since
        mac.play(T + 10 * MIN, "bbb", 200, "hymn");
        sync(phone, mac, T + 11 * MIN);
        same("the newer wins", "[worship, official]",
                phone.log.learned().get("0 " + YT + "aaa").tags.toString());
        same("what only the computer learned", "[hymn]",
                phone.log.learned().get("0 " + YT + "bbb").tags.toString());
        same("both hold the same", phone.holds(), mac.holds());
        phone.play(T + 20 * MIN, "aaa", 200, "worship", "official");  // nothing new
        sync(phone, mac, T + 21 * MIN);
        same("the same again isn't sent as news", 0, mac.log.answer(overTheWire(
                phone.log.outbox("pairing-of-phone").request), T + 22 * MIN)
                .getObject("took").getInt("learned"));
    }

    // ------------------------------------------------------------------ limits

    static void theNewestCount() throws Exception {
        section("the newest 4,000 plays, of all devices together");
        final Device phone = new Device("phone", false);
        final Device mac = new Device("mac", true);
        final StringBuilder a = new StringBuilder();
        final StringBuilder b = new StringBuilder();
        for (int i = 0; i < 3000; i++) {
            // (as the files hold them; the phone's are the older half of each minute)
            a.append("{\"p\":1,\"at\":").append(T + i * MIN).append(",\"s\":0,\"u\":\"").append(YT)
                    .append("p").append(i).append("\",\"t\":\"t\",\"a\":\"a\",\"d\":200}\n");
            b.append("{\"p\":1,\"at\":").append(T + i * MIN + 30_000).append(",\"s\":0,\"u\":\"")
                    .append(YT).append("m").append(i).append("\",\"t\":\"t\",\"a\":\"a\",\"d\":200}\n");
        }
        phone.shelf.write(MusicLog.PLAYS, a.toString());
        mac.shelf.write(MusicLog.PLAYS, b.toString());
        phone.restart();
        mac.restart();
        sync(phone, mac, T + 4000 * MIN);
        same("the computer keeps 4,000", MusicLog.KEEP_PLAYS, mac.log.plays().size());
        same("so does the phone", MusicLog.KEEP_PLAYS, phone.log.plays().size());
        same("the same ones", phone.holds(), mac.holds());
        same("the oldest kept", T + 1000 * MIN, mac.log.plays().get(0).at);
        same("the newest", T + 2999 * MIN + 30_000, mac.log.plays().get(3999).at);
        final MusicLog.Took again = sync(phone, mac, T + 4001 * MIN);
        check(!again.any() && phone.sentPlays + phone.gotPlays == 0, "and nothing travels again");
        // a file is cut back when it holds twice as many lines
        final Device d = new Device("lone", false);
        for (int i = 0; i < 2 * MusicLog.KEEP_PLAYS + 10; i++) {
            d.play(T + i * 10 * MIN, "s" + i, 200);
        }
        final int lines = d.shelf.read(MusicLog.PLAYS).split("\n").length;
        check(lines >= MusicLog.KEEP_PLAYS && lines <= 2 * MusicLog.KEEP_PLAYS,
                "the file is kept short (" + lines + " lines)");
        same("4,000 count", MusicLog.KEEP_PLAYS, d.log.plays().size());
        d.restart();
        same("also after a restart", MusicLog.KEEP_PLAYS, d.log.plays().size());
    }

    // ------------------------------------------------------------------ the computer's watch history

    static void forgetting() throws Exception {
        section("removed from the computer's watch history");
        final Device phone = new Device("phone", false);
        final Device mac = new Device("mac", true);
        phone.play(T, "gone", 200, "worship");
        phone.play(T + 5 * MIN, "stays", 200);
        mac.play(T + 10 * MIN, "gone", 200);
        sync(phone, mac, T + 11 * MIN);
        same("three plays on both", 3, mac.log.plays().size());
        mac.log.forget(YT + "gone", T + 12 * MIN);
        same("forgotten on the computer", "[stays]", ids(mac));
        check(!mac.shelf.read(MusicLog.NOTES).contains("gone")
                && !mac.shelf.read(MusicLog.PLAYS).contains("gone"),
                "its address is not in the play log, nor in the note of what was forgotten");
        sync(phone, mac, T + 13 * MIN);
        same("the phone keeps its own", 3, phone.log.plays().size());
        same("the computer doesn't take it again", "[stays]", ids(mac));
        // not even when the phone offers everything (paired again)
        sync(phone, "a-new-pairing", mac, T + 14 * MIN);
        same("nor when the phone sends everything", "[stays]", ids(mac));
        same("which loses the phone nothing", 3, phone.log.plays().size());
        // a second phone doesn't get it from the computer either
        final Device other = new Device("other", false);
        sync(other, mac, T + 15 * MIN);
        same("another phone gets what the computer holds", "[stays]", ids(other));
        // played again later: that counts
        phone.play(T + 20 * MIN, "gone", 200);
        sync(phone, mac, T + 21 * MIN);
        same("played again afterwards: taken", "[stays, gone]", ids(mac));

        // the whole history cleared
        mac.log.forget(null, T + 30 * MIN);
        same("cleared: nothing on the computer", 0, mac.log.plays().size() + mac.log.learned().size());
        check(mac.shelf.read(MusicLog.PLAYS).isEmpty() && mac.shelf.read(MusicLog.LEARNED).isEmpty(),
                "its files are gone");
        sync(phone, "yet-another-pairing", mac, T + 31 * MIN);
        same("nothing from before comes back", 0, mac.log.plays().size() + mac.log.learned().size());
        same("the phone still has all four", 4, phone.log.plays().size());
        phone.play(T + 40 * MIN, "after", 200, "hymn");
        mac.play(T + 41 * MIN, "here", 200);
        sync(phone, mac, T + 42 * MIN);
        same("what plays afterwards counts again", "[after, here]", ids(mac));
        same("and what is learned then", 1, mac.log.learned().size());
        mac.restart();
        sync(phone, "pairing-three", mac, T + 43 * MIN);
        same("the computer remembers what it forgot after a restart", "[after, here]", ids(mac));
        // genre choices are not history: they stay
        mac.log.choose("0 " + YT + "stays", "hymns", T + 50 * MIN);
        mac.log.forget(null, T + 51 * MIN);
        same("a genre choice outlives the history", "hymns", mac.log.choices().get("0 " + YT + "stays"));
    }

    // ------------------------------------------------------------------ starting over

    static void aComputerThatLostItsMusic() throws Exception {
        section("a computer that lost its music");
        final Device phone = new Device("phone", false);
        Device mac = new Device("mac", true);
        phone.play(T, "p1", 200, "worship");
        mac.play(T + MIN, "m1", 300);
        phone.log.choose("0 " + YT + "p1", "hymns", T + 2 * MIN);
        sync(phone, mac, T + 3 * MIN);
        final String before = phone.holds();
        mac = new Device("mac", true);                  // its music folder is gone
        mac.play(T + 10 * MIN, "m2", 300);
        final MusicLog.Took took = sync(phone, mac, T + 11 * MIN);
        same("it asks for everything: a second round", 2, phone.rounds);
        same("and has the phone's again, with what the phone had of its own", "[p1, m1, m2]", ids(mac));
        same("the choice too", "hymns", mac.log.choices().get("0 " + YT + "p1"));
        same("the phone got the new play", 1, took.plays);
        same("both hold the same", phone.holds(), mac.holds());
        check(phone.holds().startsWith(before.substring(0, before.indexOf('\n'))), "the phone lost nothing");
        sync(phone, mac, T + 12 * MIN);
        same("then one round again", 1, phone.rounds);
        same("with nothing in it", 0, phone.sentPlays + phone.gotPlays);
    }

    static void pairingAgain() throws Exception {
        section("paired again");
        final Device phone = new Device("phone", false);
        final Device mac = new Device("mac", true);
        phone.play(T, "p1", 200);
        mac.play(T + MIN, "m1", 300);
        sync(phone, "first", mac, T + 2 * MIN);
        sync(phone, "second", mac, T + 3 * MIN);
        same("everything is offered again", 2, phone.sentPlays);
        same("and nothing is doubled", 2, mac.log.plays().size());
        same("on the phone either", 2, phone.log.plays().size());
        sync(phone, "second", mac, T + 4 * MIN);
        same("after that, only what is new", 0, phone.sentPlays + phone.gotPlays);
        // paired with another computer: that one gets everything, the first loses nothing
        final Device laptop = new Device("laptop", true);
        laptop.play(T + 5 * MIN, "l1", 300);
        sync(phone, "third", laptop, T + 6 * MIN);
        same("another computer gets all the phone holds", "[p1, m1, l1]", ids(laptop));
        same("and the phone that computer's", "[p1, m1, l1]", ids(phone));
    }

    /** What the phone's Import database does: plays and choices put in from a file. */
    static void anImport() throws Exception {
        section("after an import on the phone");
        final Device phone = new Device("phone", false);
        final Device mac = new Device("mac", true);
        phone.play(T + 10 * MIN, "p1", 200);
        sync(phone, mac, T + 11 * MIN);
        // the file's plays (another phone's), added as BackupData does
        final List<MusicLog.Play> theirs = new ArrayList<>();
        theirs.add(new MusicLog.Play(T, 0, YT + "old1", "Song old1", "A Band", 200));
        theirs.add(new MusicLog.Play(T + MIN, 0, YT + "old2", "Song old2", "A Band", 200));
        final List<MusicLog.Play> all = MusicLog.withPlays(
                MusicLog.parsePlays(phone.shelf.read(MusicLog.PLAYS)), theirs);
        phone.shelf.write(MusicLog.PLAYS, MusicLog.playsText(all));
        final Map<String, MusicLog.Choice> chosen = MusicLog.parseChoices(
                phone.shelf.read(MusicLog.CHOICES), MusicLog.object(phone.shelf.read(MusicLog.NOTES)));
        chosen.put("0 " + YT + "old1", new MusicLog.Choice("hymns", T));
        phone.shelf.write(MusicLog.CHOICES, MusicLog.choicesText(chosen));
        phone.shelf.write(MusicLog.NOTES, MusicLog.notesAfterImport(phone.shelf.read(MusicLog.NOTES), chosen));
        phone.log.changedOutside();
        same("the phone has the file's plays", "[old1, old2, p1]", ids(phone));
        check(play(phone, "old1").foreign && !play(phone, "p1").foreign, "and knows they played elsewhere");
        check(MusicLog.withPlays(MusicLog.parsePlays(phone.shelf.read(MusicLog.PLAYS)), theirs) == null,
                "the same file again brings nothing");
        sync(phone, mac, T + 20 * MIN);
        same("the next sync offers the computer everything", "[old1, old2, p1]", ids(mac));
        same("the choice with its time", "hymns", mac.log.choices().get("0 " + YT + "old1"));
        sync(phone, mac, T + 21 * MIN);
        same("and then only what is new again", 0, phone.sentPlays);
    }

    /** A phone whose music was put back to an older state (restored), and offers that. */
    static void aPhonePutBack() throws Exception {
        section("a phone put back to an older state");
        final String a = "0 " + YT + "aaa";
        final Device phone = new Device("phone", false);
        final Device mac = new Device("mac", true);
        phone.log.choose(a, "hymns", T);
        phone.play(T, "p1", 200, "worship");
        phone.play(T + 20_000, "p2", 200);                   // p1 skipped
        sync(phone, mac, T + MIN);
        final String plays = phone.shelf.read(MusicLog.PLAYS);
        final String learned = phone.shelf.read(MusicLog.LEARNED);
        mac.log.choose(a, "gospel", T + 2 * MIN);
        mac.play(T + 3 * MIN, "p1", 200, "worship", "remastered");
        sync(phone, mac, T + 4 * MIN);
        same("the phone has the computer's newer choice", "gospel", phone.log.choices().get(a));
        // put back: the old choice without its time, the log without the skip, the old tags
        phone.shelf.write(MusicLog.CHOICES, "{\"" + a + "\":\"hymns\"}");
        phone.shelf.write(MusicLog.PLAYS, plays.substring(0, plays.indexOf("{\"k\"")));
        phone.shelf.write(MusicLog.LEARNED, learned);
        // (it still knows how far it had heard the computer: nothing of this is news there)
        phone.shelf.write(MusicLog.NOTES, MusicLog.notesAfterImport(phone.shelf.read(MusicLog.NOTES),
                MusicLog.parseChoices(phone.shelf.read(MusicLog.CHOICES), new JsonObject())));
        phone.log.changedOutside();
        same("(put back)", "hymns", phone.log.choices().get(a));
        sync(phone, mac, T + 5 * MIN);
        same("the computer's newer choice stays", "gospel", mac.log.choices().get(a));
        same("and the phone is told again", "gospel", phone.log.choices().get(a));
        same("the skip too", true, play(phone, "p1") != null && phone.log.plays().get(0).skipped);
        same("and what was learned since", "[worship, remastered]",
                phone.log.learned().get("0 " + YT + "p1").tags.toString());
        same("it holds fewer plays than the computer: it asks for them all again", 2, phone.rounds);
        same("both hold the same again", phone.holds(), mac.holds());
        sync(phone, mac, T + 6 * MIN);
        same("then one round with nothing in it", "1 0", phone.rounds + " " + (phone.sentPlays + phone.gotPlays));
    }

    /** A file lost on one side, while its notes of the sync stayed. */
    static void aLostFile() throws Exception {
        section("a lost file");
        final Device phone = new Device("phone", false);
        final Device mac = new Device("mac", true);
        for (int i = 0; i < 5; i++) {
            phone.play(T + i * 10 * MIN, "p" + i, 200, "worship");
            mac.play(T + i * 10 * MIN + 5 * MIN, "m" + i, 300, "country");
        }
        phone.log.choose("0 " + YT + "p1", "hymns", T);
        sync(phone, mac, T + 60 * MIN);
        final String all = mac.holds();
        // the phone's play log is gone
        phone.shelf.write(MusicLog.PLAYS, "");
        phone.restart();
        same("(lost)", 0, phone.log.plays().size());
        sync(phone, mac, T + 61 * MIN);
        same("the phone has it all again from the computer", all, phone.holds());
        // the computer's is gone (its other files are still there)
        mac.shelf.write(MusicLog.PLAYS, "");
        mac.restart();
        same("(lost)", 0, mac.log.plays().size());
        sync(phone, mac, T + 62 * MIN);
        same("not twice in one day", 0, mac.log.plays().size());
        sync(phone, mac, T + 62 * MIN + 86_400_000L);
        same("the next day the computer has it all again from the phone", all, mac.holds());
        same("in two rounds", 2, phone.rounds);
        // where the computer forgot on purpose, the phone holding more is as it should be
        mac.log.forget(YT + "p3", T + 3 * 86_400_000L);
        for (int day = 3; day < 6; day++) {
            sync(phone, mac, T + day * 86_400_000L + MIN);
            same("forgotten on purpose: nothing is offered again (day " + day + ")", "1 0",
                    phone.rounds + " " + phone.sentPlays);
        }
        same("the phone still has ten plays", 10, phone.log.plays().size());
        same("the computer nine", 9, mac.log.plays().size());
    }

    static void clocksGoneWrong() throws Exception {
        section("clocks gone wrong");
        final String a = "0 " + YT + "aaa";
        final Device phone = new Device("phone", false);
        final Device mac = new Device("mac", true);
        // the phone's clock was a year ahead when it made a choice and logged a play
        final long year = 365L * 86_400_000L;
        phone.log.choose(a, "rock", T + year);
        phone.play(T + year, "future", 200);
        phone.play(T, "now", 200);
        sync(phone, mac, T + MIN);
        same("a play from a year ahead isn't taken", "[now]", ids(mac));
        same("its choice is", "rock", mac.log.choices().get(a));
        // choosing again on the computer, now, still wins
        mac.log.choose(a, "hymns", T + 2 * MIN);
        sync(phone, mac, T + 3 * MIN);
        same("a new choice on the computer wins over the one from the future", "hymns",
                phone.log.choices().get(a));
        same("on both", "hymns", mac.log.choices().get(a));
        // and again on the phone, whose clock is right again
        phone.log.choose(a, "jazz", T + 4 * MIN);
        sync(phone, mac, T + 5 * MIN);
        same("and a newer one on the phone wins after that", "jazz", mac.log.choices().get(a));
    }

    static void whatIsNotAPlay() throws Exception {
        section("what isn't a play");
        final Device mac = new Device("mac", true);
        final JsonObject request = JsonParser.object().from("{\"v\":1,\"since\":-1,\"all\":true,"
                + "\"plays\":[1,\"x\",{\"at\":\"soon\",\"s\":0,\"u\":\"a\"},{\"at\":" + T + ",\"s\":0},"
                + "{\"at\":" + T + ",\"s\":0,\"u\":\"\"},{\"at\":-5,\"s\":0,\"u\":\"b\"},"
                + "{\"at\":" + T + ",\"s\":0,\"u\":\"" + YT + "fine\"}],"
                + "\"choices\":{\"a\":1,\"b\":{\"g\":7},\"c\":{\"g\":\"jazz\",\"t\":\"x\"},\"d\":[]},"
                + "\"learned\":[1,2]}");
        final JsonObject answer = mac.log.answer(request, T + MIN);
        same("only the play that is one", "[fine]", ids(mac));
        same("only the choice that is one", "{c=jazz}", mac.log.choices().toString());
        same("it says what it took", 1, answer.getObject("took").getInt("plays"));
        final JsonObject empty = mac.log.answer(new JsonObject(), T + 2 * MIN);
        check(empty.getArray("plays").size() == 1 && empty.getBoolean("again"),
                "a request with nothing in it gets everything, and is asked for everything");
    }

    static void aBigLog() throws Exception {
        section("a full log");
        final Device phone = new Device("phone", false);
        final Device mac = new Device("mac", true);
        final StringBuilder a = new StringBuilder();
        for (int i = 0; i < MusicLog.KEEP_PLAYS; i++) {
            a.append("{\"p\":1,\"at\":").append(T + i * MIN).append(",\"s\":0,\"u\":\"").append(YT)
                    .append("song").append(i % 700).append("\",\"t\":\"A Band - Song number ")
                    .append(i % 700).append(" (Official Video)\",\"a\":\"A Band\",\"d\":200}\n");
        }
        phone.shelf.write(MusicLog.PLAYS, a.toString());
        phone.restart();
        final long t0 = System.nanoTime();
        sync(phone, mac, T + 5000 * MIN);
        final long first = (System.nanoTime() - t0) / 1_000_000;
        same("all 4,000 went", MusicLog.KEEP_PLAYS, mac.log.plays().size());
        phone.play(T + 5001 * MIN, "new", 200);
        final long t1 = System.nanoTime();
        sync(phone, mac, T + 5002 * MIN);
        final long next = (System.nanoTime() - t1) / 1_000_000;
        same("then one play", 1, phone.sentPlays);
        System.out.println("   the first sync of a full log: " + first + " ms; one more play: " + next + " ms");
        check(first < 5000 && next < 1000, "quick enough");
        same("the same on both", phone.holds(), mac.holds());
    }

    // ------------------------------------------------------------------ helpers

    static String ids(final Device d) throws IOException {
        final List<String> out = new ArrayList<>();
        for (final MusicLog.Play p : d.log.plays()) {
            out.add(p.url.substring(YT.length()));
        }
        return out.toString();
    }

    /** The (last) play of this song on a device, or null. */
    static MusicLog.Play play(final Device d, final String id) throws IOException {
        MusicLog.Play found = null;
        for (final MusicLog.Play p : d.log.plays()) {
            if (p.url.equals(YT + id)) {
                found = p;
            }
        }
        return found;
    }
}
