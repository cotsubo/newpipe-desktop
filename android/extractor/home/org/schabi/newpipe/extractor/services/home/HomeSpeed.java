package org.schabi.newpipe.extractor.services.home;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.function.LongSupplier;

import javax.annotation.Nonnull;

/**
 * How fast the server's video gets to this device: measured on whatever is loaded from it, and by
 * a short test when Home Media is opened, so that a film can start in the right quality at once.
 *
 * <p>Only the time spent waiting for bytes that are on their way counts. The server's thinking
 * (it converts a film while it plays) is not the connection's fault, and neither is a player that
 * has enough and stops reading for a while: what comes then only shows that the connection is at
 * least that fast.</p>
 *
 * <p>Plain Java, no network of its own; both apps use it, from any thread.</p>
 */
public final class HomeSpeed {
    /** How long a speed that was measured stays true when nothing was loaded since. */
    public static final long FRESH_MS = 10 * 60_000L;
    /** How long a test may take, and the beginning of it that shows a connection starting up. */
    private static final double TEST_SECONDS = 2.5;
    private static final double TEST_START = 0.7;
    /** So many times what comes on the whole, for a few seconds, is another connection. */
    private static final double MUCH = 1.5;
    private static final long MS = 1_000_000L;

    private final LongSupplier clock;                    // nanoseconds
    private final Average fast = new Average(3);
    private final Average slow = new Average(12);
    private final Average moment = new Average(0.5);     // the last half second or so
    private final Average faster = new Average(12);      // while that is far above the rest
    private long fasterSince;
    private boolean any;
    private long measuredAt;
    private long before;                                 // the speed of last time
    // what isn't in the averages yet
    private long bytes;
    private long nanos;
    private long counted;                                // time up to here is in "nanos"
    // streams waiting for the connection right now
    private int waiting;
    private long nothingSince;
    private long total;                                  // the bytes that came by them so far
    private InputStream test;
    private int stops;

    public HomeSpeed() {
        this(System::nanoTime);
    }

    HomeSpeed(final LongSupplier clock) {
        this.clock = clock;
        this.counted = clock.getAsLong();
    }

    /** An average over the last seconds of loading: after {@code half} of them, one counts half. */
    private static final class Average {
        private final double half;
        private double sum;
        private double seconds;

        Average(final double half) {
            this.half = half;
        }

        void add(final double value, final double forSeconds) {
            final double keep = Math.pow(0.5, forSeconds / half);
            sum = sum * keep + value * (1 - keep);
            seconds += forSeconds;
        }

        /** The average, if nothing came for {@code more} seconds after what is in it. */
        double get(final double more) {
            final double keep = Math.pow(0.5, more / half);
            final double all = 1 - Math.pow(0.5, (seconds + more) / half);
            return all <= 0 ? 0 : sum * keep / all;
        }

        /** What is in it counts only this much (0 to 1) from now on: it is from a while ago. */
        void fade(final double share) {
            final double all = 1 - Math.pow(0.5, seconds / half);
            sum *= share;
            seconds = -half * Math.log(1 - all * share) / Math.log(2);
        }

        /** The same speed from now on, over as many seconds. (That one may fade more slowly.) */
        void is(final Average other) {
            seconds = other.seconds;
            sum = other.get(0) * (1 - Math.pow(0.5, seconds / half));
        }

        void clear() {
            sum = 0;
            seconds = 0;
        }
    }

    /**
     * Bits per second to count on, or 0 when nothing is known: the lower of what came in the last
     * seconds and what comes on the whole.
     */
    public synchronized long bps() {
        if (!any) {
            return before;
        }
        final double stuck = stuck();
        return Math.round(Math.min(fast.get(stuck), slow.get(stuck)));
    }

    /** What came in the last few seconds (0: unknown). */
    public synchronized long lately() {
        return any ? Math.round(fast.get(stuck())) : before;
    }

    /** Seconds since anything came although something is on its way. */
    private double stuck() {
        final long since = waiting > 0 ? clock.getAsLong() - nothingSince : 0;
        return since > 300 * MS ? since / 1e9 : 0;
    }

