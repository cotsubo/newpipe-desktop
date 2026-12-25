package npd;

/**
 * What was just started goes before what can wait: until it plays, Home Media's pictures stay
 * where they are (a page of them is many times the size of what a song needs to begin, and away
 * from home they share one slow connection). They come a few at a time after that.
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
    static final long LONGEST = 10_000;
    private static final int AT_ONCE = 4;
    private final long longest;
    private long until;                  // System.nanoTime()
    private boolean starting;
    private int loading;

    PlayFirst() {
        this(LONGEST);
    }

    PlayFirst(final long longestMs) {
        this.longest = longestMs;
    }

    synchronized void starts() {
        starting = true;
        until = System.nanoTime() + longest * 1_000_000;
    }

    synchronized void plays() {
        starting = false;
        notifyAll();
    }

    /** Waits for a picture's turn; {@link #loaded} must follow. */
    synchronized void picture() throws InterruptedException {
        while (true) {
            final long left = starting ? (until - System.nanoTime()) / 1_000_000 + 1 : 0;
            if (left <= 0) {
                starting = false;
                if (loading < AT_ONCE) {
                    loading++;
                    return;
                }
            }
            wait(Math.max(0, left));     // (0: until another one is done)
        }
    }

    synchronized void loaded() {
        loading--;
        notifyAll();
    }
}
