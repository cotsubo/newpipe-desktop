package org.schabi.newpipe.extractor.services.home;

import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.Executor;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/**
 * A song's file on its way from the server, in the order a player needs it: its first seconds, its
 * index (which a song saved from YouTube has at its very end), then the rest.
 *
 * <p>A player finds out about these one after the other, and each time the answer is a while away.
 * Here the index is asked for as soon as the first bytes say where it is, and the rest before the
 * player gets there.</p>
 *
 * <p>What nobody hears is left out: the cover, which is often several times what it takes to
 * begin. (The app has it from the server, as a picture.) In its place are zeros, so everything
 * else is where it was.</p>
 *
 * <p>A connection that breaks off is not the player's business: what is missing is asked for
 * again, from where it stopped.</p>
 *
 * <p>Plain Java: the phone plays through it (homemedia/SongPlay), and android/home-test tries it
 * on a computer.</p>
 */
public final class HomeSongFile implements Closeable {
    /** Three seconds of a song from YouTube. */
    public static final int HEAD = 48 * 1024;
    /** An audiobook's index can be huge: a longer one is read like the rest of the file. */
    static final long LONGEST_INDEX = 4L << 20;
    /** So many in a row, with nothing in between, and a part of the file is given up. */
    static final int FAILURES = 3;

    /** Where the file is. */
    public interface Server extends Closeable {
        /** Asks for {@code from} to {@code to}, inclusive, or as much of that as the file has. */
        Answer open(long from, long to) throws IOException;

        /** What is on its way isn't wanted any more. (From any thread.) */
        @Override
        void close();
    }

    /** What the server sends. */
    public interface Answer extends Closeable {
        /** How many bytes the whole file has. */
        long size();

        /** Waits for at least one; -1 at the end. */
        int read(byte[] b, int off, int len) throws IOException;

        @Override
        void close();
    }

    /** It is another file than before: asking again won't help. */
    public static final class Changed extends IOException {
        private static final long serialVersionUID = 1L;

        public Changed(final long now, final long before) {
            super("the file has " + now + " bytes now, not " + before);
        }
    }

    private interface Sink {
        void take(byte[] b, int n) throws IOException;
    }

    private interface Task {
        void run() throws IOException;
    }

    private final Server server;
    private final Executor background;
    private final byte[] head;
    private int have;                                   // of the head
    private long size = -1;
    private boolean known;                              // what the file is made of, namely:
    private long indexAt = Long.MAX_VALUE;              // … its end is an index, from here on
    private long silentTo;                              // … a cover goes on from the head to here
    @Nullable
    private byte[] index;
    private boolean asked;                              // for the rest, before the player did
    @Nullable
    private Part early;                                 // … and the player hasn't got there yet
    @Nullable
    private IOException failed;
    private boolean closed;

    /**
     * @param background runs three things at once at most, none for long
     * @param head       how much of its beginning is wanted before anything else
     */
    public HomeSongFile(@Nonnull final Server server, @Nonnull final Executor background,
                        final int head) {
        this.server = server;
        this.background = background;
        this.head = new byte[head];
    }

    /** Asks for the beginning. */
    @Nonnull
    public HomeSongFile begin() {
        run(() -> load(0, head.length - 1L, (b, n) -> {
            synchronized (HomeSongFile.this) {
                System.arraycopy(b, 0, head, have, n);
                have += n;
                look();
                settle();
                HomeSongFile.this.notifyAll();
            }
        }));
        return this;
    }

    private void run(final Task task) {
        background.execute(() -> {
            IOException why = null;
            try {
                task.run();
            } catch (final IOException e) {
                why = e;
            } catch (final RuntimeException e) {
                why = new IOException(e);
            }
            if (why != null) {
                synchronized (HomeSongFile.this) {
                    failed = failed == null ? why : failed;
                    HomeSongFile.this.notifyAll();
                }
            }
        });
    }

