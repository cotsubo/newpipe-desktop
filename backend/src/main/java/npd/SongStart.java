package npd;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The file of the song that was just started, in the order a player needs it: its first seconds,
 * then its index (an M4A saved from YouTube has that at its very end), then the rest.
 *
 * <p>Players find that out by asking: for the whole file, then for its end, and what was already
 * on its way of the first answer keeps a slow connection busy for seconds. So the two parts are
 * fetched as soon as the song is known, before the player asks, and the rest in pieces that are
 * small to begin with: little is wasted when the player changes its mind.</p>
 *
 * <p>A connection that hangs or breaks off is not the player's business: it would say that the
 * song's format can't be played. What is missing is asked for again, from where it stopped.</p>
 *
 * <p>Many songs carry their cover in their index: a picture, often three quarters of it, that would
 * be loaded before the first sound. It is left out ({@link #index}).</p>
 *
 * <p>Who skips through songs waits for the last one only: what is on its way for one that was left
 * is dropped ({@link #leave}).</p>
 */
final class SongStart {
    static final int HEAD = 64 * 1024;
    private static final long LONGEST_INDEX = 4L << 20;       // (an audiobook's can be huge)
    private static final long FIRST_PIECE = 128 * 1024;
    private static final long PIECE = 1L << 20;
    /** What a song that plays has in hand before the pictures come: some 25 seconds of most. */
    static final long STORE = 384 * 1024;
    /** Without a word from the player for so long (nanoseconds), it has enough for now. */
    private static final long PAUSE = 1_000_000_000L;
    /** Players ask for the index from a little before it: at a multiple of this at the latest. */
    private static final long STEP = 32 * 1024;
    static volatile long stallMs = 6_000;                     // (less in PlayFirstTest)
    private static final int FAILURES = 3;                    // in a row, before it is given up
    private static final long AGAIN = 60_000_000_000L;        // ns; the same song until then: clicked twice
    private static final Pattern CONTENT_RANGE = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)");

    private interface Source {
        HttpResponse<InputStream> open(String range) throws Exception;
    }

    private record Part(long from, byte[] data, long size, String mime) {
        long end() {
            return from + data.length;
        }
    }

    private static final class File {
        final Ahead.Song song;
        final FutureTask<Part> head;
        final FutureTask<Part> index;
        final long begun = System.nanoTime();
        private long size = Long.MAX_VALUE;
        private long sent;                     // of its beginning, to the player
        private int waiting;                   // answers that wait for the connection
        private long waited = begun;           // the last time one did
        private final List<HttpResponse<InputStream>> coming = new ArrayList<>();    // of head and index
        private boolean left;                  // something else was started since

        File(final Ahead.Song song) {
            this.song = song;
            this.head = new FutureTask<>(() -> part(this::early, 0, HEAD - 1));
            this.index = new FutureTask<>(() -> {
                final Part h = head.get();
                final long at = indexAt(h.data(), h.size());
                return at < h.data().length || h.size() - at > LONGEST_INDEX ? null
                        : index(this::early, Math.max(h.data().length, at - at % STEP), at, h.size());
            });
        }

        /** Asks for what the player hasn't asked for yet: only while this song is wanted. */
        private HttpResponse<InputStream> early(final String range) throws Exception {
            if (!head.isCancelled() && !index.isCancelled()) {
                final HttpResponse<InputStream> r = song.open(range);
                synchronized (this) {
                    if (!left) {
                        coming.add(r);
                        return r;
                    }
                }
                close(r);
            }
            throw new Refused("something else goes first");
        }

        /** Drops what is on its way; false: nothing is, head and index are here. */
        synchronized boolean leave() {
            if (head.isDone() && index.isDone()) {
                return false;
            }
            left = true;
            head.cancel(false);
            index.cancel(false);
            coming.forEach(SongStart::close);
            return true;
        }

        synchronized void waits(final boolean yes) {
            waiting += yes ? 1 : -1;
            waited = System.nanoTime();
        }

        synchronized void sent(final long from, final long to, final long of) {
            size = of;
            if (from <= sent) {
                sent = Math.max(sent, to);
            }
        }

        synchronized boolean hungry(final long enough) {
            return sent < Math.min(enough, size) && (waiting > 0 || System.nanoTime() - waited < PAUSE);
        }

        boolean failed() {
            if (!head.isDone()) {
                return false;
            }
            try {
                head.get();
                return false;
            } catch (final ExecutionException | InterruptedException e) {
                return true;
            }
        }
    }

    /** What is asked for of a file: {@code from}..{@code to}, inclusive. */
    record Range(long from, long to) {
        /** Null: not one plain range, or none of this file. */
        static Range of(final String range, final long size) {
            if (range == null) {
                return size > 0 ? new Range(0, size - 1) : null;
            }
            final Matcher m = Ahead.RANGE.matcher(range.trim());
            if (!m.matches() || m.group(1).isEmpty() && m.group(2).isEmpty()) {
                return null;
            }
            final long from = m.group(1).isEmpty() ? Math.max(0, size - Long.parseLong(m.group(2))) : Long.parseLong(m.group(1));
            final long to = m.group(1).isEmpty() || m.group(2).isEmpty() ? size - 1 : Math.min(size - 1, Long.parseLong(m.group(2)));
            return from > to ? null : new Range(from, to);
        }
    }

    interface Answer {
        /** Sends the headers; what is written next is the body. */
        OutputStream begin(Range part, long size, String mime) throws IOException;
    }

    private final PlayFirst first;
    private volatile File file;
    private volatile String left;             // the key of a song that was dropped for another one

    SongStart(final PlayFirst first) {
        this.first = first;
    }

    /**
     * Something is started: what is still on its way for the song before would hold it up, and is
     * dropped. ({@code item}: the id of what is started, or null; it may be that same song again.)
     */
    synchronized void leave(final String item) {
        if (file != null && (item == null || !file.song.key().contains(item))) {
            drop();
        }
    }

    private void drop() {
        if (file != null && file.leave()) {
            left = file.song.key();
            file = null;
        }
    }

    /** This song starts now: begins to fetch what the player will ask for first. */
    synchronized void begin(final Ahead.Song song) {
        final File before = file;
        if (before != null && before.song.key().equals(song.key()) && System.nanoTime() - before.begun < AGAIN
                && !before.failed()) {
            return;                       // it is on its way
        }
        drop();
        final File f = new File(song);
        file = f;
        if (song.key().equals(left)) {
            left = null;
        }
        final Thread t = new Thread(() -> {
            f.head.run();
            f.index.run();
        }, "song-start");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Whether the connection doesn't bring this song as fast as the player takes it, and there is less
     * than {@code enough} of it yet. (Not, when the player has taken what it wants for now.)
     */
    boolean hungry(final long enough) {
        final File f = file;
        return f != null && f.hungry(enough);
    }

    private synchronized void forget(final File f) {
        if (file == f) {
            file = null;
        }
    }

    /** Answers a request for this song's file; false: not from here (nothing was sent). */
    boolean answer(final String key, final String range, final Answer to) throws Exception {
        if (key.equals(left) && first.starting()) {
            throw new Left();
        }
        final File f = file;
        if (f == null || !f.song.key().equals(key)) {
            return false;
        }
        final Part head;
        try {
            head = f.head.get();
        } catch (final CancellationException e) {
            throw new Left();
        } catch (final ExecutionException e) {
            forget(f);                    // as if it had never been tried
            return false;
        }
        final Range r = Range.of(range, head.size());
        if (r == null) {
            return false;
        }
        final Player out = new Player(f, to.begin(r, head.size(), head.mime()), r.from(), head.size());
        try {
            long at = write(head, r.from(), r.to(), out);
            long piece = FIRST_PIECE;
            while (at <= r.to()) {
                Part index = null;
                try {
                    index = f.index.get();              // before any more of the rest
                } catch (final CancellationException e) {
                    throw new Left();
                } catch (final ExecutionException e) {
                    // then it is fetched like the rest
                }
                if (index != null && at >= index.from()) {
                    at = write(index, at, r.to(), out);
                    continue;
                }
                final long last = Math.min(Math.min(r.to(), at + piece - 1), index == null ? Long.MAX_VALUE : index.from() - 1);
                pass(f.song::open, at, last, out);
                at = last + 1;
                piece = Math.min(PIECE, piece * 2);
            }
        } catch (final Exception e) {
            if (!(e instanceof Gone)) {
                forget(f);                      // the player asks again: then without all this
            }
            throw e;
        } finally {
            f.waits(false);
        }
        out.close();         // (only when it is whole: see Server.relay)
        return true;
    }

    private static long write(final Part p, final long at, final long to, final OutputStream out) throws IOException {
        if (at < p.from() || at >= p.end()) {
            return at;
        }
        final int n = (int) (Math.min(to + 1, p.end()) - at);
        out.write(p.data(), (int) (at - p.from()), n);
        return at + n;
    }

    /** Where an MP4 whose sound comes first has its index ("moov"); 0: at the front, or no MP4. */
    static long indexAt(final byte[] head, final long size) {
        long at = 0;
        while (at + 16 <= head.length) {
            final int i = (int) at;
            final String type = type(head, i);
            long length = number(head, i, 4);
            if (length == 1) {
                length = number(head, i + 8, 8);
            }
            if (at == 0 && !"ftyp".equals(type) || "moov".equals(type) || length < 8) {
                return 0;
            }
            at += length;
            if ("mdat".equals(type)) {
                return at < size ? at : 0;
            }
        }
        return 0;
    }

    /**
     * The index at {@code at}, from {@code from} on, without what a player has no use for: title, artist
     * and cover ("udta") come last in it. In their place stands an empty box ("free") of the same
     * size, so that everything else is where it was. (The window has the picture from the server.)
     */
    private static Part index(final Source song, final long from, final long at, final long size) throws Exception {
        final byte[] b = new byte[(int) (size - from)];
        final int moov = (int) (at - from);
        // the rest of it grows with the song: four bytes for each of its some 370 (at 128 kbit/s)
        int have = more(song, from, b, 0, moov + size / 80 + 4096);
        long box = number(b, moov, 4) == b.length - moov ? moov + 8 : b.length;
        while (box + 8 <= b.length) {
            have = more(song, from, b, have, box + 8);
            final int i = (int) box;
            final long length = number(b, i, 4);
            if (length < 8) {
                break;
            }
            box += length;
            if (box == b.length && box > have && "udta".equals(type(b, i))) {
                Arrays.fill(b, i + 8, b.length, (byte) 0);
                System.arraycopy("free".getBytes(StandardCharsets.ISO_8859_1), 0, b, i + 4, 4);
                have = b.length;
            }
        }
        more(song, from, b, have, b.length);
        return new Part(from, b, size, null);
    }

    /** Of what starts at {@code from}, {@code have} bytes are in {@code b}: fetches what is missing up to {@code to}. */
    private static int more(final Source song, final long from, final byte[] b, final int have, final long to)
            throws Exception {
        final int end = (int) Math.min(b.length, to);
        if (end <= have) {
            return have;
        }
        final byte[] more = part(song, from + have, from + end - 1).data();
        System.arraycopy(more, 0, b, have, end - have);
        return end;
    }

    private static String type(final byte[] b, final int box) {
        return new String(b, box + 4, 4, StandardCharsets.ISO_8859_1);
    }

    private static long number(final byte[] b, final int at, final int length) {
        long n = 0;
        for (int i = 0; i < length; i++) {
            n = n << 8 | b[at + i] & 0xff;
        }
        return n;
    }

    private static Part part(final Source song, final long from, final long to) throws Exception {
        final ByteArrayOutputStream all = new ByteArrayOutputStream();
        final HttpResponse<InputStream> r = pass(song, from, to, all);
        return new Part(from, all.toByteArray(), number(r, 3), r.headers().firstValue("content-type").orElse(null));
    }

    /**
     * Fetches {@code from}..{@code to}, or what the file has of it, and passes it on as it comes. When
     * a connection hangs or breaks off, the next one goes on from there: what is only slow is never
     * fetched twice.
     *
     * @return the last answer (read to its end)
     */
    private static HttpResponse<InputStream> pass(final Source song, final long from, final long to,
                                                  final OutputStream out) throws Exception {
        long at = from;
        int failures = 0;
        while (true) {
            final long start = at;
            final Counted c = new Counted(out);
            try {
                final HttpResponse<InputStream> r = AskAgain.ask(() -> open(song, start, to), SongStart::close);
                try (InputStream in = r.body()) {
                    Net.copy(in, c, stallMs);
                }
                if (start + c.count > Math.min(to, number(r, 3) - 1)) {
                    return r;
                }
                throw new IOException("the server's answer ended early");
            } catch (final Gone e) {
                throw e;
            } catch (final IOException e) {
                failures = c.count > 0 ? 1 : failures + 1;
                if (failures >= FAILURES) {
                    throw e;
                }
            }
            at += c.count;          // (what has come of it is right)
        }
    }

    /** Of "bytes 0-65535/2676306": 1 the first, 2 the last, 3 how many the file has. */
    private static long number(final HttpResponse<InputStream> r, final int which) {
        final Matcher m = CONTENT_RANGE.matcher(r.headers().firstValue("content-range").orElse(""));
        return m.matches() ? Long.parseLong(m.group(which)) : -1;
    }

    private static HttpResponse<InputStream> open(final Source song, final long from, final long to) throws Exception {
        final HttpResponse<InputStream> r = song.open("bytes=" + from + "-" + to);
        if (r.statusCode() != 206 || number(r, 1) != from) {
            close(r);
            throw new Refused("the server doesn't send it in parts (HTTP " + r.statusCode() + ")");
        }
        return r;
    }

    private static void close(final HttpResponse<InputStream> r) {
        try {
            r.body().close();
        } catch (final IOException e) {
            // closed
        }
    }

    /** Something else was started before this song could play: what is asked for of it only holds that up. */
    static final class Left extends IOException {
        private static final long serialVersionUID = 1L;

        Left() {
            super("something else was started");
        }
    }

    /** Asking again won't change it. */
    private static final class Refused extends Exception {
        private static final long serialVersionUID = 1L;

        Refused(final String why) {
            super(why);
        }
    }

    /** The window closed its side. */
    private static final class Gone extends IOException {
        private static final long serialVersionUID = 1L;

        Gone(final IOException why) {
            super(why.getMessage(), why);
        }
    }

    /** Where the player reads an answer: how far it has got, and that it waits when nothing comes. */
    private static final class Player extends OutputStream {
        private final File file;
        private final OutputStream out;
        private final long size;
        private long at;

        Player(final File file, final OutputStream out, final long at, final long size) {
            this.file = file;
            this.out = out;
            this.at = at;
            this.size = size;
            file.waits(true);
        }

        @Override
        public void write(final int b) throws IOException {
            write(new byte[]{(byte) b}, 0, 1);
        }

        @Override
        public void write(final byte[] b, final int off, final int len) throws IOException {
            file.waits(false);              // (it takes its time when it has enough)
            try {
                out.write(b, off, len);
                out.flush();
            } catch (final IOException e) {
                throw new Gone(e);
            } finally {
                file.waits(true);
            }
            file.sent(at, at + len, size);
            at += len;
        }

        @Override
        public void close() throws IOException {
            out.close();
        }
    }

    private static final class Counted extends OutputStream {
        private final OutputStream out;
        private long count;

        Counted(final OutputStream out) {
            this.out = out;
        }

        @Override
        public void write(final int b) throws IOException {
            write(new byte[]{(byte) b}, 0, 1);
        }

        @Override
        public void write(final byte[] b, final int off, final int len) throws IOException {
            out.write(b, off, len);
            count += len;
        }
    }
}
