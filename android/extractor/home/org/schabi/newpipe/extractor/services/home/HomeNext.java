package org.schabi.newpipe.extractor.services.home;

import java.io.Closeable;
import java.io.IOException;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;

import javax.annotation.Nullable;

/**
 * The next piece of a film, asked for while the end of the one before is still coming. Away from
 * home it takes a third of a second until an answer starts to come, and a film has a piece every
 * three seconds: asked for one after the other, a slow connection would be idle a tenth of the
 * time. (And the first one, asked for while the app gets its player ready.) Plain Java;
 * {@code T} is an answer from the server whose body hasn't been read.
 */
public final class HomeNext<T extends Closeable> {
    /** Older answers aren't used: the server gives up on one that isn't read. */
    private static final long LONGEST_MS = 8_000;

    private final Executor background;
    @Nullable
    private Asked asked;

    public HomeNext(final Executor background) {
        this.background = background;
    }

    private final class Asked extends FutureTask<T> {
        private final String of;
        private final String path;
        private final long at = System.nanoTime();
        private boolean unwanted;

        Asked(final String of, final String path, final Callable<T> server) {
            super(server);
            this.of = of;
            this.path = path;
        }

        @Override
        protected void done() {
            synchronized (this) {
                if (!unwanted) {
                    return;
                }
            }
            close();
        }

        /** (Closing may take a moment, and Android lets no app do that on its main thread.) */
        void drop() {
            synchronized (this) {
                unwanted = true;
            }
            if (isDone()) {
                background.execute(this::close);
            }
        }

        private void close() {
            try {
                get().close();
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (final ExecutionException | IOException e) {
                // there was no answer, or it is gone
            }
        }
    }

    /**
     * Asks for {@code path} in the background, unless that was done.
     *
     * @param of the film it is a piece of
     */
    public void ask(final String of, final String path, final Callable<T> server) {
        final Asked now;
        synchronized (this) {
            if (asked != null && asked.path.equals(path)) {
                return;
            }
            drop();
            now = new Asked(of, path, server);
            asked = now;
        }
        background.execute(now);
    }

    /**
     * The answer for {@code path}, waiting for it, when it was asked for a moment ago; else null
     * (what was asked for instead isn't needed any more), and the caller has to ask.
     */
    @Nullable
    public T take(final String path) throws InterruptedException {
        final Asked then;
        synchronized (this) {
            then = asked;
            if (then == null) {
                return null;
            }
            if (!then.path.equals(path)
                    || System.nanoTime() - then.at > LONGEST_MS * 1_000_000L) {
                drop();
                return null;
            }
            asked = null;
        }
        try {
            return then.get();
        } catch (final ExecutionException e) {
            return null;
        }
    }

    /** What was asked for isn't needed any more. */
    public synchronized void drop() {
        if (asked != null) {
            asked.drop();
            asked = null;
        }
    }

    /** The same, if it is a piece of that film. */
    public synchronized void drop(final String of) {
        if (asked != null && asked.of.equals(of)) {
            drop();
        }
    }
}
