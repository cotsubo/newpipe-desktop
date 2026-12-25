package npd;

import org.schabi.newpipe.extractor.services.home.HomePictures;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Callable;

/**
 * What was just started goes before what can wait: until it plays, Home Media's pictures stay
 * where they are (a page of them is many times the size of what a song needs to begin, and away
 * from home they share one slow connection). Those on their way already are dropped, and fetched
 * again: usually a song is started just after its list came up, while the pictures still load.
 * After that they come a few at a time, over a slow connection one after the other
 * ({@link HomePictures}). A film goes on needing the connection: they also wait while it has
 * little in store ({@link #runsLow}).
 *
 * <p>The window says when it looks something up to play it now ({@code api/stream?start=now}) and
 * when it plays ({@code POST api/started}). What never plays holds nothing up for longer than
 * {@link #LONGEST}.</p>
 *
 * <p>The window asks for these pictures under this computer's other name (app.js, {@code img}):
 * a browser has six connections to a server, and pictures that wait here would leave none for
 * the song.</p>
 */
final class PlayFirst {
    /** Long: over a very slow connection the pictures would else come in the way just the same. */
    static final long LONGEST = 30_000;
    /** For this long, once a film needs the connection. (It is looked at all the time.) */
    static final long LOW = 2_000;

    /** A picture that is here: the server's answer, and all of what came with it. */
    record Picture(HttpResponse<InputStream> answer, byte[] data) {
    }

    interface Network {
        HttpResponse<InputStream> ask(HttpRequest question) throws Exception;

        /** What comes with the answer. */
        default InputStream body(final HttpResponse<InputStream> answer) {
            return answer.body();
        }
    }

    /** A picture on its way. */
    private static final class Load {
        private final HomePictures.Turn turn;
        private Thread asking;           // waits for the server's answer
        private InputStream body;        // of that answer
        private boolean dropped;

        Load(final HomePictures.Turn turn) {
            this.turn = turn;
        }
    }

    private final long longest;
    private final HomePictures turns = new HomePictures();
    private final Set<Load> loads = new HashSet<>();
    private long until;                  // System.nanoTime()
    private boolean starting;
    private long lowUntil = System.nanoTime();

    PlayFirst() {
        this(LONGEST);
    }

    PlayFirst(final long longestMs) {
        this.longest = longestMs;
    }

    synchronized void starts() {
        starting = true;
        until = System.nanoTime() + longest * 1_000_000;
        for (final Load l : loads) {
            l.dropped = true;
            if (l.body != null) {
                close(l.body);
            } else if (l.asking != null) {
                l.asking.interrupt();
            }
        }
    }

    /** A film that plays has little in store, or one is about to begin: no more pictures for now. */
    synchronized void runsLow() {
        lowUntil = System.nanoTime() + LOW * 1_000_000;
    }

    synchronized void plays() {
        starting = false;
        notifyAll();
    }

    /** Whether something was started that doesn't play yet. */
    synchronized boolean starting() {
        return starting && System.nanoTime() < until;
    }

    /** A picture, as soon as it may come: {@code question} is made up when its turn has come. */
    Picture picture(final Callable<HttpRequest> question, final Network network) throws Exception {
        while (true) {
            final Load l = turn();
            Picture p = null;
            Exception why = null;
            final boolean here;
            try {
                p = load(l, question.call(), network);
            } catch (final Exception e) {
                why = e;
            } finally {
                here = done(l);
            }
            if (here && why != null) {
                throw why;
            }
            if (here) {
                return p;
            }
        }
    }

    private synchronized Load turn() throws InterruptedException {
        while (true) {
            final long now = System.nanoTime();
            starting = starting && until - now > 0;
            final long left = Math.max(starting ? until - now : 0, lowUntil - now);
            final HomePictures.Turn turn = left <= 0 ? turns.turn() : null;
            if (turn != null) {
                final Load l = new Load(turn);
                loads.add(l);
                return l;
            }
            wait(left <= 0 ? 50 : left / 1_000_000 + 1);
        }
    }

    private Picture load(final Load l, final HttpRequest question, final Network network) throws Exception {
        asks(l);
        final HttpResponse<InputStream> r = network.ask(question);
        l.turn.weighs(r.headers().firstValueAsLong("content-length").orElse(-1));
        final ByteArrayOutputStream all = new ByteArrayOutputStream() {
            @Override
            public synchronized void write(final byte[] b, final int off, final int len) {
                super.write(b, off, len);
                l.turn.came(len);
            }
        };
        try (InputStream in = network.body(r)) {
            answered(l, in);
            Net.copy(in, all);
        }
        return new Picture(r, all.toByteArray());
    }

    private synchronized void asks(final Load l) throws IOException {
        if (l.dropped) {
            throw new IOException("something else goes first");
        }
        l.asking = Thread.currentThread();
    }

    private synchronized void answered(final Load l, final InputStream body) {
        l.body = body;
        if (l.dropped) {
            close(body);
        }
    }

    /** Leaves its place to the next one; false: it was dropped, and has to be fetched again. */
    private synchronized boolean done(final Load l) {
        loads.remove(l);
        l.turn.done();
        notifyAll();
        if (l.dropped) {
            Thread.interrupted();        // (that was for the picture, not for what this thread does next)
        }
        return !l.dropped;
    }

    private static void close(final InputStream in) {
        try {
            in.close();
        } catch (final IOException e) {
            // closed
        }
    }
}
