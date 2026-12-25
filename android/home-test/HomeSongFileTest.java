package org.schabi.newpipe.extractor.services.home;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A song's file as the phone's player gets it (HomeSongFile): the same sound, in the order that
 * starts soonest, without the cover, also over a connection that breaks off.
 * Run: bash android/home-test/run.sh
 */
public final class HomeSongFileTest {
    private static final int HEAD = HomeSongFile.HEAD;
    private static final ExecutorService POOL = Executors.newCachedThreadPool(r -> {
        final Thread t = new Thread(r);
        t.setDaemon(true);
        return t;
    });
    private static int failed;
    private static int passed;

    private HomeSongFileTest() {
    }

    public static void main(final String[] args) throws Exception {
        final byte[] sound = noise(1_400_000, 1);
        final byte[] cover = noise(95_000, 2);

        // A song saved from YouTube: the index at the end, the cover last in it
        final byte[] tags = join(tag("©nam", "Song"), tag("©ART", "Someone"));
        final byte[] saved = join(FTYP, box("mdat", sound), moov(21_000, join(tags, covr(cover))));
        final int savedIndex = FTYP.length + 8 + sound.length;
        Server s = new Server(saved, 20);
        s.holdsUntil = 2;
        byte[] got = play(s, 0, savedIndex, 40);
        check("saved from YouTube: the sound is the same", same(got, saved, 0, savedIndex));
        check("… and so is what the player needs of the index, with title and artist",
                same(got, saved, savedIndex, find(saved, "covr", savedIndex) - 4));
        check("… the cover is an empty box", sound(got, find(got, "free", savedIndex) - 4));
        check("… every box ends where the one around it does", whole(got));
        check("… asked for: the beginning, the index, the rest, once each (" + s + ")",
                s.asked.size() == 3 && s.asked.get(0).equals("0-" + (HEAD - 1))
                        && s.asked.get(1).startsWith(savedIndex + "-")
                        && s.asked.get(2).equals(HEAD + "-" + (savedIndex - 1)));
        check("… the cover stays on the server", s.sent < saved.length - 70_000);
        check("… the index comes along with the beginning", !s.late);
        check("… the rest when both are here (" + s.onTheWay + ")",
                s.onTheWay.equals(List.of(0, 1, 0)));

        // … before the player reads anything
        s = new Server(saved, 20);
        HomeSongFile file = new HomeSongFile(s, POOL, HEAD).begin();
        Thread.sleep(300);
        check("all three are asked for without the player", s.asked.size() == 3);
        file.close();
        check("… and given up when it goes away", s.isLeft() && s.closed);

        // Something comes after the cover, or there is none
        final byte[] after = join(FTYP, box("mdat", sound),
                moov(21_000, join(tags, covr(cover), tag("----", "iTunSMPB"))));
        got = play(new Server(after, 5), 0, savedIndex, 40);
        check("a tag after the cover: the index still holds together", whole(got)
                && same(got, after, 0, find(after, "covr", savedIndex) - 4));
        final byte[] bare = join(FTYP, box("mdat", sound), moov(21_000, tags));
        got = play(new Server(bare, 5), 0, savedIndex, 40);
        check("no cover: nothing is changed", Arrays.equals(got, bare));
        final byte[] odd = join(FTYP, box("mdat", sound), box("moov", join(box("trak",
                noise(21_000, 3)), box("udta", join(box("meta", join(new byte[4], box("ilst",
                join(tags, covr(cover))))), box("name", cover))))));
        got = play(new Server(odd, 5), 0, savedIndex, 40);
        check("more after the tags: the index still holds together", whole(got)
                && same(got, odd, 0, savedIndex + 8 + 21_008));
        final byte[] long_ = join(FTYP, box("mdat", sound), moov(90_000, join(tags, covr(cover))));
        s = new Server(long_, 5);
        got = play(s, 0, savedIndex, 40);
        check("a longer index than thought: asked for more of it (" + s + ")", whole(got)
                && same(got, long_, 0, savedIndex + 8 + 90_008) && s.asked.size() > 3
                && s.sent < long_.length - 70_000);
        final byte[] huge = join(FTYP, box("mdat", sound), moov(5_000_000, tags));
        got = play(new Server(huge, 5), 0, savedIndex, 40);
        check("an audiobook's huge index is read like the rest", Arrays.equals(got, huge));

        // The index comes first
        final byte[] first = join(FTYP, moov(21_000, join(tags, covr(cover))), box("mdat", sound));
        s = new Server(first, 5);
        got = play(s, 0);
        final int covered = find(first, "covr", 0) - 4 + 24 + cover.length;
        check("index first: the same but for the cover, which stays on the server (" + s + ")",
                same(got, first, 0, HEAD) && same(got, first, covered, first.length)
                        && whole(got) && s.asked.get(1).equals(covered + "-" + (first.length - 1)));
        final byte[] small = join(FTYP, moov(21_000, join(tags, covr(noise(5_000, 4)))),
                box("mdat", sound));
        s = new Server(small, 20);
        s.holdsUntil = 2;
        got = play(s, 0);
        check("… a small cover: nothing is changed, and the rest comes along with the beginning",
                Arrays.equals(got, small) && !s.late);

        // MP3 and FLAC, whose covers come first, and anything else
        final byte[] mp3 = join(id3(join(frame("TIT2", new byte[]{0, 'S'}), frame("APIC", cover))),
                sound);
        s = new Server(mp3, 20);
        s.holdsUntil = 2;
        got = play(s, 0);
        final int tagged = mp3.length - sound.length;
        check("an MP3 with a cover: the sound is the same, the cover stays on the server (" + s
                + ")", same(got, mp3, 0, HEAD)
                && same(got, mp3, tagged, mp3.length) && !s.late
                && s.asked.get(1).equals(tagged + "-" + (mp3.length - 1)));
        final byte[] flac = join("fLaC".getBytes(StandardCharsets.ISO_8859_1), block(0, 34, false),
                block(4, 200, false), block(6, 90_000, false), block(1, 500, true), sound);
        s = new Server(flac, 5);
        got = play(s, 0);
        final int pictured = 4 + 38 + 204 + 90_004;
        check("a FLAC with a cover (" + s + ")", same(got, flac, 0, HEAD)
                && same(got, flac, pictured, flac.length)
                && s.asked.get(1).equals(pictured + "-" + (flac.length - 1)));
        for (final byte[] plain : List.of(join("OggS".getBytes(StandardCharsets.ISO_8859_1), sound),
                Arrays.copyOf(sound, HEAD), Arrays.copyOf(sound, 700), Arrays.copyOf(saved, 9),
                join(id3(frame("TIT2", new byte[]{0, 'S'})), sound))) {
            s = new Server(plain, 5);
            got = play(s, 0);
            check(plain.length + " bytes of something else: as they are (" + s + ")",
                    Arrays.equals(got, plain) && s.asked.size() <= 2);
        }

        // The player goes elsewhere
        got = new byte[saved.length];
        s = new Server(saved, 5);
        file = new HomeSongFile(s, POOL, HEAD).begin();
        read(file, got, 0, 100);
        read(file, got, savedIndex, saved.length);
        read(file, got, 700_000, 900_000);
        check("a jump: the rest that isn't read any more is given up", s.isLeft());
        read(file, got, 0, savedIndex);
        check("reading in any order", same(got, saved, 0, savedIndex) && whole(got));
        file.close();
        check("… leaves nothing open", s.isLeft());

        // Connections that break off, here or there
        for (final int every : new int[]{100_000, 30_000, 9_000}) {
            s = new Server(saved, 2);
            s.breaksAfter = every;
            got = play(s, 0, savedIndex, 40);
            check("the connection breaks after each " + every + " bytes: nothing is missing, or"
                    + " sent twice (" + s.asked.size() + " times)", same(got, saved, 0, savedIndex)
                    && whole(got) && s.sent < saved.length - 60_000);
        }
        s = new Server(saved, 2);
        s.refuses = 2;
        got = play(s, 0, savedIndex, 40);
        check("the server refuses twice, then answers", same(got, saved, 0, savedIndex));
        s = new Server(saved, 2);
        s.refuses = Integer.MAX_VALUE;
        file = new HomeSongFile(s, POOL, HEAD).begin();
        check("it refuses for good: that is said, after three times",
                "no".equals(message(file)) && file.isOver() && s.asked.size() == 3);

        // Another file in its place
        s = new Server(saved, 2);
        file = new HomeSongFile(s, POOL, HEAD).begin();
        read(file, new byte[saved.length], 0, 100);
        s.file = bare;
        String why = "";
        try {
            final HomeSongFile.Part part = new HomeSongFile.Part(s, 60_000, 90_000, saved.length);
            part.read(new byte[100], 0, 100);
        } catch (final HomeSongFile.Changed e) {
            why = e.getMessage();
        }
        check("another file in its place is noticed", why.contains(bare.length + " bytes now"));
        file.close();

        // The player is gone, or stops waiting
        s = new Server(saved, 3_000);
        final HomeSongFile slow = new HomeSongFile(s, POOL, HEAD).begin();
        final String[] said = new String[2];
        final Thread waits = new Thread(() -> {
            said[0] = message(slow);
            said[1] = String.valueOf(Thread.currentThread().isInterrupted());
        });
        waits.start();
        Thread.sleep(100);
        waits.interrupt();
        waits.join(1_000);
        check("a player that is interrupted stops waiting, and stays interrupted",
                "not wanted any more".equals(said[0]) && "true".equals(said[1]));
        final Thread waitsToo = new Thread(() -> said[0] = message(slow));
        waitsToo.start();
        Thread.sleep(100);
        final long now = System.nanoTime();
        slow.close();
        waitsToo.join(1_000);
        check("closed: nobody waits any longer", !waitsToo.isAlive()
                && System.nanoTime() - now < 500_000_000L && slow.isOver());
        check("… and nothing is left open", s.isLeft());

        System.out.println("A song's file: " + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The player
    //////////////////////////////////////////////////////////////////////////*/

    /** As ExoPlayer reads it: a little of each place first, then on from the first to the end. */
    private static byte[] play(final Server server, final int... places) throws IOException {
        final HomeSongFile file = new HomeSongFile(server, POOL, HEAD).begin();
        final byte[] out = new byte[(int) file.size()];
        for (int i = 0; i < places.length; i++) {
            final boolean last = i == places.length - 1;
            final int index = places.length > 1 ? places[1] : out.length;
            final int to = last ? index : i == 0 ? Math.min(64, out.length) : out.length;
            read(file, out, places[i], to);
        }
        if (file.isOver()) {
            throw new IllegalStateException("something went wrong on the side: " + server);
        }
        file.close();
        if (!server.isLeft()) {
            throw new IllegalStateException(server.open.size() + " answers left open: " + server);
        }
        return out;
    }

    private static void read(final HomeSongFile file, final byte[] out, final int from,
                             final int to) throws IOException {
        final byte[] b = new byte[10_000];
        HomeSongFile.Part rest = null;
        int at = from;
        while (at < to) {
            int n = rest != null ? 0 : file.read(at, b, 7, Math.min(b.length - 7, to - at));
            if (n == 0) {
                rest = rest == null ? file.rest(at) : rest;
                n = rest.read(b, 7, Math.min(b.length - 7, to - at));
                if (n < 0) {
                    rest.close();
                    rest = null;
                    if (at != file.restEnds()) {
                        throw new IOException("the rest ends at " + at);
                    }
                    continue;
                }
            }
            System.arraycopy(b, 7, out, at, n);
            at += n;
        }
        if (rest != null) {
            rest.close();
        }
    }

    private static String message(final HomeSongFile file) {
        try {
            return "read " + file.read(0, new byte[10], 0, 10);
        } catch (final IOException e) {
            return e.getMessage();
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The server
    //////////////////////////////////////////////////////////////////////////*/

    private static final class Server implements HomeSongFile.Server {
        private final long trip;
        private final List<String> asked = new ArrayList<>();
        /** How many answers were on their way when each was asked for. */
        private final List<Integer> onTheWay = new ArrayList<>();
        private final Set<Object> open = ConcurrentHashMap.newKeySet();
        private volatile byte[] file;
        private volatile int breaksAfter = Integer.MAX_VALUE;
        private volatile int refuses;
        /** Of its first answer there is only the beginning, until it was asked that many times. */
        private volatile int holdsUntil;
        private volatile boolean late;
        private volatile boolean closed;
        private long sent;

        /** @param trip milliseconds, there and back */
        Server(final byte[] file, final long trip) {
            this.file = file;
            this.trip = trip;
        }

        @Override
        public HomeSongFile.Answer open(final long from, final long to) throws IOException {
            final byte[] all = file;
            synchronized (this) {
                asked.add(from + "-" + to);
                onTheWay.add(open.size());
            }
            sleep(trip);
            synchronized (this) {
                if (closed || refuses > 0) {
                    refuses--;
                    throw new IOException("no");
                }
            }
            final long end = Math.min(to + 1, all.length);
            final HomeSongFile.Answer answer = new HomeSongFile.Answer() {
                private long at = from;

                @Override
                public long size() {
                    return all.length;
                }

                @Override
                public int read(final byte[] b, final int off, final int len) throws IOException {
                    if (closed || !open.contains(this) || at - from >= breaksAfter) {
                        throw new IOException("broken off");
                    }
                    if (at >= end) {
                        return -1;
                    }
                    for (int i = 0; from == 0 && at > 0 && times() < holdsUntil && !late; i++) {
                        sleep(5);
                        late = i > 400;
                    }
                    final int n = (int) Math.min(Math.min(len, 1_400), end - at);
                    System.arraycopy(all, (int) at, b, off, n);
                    at += n;
                    synchronized (Server.this) {
                        sent += n;
                    }
                    return n;
                }

                @Override
                public void close() {
                    open.remove(this);
                }
            };
            open.add(answer);
            return answer;
        }

        private void sleep(final long ms) throws IOException {
            for (long left = ms; left > 0 && !closed; left -= 5) {
                try {
                    Thread.sleep(Math.min(5, left));
                } catch (final InterruptedException e) {
                    throw new IOException(e);
                }
            }
        }

        private synchronized int times() {
            return asked.size();
        }

        /** Whether nothing is on its way any more, in a moment. */
        boolean isLeft() {
            for (int i = 0; i < 100 && !open.isEmpty(); i++) {
                try {
                    Thread.sleep(5);
                } catch (final InterruptedException e) {
                    return false;
                }
            }
            return open.isEmpty();
        }

        @Override
        public void close() {
            closed = true;
        }

        @Override
        public synchronized String toString() {
            return String.join(", ", asked);
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Files
    //////////////////////////////////////////////////////////////////////////*/

    private static final byte[] FTYP = box("ftyp", "M4A 0000M4A mp42isom".getBytes(
            StandardCharsets.ISO_8859_1));

    private static byte[] noise(final int length, final int seed) {
        final byte[] b = new byte[length];
        new Random(seed).nextBytes(b);
        return b;
    }

    private static byte[] join(final byte[]... parts) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (final byte[] p : parts) {
            out.write(p, 0, p.length);
        }
        return out.toByteArray();
    }

    private static byte[] number(final int n) {
        return new byte[]{(byte) (n >>> 24), (byte) (n >>> 16), (byte) (n >>> 8), (byte) n};
    }

    private static byte[] box(final String type, final byte[] inside) {
        return join(number(inside.length + 8), type.getBytes(StandardCharsets.ISO_8859_1), inside);
    }

    private static byte[] tag(final String type, final String text) {
        return box(type, box("data", join(new byte[8], text.getBytes(StandardCharsets.UTF_8))));
    }

    private static byte[] covr(final byte[] picture) {
        return box("covr", box("data", join(new byte[8], picture)));
    }

    private static byte[] moov(final int table, final byte[] tags) {
        return box("moov", join(box("trak", noise(table, 3)), box("udta", box("meta",
                join(new byte[4], box("hdlr", new byte[25]), box("ilst", tags))))));
    }

    private static byte[] id3(final byte[] frames) {
        final int n = frames.length;
        return join(new byte[]{'I', 'D', '3', 3, 0, 0, (byte) (n >> 21 & 0x7f),
                (byte) (n >> 14 & 0x7f), (byte) (n >> 7 & 0x7f), (byte) (n & 0x7f)}, frames);
    }

    private static byte[] frame(final String id, final byte[] inside) {
        return join(id.getBytes(StandardCharsets.ISO_8859_1), number(inside.length), new byte[2],
                inside);
    }

    private static byte[] block(final int type, final int length, final boolean last) {
        final byte[] header = number(length);
        header[0] = (byte) (type | (last ? 0x80 : 0));
        return join(header, noise(length, type + 9));
    }

    private static int find(final byte[] b, final String type, final int from) {
        final byte[] t = type.getBytes(StandardCharsets.ISO_8859_1);
        for (int i = from; i + 4 <= b.length; i++) {
            if (Arrays.equals(b, i, i + 4, t, 0, 4)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean same(final byte[] a, final byte[] b, final int from, final int to) {
        return a.length == b.length && from >= 0 && Arrays.equals(a, from, to, b, from, to);
    }

    /** Whether there is nothing but zeros in the box that begins there, which is the last. */
    private static boolean sound(final byte[] b, final int box) {
        for (int i = box + 8; i < b.length; i++) {
            if (b[i] != 0) {
                return false;
            }
        }
        return box > 0 && size(b, box) == b.length - box;
    }

    private static int size(final byte[] b, final int at) {
        return (b[at] & 0xff) << 24 | (b[at + 1] & 0xff) << 16 | (b[at + 2] & 0xff) << 8
                | b[at + 3] & 0xff;
    }

    /** Whether an MP4's boxes fill each other, down to the tags. */
    private static boolean whole(final byte[] b) {
        return whole(b, 0, b.length);
    }

    private static boolean whole(final byte[] b, final int from, final int to) {
        int at = from;
        while (at < to) {
            if (at + 8 > to || size(b, at) < 8 || at + size(b, at) > to) {
                return false;
            }
            final String type = new String(b, at + 4, 4, StandardCharsets.ISO_8859_1);
            if (Set.of("moov", "udta", "ilst").contains(type)
                    && !whole(b, at + 8, at + size(b, at))
                    || "meta".equals(type) && !whole(b, at + 12, at + size(b, at))) {
                return false;
            }
            at += size(b, at);
        }
        return at == to;
    }

    private static void check(final String what, final boolean right) {
        if (right) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL: " + what);
        }
    }
}