    /** Whether the speed was measured not long ago (else it is unknown, or last time's). */
    public synchronized boolean known() {
        return any && clock.getAsLong() - measuredAt < FRESH_MS * MS;
    }

    /** The speed the last time the app ran: better than nothing until something is measured. */
    public synchronized void lastTime(final long bps) {
        before = Math.max(0, bps);
    }

    /** Another network, or another way to the server: what was measured is about the old one. */
    public synchronized void forget() {
        clear();
        any = false;
        before = 0;
    }

    private void clear() {
        fast.clear();
        slow.clear();
        moment.clear();
        faster.clear();
        bytes = 0;
        nanos = 0;
    }

    /**
     * Something is given up because it comes at {@code bps} only. That is the connection now: what
     * it gave before would count for many seconds more in the averages.
     */
    public synchronized void only(final double bps) {
        if (any && bps > 0 && bps < bps()) {
            clear();
            count(bps, 1);
        }
    }

    /** {@code in}, measuring what is read from it. */
    public InputStream measure(final InputStream in) {
        return new Measured(in, clock.getAsLong());
    }

    /**
     * The same for an answer that has waited here to be read.
     *
     * @param came when it began to come (System.nanoTime())
     */
    public InputStream measure(final InputStream in, final long came) {
        return new Measured(in, came);
    }

    private final class Measured extends FilterInputStream {
        private boolean begun;
        // it is read later than it came: some of it is here already
        private boolean here;
        // since the connection was last waited for
        private long since;
        private long held;
        private long reading;
        // the last while, whoever was the slower one
        private long from;
        private long came;
        private long sure;

        Measured(final InputStream in, final long answered) {
            super(in);
            from = answered;
        }

        @Override
        public int read() throws IOException {
            final byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(@Nonnull final byte[] b, final int off, final int len) throws IOException {
            final long start = clock.getAsLong();
            waits(start);
            int n = 0;
            final long end;
            try {
                n = in.read(b, off, len);
            } finally {
                end = clock.getAsLong();
                waited(end, n);
            }
            if (!begun) {                         // these came along with the answer
                begun = true;
                here = start - from > 100 * MS;
                since = end;
                if (here) {
                    came = Math.max(0, n);
                } else {
                    from = end;
                }
            } else if (n > 0) {
                held += n;
                came += n;
                reading += end - start;
                if (end - start > MS) {           // it had to come first
                    if (here) {                   // (but not what was read before it)
                        here = false;
                        held = n;
                        since = start;
                        reading = end - start;
                    }
                    if (reading * 2 >= end - since) {
                        add(held, since, end);
                        sure += held;
                    }
                    since = end;
                    held = 0;
                    reading = 0;
                }
            }
            if (n < 0 || end - (here ? since : from) > 2000 * MS || came > 2_000_000) {
                atLeast(end);
            }
            return n;
        }

        @Override
        public void close() throws IOException {
            atLeast(clock.getAsLong());
            super.close();
        }

        /** Mostly it was the reader that was slower: the connection gives this much or more. */
        private void atLeast(final long end) {
            if (came >= 64_000 && sure * 2 < came && end - from > 0) {
                gives(came * 8e9 / (end - from), (end - from) / 1e9);
            }
            from = end;
            came = 0;
            sure = 0;
            here = false;
        }
    }

    private synchronized void waits(final long now) {
        if (waiting++ == 0) {
            nothingSince = now;
        }
    }

    private synchronized void waited(final long now, final int came) {
        waiting--;
        nothingSince = now;
        total += Math.max(0, came);
    }

    private synchronized long total() {
        return total;
    }

    /** {@code n} bytes came from one time to another. (Several streams may share the way here.) */
    private synchronized void add(final long n, final long from, final long to) {
        bytes += n;
        final long start = counted - from > 0 ? counted : from;
        if (to - start > 0) {
            nanos += to - start;
            counted = to;
        }
        if (nanos >= 100 * MS || bytes >= 256_000 && nanos > 0) {
            count(bytes * 8e9 / nanos, nanos / 1e9);
            bytes = 0;
            nanos = 0;
        }
    }

