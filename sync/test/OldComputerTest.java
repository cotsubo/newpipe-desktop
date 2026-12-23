import com.grack.nanojson.JsonObject;
import npd.sync.PhoneClient;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

/**
 * This NewPipe Sync with an older computer app: the two are never updated at the same moment. A
 * fake phone running today's phone-side code syncs with an older release's engine, which knows
 * nothing of the music player's log: subscriptions and playlists must sync as they always did,
 * nothing of the music may go either way, and nothing may fail. Then the computer is updated (the
 * new engine on the same data folder), and the music goes along at the next sync.
 *
 *   sync/test/old-peers.sh        (gets the older engine and runs this)
 */
public class OldComputerTest {
    public static void main(final String[] args) throws Exception {
        final Path oldJar = Path.of(args[0]);
        final Path newJar = Path.of(args[1]);
        final Path work = Path.of(args[2]);
        SyncTest.schema = Path.of(args[3]);
        final Path macDir = work.resolve("mac");
        Files.createDirectories(macDir);
        try (Connection c = SyncTest.newLibrary(macDir.resolve("newpipe.db"))) {
            SyncTest.seedMac(c);
        }
        final long now = System.currentTimeMillis();
        SyncTest.seedMacMusic(macDir, now);
        final String seeded = music(macDir);

        SyncTest.newLibrary(work.resolve("phone.db")).close();
        final SyncTest.Phone ph = new SyncTest.Phone(work.resolve("phone.db"), "phone-new", "New Phone");
        SyncTest.addSub(ph.sql, "PHONEONLY1", "Phone only");
        SyncTest.addPlaylist(ph.sql, "phone list", "PHVID00001", "PHVID00002");
        ph.play(now - 1_800_000, SyncTest.PHONE_SONG, "The Example Band - A Song From The Phone (Official Audio)", "example");
        ph.play(now - 1_500_000, SyncTest.PHONE_SONG_2, "The Example Band - Another Song From The Phone (Official Audio)");
        ph.music.choose("0 " + SyncTest.YT + "watch?v=" + SyncTest.PHONE_SONG, "gospel", now - 1_400_000);

        System.out.println("== an older computer app (" + oldJar.getFileName() + ")");
        Process engine = SyncTest.startEngine(oldJar, macDir, work.resolve("old-engine.err"));
        try {
            SyncTest.mac = DriverManager.getConnection("jdbc:sqlite:" + macDir.resolve("newpipe.db"));
            final JsonObject on = SyncTest.api("sync/enable", "{\"on\":true}");
            SyncTest.here = Collections.singletonList(new String[]{"127.0.0.1", String.valueOf(on.getInt("port"))});
            ph.pairing = PhoneClient.parseLink(SyncTest.api("sync/pair", "{}").getString("link"));
            final JsonObject hello = PhoneClient.call(ph.pairing, ph.dev, ph, SyncTest.here, "hello", null);
            System.out.println("   it is NewPipe Desktop " + hello.getString("version"));
            SyncTest.check(!hello.has("music"), "it says nothing of music");

            final long macSubs = SyncTest.macCount("SELECT COUNT(*) FROM subscriptions");
            final PhoneClient.Result r1 = ph.sync();
            System.out.println("   phone: " + r1.phone + "; mac: " + r1.mac);
            SyncTest.check(SyncTest.macCount("SELECT COUNT(*) FROM subscriptions") == macSubs + 1
                    && ph.count("SELECT COUNT(*) FROM subscriptions") == macSubs + 1, "subscriptions sync both ways");
            SyncTest.check(SyncTest.macItems("phone list").equals("PHVID00001,PHVID00002")
                    && SyncTest.items(ph, "watch later").equals(SyncTest.macItems("watch later")), "playlists sync both ways");
            SyncTest.check(r1.music == null, "the music player's log is not offered to it");
            SyncTest.check(music(macDir).equals(seeded), "its own music is as it was");
            SyncTest.check(ph.music.plays().size() == 2 && ph.music.choices().size() == 1 && !ph.played(SyncTest.MAC_SONG),
                    "the phone's music is as it was");
            final PhoneClient.Result r2 = ph.sync();
            SyncTest.check(!r2.phone.any() && "no changes".equals(r2.mac) && r2.music == null, "a second sync changes nothing");
            SyncTest.addSub(ph.sql, "PHONELATER", "Added later");
            SyncTest.api("unsubscribe", "{\"url\":\"" + SyncTest.YT + "channel/MAC003\"}");
            ph.sync();
            SyncTest.check(SyncTest.macCount("SELECT COUNT(*) FROM subscriptions WHERE url LIKE '%PHONELATER'") == 1
                    && ph.count("SELECT COUNT(*) FROM subscriptions WHERE url LIKE '%MAC003'") == 0, "changes on both sides sync as ever");
            SyncTest.check(music(macDir).equals(seeded) && ph.music.plays().size() == 2, "and still no music has moved");
        } finally {
            SyncTest.mac.close();
            engine.destroy();
            engine.waitFor(10, TimeUnit.SECONDS);
        }

        System.out.println("== the computer app is updated (the same library and pairing)");
        engine = SyncTest.startEngine(newJar, macDir, work.resolve("new-engine.err"));
        try {
            SyncTest.mac = DriverManager.getConnection("jdbc:sqlite:" + macDir.resolve("newpipe.db"));
            SyncTest.here = Collections.singletonList(new String[]{"127.0.0.1",
                    String.valueOf(SyncTest.api("sync", null).getInt("port"))});
            final PhoneClient.Result r = ph.sync();
            SyncTest.check(!r.phone.any() && "no changes".equals(r.mac), "the library was the same already");
            SyncTest.check(r.music != null && r.music.plays == 2 && r.music.sentPlays == 2,
                    "now the music goes: two plays each way");
            SyncTest.check(ph.played(SyncTest.MAC_SONG) && Files.readString(macDir.resolve("music/plays.jsonl"))
                    .contains(SyncTest.PHONE_SONG), "the phone has the computer's plays, and the computer the phone's");
            SyncTest.check("folk".equals(ph.music.choices().get("0 " + SyncTest.YT + "watch?v=" + SyncTest.MAC_SONG))
                    && "gospel".equals(SyncTest.macSong(SyncTest.PHONE_SONG).getObject("song").getString("chosen")),
                    "and the genre choices made before the update, both ways");
            final PhoneClient.Result again = ph.sync();
            SyncTest.check(again.music != null && !again.music.any() && again.music.sentPlays == 0, "then nothing more");
        } finally {
            SyncTest.mac.close();
            engine.destroy();
            engine.waitFor(10, TimeUnit.SECONDS);
        }
        System.out.println(SyncTest.failures == 0 ? "ALL PASSED" : SyncTest.failures + " FAILED");
        System.exit(SyncTest.failures == 0 ? 0 : 1);
    }

    /** The computer's music files, as one text. */
    private static String music(final Path macDir) throws Exception {
        final StringBuilder sb = new StringBuilder();
        for (final String name : new String[]{"plays.jsonl", "learned.json", "genres.json"}) {
            final Path f = macDir.resolve("music").resolve(name);
            sb.append(name).append('\n').append(Files.exists(f) ? Files.readString(f) : "").append('\n');
        }
        return sb.toString();
    }
}
