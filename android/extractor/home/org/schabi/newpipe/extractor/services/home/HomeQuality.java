package org.schabi.newpipe.extractor.services.home;

import java.util.List;

/**
 * Which quality of a film to load next. A film must not stop to load, so this looks at two things:
 * how fast the connection is ({@link HomeSpeed}), and how much of the film is loaded ahead. With
 * little ahead it takes clearly less than the connection gives; with a minute or two ahead it can
 * take all of it, and sit out a slow spell without the picture getting worse. And a server that
 * has a lot to do may not make a quality as fast as it plays: a smaller one is less work.
 *
 * <p>Qualities are numbered best first, as in {@link HomeFilm#qualities()}. Both apps use these
 * rules (NewPipe Sync in the player's track selection, NewPipe Desktop for its window), and
 * FilmTest (backend/test) plays films over made-up connections with them. Not for several threads
 * at once.</p>
 */
public final class HomeQuality {
    /** Taken for the connection's speed when nothing is known about it. */
    private static final long UNKNOWN_BPS = 2_000_000;
    /** How much of the connection a film may take when it starts: speeds come and go. */
    private static final double START_SHARE = 0.6;
    /** A piece of film, in seconds. */
    private static final double PIECE = 3;
    /** How long the server takes until the first piece of another quality comes, in seconds. */
    private static final double NEW_QUALITY = 1.4;
    /** A quality that takes no more of the connection than this loads three times as fast. */
    private static final double EASY = 0.35;
    /** And with this, its pieces take less than a second: a film begins hardly sooner in less. */
    private static final double QUICK = 0.27;
    /** With less than this ahead (seconds), a quality the connection can't carry is left. */
    private static final double LOW = 15;
    /**
     * So much of what is loaded ahead (seconds) stays when a better quality takes its place: with
     * less, a film stops more often when the connection is gone again a moment later.
     */
    private static final double STAYS = 40;
    /** … and so much when that one is {@link #EASY}: there will soon be more. */
    private static final double STAYS_EASY = 12;
    /** A picture with fewer lines than this is one to get away from. */
    private static final int DECENT = 480;
    /** So many times the speed of the last change is a connection that has got better since. */
    private static final double BETTER = 1.4;
    /** Seconds after which a film begins with one piece loaded. */
    private static final double START_WAIT = 4;
    /** By then its first piece is to be here: with a player's own second, a start in five. */
    private static final double START_BY = 4;
    /** How long a film stops at least when a piece is late: until there is one more, too. */
    private static final double STOP = 2;
    /** A server that takes more of a piece's length than this to make it is hardly in time. */
    private static final double WORK = 0.85;
    /** It isn't asked for a size it couldn't make in time for this long (seconds). */
    private static final double REST = 120;
    /** An MP4's index, which is read before anything plays: about this much per second of film. */
    private static final int INDEX_BYTES = 550;

    private final List<HomeFilm.Quality> qualities;
    private final long[] bps;
    private final int top;               // the best one there is of the size that was chosen
    private int first;                   // … and allowed at the moment
    private final int last;              // the smallest
    private final double carries;        // the most of a connection that can be used
    private double heavy = 1;            // the film's real bits, of those it was thought to have
    private int at;
    private double changedAt;
    private long changedIn;              // … and the connection's speed then
    private boolean wentDown;
    private int late;                    // how far the server is behind with this quality: 2, too far
    private double took;                 // … for its last piece, in seconds
    private int managed;                 // the best one it makes in time, when it has a lot to do
    private double restsUntil;           // … and it isn't asked for a better one before that
    private boolean settled;             // it isn't the first guess any more
    private boolean begun;               // the film plays, from where it started

    /**
     * @param lines only the qualities of this size (1080: the person chose it); 0: any
     * @param most  none bigger than this size, if there is a smaller one; 0: any
     * @param gap   seconds that pass between two pieces before the next one starts to come (0
     *              when it is asked for before the last one has ended)
     */
    public HomeQuality(final HomeFilm film, final int lines, final int most, final double gap) {
        carries = (PIECE - gap) / PIECE * 0.97;
        final List<HomeFilm.Quality> list = film.qualities();
        qualities = list;
        bps = new long[list.size()];
        int from = -1;
        int to = -1;
        for (int i = 0; i < bps.length; i++) {
            bps[i] = list.get(i).bps();
            if (lines == 0 || list.get(i).lines == lines) {
                from = from < 0 ? i : from;
                to = i;
            }
        }
        last = to < 0 ? bps.length - 1 : to;
        top = Math.max(from, 0);
        at = last;
        atMost(most);
    }

    /** None bigger than this size from now on, if there is a smaller one; 0: any of them. */
    public void atMost(final int lines) {
        first = top;
        while (lines > 0 && first < last && qualities.get(first).lines > lines) {
            first++;
        }
        at = Math.max(at, first);
    }

