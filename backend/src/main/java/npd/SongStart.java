package npd;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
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
 */
final class SongStart {
    static final int HEAD = 64 * 1024;
    private static final long LONGEST_INDEX = 4L << 20;       // (an audiobook's can be huge)
    private static final long FIRST_PIECE = 128 * 1024;
    private static final long PIECE = 1L << 20;
    /** Players ask for the index from a little before it: at a multiple of this at the latest. */
    private static final long STEP = 32 * 1024;
    static volatile long stallMs = 6_000;                     // (less in PlayFirstTest)
    private static final int FAILURES = 3;                    // in a row, before it is given up
    private static final long AGAIN = 60_000_000_000L;        // ns; the same song until then: clicked twice
    private static final Pattern CONTENT_RANGE = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)");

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

        File(final Ahead.Song song) {
            this.song = song;
            this.head = new FutureTask<>(() -> part(song, 0, HEAD - 1));
            this.index = new FutureTask<>(() -> {
                final Part h = head.get();
                final long at = indexAt(h.data(), h.size());
                return at < h.data().length || h.size() - at > LONGEST_INDEX ? null
                        : part(song, Math.max(h.data().length, at - at % STEP), h.size() - 1);
            });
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

    private volatile File file;

    /** This song starts now: begins to fetch what the player will ask for first. */
    synchronized void begin(final Ahead.Song song) {
        final File before = file;
        if (before != null && before.song.key().equals(song.key()) && System.nanoTime() - before.begun < AGAIN
                && !before.failed()) {
            return;                       // it is on its way
        }
        final File f = new File(song);
        file = f;
        final Thread t = new Thread(() -> {
            f.head.run();
            f.index.run();
        }, "song-start");
        t.setDaemon(true);
        t.start();
    }

    private synchronized void forget(final File f) {
        if (file == f) {
            file = null;
        }
    }

    /** Answers a request for this song's file; false: not from here (nothing was sent). */
    boolean answer(final String key, final String range, final Answer to) throws Exception {
        final File f = file;
        if (f == null || !f.song.key().equals(key)) {
            return false;
        }
        final Part head;
        try {
            head = f.head.get();
        } catch (final ExecutionException e) {
            forget(f);                    // as if it had never been tried
            return false;
        }
        final Range r = Range.of(range, head.size());
        if (r == null) {
            return false;
        }
        final OutputStream out = to.begin(r, head.size(), head.mime());
        long at = write(head, r.from(), r.to(), out);
        long piece = FIRST_PIECE;
        while (at <= r.to()) {
            out.flush();
            Part index = null;
            try {
                index = f.index.get();              // before any more of the rest
            } catch (final ExecutionException e) {
                // then it is fetched like the rest
            }
            if (index != null && at >= index.from()) {
                at = write(index, at, r.to(), out);
                continue;
            }
            final long last = Math.min(Math.min(r.to(), at + piece - 1), index == null ? Long.MAX_VALUE : index.from() - 1);
            try {
                pass(f.song, at, last, out);
            } catch (final Exception e) {
                if (!(e instanceof Gone)) {
                    forget(f);                      // the player asks again: then without all this
                }
                throw e;
            }
            at = last + 1;
            piece = Math.min(PIECE, piece * 2);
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
            final String type = new String(head, i + 4, 4, StandardCharsets.ISO_8859_1);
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

    private static long number(final byte[] b, final int at, final int length) {
        long n = 0;
        for (int i = 0; i < length; i++) {
            n = n << 8 | b[at + i] & 0xff;
        }
        return n;
    }

    private static Part part(final Ahead.Song song, final long from, final long to) throws Exception {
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
    private static HttpResponse<InputStream> pass(final Ahead.Song song, final long from, final long to,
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

    private static HttpResponse<InputStream> open(final Ahead.Song song, final long from, final long to) throws Exception {
        final HttpResponse<InputStream> r = song.open("bytes=" + from + "-" + to);
        if (r.statusCode() != 206 || number(r, 1) != from) {
            close(r);
            throw new NoParts("the server doesn't send it in parts (HTTP " + r.statusCode() + ")");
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

    /** An answer, but not this one: asking again won't change it. */
    private static final class NoParts extends Exception {
        private static final long serialVersionUID = 1L;

        NoParts(final String why) {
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
            try {
                out.write(b, off, len);
            } catch (final IOException e) {
                throw new Gone(e);
            }
            count += len;
        }
    }
}