    /** What the file is made of, as soon as there is enough of it to tell. */
    private void look() {
        if (known) {
            return;
        }
        final long[] parts = parts(head, have, size);
        if (parts == null && have < Math.min(head.length, size)) {
            return;
        }
        known = true;
        if (parts != null && parts[0] >= head.length && parts[0] < size
                && size - parts[0] <= LONGEST_INDEX) {
            indexAt = parts[0];
            run(() -> {
                final byte[] all = index(parts[0]);
                synchronized (HomeSongFile.this) {
                    index = all;
                    settle();
                    HomeSongFile.this.notifyAll();
                }
            });
        }
        silentTo = parts == null ? 0 : Math.min(size, parts[1]);
    }

    /** Asks for the rest, once that takes nothing from the beginning and the index. */
    private void settle() {
        if (asked || closed || !known || indexAt < Long.MAX_VALUE
                && (index == null || have < head.length)) {
            return;
        }
        asked = true;
        final long at = Math.max(head.length, silentTo);
        if (at < restEnds()) {
            early = new Part(server, at, restEnds() - 1, size);
            run(early.asks());
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The player's side
    //////////////////////////////////////////////////////////////////////////*/

    /** How many bytes the file has. Waits for the first answer. */
    public synchronized long size() throws IOException {
        while (size < 0) {
            await();
        }
        return size;
    }

    /**
     * Reads what is at {@code at} if that belongs to the beginning, the index, or the cover that
     * is left out. Waits for it when it is on its way.
     *
     * @return how many bytes; 0 when it is part of the {@link #rest}, or the file is over
     */
    public synchronized int read(final long at, @Nonnull final byte[] b, final int off,
                                 final int len) throws IOException {
        while (!known || at >= have && at < Math.min(head.length, size)) {
            await();
        }
        if (at < have) {
            final int n = (int) Math.min(len, have - at);
            System.arraycopy(head, (int) at, b, off, n);
            return n;
        }
        if (at < silentTo) {
            final int n = (int) Math.min(len, silentTo - at);
            Arrays.fill(b, off, off + n, (byte) 0);
            return n;
        }
        if (at < indexAt || at >= size) {
            return 0;
        }
        while (index == null) {
            await();
        }
        final int n = (int) Math.min(len, size - at);
        System.arraycopy(index, (int) (at - indexAt), b, off, n);
        return n;
    }

    private void await() throws IOException {
        if (failed != null) {
            throw new IOException(failed.getMessage(), failed);
        }
        if (closed) {
            throw new InterruptedIOException("closed");
        }
        try {
            wait();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("not wanted any more");
        }
    }

    /** Whether it can't go on: a new one has to be made. */
    public synchronized boolean isOver() {
        return closed || failed != null;
    }

    /** Where the {@link #rest} ends: at the index, or with the file. (Once {@link #read} said.) */
    public synchronized long restEnds() {
        return Math.min(size, indexAt);
    }

    /** The file from {@code at} on, up to {@link #restEnds}. Close it. */
    @Nonnull
    public synchronized Part rest(final long at) {
        final Part before = early;
        early = null;
        if (before != null && before.from == at) {
            return before;
        } else if (before != null) {
            background.execute(before::close);      // it goes on elsewhere
        }
        return new Part(server, at, restEnds() - 1, size);
    }

    @Override
    public void close() {
        final Part before;
        synchronized (this) {
            closed = true;
            before = early;
            early = null;
            notifyAll();
        }
        server.close();
        if (before != null) {
            before.close();
        }
    }

    /** A stretch of the file as it comes, going on by itself where a connection breaks off. */
    public static final class Part implements Closeable {
        private final Server server;
        private final long from;
        private final long to;
        private final long size;
        private long at;
        private int failures;
        @Nullable
        private Answer answer;
        private boolean asking;
        private boolean over;

        /**
         * @param to   inclusive
         * @param size what the whole file has
         */
        public Part(@Nonnull final Server server, final long from, final long to,
                    final long size) {
            this.server = server;
            this.from = from;
            this.to = to;
            this.size = size;
            this.at = from;
        }

        /** Asks for it before it is read, which then waits for that answer. */
        private synchronized Task asks() {
            asking = true;
            return () -> {
                Answer a = null;
                try {
                    a = open(from);
                } catch (final IOException e) {
                    // the player's thread asks again
                } finally {
                    synchronized (Part.this) {
                        asking = false;
                        if (!over) {
                            answer = a;
                            a = null;
                        }
                        Part.this.notifyAll();
                    }
                    if (a != null) {
                        a.close();
                    }
                }
            };
        }

        private Answer open(final long now) throws IOException {
            final Answer a = server.open(now, to);
            if (a.size() != size) {
                a.close();
                throw new Changed(a.size(), size);
            }
            return a;
        }

        /** Waits for at least one byte; -1 at the end. */
        public int read(@Nonnull final byte[] b, final int off, final int len)
                throws IOException {
            while (at <= to) {
                try {
                    final int n = answer().read(b, off, (int) Math.min(len, to + 1 - at));
                    if (n < 0) {
                        throw new EOFException("the server's answer ended early");
                    }
                    at += n;
                    failures = n > 0 ? 0 : failures;
                    return n;
                } catch (final IOException e) {
                    drop();
                    if (e instanceof Changed || Thread.currentThread().isInterrupted()
                            || isClosed() || ++failures >= FAILURES) {
                        throw e;
                    }
                }
            }
            return -1;
        }

        private Answer answer() throws IOException {
            synchronized (this) {
                while (asking && !over) {
                    try {
                        wait();
                    } catch (final InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new InterruptedIOException("not wanted any more");
                    }
                }
                if (answer != null) {
                    return answer;
                }
            }
            final Answer a = open(at);
            synchronized (this) {
                if (!over) {
                    answer = a;
                    return a;
                }
            }
            a.close();
            throw new InterruptedIOException("closed");
        }

        private synchronized boolean isClosed() {
            return over;
        }

        private void drop() {
            final Answer a;
            synchronized (this) {
                a = answer;
                answer = null;
            }
            if (a != null) {
                a.close();
            }
        }

        @Override
        public void close() {
            synchronized (this) {
                over = true;
                notifyAll();
            }
            drop();
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The server's side
    //////////////////////////////////////////////////////////////////////////*/

    /** What is only slow is never asked for twice. */
    private void load(final long from, final long to, final Sink sink) throws IOException {
        final byte[] b = new byte[8 * 1024];
        long at = from;
        int failures = 0;
        while (true) {
            final long before = at;
            try (Answer a = server.open(at, to)) {
                final long end = Math.min(to + 1, sized(a.size()));
                while (at < end) {
                    final int n = a.read(b, 0, (int) Math.min(b.length, end - at));
                    if (n < 0) {
                        throw new EOFException("the server's answer ended early");
                    }
                    sink.take(b, n);
                    at += n;
                }
                return;
            } catch (final IOException e) {
                failures = at > before ? 1 : failures + 1;
                if (e instanceof Changed || failures >= FAILURES || isOver()) {
                    throw e;
                }
            }
        }
    }

    private synchronized long sized(final long said) throws IOException {
        if (said <= 0 || size >= 0 && size != said) {
            throw new Changed(said, size);
        }
        size = said;
        notifyAll();
        return said;
    }

    /**
     * The file from its index ("moov") on, without the cover. Title, artist and cover ("udta")
     * come last in it: from the cover on, an empty box ("free") takes their place.
     */
    private byte[] index(final long at) throws IOException {
        final byte[] b = new byte[(int) (size() - at)];
        // It grows with the song, by a few bytes for each of its fiftieths of a second. (Three
        // minutes at 128 kbit/s have 35 KB, of the 40 that this is.)
        int got = more(at, b, 0, size() / 80 + 4096);
        long box = "moov".equals(type(b, 0)) && number(b, 0) == b.length ? 8 : b.length;
        while (box + 8 <= b.length) {
            got = more(at, b, got, box + 8);
            final int i = (int) box;
            final long length = number(b, i);
            if (length < 8) {
                break;
            }
            if (i + length == b.length && b.length > got && "udta".equals(type(b, i))) {
                final int cover = cover(b, 0, got, true);
                final int free = cover < 0 ? i : cover;
                Arrays.fill(b, free, b.length, (byte) 0);
                for (int k = 0; k < 4; k++) {
                    b[free + k] = (byte) (b.length - free >>> 24 - 8 * k);
                    b[free + 4 + k] = (byte) "free".charAt(k);
                }
                return b;
            }
            box += length;
        }
        more(at, b, got, b.length);
        return b;
    }

    /** {@code got} bytes of the file from {@code at} on are in {@code b}: loads up to {@code to}. */
    private int more(final long at, final byte[] b, final int got, final long to)
            throws IOException {
        final int end = (int) Math.min(b.length, to);
        if (end <= got) {
            return got;
        }
        final int[] here = {got};
        load(at + got, at + end - 1, (part, n) -> {
            System.arraycopy(part, 0, b, here[0], n);
            here[0] += n;
        });
        return end;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // What files are made of
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * What there is to know of a file before a player gets it.
     *
     * @param b    its beginning, of which {@code have} bytes are here
     * @param size what the whole file has
     * @return where its end is an index (its size: nowhere), and where a cover ends that comes
     *         before the sound (0: there is none); null when it takes more of it to tell
     */
    @Nullable
    static long[] parts(final byte[] b, final int have, final long size) {
        if (have < 16) {
            return null;
        }
        final long[] plain = {size, 0};
        if (b[0] == 'I' && b[1] == 'D' && b[2] == '3') {        // an MP3's tag, cover included
            return new long[]{size, 10 + ((b[6] & 0x7f) << 21 | (b[7] & 0x7f) << 14
                    | (b[8] & 0x7f) << 7 | b[9] & 0x7f)};
        }
        if (b[0] == 'f' && b[1] == 'L' && b[2] == 'a' && b[3] == 'C') {
            for (long at = 4; at + 4 <= have;) {
                final int i = (int) at;
                at += 4 + (number(b, i) & 0xffffff);
                if ((b[i] & 0x7f) == 6) {
                    return new long[]{size, at};                // (a picture)
                } else if (b[i] < 0) {
                    return plain;                               // (the last before the sound)
                }
            }
            return null;
        }
        if (!"ftyp".equals(type(b, 0))) {
            return plain;
        }
        for (long at = 0; at + 16 <= have;) {
            final int i = (int) at;
            final long length = number(b, i) == 1
                    ? number(b, i + 8) << 32 | number(b, i + 12) : number(b, i);
            if (length < 8) {
                return plain;
            }
            at += length;
            if ("mdat".equals(type(b, i))) {
                return at < size ? new long[]{at, 0} : plain;
            } else if ("moov".equals(type(b, i))) {             // the index comes first
                final int cover = cover(b, i, have, false);
                return at <= b.length ? plain
                        : cover < 0 ? null : new long[]{size, cover + number(b, cover)};
            }
        }
        return null;
    }

    /**
     * Where the cover is in the index of an MP4 that begins at {@code index}, or -1 when that
     * isn't among the first {@code have} bytes.
     *
     * @param last only when nothing but other tags comes after it in {@code b}
     */
    private static int cover(final byte[] b, final int index, final int have,
                             final boolean last) {
        long at = index;
        for (final String box : new String[]{"moov", "udta", "meta", "ilst", "covr"}) {
            while (at + 8 <= have && !box.equals(type(b, (int) at))) {
                final long length = number(b, (int) at);
                if (length < 8) {
                    return -1;
                }
                at += length;
            }
            if (at + 8 > have || last && !"covr".equals(box)
                    && at + number(b, (int) at) != b.length) {
                return -1;
            }
            at += "covr".equals(box) ? 0 : "meta".equals(box) ? 12 : 8;
        }
        return (int) at;
    }

    private static String type(final byte[] b, final int box) {
        return new String(b, box + 4, 4, StandardCharsets.ISO_8859_1);
    }

    private static long number(final byte[] b, final int at) {
        return (b[at] & 0xffL) << 24 | (b[at + 1] & 0xff) << 16 | (b[at + 2] & 0xff) << 8
                | b[at + 3] & 0xff;
    }
}