    /** Bits per second, as heavy as this film turned out so far. */
    private double needs(final int quality) {
        return bps[quality] * heavy;
    }

    /** A piece has come, of this many bytes: some films are more work than others. */
    public void came(final int quality, final long bytes) {
        if (quality >= 0 && quality < bps.length) {
            final double was = bytes * 8 / (bps[quality] * PIECE);
            heavy = Math.max(0.85, Math.min(1.6, heavy * 0.85 + was * 0.15));
        }
    }

    /**
     * The server has made the next piece of the quality the player is on.
     *
     * @param seconds how long that took, or 0: it was there before it was asked for
     */
    public void made(final double seconds) {
        late = seconds > PIECE ? 2 : seconds > PIECE * WORK ? late + 1 : 0;
        took = seconds;
        if (late == 0) {
            managed = Math.min(managed, at);
        }
    }

    /** The next quality with a smaller picture (that is less work for the server), or the last. */
    private int smaller() {
        int to = at + 1;
        while (to < last && qualities.get(to).lines >= qualities.get(at).lines) {
            to++;
        }
        return to;
    }

    /**
     * The best quality from that one on that takes no more than {@code bits} per second, else the
     * smallest.
     */
    private int best(final double bits, final int from) {
        for (int i = Math.max(first, from); i < last; i++) {
            if (needs(i) <= bits) {
                return i;
            }
        }
        return last;
    }

    /**
     * The quality to start in on a connection of {@code speed} bits per second (0: unknown), at
     * the beginning or after a jump to a place that isn't loaded: the best one that needs clearly
     * less, so that the first piece is there quickly and the next ones stay ahead of the film.
     */
    public int startIn(final long speed) {
        return best((speed > 0 ? speed : UNKNOWN_BPS) * START_SHARE, managed);
    }

    /** It starts in that quality ({@link #startIn}): what was decided before doesn't count. */
    public void started(final int quality, final double now) {
        isOn(quality);
        changedAt = now;
        changedIn = 0;
        late = 0;
        wentDown = false;
        settled = false;
        begun = false;
    }

    /** The film plays now, from where it was started. */
    public void plays() {
        begun = true;
    }

    /**
     * The quality for the next piece.
     *
     * @param ahead  seconds of film loaded ahead of where it plays
     * @param speed  bits per second to count on ({@link HomeSpeed#bps()})
     * @param lately bits per second of the last moments ({@link HomeSpeed#lately()}), or of the
     *               piece that has just come, if that was slower
     * @param now    the time, in seconds, on any clock
     */
    public int next(final double ahead, final long speed, final long lately, final double now) {
        if (late > 1 && ahead < Math.max(LOW, took * 2.5) && at < last) {
            managed = smaller();                 // (it isn't the connection)
            restsUntil = now + REST;
            change(managed, now, speed, true);
            return at;
        }
        if (speed <= 0) {
            return at;
        }
        final int from = now < restsUntil ? managed : 0;
        final int fits = best(speed * share(ahead), from);
        final boolean easy = best(speed * EASY, from) < at;
        if (fits < at) {
            // Better: with enough loaded ahead, and time in between, or a connection that comes
            // and goes would show in the picture. Sooner where it is far from its limits, or has
            // got better since the last change.
            final double wait = !settled ? 0 : easy || speed > changedIn * BETTER ? 5
                    : wentDown && needs(fits) * 2 > speed ? 25 : 12;
            if (now - changedAt >= wait && (ahead >= 12 || ahead >= 4 && easy)) {
                change(better(ahead, speed, from, fits), now, speed, false);
            }
        } else if (at < last && (ahead < LOW && needs(at) > lately * carries
                || ahead < LOW / 2 && needs(at) > Math.min(speed, lately) * 0.75)) {
            // Worse, once what is loaded ahead is running out.
            final long bits = Math.min(speed, lately);
            final int to = Math.max(best(bits * share(ahead), from), at + 1);
            final int soon = inTime(to, ahead, bits);
            change(soon < 0 ? to : soon, now, bits, true);
        }
        return at;
    }

    /**
     * The better quality to go on with. It should also take the place of what is loaded ahead
     * ({@link #keep}): that may be a minute or two of a much smaller picture. On a connection that
     * is clearly fast again, first a decent one that loads in no time, and is on the screen in
     * no time; else the best one that needn't wait for more to be loaded ahead.
     */
    private int better(final double ahead, final long speed, final int from, final int fits) {
        final int easy = best(speed * EASY, from);
        if (ahead > STAYS_EASY + 6 && qualities.get(at).lines < DECENT
                && qualities.get(easy).lines >= DECENT) {
            return easy;
        }
        final int soon = best(speed * share(Math.min(ahead, STAYS)), from);
        return soon < at ? soon : fits;
    }

