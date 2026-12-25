package npd;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.channels.ClosedChannelException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import javax.net.ssl.SSLException;

/**
 * Helpers for unreliable connections (VPNs, hotel Wi-Fi): Java's HTTP client has no read
 * timeout, so a connection that stops sending mid-answer would otherwise hang forever.
 */
final class Net {
    /** Give up on a download when no bytes have arrived for this long. */
    static volatile long stallMs = 20_000;           // (less in RouteTest)

    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "stall-watchdog");
        t.setDaemon(true);
        return t;
    });

    private Net() {
    }

    /** Thrown when the other side stopped sending. */
    static final class StalledException extends IOException {
        StalledException() {
            super("The connection stopped sending data");
        }
    }

    /**
     * Copy {@code in} to {@code out}, closing {@code in} (which wakes up a blocked read) if no
     * data arrives for {@link #stallMs}.
     */
    static long copy(final InputStream in, final OutputStream out) throws IOException {
        return copy(in, out, stallMs);
    }

    static long copy(final InputStream in, final OutputStream out, final long patienceMs) throws IOException {
        final AtomicLong last = new AtomicLong(System.currentTimeMillis());
        final AtomicBoolean stalled = new AtomicBoolean();
        final ScheduledFuture<?> dog = WATCHDOG.scheduleWithFixedDelay(() -> {
            if (System.currentTimeMillis() - last.get() > patienceMs) {
                stalled.set(true);
                try {
                    in.close();
                } catch (final IOException ignored) {
                    // closing anyway
                }
            }
        }, Math.min(2000, patienceMs), Math.min(2000, patienceMs), TimeUnit.MILLISECONDS);
        long total = 0;
        try {
            final byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) >= 0) {
                last.set(System.currentTimeMillis());
                out.write(buf, 0, n);
                last.set(System.currentTimeMillis());
                total += n;
            }
        } catch (final IOException e) {
            if (stalled.get()) {
                throw new StalledException();
            }
            throw e;
        } finally {
            dog.cancel(false);
        }
        if (stalled.get()) {
            throw new StalledException();
        }
        return total;
    }

    /** The first bytes of {@code in}, up to {@code n}, with the same patience. */
    static byte[] start(final InputStream in, final int n) throws IOException {
        final AtomicBoolean stalled = new AtomicBoolean();
        final ScheduledFuture<?> dog = WATCHDOG.schedule(() -> {
            stalled.set(true);
            try {
                in.close();
            } catch (final IOException ignored) {
                // closing anyway
            }
        }, stallMs, TimeUnit.MILLISECONDS);
        try {
            final byte[] b = in.readNBytes(n);
            if (!stalled.get()) {
                return b;
            }
        } catch (final IOException e) {
            if (!stalled.get()) {
                throw e;
            }
        } finally {
            dog.cancel(false);
        }
        throw new StalledException();
    }

    /** Connection-level failures worth one more try: the request most likely never got an answer. */
    static boolean retryable(final IOException e) {
        if (e instanceof HttpConnectTimeoutException || e instanceof ConnectException
                || e instanceof StalledException || e instanceof ClosedChannelException
                || e instanceof SSLException || e instanceof java.io.EOFException) {
            return true;
        }
        if (e instanceof HttpTimeoutException) {
            return false; // waited the full time already
        }
        final String m = String.valueOf(e.getMessage()).toLowerCase(java.util.Locale.ROOT);
        return m.equals("closed") || m.equals("shutdownnow")    // YouTube may not go around the VPN any more: Route.choose
                || m.contains("connection reset") || m.contains("connection closed") || m.contains("eof")
                || m.contains("goaway") || m.contains("stream closed") || m.contains("broken pipe")
                || m.contains("connection abort") || m.contains("too many concurrent streams");
    }

    /** The window closed its side of a video request (it seeked, or moved to another video). */
    static boolean clientGone(final Throwable e) {
        final String m = String.valueOf(e.getMessage()).toLowerCase(java.util.Locale.ROOT);
        return e instanceof IOException && (m.contains("broken pipe") || m.contains("connection reset by peer")
                || m.contains("stream is closed") || m.contains("insufficient bytes written"));
    }

    static void pause(final int attempt) {
        try {
            Thread.sleep(attempt == 1 ? 400 : 1500);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
