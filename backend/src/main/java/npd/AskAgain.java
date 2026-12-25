package npd;

import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * A small question that something waits for, over a connection that can hang: when no answer has
 * come after a few seconds, or the connection failed, it is asked once more while the first try
 * goes on, and the first answer counts. A hung connection then costs seconds, not the minute it
 * takes to give it up. (Not for large answers: they would be sent twice just when it is slow.)
 */
public final class AskAgain {
    /** How long to wait for an answer before asking once more; the last: before giving up. */
    static volatile long[] patienceMs = {4_000, 8_000, 30_000};       // (less in tests)

    private static final ExecutorService POOL = Executors.newCachedThreadPool(r -> {
        final Thread t = new Thread(r, "ask-again");
        t.setDaemon(true);
        return t;
    });

    private AskAgain() {
    }

    public static <T> T ask(final Callable<T> question) throws Exception {
        return ask(question, late -> { });
    }

    /** {@code tooLate} gets the answers that came after the first. */
    static <T> T ask(final Callable<T> question, final Consumer<T> tooLate) throws Exception {
        final CompletionService<T> tries = new ExecutorCompletionService<>(POOL);
        final long[] patience = patienceMs;
        IOException why = null;
        int open = 0;
        try {
            for (int i = 0; i < patience.length; i++) {
                tries.submit(question);
                open++;
                final long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(patience[i]);
                while (open > 0) {
                    final Future<T> f = tries.poll(until - System.nanoTime(), TimeUnit.NANOSECONDS);
                    if (f == null) {
                        break;                        // late
                    }
                    open--;
                    try {
                        return f.get();
                    } catch (final ExecutionException e) {
                        if (!(e.getCause() instanceof IOException x)) {
                            throw e.getCause() instanceof Exception x ? x : e;     // an answer too: no
                        }
                        why = x;
                    }
                }
                if (open == 0 && i + 1 < patience.length) {
                    Net.pause(i + 1);
                }
            }
            throw why != null ? why : new HttpTimeoutException("no answer");
        } finally {
            if (open > 0) {
                final int rest = open;
                POOL.execute(() -> leave(tries, rest, tooLate));
            }
        }
    }

    private static <T> void leave(final CompletionService<T> tries, final int count, final Consumer<T> tooLate) {
        for (int i = 0; i < count; i++) {
            try {
                tooLate.accept(tries.take().get());
            } catch (final ExecutionException e) {
                // no answer: nothing to clear away
            } catch (final InterruptedException e) {
                return;
            }
        }
    }
}