    /**
     * The best of these qualities (that one and the smaller ones) whose first piece is here
     * before the film has to stop, or -1.
     */
    private int inTime(final int from, final double ahead, final long bits) {
        for (int i = from; i <= last; i++) {
            if (NEW_QUALITY + needs(i) * PIECE * 1.2 / bits < ahead) {
                return i;
            }
        }
        return -1;
    }

    private void change(final int to, final double now, final long speed, final boolean down) {
        at = to;
        late = 0;
        changedAt = now;
        changedIn = speed;
        wentDown = down;
        settled = true;
    }

    /** How much of the connection a film may take with this many seconds of it loaded ahead. */
    private double share(final double ahead) {
        final double some = carries * 0.88;              // with half a minute
        return ahead <= 10 ? START_SHARE
                : ahead <= 30 ? START_SHARE + (ahead - 10) / 20 * (some - START_SHARE)
                : ahead <= 90 ? some + (ahead - 30) / 60 * (carries - some) : carries;
    }

    /**
     * While a piece is loading: the quality to load it in instead, when it won't be here before
     * the film has to stop (or should begin) and a smaller one would be; else the quality it is
     * loading in.
     *
     * @param ahead   seconds of film loaded ahead
     * @param bytes   how much of the piece has come
     * @param size    of how many bytes (0: unknown)
     * @param waited  seconds since it was asked for
     * @param lately  bits per second of the last moments, or of this piece, if that is slower
     */
    public int instead(final double ahead, final long bytes, final long size, final double waited,
                       final long lately, final double now) {
        if (lately <= 0 || at >= last || waited < 1) {
            return at;
        }
        final double all = size > 0 ? size : needs(at) * PIECE / 8 * 1.1;
        final double left = Math.max(0, all - bytes) * 8 / lately
                + (bytes == 0 ? Math.max(0, NEW_QUALITY - waited) : 0);
        final boolean begins = !begun && ahead < 1;
        // The film would begin with this piece, and stop again: the next one has to be smaller,
        // and none is so small that it would be here in time.
        final boolean stops = begins && needs(at) > lately * 0.75
                && inTime(at + 1, PIECE, lately) < 0;
        if (begins ? !stops && waited + left < START_BY + 0.2 : ahead > left + 0.5) {
            return at;
        }
        for (int i = at + 1; i <= last; i++) {
            final double takes = NEW_QUALITY + needs(i) * PIECE / lately;
            final boolean soon = begins ? waited + takes < START_BY : takes < ahead;
            // (what has come of this piece is lost: that has to be worth it)
            final double gains = stops ? -STOP : begins && soon ? 0 : 1;
            if (takes + gains < left
                    && (soon || needs(i) <= lately * START_SHARE || i == last)) {
                final boolean guess = !settled;
                change(i, now, lately, true);
                settled = !guess;            // (so that a film may begin: better ones can follow)
                return i;
            }
            if (begins && !stops && needs(i) <= lately * QUICK) {
                break;
            }
        }
        return at;
    }

    /**
     * Whether enough is loaded to begin playing (or to go on after a stop). One piece is, when the
     * next will come in time even if the connection falls to half its speed; else a second one is
     * worth a moment's wait, as long as the film still starts within five seconds.
     *
     * @param ahead  seconds of film loaded
     * @param speed  bits per second to count on
     * @param waited seconds since the film was asked for, or since it stopped
     */
    public boolean enough(final double ahead, final long speed, final double waited) {
        return ahead >= 2 * PIECE - 0.5
                || ahead >= PIECE - 0.5 && (waited >= START_WAIT
                        || speed > 0 && needs(at) * PIECE / (speed * 0.5) + 0.5 < ahead);
    }

    /** The quality chosen last. */
    public int now() {
        return at;
    }

    /** The player is on this quality (it chose, or the person did). */
    public void isOn(final int quality) {
        if (quality >= first && quality <= last) {
            at = quality;
        }
    }

    /**
     * How many seconds of what is loaded ahead in a worse quality to keep, now that a better one
     * was chosen; the rest is loaded again. After a slow spell nobody should have to look at a
     * small picture for two more minutes: forty seconds stay, or twelve with plenty of speed to
     * spare. All of it does when the better one takes more of the connection than a film may with
     * that much ahead, or when the server was too slow for it: it may still be.
     */
    public double keep(final int loadedIn, final double ahead, final long speed) {
        final double some = at < managed ? ahead : needs(at) <= speed * EASY ? STAYS_EASY
                : needs(at) <= speed * share(STAYS) ? STAYS : ahead;
        return loadedIn > at && ahead > some + 6 ? some : ahead;
    }

    /**
     * Whether the original file, played as it is, starts at once and stays well ahead on this
     * connection. (Its index comes before the first picture: megabytes for a long film.)
     */
    public static boolean originalFits(final long speed, final long originalBps,
                                       final long seconds) {
        return speed >= originalBps * 2.5
                && seconds * INDEX_BYTES * 8.0 / Math.max(speed, 1) <= 1.5;
    }
}
