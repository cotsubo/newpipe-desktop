package org.schabi.newpipe.homemedia;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Checks SaveProgress (Saving to Home Media's bars) without Android: android/saves-test/run.sh. */
public final class SaveProgressTest {
    private static int failures;
    private static int checks;

    private SaveProgressTest() {
    }

    public static void main(final String[] args) {
        realEntriesToday();
        fullerEntries();
        phoneSide();
        order();
        unreachable();
        realEntriesWithFields();
        stopAndDelete();
        didNotTake();
        moves();
        checking();
        formats();
        System.out.println(checks + " checks, " + failures + " failed");
        if (failures > 0) {
            System.exit(1);
        }
    }

    /** What the laptop wrote on 2026-12-20 (youtube_inbox.py before the extra fields). */
    private static void realEntriesToday() {
        final long now = 1797801300L;
        final Map<String, Object> status = new LinkedHashMap<>();
        status.put("af3d", entry("downloading",
                "VeggieTales [1993-2016] Collection [480p DVDRip]-CptCrunch", "video",
                "33% of 16.9 GB", 1797799879.8867));
        status.put("753e", entry("downloading", "Star Wars Episode I-VI 720p", "video",
                "1% of 6.8 GB", 1797800180.377897));
        status.put("9f13", entry("failed", "Stargate Atlantis S01-05", "video",
                "This is 184 GB, too big to save from the phone.", 1797801282.1227095));
        status.put("new1", entry("downloading", "Some.Movie.2001", "video",
                "finding the files…", 1797801290.0));
        status.put("done", entry("done", "Old.Film.1950", "video",
                "In Home Media → Saved videos.", 1797790000.0));
        status.put("same", entry("done", "Dup", "video", "Already saved.", 1797780000.0));

        final List<SaveProgress.Entry> rows = SaveProgress.build(new ArrayList<>(), status, now,
                10);
        final SaveProgress.Entry veggie = find(rows, "af3d");
        same("33% → downloading", SaveProgress.Phase.DOWNLOADING, veggie.phase);
        near("33% → bar at 0.33", 0.33, veggie.fraction);
        same("message shown as it is", "Downloading on the laptop: 33% of 16.9 GB", veggie.line);
        near("1% → bar at 0.01", 0.01, find(rows, "753e").fraction);
        final SaveProgress.Entry finding = find(rows, "new1");
        near("finding the files → a moving bar", -1, finding.fraction);
        same("finding the files → said", "Downloading on the laptop: finding the files…",
                finding.line);
        final SaveProgress.Entry failed = find(rows, "9f13");
        same("failed", SaveProgress.Phase.FAILED, failed.phase);
        same("failed says why", "✗ This is 184 GB, too big to save from the phone.",
                failed.line);
        same("done says where", "✓ In Home Media → Saved videos.", find(rows, "done").line);
        same("already saved", "✓ Already saved.", find(rows, "same").line);
        same("where for a video", "Home Media › Saved videos", veggie.where);
        same("laptop's at (a float) read", 1797799879L, veggie.at);
    }

    /** What newer laptops add: queued with a place, bytes, speed, eta, seeders, heartbeat. */
    private static void fullerEntries() {
        final long now = 1797802000L;
        final Map<String, Object> status = new LinkedHashMap<>();
        final Map<String, Object> dl = entry("downloading", "VeggieTales", "video",
                "34% of 16.9 GB", 1797799879.8867);
        dl.put("progress", 0.3424);
        dl.put("done", 5_780_000_000L);
        dl.put("size", 16_880_000_000L);
        dl.put("speed", 3_100_000);
        dl.put("eta", 3580);
        dl.put("peers", 9);
        dl.put("seeders", 8);
        dl.put("updated", (double) now - 4);
        status.put("dl", dl);
        final Map<String, Object> stuck = entry("downloading", "Star Wars", "video",
                "1% of 6.8 GB", 1797800180.0);
        stuck.put("progress", 0.0147);
        stuck.put("done", 100_000_000L);
        stuck.put("size", 6_800_000_000L);
        stuck.put("speed", 0);
        stuck.put("peers", 8);
        stuck.put("seeders", 0);
        stuck.put("updated", now - 600);
        status.put("stuck", stuck);
        final Map<String, Object> q2 = entry("queued", "Second", "video",
                "waiting: 1 ahead of it", 1797801900.0);
        q2.put("position", 2);
        q2.put("updated", now - 3);
        status.put("q2", q2);
        final Map<String, Object> q1 = entry("queued", "First", "song", "next in line",
                1797801950.0);
        q1.put("position", 1);
        status.put("q1", q1);
        final Map<String, Object> pl = entry("downloading", "Piano EP", "song", "3 of 12",
                1797801000.0);
        pl.put("progress", 0.21);
        status.put("pl", pl);

        final List<SaveProgress.Entry> rows = SaveProgress.build(new ArrayList<>(), status, now,
                10);
        final SaveProgress.Entry d = find(rows, "dl");
        near("progress wins over the message", 0.3424, d.fraction);
        same("full line", "Downloading on the laptop: 34% · 5.8 GB of 16.9 GB · 3.1 MB/s · "
                + "about 1 h left · 8 seeders", d.line);
        final SaveProgress.Entry s = find(rows, "stuck");
        same("no seeders, quiet laptop", "Downloading on the laptop: 1.5% · 100 MB of 6.8 GB "
                + "· no one is sharing it right now (no news from the laptop for 10 min)",
                s.line);
        same("queued", SaveProgress.Phase.QUEUED, find(rows, "q1").phase);
        near("queued → a moving bar", -1, find(rows, "q1").fraction);
        same("next in line", "In the laptop's queue: next in line", find(rows, "q1").line);
        same("second in line", "In the laptop's queue: number 2 in line",
                find(rows, "q2").line);
        same("song goes to Music", "Home Media › Music", find(rows, "q1").where);
        near("playlist progress", 0.21, find(rows, "pl").fraction);
        same("playlist line", "Downloading on the laptop: 21% · 3 of 12", find(rows, "pl").line);

        // without "progress", "3 of 12" and done/size work too
        final Map<String, Object> old = entry("downloading", "P", "song", "3 of 12", 1.0);
        near("3 of 12", 0.25, SaveProgress.fraction(old));
        final Map<String, Object> bytes = entry("downloading", "B", "video", "", 1.0);
        bytes.put("done", 50);
        bytes.put("size", 200);
        near("done/size", 0.25, SaveProgress.fraction(bytes));
        final Map<String, Object> pct = entry("downloading", "C", "video", "", 1.0);
        pct.put("progress", 42);
        near("progress given as a percent", 0.42, SaveProgress.fraction(pct));
        near("comma decimals", 0.125, SaveProgress.fraction(entry("downloading", "D", "video",
                "12,5 % of 3 GB", 1.0)));
    }

    /** What the phone sent: still on the phone, sent but not picked up, picked up. */
    private static void phoneSide() {
        final long now = 2_000_000_000L;
        final List<SaveProgress.Sent> sent = new ArrayList<>();
        sent.add(new SaveProgress.Sent("phone", "On.Phone", "video", now - 30, false, true));
        sent.add(new SaveProgress.Sent("fresh", "Fresh", "video", now - 20, false, false));
        sent.add(new SaveProgress.Sent("slow", "Slow", "ebook", now - 600, false, false));
        sent.add(new SaveProgress.Sent("taken", "Phone's name", "video", now - 100, false,
                false));
        sent.add(new SaveProgress.Sent("ancient", "Ancient", "video", now - 3 * 24 * 3600,
                false, false));
        sent.add(new SaveProgress.Sent("plist", "Piano EP", "song", now - 10, true, false));
        final Map<String, Object> status = new LinkedHashMap<>();
        status.put("taken", entry("downloading", "", "video", "finding the files…",
                (double) now - 80));

        final List<SaveProgress.Entry> rows = SaveProgress.build(sent, status, now, 10);
        final SaveProgress.Entry phone = find(rows, "phone");
        same("still on the phone", SaveProgress.Phase.ON_PHONE, phone.phase);
        near("on the phone → empty bar", 0, phone.fraction);
        final SaveProgress.Entry fresh = find(rows, "fresh");
        same("sent", SaveProgress.Phase.SENT, fresh.phase);
        near("sent → a moving bar", -1, fresh.fraction);
        same("sent, waiting", "Sent. Waiting for the laptop to pick it up…", fresh.line);
        same("sent long ago while the laptop is busy",
                "Sent. The laptop takes it after what it is downloading now.",
                find(rows, "slow").line);
        same("ebook goes to Ebooks", "Audiobookshelf › Ebooks", find(rows, "slow").where);
        final SaveProgress.Entry taken = find(rows, "taken");
        same("picked up", SaveProgress.Phase.DOWNLOADING, taken.phase);
        same("the phone's name when the laptop has none", "Phone's name", taken.title);
        same("the phone's time (asked), not the laptop's (taken)", now - 100, taken.at);
        same("forgotten after two days", null, findOrNull(rows, "ancient"));
        same("a playlist goes to Playlists", "Home Media › Playlists",
                find(rows, "plist").where);

        // nothing busy on the laptop and not picked up for 10 minutes: say so
        final List<SaveProgress.Sent> one = new ArrayList<>();
        one.add(new SaveProgress.Sent("slow", "Slow", "video", now - 600, false, false));
        same("laptop off?", "Sent 10 min ago; the laptop hasn't picked it up yet. Is it on and "
                + "online?", SaveProgress.build(one, new LinkedHashMap<>(), now, 10).get(0).line);

        // the laptop keeps its newest 30: an old request that fell off isn't "not picked up"
        final Map<String, Object> full = new LinkedHashMap<>();
        for (int i = 0; i < 30; i++) {
            full.put("x" + i, entry("done", "X" + i, "video", "In Home Media → Saved videos.",
                    (double) now - 5000 + i));
        }
        final List<SaveProgress.Sent> old = new ArrayList<>();
        old.add(new SaveProgress.Sent("gone", "Gone", "video", now - 9000, false, false));
        same("fell off the laptop's list", null,
                findOrNull(SaveProgress.build(old, full, now, 40), "gone"));
    }

    /** Downloading, then the queue by place, then sent, then on the phone, then finished. */
    private static void order() {
        final long now = 2_000_000_000L;
        final List<SaveProgress.Sent> sent = new ArrayList<>();
        sent.add(new SaveProgress.Sent("onphone", "P", "video", now - 5, false, true));
        sent.add(new SaveProgress.Sent("sent", "S", "video", now - 6, false, false));
        final Map<String, Object> status = new LinkedHashMap<>();
        status.put("done-old", entry("done", "D1", "video", "", (double) now - 900));
        status.put("q2", place(entry("queued", "Q2", "video", "", (double) now - 50), 2));
        status.put("dl", entry("downloading", "DL", "video", "5% of 1 GB", (double) now - 300));
        status.put("q1", place(entry("queued", "Q1", "video", "", (double) now - 40), 1));
        status.put("done-new", entry("done", "D2", "video", "", (double) now - 100));
        status.put("bad", entry("failed", "F", "video", "", (double) now - 500));
        final List<SaveProgress.Entry> rows = SaveProgress.build(sent, status, now, 2);
        final StringBuilder ids = new StringBuilder();
        for (final SaveProgress.Entry e : rows) {
            ids.append(e.id).append(' ');
        }
        same("order", "dl q1 q2 sent onphone done-new bad", ids.toString().trim());
        same("empty failed message", "✗ Didn't work.", find(rows, "bad").line);
        same("empty done message", "✓ Saved in Home Media › Saved videos.",
                find(rows, "done-new").line);
    }

    /** The server can't be reached: only the phone's own list. */
    private static void unreachable() {
        final long now = 2_000_000_000L;
        final List<SaveProgress.Sent> sent = new ArrayList<>();
        sent.add(new SaveProgress.Sent("a", "A", "video", now - 3 * 24 * 3600, false, false));
        final List<SaveProgress.Entry> rows = SaveProgress.build(sent, null, now, 10);
        same("kept while the server can't be asked", 1, rows.size());
        same("says it can't look", "Sent. Can't reach your home media server right now to see "
                + "how it's going.", rows.get(0).line);
    }

    /** What the laptop wrote at 15:43 CST once the fields were live. */
    private static void realEntriesWithFields() {
        final long now = 1797803005L;
        final Map<String, Object> status = new LinkedHashMap<>();
        final Map<String, Object> q = entry("queued", "Album – Piano EP", "song", "next in line",
                1797802993.4436395);
        q.put("position", 1);
        q.put("updated", 1797802993.496113);
        status.put("39f1", q);
        final Map<String, Object> v = entry("downloading",
                "VeggieTales [1993-2016] Collection [480p DVDRip]-CptCrunch", "video",
                "55% of 16.9 GB", 1797799879.8867);
        v.put("progress", 0.5598);
        v.put("done", 9449258673L);
        v.put("size", 16878911153L);
        v.put("speed", 3304812);
        v.put("eta", 2248);
        v.put("peers", 33);
        v.put("seeders", 12);
        v.put("updated", 1797803003.4923627);
        status.put("af3d", v);
        final Map<String, Object> sw = entry("downloading", "Star Wars", "video",
                "3% of 6.8 GB", 1797800180.377897);
        sw.put("progress", 0.0341);
        sw.put("done", 231880000L);
        sw.put("size", 6800000000L);
        sw.put("speed", 0);
        sw.put("peers", 7);
        sw.put("seeders", 0);
        sw.put("updated", 1797803003.49);
        status.put("753e", sw);
        final Map<String, Object> slot = entry("queued", "Waiting.For.A.Slot", "video",
                "waiting: 2 ahead of it", 1797802900.0);
        slot.put("position", 3);
        slot.put("progress", 0.12);
        slot.put("done", 120);
        slot.put("size", 1000);
        status.put("slot", slot);
        final Map<String, Object> pl = entry("downloading", "Piano EP", "song",
                "adding it to Home Media…", 1797802990.0);
        pl.put("progress", 1.0);
        status.put("pl", pl);
        final Map<String, Object> find = entry("downloading", "New.One", "video",
                "finding the files…", 1797803000.0);
        find.put("peers", 4);
        find.put("seeders", 2);
        status.put("find", find);
        final Map<String, Object> yt = entry("downloading", "A YouTube video", "video",
                "starting…", 1797803001.0);
        status.put("yt", yt);

        final List<SaveProgress.Entry> rows = SaveProgress.build(new ArrayList<>(), status, now,
                10);
        same("real queued", "In the laptop's queue: next in line", find(rows, "39f1").line);
        near("real queued → a moving bar", -1, find(rows, "39f1").fraction);
        same("real downloading", "Downloading on the laptop: 55% · 9.4 GB of 16.9 GB · "
                + "3.3 MB/s · about 37 min left · 12 seeders", find(rows, "af3d").line);
        near("real downloading bar", 0.5598, find(rows, "af3d").fraction);
        same("stalled", "Downloading on the laptop: 3.4% · 232 MB of 6.8 GB · no one is sharing "
                + "it right now", find(rows, "753e").line);
        same("waiting for a slot, partly there", "In the laptop's queue: number 3 in line (12% "
                + "downloaded)", find(rows, "slot").line);
        near("waiting for a slot keeps its bar", 0.12, find(rows, "slot").fraction);
        same("playlist being added", "Downloading on the laptop: 100% · adding it to Home "
                + "Media…", find(rows, "pl").line);
        same("finding the files with seeders", "Downloading on the laptop: finding the files… · "
                + "2 seeders", find(rows, "find").line);
        same("starting (old-style)", "Downloading on the laptop: starting…",
                find(rows, "yt").line);
        same("order: downloading by when, then the queue by place",
                "af3d 753e pl find yt 39f1 slot", ids(rows));
    }

    private static String ids(final List<SaveProgress.Entry> rows) {
        final StringBuilder sb = new StringBuilder();
        for (final SaveProgress.Entry e : rows) {
            sb.append(e.id).append(' ');
        }
        return sb.toString().trim();
    }

    /** Stop and delete: on the phone, on its way, answered, refused; and hidden rows. */
    private static void stopAndDelete() {
        final long now = 2_000_000_000L;
        final Map<String, Object> status = new LinkedHashMap<>();
        final Map<String, Object> dl = entry("downloading", "DogCart1947", "video",
                "0% of 15 MB", (double) now - 300);
        dl.put("size", 15_000_000);
        dl.put("done", 0);
        dl.put("seeders", 0);
        status.put("dl", dl);
        final Map<String, Object> dl2 = entry("downloading", "Moving", "video", "20% of 5 GB",
                (double) now - 300);
        dl2.put("progress", 0.2);
        dl2.put("size", 5_000_000_000L);
        dl2.put("done", 1_000_000_000L);
        dl2.put("speed", 2_800_000);
        dl2.put("seeders", 0);
        dl2.put("peers", 6);
        status.put("dl2", dl2);
        status.put("done", entry("done", "Old.Film", "video", "In Home Media → Saved videos.",
                (double) now - 4000));
        status.put("gone", entry("deleted", "Gone.Film", "video", "Deleted from Home Media.",
                (double) now - 5000));
        status.put("halt", entry("stopped", "Halted", "video",
                "Stopped; what it had downloaded is deleted.", (double) now - 6000));
        final Map<String, Object> refused = entry("done", "Kept.Film", "video",
                "In Home Media → Saved videos.", (double) now - 7000);
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("id", "c-refused");
        answer.put("action", "delete");
        answer.put("ok", false);
        answer.put("message", "Its files aren't in a Home Media folder.");
        refused.put("command", answer);
        status.put("refused", refused);
        final Map<String, Object> answered = entry("stopped", "Was.Downloading", "video",
                "Stopped; what it had downloaded is deleted.", (double) now - 100);
        final Map<String, Object> ok = new LinkedHashMap<>();
        ok.put("id", "c-ok");
        ok.put("ok", true);
        answered.put("command", ok);
        status.put("answered", answered);
        status.put("hiddenDone", entry("done", "Hidden", "video", "", (double) now - 8000));
        status.put("hiddenBusy", entry("downloading", "Busy", "video", "5% of 1 GB",
                (double) now - 8000));

        final List<SaveProgress.Sent> sent = new ArrayList<>();
        sent.add(new SaveProgress.Sent("fresh", "Fresh", "video", now - 20, false, false));
        final List<SaveProgress.Command> commands = new ArrayList<>();
        commands.add(new SaveProgress.Command("c1", "stop", "dl", now - 5, false));
        commands.add(new SaveProgress.Command("c2", "delete", "done", now - 500, false));
        commands.add(new SaveProgress.Command("c3", "stop", "fresh", now - 3, true));
        commands.add(new SaveProgress.Command("c-refused", "delete", "refused", now - 60,
                false));
        commands.add(new SaveProgress.Command("c-ok", "stop", "answered", now - 50, false));
        final java.util.Set<String> hidden = new java.util.HashSet<>();
        hidden.add("hiddenDone");
        hidden.add("hiddenBusy");
        hidden.add("gone");

        final List<SaveProgress.Entry> rows = SaveProgress.build(sent, status, now, 20, false,
                commands, hidden);
        final SaveProgress.Entry stopping = find(rows, "dl");
        same("stopping", "Stopping it on the laptop…", stopping.line);
        same("stopping keeps its phase", SaveProgress.Phase.DOWNLOADING, stopping.phase);
        same("stopping is pending", "stop", stopping.pending);
        near("stopping → a moving bar", -1, stopping.fraction);
        same("busy while stopping", true, stopping.busy());
        final SaveProgress.Entry deleting = find(rows, "done");
        same("no answer for 8 min", "Asked the laptop 8 min ago to delete it; no answer yet. "
                + "Is it on? (Its Home Media software may need an update.) Tap to ask again.",
                deleting.line);
        same("no answer: may ask again", true, deleting.late);
        same("stopping is not late yet", false, stopping.late);
        same("a saved one being deleted shows a bar", true, deleting.busy());
        same("…but isn't on its way", false, deleting.active());
        same("stop waiting on the phone", "Stopping it: waits on this phone until your server "
                + "can be reached.", find(rows, "fresh").line);
        same("refused", "Couldn't delete it: Its files aren't in a Home Media folder.",
                find(rows, "refused").line);
        same("refused: nothing pending", "", find(rows, "refused").pending);
        same("answered: the laptop's word", "■ Stopped; what it had downloaded is deleted.",
                find(rows, "answered").line);
        same("answered: nothing pending", "", find(rows, "answered").pending);
        same("stopped", SaveProgress.Phase.STOPPED, find(rows, "halt").phase);
        same("stopped line", "■ Stopped; what it had downloaded is deleted.",
                find(rows, "halt").line);
        same("hidden finished row", null, findOrNull(rows, "hiddenDone"));
        same("hidden deleted row", null, findOrNull(rows, "gone"));
        same("a hidden row that is busy still shows", "hiddenBusy",
                find(rows, "hiddenBusy").id);
        same("no full copy, but parts come in", "Downloading on the laptop: 20% · 1.0 GB of "
                + "5.0 GB · 2.8 MB/s · 6 peers", find(rows, "dl2").line);

        // without a command: a deleted entry, and the phase words
        final Map<String, Object> one = new LinkedHashMap<>();
        one.put("d", entry("deleted", "D", "video", "", (double) now));
        same("deleted with no message", "🗑 Deleted from Home Media.",
                SaveProgress.build(new ArrayList<>(), one, now, 5).get(0).line);
        same("phase cancelled", SaveProgress.Phase.STOPPED, SaveProgress.phase("cancelled"));
        same("phase removed", SaveProgress.Phase.DELETED, SaveProgress.phase("removed"));

        // a playlist is marked, for "Delete the playlist"
        final Map<String, Object> pl = new LinkedHashMap<>();
        final Map<String, Object> p1 = entry("done", "Piano EP", "song",
                "3 songs — Home Media › Playlists", (double) now);
        p1.put("playlist", true);
        pl.put("p", p1);
        same("playlist flag", true, SaveProgress.build(new ArrayList<>(), pl, now, 5).get(0)
                .playlist);
    }

    /** The laptop answers ok, but the entry says the stop or delete didn't take. */
    private static void didNotTake() {
        final long now = 2_000_000_000L;
        final Map<String, Object> status = new LinkedHashMap<>();
        final Map<String, Object> still = entry("downloading", "Still.Going", "video",
                "33% of 6.8 GB", (double) now - 9000);
        still.put("command", answer("c1", true));
        status.put("still", still);
        final Map<String, Object> back = entry("queued", "Back.In.Line", "video",
                "next in line", (double) now - 500);
        back.put("position", 1);
        back.put("command", answer("c2", true));
        status.put("back", back);
        final Map<String, Object> listed = entry("done", "Still.Listed", "video",
                "In Home Media → Saved videos.", (double) now - 800);
        listed.put("command", answer("c3", true));
        status.put("listed", listed);
        final Map<String, Object> fine = entry("stopped", "Fine", "video",
                "Stopped; what it had downloaded is deleted.", (double) now - 700);
        fine.put("command", answer("c4", true));
        status.put("fine", fine);
        final Map<String, Object> shared = entry("done", "Shared", "video",
                "Saved; it is no longer shared back.", (double) now - 600);
        shared.put("command", answer("c5", true));
        status.put("shared", shared);
        final List<SaveProgress.Command> commands = new ArrayList<>();
        commands.add(new SaveProgress.Command("c1", "stop", "still", now - 60, false));
        commands.add(new SaveProgress.Command("c2", "stop", "back", now - 60, false));
        commands.add(new SaveProgress.Command("c3", "delete", "listed", now - 60, false));
        commands.add(new SaveProgress.Command("c4", "stop", "fine", now - 60, false));
        commands.add(new SaveProgress.Command("c5", "stop", "shared", now - 60, false));
        final List<SaveProgress.Entry> rows = SaveProgress.build(new ArrayList<>(), status, now,
                20, false, commands, new java.util.HashSet<>());
        same("said stopped, still going", "The laptop said it stopped this, but it is still "
                + "going. Tap to stop it again.", find(rows, "still").line);
        same("…and may be stopped again", "", find(rows, "still").pending);
        same("said stopped, back in the queue", "The laptop said it stopped this, but it is "
                + "still in its queue. Tap to stop it again.", find(rows, "back").line);
        same("said deleted, still saved", "The laptop said it deleted this, but it still lists "
                + "it as saved. Tap to try again.", find(rows, "listed").line);
        same("stopped as said", "■ Stopped; what it had downloaded is deleted.",
                find(rows, "fine").line);
        same("a finished one no longer shared back", "✓ Saved; it is no longer shared back.",
                find(rows, "shared").line);
    }

    private static Map<String, Object> answer(final String id, final boolean ok) {
        final Map<String, Object> a = new LinkedHashMap<>();
        a.put("id", id);
        a.put("ok", ok);
        return a;
    }

    /**
     * Moves: one video already in the library (a row of its own, answered in "moves"), and a
     * whole save (answered on its entry, like a stop).
     */
    private static void moves() {
        final long now = 2_000_000_000L;
        final Map<String, Object> status = new LinkedHashMap<>();
        status.put("veg", entry("done", "VeggieTales [1993-2016] Collection", "video",
                "In Home Media → Saved videos.", (double) now - 9000));
        final Map<String, Object> moved = entry("done", "Star Wars I-VI", "movie",
                "In Home Media → Movies.", (double) now - 8000);
        final Map<String, Object> ok = new LinkedHashMap<>();
        ok.put("id", "m-save-ok");
        ok.put("ok", true);
        ok.put("message", "Moved 6 videos to Home Media → Movies.");
        moved.put("command", ok);
        status.put("sw", moved);
        final Map<String, Object> cant = entry("done", "Greek course", "video",
                "In Home Media → Saved videos.", (double) now - 7000);
        final Map<String, Object> no = new LinkedHashMap<>();
        no.put("id", "m-save-no");
        no.put("ok", false);
        no.put("message", "It came from Proton Drive, which would bring it back.");
        cant.put("command", no);
        status.put("greek", cant);
        status.put("busy", entry("downloading", "Still.Coming", "video", "5% of 1 GB",
                (double) now - 60));
        status.put("slow", entry("done", "Slow.Save", "video", "", (double) now - 6000));

        final List<SaveProgress.Command> commands = new ArrayList<>();
        // whole saves
        commands.add(new SaveProgress.Command("m-save", "move", "veg", now - 5, false, "",
                "movie", ""));
        commands.add(new SaveProgress.Command("m-save-ok", "move", "sw", now - 400, false, "",
                "movie", ""));
        commands.add(new SaveProgress.Command("m-save-no", "move", "greek", now - 300, false,
                "", "movie", ""));
        commands.add(new SaveProgress.Command("m-busy", "move", "busy", now - 5, false, "",
                "movie", ""));
        commands.add(new SaveProgress.Command("m-slow", "move", "slow", now - 600, false, "",
                "show", ""));
        // single videos
        commands.add(new SaveProgress.Command("m1", "move", "", now - 10, false, "item1",
                "movie", "Jonah A VeggieTales Movie"));
        commands.add(new SaveProgress.Command("m2", "move", "", now - 90, false, "item2",
                "movie", "1999 - Larry-Boy and the Rumor Weed"));
        commands.add(new SaveProgress.Command("m3", "move", "", now - 80, false, "item3",
                "show", "Lecture 4"));
        commands.add(new SaveProgress.Command("m4", "move", "", now - 3, true, "item4",
                "video", "Home film"));
        commands.add(new SaveProgress.Command("m5", "move", "", now - 500, false, "item5",
                "movie", "No Answer"));
        commands.add(new SaveProgress.Command("m6", "move", "", now - 100, false, "item6",
                "movie", "Hidden Done"));
        commands.add(new SaveProgress.Command("m7", "move", "", now - 3 * 24 * 3600, false,
                "item7", "movie", "Long Ago"));
        commands.add(new SaveProgress.Command("m8", "move", "", now - 21 * 3600, false,
                "item8", "movie", "Yesterday"));
        // asked twice (Ask again): the earlier one gives way
        commands.add(new SaveProgress.Command("m9a", "move", "", now - 400, false, "item9",
                "movie", "Asked Twice"));
        commands.add(new SaveProgress.Command("m9b", "move", "", now - 4, false, "item9",
                "movie", "Asked Twice"));
        final Map<String, Object> answers = new LinkedHashMap<>();
        final Map<String, Object> a2 = new LinkedHashMap<>();
        a2.put("id", "m2");
        a2.put("item", "item2");
        a2.put("ok", true);
        a2.put("to", "movie");
        a2.put("message", "Moved to Home Media → Movies as Larry-Boy and the Rumor Weed (1999).");
        answers.put("m2", a2);
        final Map<String, Object> a3 = new LinkedHashMap<>();
        a3.put("id", "m3");
        a3.put("ok", false);
        a3.put("message", "The Greek course's videos stay in their course.");
        answers.put("m3", a3);
        final Map<String, Object> a6 = new LinkedHashMap<>();
        a6.put("id", "m6");
        a6.put("ok", true);
        answers.put("m6", a6);
        final java.util.Set<String> hidden = new java.util.HashSet<>();
        hidden.add("m6");
        hidden.add("m1");                    // a move still on its way can't be hidden

        final List<SaveProgress.Entry> rows = SaveProgress.build(new ArrayList<>(), status, now,
                20, false, commands, hidden, answers);

        final SaveProgress.Entry whole = find(rows, "veg");
        same("a save being moved", "The laptop is moving it to Home Media → Movies…",
                whole.line);
        same("…is pending", "move", whole.pending);
        same("…shows a bar", true, whole.busy());
        same("…is no move row (it is the save)", false, whole.move);
        final SaveProgress.Entry wholeDone = find(rows, "sw");
        same("a save moved: the laptop's sentence", "✓ Moved 6 videos to Home Media → Movies.",
                wholeDone.line);
        same("…and where it is now", "Home Media › Movies", wholeDone.where);
        same("…nothing pending", "", wholeDone.pending);
        same("a save the laptop won't move",
                "Couldn't move it: It came from Proton Drive, which would bring it back.",
                find(rows, "greek").line);
        same("what is still downloading isn't moved",
                "Downloading on the laptop: 5% of 1 GB", find(rows, "busy").line);
        final SaveProgress.Entry slow = find(rows, "slow");
        same("a save's move without an answer", true, slow.late);
        same("…says so", "Asked the laptop 10 min ago to move it; no answer yet. Is it on? "
                + "(Its Home Media software may need an update.) Tap to ask again.", slow.line);

        final SaveProgress.Entry asked = find(rows, "m1");
        same("one video: asked", "The laptop is moving it to Home Media → Movies…", asked.line);
        same("…its own row", true, asked.move);
        same("…named as the video", "Jonah A VeggieTales Movie", asked.title);
        same("…where it goes", "Home Media › Movies", asked.where);
        same("…sent", SaveProgress.Phase.SENT, asked.phase);
        same("…pending", "move", asked.pending);
        final SaveProgress.Entry done = find(rows, "m2");
        same("one video: moved", "✓ Moved to Home Media → Movies as Larry-Boy and the Rumor "
                + "Weed (1999).", done.line);
        same("…done", SaveProgress.Phase.DONE, done.phase);
        same("…nothing pending", "", done.pending);
        same("…no bar", false, done.busy());
        final SaveProgress.Entry refused = find(rows, "m3");
        same("one video: refused", "✗ The Greek course's videos stay in their course.",
                refused.line);
        same("…failed", SaveProgress.Phase.FAILED, refused.phase);
        same("…to Shows", "Home Media › Shows", refused.where);
        final SaveProgress.Entry here = find(rows, "m4");
        same("one video: still on the phone", SaveProgress.Phase.ON_PHONE, here.phase);
        same("…to Saved videos", "Home Media › Saved videos", here.where);
        final SaveProgress.Entry late = find(rows, "m5");
        same("one video: no answer", true, late.late);
        same("…says so", "Asked the laptop 8 min ago to move it; no answer yet. Is it on? (Its "
                + "Home Media software may need an update.) Tap to ask again.", late.line);
        same("a finished move taken off the list stays off", null, findOrNull(rows, "m6"));
        same("an old unanswered move is dropped", null, findOrNull(rows, "m7"));
        same("…also once the laptop would have forgotten its answer", null,
                findOrNull(rows, "m8"));
        same("asked again: the earlier one gives way", null, findOrNull(rows, "m9a"));
        same("…to the new one", "The laptop is moving it to Home Media → Movies…",
                find(rows, "m9b").line);

        // answers unread (server out of reach): asked ones say so, answered ones aren't lost
        final List<SaveProgress.Entry> blind = SaveProgress.build(new ArrayList<>(), null, now,
                20, false, commands, hidden, null);
        same("out of reach: says so", "Asked. Can't reach your home media server right now to "
                + "see how it went.", find(blind, "m1").line);
        same("out of reach: yesterday's stays until the laptop can be asked",
                SaveProgress.Phase.SENT, find(blind, "m8").phase);
        same("out of reach: a very old one is dropped all the same", null,
                findOrNull(blind, "m7"));
        // the first look, before anything was read
        final List<SaveProgress.Entry> first = SaveProgress.build(new ArrayList<>(), null, now,
                20, true, commands, hidden, null);
        same("first look", "Asked. Looking for the laptop's answer…", find(first, "m1").line);
        same("first look, on the phone", "Asking the laptop to move it…", find(first, "m4").line);
        // without the moves list (an older call) a save's move still shows
        same("older call", "The laptop is moving it to Home Media → Movies…",
                find(SaveProgress.build(new ArrayList<>(), status, now, 20, false, commands,
                        hidden), "veg").line);
    }

    private static void checking() {
        final long now = 2_000_000_000L;
        final List<SaveProgress.Sent> sent = new ArrayList<>();
        sent.add(new SaveProgress.Sent("p", "P", "video", now - 1, false, true));
        sent.add(new SaveProgress.Sent("s", "S", "video", now - 900, false, false));
        final List<SaveProgress.Entry> rows = SaveProgress.build(sent, null, now, 10, true);
        same("first look: sending", "Sending it to your home media server…",
                find(rows, "p").line);
        near("sending → a moving bar", -1, find(rows, "p").fraction);
        same("first look: asking", "Sent. Asking the laptop how it is going…",
                find(rows, "s").line);
    }

    private static void formats() {
        same("bytes GB", "16.9 GB", SaveProgress.bytes(16_880_000_000L));
        same("bytes MB", "850 MB", SaveProgress.bytes(850_000_000L));
        same("bytes kB", "12 kB", SaveProgress.bytes(12_345));
        same("duration s", "45 s", SaveProgress.duration(45));
        same("duration min", "9 min", SaveProgress.duration(540));
        same("duration h", "2 h 5 min", SaveProgress.duration(7500));
        same("percent", "33%", SaveProgress.percent(0.3399));
        same("small percent", "1.5%", SaveProgress.percent(0.0147));
        same("phase seeding = saved", SaveProgress.Phase.DONE, SaveProgress.phase("seeding"));
        same("phase unknown = busy", SaveProgress.Phase.DOWNLOADING,
                SaveProgress.phase("fetching"));
    }

    private static Map<String, Object> entry(final String state, final String title,
                                             final String kind, final String message,
                                             final double at) {
        final Map<String, Object> m = new LinkedHashMap<>();
        m.put("state", state);
        m.put("title", title);
        m.put("kind", kind);
        m.put("message", message);
        m.put("at", at);
        return m;
    }

    private static Map<String, Object> place(final Map<String, Object> m, final int position) {
        m.put("position", position);
        return m;
    }

    private static SaveProgress.Entry find(final List<SaveProgress.Entry> rows, final String id) {
        final SaveProgress.Entry e = findOrNull(rows, id);
        if (e == null) {
            throw new AssertionError("no row " + id);
        }
        return e;
    }

    private static SaveProgress.Entry findOrNull(final List<SaveProgress.Entry> rows,
                                                 final String id) {
        for (final SaveProgress.Entry e : rows) {
            if (e.id.equals(id)) {
                return e;
            }
        }
        return null;
    }

    private static void same(final String what, final Object want, final Object got) {
        checks++;
        if (want == null ? got != null : !want.equals(got)) {
            failures++;
            System.out.println("FAIL " + what + "\n  want: " + want + "\n  got:  " + got);
        }
    }

    private static void near(final String what, final double want, final double got) {
        checks++;
        if (Math.abs(want - got) > 1e-6) {
            failures++;
            System.out.println("FAIL " + what + ": want " + want + ", got " + got);
        }
    }
}