    private synchronized void gives(final double bps, final double seconds) {
        if (!any || bps > fast.get(0) || bps > slow.get(0)) {
            count(bps, seconds);
        }
    }

    private void count(final double bps, final double seconds) {
        final double ago = (clock.getAsLong() - measuredAt) / 1e9 - seconds;
        if (any && ago > 1) {                            // connections change: this one is now
            final double share = Math.max(0.05, Math.pow(0.5, ago / 15));
            fast.fade(share);
            slow.fade(share);
            moment.clear();
        }
        // A film's pieces take a moment each when the connection got much better, so the averages
        // would take minutes to say so. A few seconds of clearly more are as good as another
        // connection. (More on the whole, that is: each piece begins to come slowly, and what
        // comes in a tenth of a second is now a lot and now little.)
        final long now = clock.getAsLong();
        moment.add(bps, seconds);
        if (!any || moment.get(0) < slow.get(0) * MUCH) {
            faster.clear();
        } else {
            fasterSince = faster.seconds == 0 ? now : fasterSince;
            faster.add(bps, seconds);
        }
        fast.add(bps, seconds);
        slow.add(bps, seconds);
        if (faster.seconds > 0.4 && now - fasterSince > 6_000 * MS) {
            fast.is(faster);
            slow.is(faster);
            faster.clear();
        }
        any = true;
        measuredAt = now;
    }

    /**
     * What to ask the server for, for {@link #test}: enough to tell whether a film can be played
     * as it is, and where bytes cost money, no more than it takes to choose a quality.
     */
    public static String testPath(final boolean sparing) {
        return "/Playback/BitrateTest?size=" + (sparing ? 2_500_000 : 10_000_000);
    }

    /**
     * Reads the answer to {@link #testPath} for a moment, closes it (on a slow connection long
     * before its end), and knows the speed then. What else comes from the server meanwhile (the
     * page's pictures, say) counts as well: it takes its share of the connection.
     *
     * @param since {@link #stops()} when it was asked for: when something was started after that,
     *              there is no test
     */
    public void test(final InputStream in, final int since) throws IOException {
        synchronized (this) {
            if (stops != since) {
                in.close();
                return;
            }
            test = in;
        }
        final byte[] buf = new byte[64 * 1024];
        final long start = clock.getAsLong();
        final long others = total();
        long now = start;
        long own = 0;
        long got = 0;
        long atStart = 0;                                // what came while it got going
        long going = start;
        try {
            for (int n; now - start < TEST_SECONDS * 1e9 && (n = in.read(buf)) > 0; ) {
                now = clock.getAsLong();
                own += n;
                got = own + total() - others;
                if (going == start || now - start < TEST_START * 1e9) {
                    atStart = got;
                    going = now;
                }
            }
        } catch (final IOException e) {
            now = clock.getAsLong();                     // stopTest, or the connection is gone
        } finally {
            endTest();
        }
        // (over before it got going: the connection is fast, or something else was opened)
        final boolean all = now - going < 300 * MS;
        final long came = all ? got : got - atStart;
        final double took = (all ? now - start : now - going) / 1e9;
        if (took > 0 && (came >= 100_000 || came >= 16_000 && took > 0.5)) {
            synchronized (this) {
                clear();
                count(came * 8 / took, Math.max(took, 0.5));
            }
        }
    }

    /** Whether a test is going on. */
    public synchronized boolean testing() {
        return test != null;
    }

    /** Something is about to play, and the connection is for that: the test ends with what it has. */
    public void stopTest() {
        synchronized (this) {
            stops++;
        }
        endTest();
    }

    /** How often something was started so far ({@link #stopTest}). */
    public synchronized int stops() {
        return stops;
    }

    private void endTest() {
        final InputStream in;
        synchronized (this) {
            in = test;
            test = null;
        }
        if (in != null) {
            try {
                in.close();
            } catch (final IOException e) {
                // it is over either way
            }
        }
    }
}
