package org.schabi.newpipe.extractor.services.home;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;

import javax.annotation.Nullable;

/**
 * The pictures on the app's pages, over a slow connection. They are given up when a film is
 * started, but what the server has sent of them is on its way, and comes before anything else
 * does: the rest of four pictures took three seconds or more. So another one is asked for only
 * when what is on its way will be here in a moment (over a fast connection, that is several at
 * once), and the slower the connection, the smaller they are ({@link #small}).
 *
 * <p>Both apps use it, from any thread.</p>
 */
public final class HomePictures {
    private static final int MOST = 4;
    /**
     * In seconds. (With less, they come so thinly over a connection with a long way that it is
     * taken for a slower one, {@link HomeSpeed}, and a film starts smaller than it could.)
     */
    private static final double MOMENT = 0.6;
    /** What a picture weighs, more or less, in bytes: until the server says it. */
    private static final int USUAL = 60_000;
    /** The others don't wait for one that brings nothing for so long. */
    private static final double HANGS = 4;
    /** Below this, in bits per second, smaller ones do. */
    private static final long SLOW = 3_000_000;

    private static volatile HomeSpeed connection = new HomeSpeed();

    private final LongSupplier speed;
    private final LongSupplier clock;                    // nanoseconds
    private final List<Turn> turns = new ArrayList<>();

    public HomePictures() {
        this(() -> connection.bps(), System::nanoTime);
    }

    /** @param speed of the connection, in bits per second (0: unknown) */
    HomePictures(final LongSupplier speed, final LongSupplier clock) {
        this.speed = speed;
        this.clock = clock;
    }

    /** What the app measures on its connection to the server. */
    public static void over(final HomeSpeed measured) {
        connection = measured;
    }

    /**
     * Whether the pages ask for smaller ones, which weigh a third: a page of them is complete in
     * a third of the time, and nothing waits long behind one. (Only when the connection was found
     * to be slow just now: last time it may have been another one.)
     */
    public static boolean small() {
        final HomeSpeed now = connection;
        return now.known() && now.bps() < SLOW;
    }

    /** A picture on its way. */
    public final class Turn {
        private long left = USUAL;
        private long since = clock.getAsLong();

        /** The server says how many bytes it is (-1: it doesn't). */
        public void weighs(final long bytes) {
            left(bytes < 0 ? left : bytes);
        }

        /** So many more of them are here. */
        public void came(final long bytes) {
            left(Math.max(0, left - bytes));
        }

        private void left(final long bytes) {
            synchronized (HomePictures.this) {
                left = bytes;
                since = clock.getAsLong();
            }
        }

        /** It is here, or given up. */
        public void done() {
            synchronized (HomePictures.this) {
                turns.remove(this);
            }
        }
    }

    /** For another picture: it may come now. Null: not yet. */
    @Nullable
    public synchronized Turn turn() {
        final long now = clock.getAsLong();
        long toCome = 0;
        for (final Turn t : turns) {
            toCome += now - t.since > HANGS * 1e9 ? 0 : Math.max(1, t.left);
        }
        if (turns.size() >= MOST || toCome > 0 && toCome * 8 > speed.getAsLong() * MOMENT) {
            return null;
        }
        final Turn t = new Turn();
        turns.add(t);
        return t;
    }
}
