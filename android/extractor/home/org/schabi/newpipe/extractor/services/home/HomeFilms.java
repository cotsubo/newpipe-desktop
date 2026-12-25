package org.schabi.newpipe.extractor.services.home;

import java.io.Closeable;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/**
 * Home Media's films while they play, in whichever quality the connection carries at the moment.
 * The server converts a film as it is asked for, and its pieces pass through here. So this sees
 * how fast the connection is ({@link HomeSpeed}), decides which quality comes next
 * ({@link HomeQuality}), and asks for the next piece in time ({@link HomeNext}). The player says
 * how much of the film it has and does as it is told: ExoPlayer in NewPipe Sync (FilmPlay), the
 * window in NewPipe Desktop (npd.Films, web/film.js).
 *
 * <p>Plain Java, for any thread; the network is the app's ({@link Server}).</p>
 */
public final class HomeFilms {
    /** What the server answered. Its body hasn't been read. */
    public interface Answer extends Closeable {
        int status();

        /** Of the body, in bytes, or -1. */
        long length();

        InputStream body() throws IOException;

        /** Closes it from another thread than the one that reads it, which then fails. */
        default void cancel() throws IOException {
            close();
        }
    }

    /** The home media server, signed in. */
    public interface Server {
        /** Asks for something: a path with its query. */
        Answer get(String path) throws Exception;

        /** A conversion (its play session) isn't needed any more. */
        void over(String conversion);

        /** Whether something is loading from it, or about to, that doesn't come through here. */
        default boolean busy() {
            return false;
        }
    }

    /** A test when Home Media is opened isn't repeated within this time. */
    private static final long TEST_AGAIN_MS = 3 * 60_000;
    /** A piece has to come for this many seconds before it tells how fast the connection is. */
    private static final double TELLS = 0.5;
    /** A piece that starts to come after this many seconds only had to be made first. */
    private static final double MAKES = 1;
    /** A test that takes longer than this many seconds stands still. */
    private static final double TEST_ENDS = 8;
    /** What the pictures on one of the app's pages weigh, more or less, in bits. */
    private static final double PICTURES = 4e6;
    /** For this many seconds a film that began (or went elsewhere) goes first in any case. */
    private static final double BEGINS = 30;
    /** Jumps are in a row when each follows the one before within this many seconds. */
    private static final double IN_A_ROW = 0.5;

    private final Server server;
    private final HomeSpeed speed;
    private final HomeFilm.Conversions conversions = new HomeFilm.Conversions();
    private final ExecutorService background = Executors.newCachedThreadPool(r -> {
        final Thread t = new Thread(r, "home-films");
        t.setDaemon(true);
        return t;
    });
    private final HomeNext<Asking> next = new HomeNext<>(background);
    private final AtomicBoolean testing = new AtomicBoolean();
    private final AtomicInteger busy = new AtomicInteger();
    private volatile long testedAt;
    private volatile String way = "";
    private volatile double wait = 0.4;       // seconds until a piece starts to come
    private volatile int begun;               // how many films
    // the film that plays, and maybe the one after it, by their sessions
    private final Map<String, Showing> showings = new LinkedHashMap<>();
    // the one that was begun early, until it plays, and who has it by now
    @Nullable
    private HomeFilm.Asked early;
    private Has earlyWith = Has.NOBODY;

    private enum Has { NOBODY, THE_QUEUE, THE_PLAYER }

    public HomeFilms(final HomeSpeed speed, final Server server) {
        this.speed = speed;
        this.server = server;
    }

    private static final class Asking implements Closeable {
        private final Answer answer;
        private final double took;
        private final long at = System.nanoTime();
        private final boolean first;             // of a conversion, which had to begin (anew)

        Asking(final Answer answer, final double took, final boolean first) {
            this.answer = answer;
            this.took = took;
            this.first = first;
        }

        @Override
        public void close() throws IOException {
            answer.close();
        }
    }

    private static double now() {
        return System.nanoTime() / 1e9;
    }

    /** What the server sends, measured on its way. */
    public InputStream measure(final InputStream in) {
        return measure(in, System.nanoTime());
    }

    private InputStream measure(final InputStream in, final long came) {
        busy.incrementAndGet();
        return new FilterInputStream(speed.measure(in, came)) {
            private final AtomicBoolean open = new AtomicBoolean(true);

            @Override
            public void close() throws IOException {
                if (open.compareAndSet(true, false)) {
                    busy.decrementAndGet();
                }
                super.close();
            }
        };
    }

    /** The way to the server now, in any words: what was measured is about another one. */
    public void goesTo(final String address) {
        if (!address.equals(way)) {
            if (!way.isEmpty()) {
                speed.forget();
                testedAt = 0;
            }
            way = address;
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // What plays
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * A film is about to play.
     *
     * @param lines the size the person chose (720), or 0: whatever the connection carries
     * @param most  none bigger than this (720), or 0: up to the best
     */
    public synchronized Showing begin(final HomeFilm.Asked asked, final int lines,
                                      final int most) {
        speed.stopTest();
        next.drop();
        begun++;
        showings.remove(asked.session);
        while (showings.size() > 1) {
            showings.remove(showings.keySet().iterator().next());
        }
        final Showing s = new Showing(asked, new HomeQuality(asked.film, lines, most, 0.05),
                lines > 0);
        showings.put(asked.session, s);
        return s;
    }

    @Nullable
    public synchronized Showing showing(final String session) {
        return showings.get(session);
    }

    /** How many films have begun so far. */
    public int begun() {
        return begun;
    }

    /**
     * Whether a film needs the connection for itself: it begins, or it has little in store and
     * the connection is slow. The pictures on the app's pages wait meanwhile; a page of them would
     * take from it, for seconds, what it needs to begin or to go on.
     */
    public synchronized boolean goesFirst() {
        for (final Showing s : showings.values()) {
            if (isEarly(s.asked.session) || s.isShort()) {
                return true;
            }
        }
        return false;
    }

    /**
     * What the player tells the server about a film (start, progress) goes there under the name
     * of the conversion that is going on: the server knows it by that. Null: there is none.
     */
    @Nullable
    public String conversion(final String session) {
        synchronized (this) {
            final Showing s = showings.get(session);
            if (s != null) {
                s.heard = now();
            }
        }
        return conversions.told(session);
    }

    /** The player stopped. (The film may still be played again from there.) */
    public void stopped(final String session) {
        next.drop(session);
        conversions.stop(session);
        endThoseOver();
    }

    /** The film is closed: nothing of it needs to be converted any more. */
    public void end(final String session) {
        final List<Piece> loading;
        synchronized (this) {
            final Showing s = showings.remove(session);
            loading = s == null ? new ArrayList<>() : new ArrayList<>(s.loading);
        }
        for (final Piece p : loading) {
            p.cancel();
        }
        stopped(session);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // What is about to play
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * A film's page is open, and the film plays right after, from piece {@code n}: the server
     * begins with that one now, while the app still gets its player ready. What played until now
     * gets nothing more: this one needs the connection for itself. The player goes on with it
     * under the same name ({@link #begunAs}, {@link #play}). When it doesn't come, that is to be
     * ended ({@link #notEarly}).
     *
     * @return null when it was begun already, or the player has that film
     */
    @Nullable
    public Showing early(final HomeFilm.Asked asked, final int most, final int n,
                         final String deviceId) {
        synchronized (this) {
            for (final Showing s : showings.values()) {
                if (isSame(s.asked.film, asked.film)) {
                    return null;
                }
            }
        }
        notEarly(null);
        final Showing s;
        final int quality;
        final List<Piece> others = new ArrayList<>();
        synchronized (this) {
            for (final Showing other : showings.values()) {
                others.addAll(other.loading);
            }
            s = begin(asked, 0, most);
            quality = s.from(n);
            early = asked;
            earlyWith = Has.NOBODY;
        }
        for (final Piece p : others) {
            p.cancel();
        }
        final HomeFilm.Conversions.From from = conversions.asked(asked.session, quality, n);
        endThoseOver();
        next.ask(asked.session, asked.film.serverPath(quality, n, from.name, deviceId),
                () -> ask(asked.film, quality, n, from, deviceId));
        return s;
    }

    private static boolean isSame(final HomeFilm one, final HomeFilm other) {
        return one.folder("").equals(other.folder(""));
    }

    private boolean isEarly(final String session) {
        return early != null && early.session.equals(session);
    }

    /** Whether another film is about to play. */
    private boolean givesWay(final String session) {
        return early != null && !early.session.equals(session);
    }

    /**
     * The name to play a film under, to go on with what was begun early; or null: there is
     * nothing (or the queue has it already, and this is the same film once more).
     */
    @Nullable
    public synchronized String begunAs(final HomeFilm film) {
        if (early == null || earlyWith != Has.NOBODY || !isSame(film, early.film)) {
            return null;
        }
        earlyWith = Has.THE_QUEUE;
        return early.session;
    }

    /**
     * The player has a film now, to play it in whatever quality the connection carries; it goes
     * on with what was begun early.
     *
     * @param most none bigger than this (720), or 0: up to the best
     */
    public Showing play(final HomeFilm.Asked asked, final int most) {
        final boolean another;
        synchronized (this) {
            another = givesWay(asked.session);
        }
        if (another) {
            notEarly(null);
        }
        synchronized (this) {
            final Showing s = showings.get(asked.session);
            if (s == null) {
                return begin(asked, 0, most);
            }
            s.atMost(most);
            if (isEarly(asked.session)) {
                earlyWith = Has.THE_PLAYER;
            }
            return s;
        }
    }

    /**
     * What was begun early isn't wanted after all; unless the player has it by now: then it is
     * like any other film.
     *
     * @param only when it is this one, or null: whichever
     */
    public void notEarly(@Nullable final String only) {
        final String session;
        synchronized (this) {
            if (early == null || only != null && !isEarly(only)) {
                return;
            }
            session = early.session;
            early = null;
            if (earlyWith == Has.THE_PLAYER) {
                return;
            }
        }
        end(session);
    }

    /** What the server knows as {@code id} plays, but not as a film in all its sizes. */
    public void otherwise(@Nullable final String id) {
        synchronized (this) {
            if (early == null || !early.film.id().equalsIgnoreCase(id)) {
                return;
            }
        }
        notEarly(null);
    }

    /**
     * The player is closed, whatever it had open. What was begun early and hasn't played yet goes
     * on: an app may make a player and close it again before it makes the one that plays.
     */
    public void endAll() {
        final List<String> sessions;
        synchronized (this) {
            earlyWith = Has.NOBODY;
            sessions = new ArrayList<>(showings.keySet());
            if (early != null) {
                sessions.remove(early.session);
            }
        }
        for (final String session : sessions) {
            end(session);
        }
    }

    /** The server needn't go on with these. */
    private void endThoseOver() {
        for (final String conversion : conversions.over()) {
            background.execute(() -> server.over(conversion));
        }
    }

    /** One film, as the player sees it. */
    public final class Showing {
        private final HomeFilm.Asked asked;
        private final HomeQuality rules;
        private final double piece;
        private final boolean picked;             // the person chose its size
        private final List<Piece> loading = new ArrayList<>();
        private double since;                     // when it began, or went elsewhere
        private double lastPiece = now();         // when a piece was asked for last, or was over
        private int asksFor = -1;                 // the piece that was asked for last
        private double jumped = now() - IN_A_ROW;     // when that wasn't the next one, last
        // the last piece the server sent: from which conversion, and when it had made it
        private String madeBy = "";
        private int madeLast;
        private double madeAt;
        // the quality for the next piece, chosen while the end of the one before is still coming
        private int decidedFor = -1;
        private int decided;
        // as the player said last
        private boolean told;                     // it does (Apple's own player doesn't)
        private double heard = now();
        private double ahead;                     // seconds until it runs out of film
        private double rate = 1;                  // its speed
        private boolean plays;
        private boolean fixed;                    // a quality was picked in the player's own menu

        private Showing(final HomeFilm.Asked asked, final HomeQuality rules,
                        final boolean picked) {
            this.asked = asked;
            this.rules = rules;
            this.picked = picked;
            this.piece = asked.film.pieceMicros(1000) / 1e9;
            started(-1, rules.startIn(speed.bps()));
        }

        public HomeFilm film() {
            return asked.film;
        }

        public String session() {
            return asked.session;
        }

        /** How long its pieces are, in seconds. */
        public double piece() {
            return piece;
        }

        /** The quality the player is on, or was told to load. */
        public int quality() {
            synchronized (HomeFilms.this) {
                return rules.now();
            }
        }

        /**
         * What the player has.
         *
         * @param on      the quality it loads
         * @param seconds of film loaded after the place it is at
         * @param moves   whether it plays (and isn't waiting)
         * @param faster  its speed: twice as fast needs twice the bits
         */
        public void has(final int on, final double seconds, final boolean moves,
                        final double faster) {
            synchronized (HomeFilms.this) {
                told = true;
                heard = now();
                rate = Math.max(0.25, faster);
                plays = moves;
                ahead = Math.max(0, seconds) / rate;
                rules.isOn(on);
            }
        }

        /** None bigger than this size: that is all the device can show, say. 0: any of them. */
        public void atMost(final int lines) {
            synchronized (HomeFilms.this) {
                rules.atMost(lines);
                if (decided < rules.now()) {
                    decidedFor = -1;
                }
            }
        }

        /** Whether the person picked a quality in the player's own menu: then it stays. */
        public void stays(final boolean yes) {
            synchronized (HomeFilms.this) {
                fixed = yes;
            }
        }

        private long carries() {
            return Math.round(speed.bps() / rate);
        }

        /** The quality to start in at a place that isn't loaded. */
        public int jump() {
            synchronized (HomeFilms.this) {
                return fixed ? rules.now() : rules.startIn(carries());
            }
        }

        /** It loads from another place now, from piece {@code n} on, in that quality. */
        public void started(final int n, final int quality) {
            synchronized (HomeFilms.this) {
                decidedFor = -1;
                if (Math.abs(asksFor - n) > 1) {
                    asksFor = -1;              // what is on its way is of no use any more
                }
                since = now();
                rules.started(quality, since);
            }
        }

        /** The quality for piece {@code n}, the next one. (The answer stays the same for it.) */
        public int next(final int n) {
            synchronized (HomeFilms.this) {
                return decide(n, ahead, speed.lately());
            }
        }

        /**
         * It goes on at piece {@code n} with nothing loaded there: the quality to load it in, and
         * from then on it is as if the film started. (The answer stays the same for this piece.)
         */
        public int from(final int n) {
            synchronized (HomeFilms.this) {
                if (decidedFor != n) {
                    final int quality = jump();
                    started(n, quality);
                    comes(n, quality);
                }
                rules.isOn(decided);
                return decided;
            }
        }

        /** Piece {@code n} is to come in that quality, whatever {@link #next} would say. */
        public void comes(final int n, final int quality) {
            synchronized (HomeFilms.this) {
                decidedFor = n;
                decided = quality;
            }
        }

        private int decide(final int n, final double before, final double comes) {
            if (decidedFor != n) {
                final int on = rules.now();
                decided = fixed ? on : rules.next(before, carries(), Math.round(comes / rate),
                        now());
                if (n > asked.film.lastToBegin()) {
                    decided = Math.max(decided, on);        // (a better one isn't worth it now)
                }
                decidedFor = n;
            }
            rules.isOn(decided);
            return decided;
        }

        /**
         * The quality to load piece {@code n} in, which the player is waiting for in quality
         * {@code on}: another one when it won't be here in time.
         */
        public int instead(final int n, final int on) {
            synchronized (HomeFilms.this) {
                int to = on;
                for (final Piece p : loading) {
                    if (!fixed && p.asked.piece == n && p.asked.quality == on && !p.isWhole()
                            && (plays || p.tells())) {
                        final double gives = p.comes();
                        to = rules.instead(ahead, p.got, p.size, now() - p.at,
                                Math.round(gives / rate), now());
                        if (to != on) {
                            speed.only(gives);
                            comes(n, to);
                        }
                        break;
                    }
                }
                rules.isOn(to);
                return to;
            }
        }

        /**
         * How many of the seconds loaded in quality {@code on} stay, now that the next piece
         * comes in another one; the rest is loaded again.
         */
        public double keep(final int on) {
            synchronized (HomeFilms.this) {
                return rules.keep(on, ahead, carries()) * rate;
            }
        }

        /** Whether the film can begin to play, or go on, after that many seconds of waiting. */
        public boolean enough(final double waited) {
            synchronized (HomeFilms.this) {
                final boolean yes = rules.enough(ahead, carries(), waited);
                if (yes) {
                    rules.plays();
                    if (isEarly(asked.session)) {
                        early = null;            // it plays: like any other from now on
                    }
                }
                return yes;
            }
        }

        /** The same for a film that isn't loading yet: once one piece is there. */
        public boolean enoughWithOne() {
            synchronized (HomeFilms.this) {
                return rules.enough(piece, speed.bps(), 0);
            }
        }

        /** Seconds since anything was asked for. */
        public double idle() {
            synchronized (HomeFilms.this) {
                return loading.isEmpty() ? now() - lastPiece : 0;
            }
        }

        /** The piece on its way isn't wanted any more: whoever reads it is told so at once. */
        public void cancel(final int n) {
            final List<Piece> those = new ArrayList<>();
            synchronized (HomeFilms.this) {
                for (final Piece p : loading) {
                    if (p.asked.piece == n) {
                        those.add(p);
                    }
                }
            }
            for (final Piece p : those) {
                p.cancel();
            }
        }

        /** It asks for piece {@code n}: whether that is a jump, right after another one. */
        private boolean jumpsAgain(final int n) {
            final boolean jumps = n != asksFor && n != asksFor + 1;
            final boolean again = jumps && now() - jumped < IN_A_ROW;
            if (jumps) {
                jumped = now();
            }
            asksFor = n;
            return again;
        }

        /** The server sends piece {@code n}: whether it makes them as fast as they are needed. */
        private void made(final int n, final String conversion, final Asking piece) {
            final double at = piece.at / 1e9;
            if (n == madeLast + 1 && conversion.equals(madeBy) && !piece.first) {
                // (what it has ready comes at once; and it doesn't hurry when it isn't asked)
                rules.made(piece.took < MAKES || at - piece.took - madeAt > this.piece / rate ? 0
                        : (at - madeAt) * rate);
            }
            madeBy = conversion;
            madeLast = n;
            madeAt = at;
        }

        private double aheadNow() {
            return Math.max(0, ahead - (plays ? now() - heard : 0));
        }

        /**
         * Whether it has less in store than four pieces and what plays while the pictures of a
         * page come. (After its first moments that matters only where they take more than a
         * second; and in a size that was picked it may never have more.)
         */
        private boolean isShort() {
            final double pictures = PICTURES / Math.max(speed.bps(), 1e5);       // seconds
            return now() - heard < 5 && asksFor < asked.film.pieces() - 1
                    && aheadNow() < 4 * piece + pictures
                    && (now() - since < BEGINS || pictures > 1 && !picked && !fixed);
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Its pieces
    //////////////////////////////////////////////////////////////////////////*/

    /** One piece on its way from the server to the player. */
    public final class Piece implements Closeable {
        private final HomeFilm.Asked asked;
        private final String deviceId;
        private final double at = now();
        private double began;
        private volatile Answer answer;
        private volatile boolean cancelled;
        private long size;
        private volatile long got;
        private InputStream body;

        private Piece(final HomeFilm.Asked asked, final String deviceId) {
            this.asked = asked;
            this.deviceId = deviceId;
        }

        /** As the server answered (its body is to be read from {@link #body}). */
        public Answer answer() {
            return answer;
        }

        public InputStream body() {
            return body;
        }

        private void begin(final Asking asking) throws IOException {
            final Answer from = asking.answer;
            answer = from;
            began = now();
            size = from.status() == 200 ? Math.max(0, from.length()) : 0;
            body = new FilterInputStream(measure(from.body(), asking.at)) {
                @Override
                public int read() throws IOException {
                    final byte[] one = new byte[1];
                    return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
                }

                @Override
                public int read(@Nonnull final byte[] b, final int off, final int len)
                        throws IOException {
                    final int n = super.read(b, off, len);
                    if (n > 0) {
                        got += n;
                        // (it would take its share of the connection from this one)
                        if (size > 0 && (size - got) * 8 <= comes() * Math.min(wait, 1)) {
                            askNext();
                        }
                    }
                    return n;
                }
            };
            checkWanted();
        }

        /** Goes no further with one that isn't wanted any more. */
        private void checkWanted() throws IOException {
            if (cancelled) {
                throw new IOException("cancelled");
            }
        }

        private boolean isWhole() {
            return size > 0 && got >= size;
        }

        private boolean tells() {
            return began > 0 && now() - began > TELLS;
        }

        /**
         * How fast it comes (bits per second): no faster than it did so far, once that can be
         * told, whatever the connection gave before.
         */
        private double comes() {
            return Math.min(speed.lately(), tells() ? got * 8 / (now() - began) : Double.MAX_VALUE);
        }

        /**
         * The end of this piece is coming: by the time it is here, the next one can be on its
         * way, in the quality it will be wanted in.
         */
        private void askNext() {
            final int n = asked.piece + 1;
            int quality = asked.quality;
            synchronized (HomeFilms.this) {
                final Showing s = showings.get(asked.session);
                if (n >= asked.film.pieces() || s == null || givesWay(asked.session)
                        || s.asksFor != asked.piece) {      // (it goes on somewhere else)
                    return;
                }
                if (s.told) {
                    final double ahead = s.aheadNow() + s.piece / s.rate;
                    s.rules.isOn(asked.quality);
                    quality = s.decide(n, ahead, comes());
                    if (ahead > 90 || s.rules.keep(asked.quality, ahead, s.carries()) < ahead - 1) {
                        return;      // there is time, or some of what is loaded comes again
                    }
                }
            }
            final int in = quality;
            final HomeFilm.Conversions.From from = conversions.next(asked.session, in, n);
            if (from != null) {
                next.ask(asked.session, asked.film.serverPath(in, n, from.name, deviceId),
                        () -> ask(asked.film, in, n, from, deviceId));
            }
        }

        /** Whether it broke off because it isn't wanted any more. */
        public boolean isCancelled() {
            return cancelled;
        }

        private void cancel() {
            cancelled = true;
            final Answer a = answer;
            if (a != null) {
                try {
                    a.cancel();
                } catch (final IOException e) {
                    // it is over either way
                }
            }
        }

        @Override
        public void close() throws IOException {
            synchronized (HomeFilms.this) {
                final Showing s = showings.get(asked.session);
                if (s != null) {
                    s.loading.remove(this);
                    s.lastPiece = now();
                    if (isWhole()) {
                        s.rules.came(asked.quality, size);
                    }
                }
            }
            if (body != null) {
                body.close();
            }
            if (answer != null) {
                answer.close();
            }
        }
    }

    /**
     * Asks the server for piece {@code n} of that film. A conversion can't begin near the film's
     * end: there, it begins with an earlier piece, and comes to this one.
     */
    private Asking ask(final HomeFilm film, final int quality, final int n,
                       final HomeFilm.Conversions.From from, final String deviceId)
            throws Exception {
        final double asked = now();
        final int begins = film.lastToBegin();
        if (from.begins && n > begins) {
            server.get(film.serverPath(quality, begins, from.name, deviceId)).close();
        }
        return new Asking(server.get(film.serverPath(quality, n, from.name, deviceId)),
                now() - asked, from.begins);
    }

    /**
     * A piece the player asked for, from the server; to be closed. When it jumps on and on (the
     * slider is dragged, or a key is held), the server isn't asked to begin at every place on the
     * way, which would keep it busy for long: only at the first one, and at the last.
     */
    public Piece piece(final HomeFilm.Asked asked, final String deviceId) throws Exception {
        synchronized (this) {
            if (givesWay(asked.session)) {
                throw new IOException("another film is about to play");
            }
        }
        final Piece p = new Piece(asked, deviceId);
        final List<Piece> left = new ArrayList<>();
        final boolean another;
        synchronized (this) {
            final Showing s = showings.get(asked.session);
            another = s != null && s.jumpsAgain(asked.piece) && s.told;
            if (s != null) {
                for (final Piece other : s.loading) {
                    if (s.told && !other.isWhole()) {
                        other.cancelled = true;
                        left.add(other);
                    }
                }
                s.loading.add(p);
            }
        }
        for (final Piece other : left) {
            other.cancel();                     // (the player loads one at a time: it gave these up)
        }
        try {
            while (another && !p.cancelled && now() - p.at < IN_A_ROW) {
                Thread.sleep(20);               // (is this the last one?)
            }
            final HomeFilm.Conversions.From from;
            synchronized (this) {
                p.checkWanted();
                from = conversions.asked(asked.session, asked.quality, asked.piece);
            }
            endThoseOver();
            Asking asking = next.take(asked.film.serverPath(asked.quality, asked.piece, from.name,
                    deviceId));
            if (asking != null && asking.answer.status() != 200) {
                asking.close();
                asking = null;
            }
            if (asking == null) {
                p.checkWanted();                   // (what it comes from may be over by now)
                asking = ask(asked.film, asked.quality, asked.piece, from, deviceId);
            }
            if (asking.answer.status() == 200) {
                conversions.came(asked, from.name);
                synchronized (this) {
                    final Showing s = showings.get(asked.session);
                    if (s != null) {
                        s.made(asked.piece, from.name, asking);
                    }
                }
            }
            if (!asking.first) {                // (a new conversion takes longer to begin)
                wait = wait * 0.7 + Math.min(asking.took, 2) * 0.3;
            }
            p.begin(asking);
            return p;
        } catch (final Exception e) {
            p.close();
            throw e;
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The speed
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * Home Media was opened: finds out how fast the connection is, so that a film can start in
     * the right quality. The page's own pictures go first, and may tell already.
     *
     * @param sparing whether bytes cost money here
     */
    public void test(final boolean sparing) {
        if (!testing.compareAndSet(false, true)) {
            return;
        }
        final int stops = speed.stops();
        background.execute(() -> {
            try {
                for (int i = 0; i < 30 && (i < 3 || loading()); i++) {
                    Thread.sleep(200);
                }
                if (loading() || filmShowing() || speed.stops() != stops || speed.known()
                        && (sparing || System.currentTimeMillis() - testedAt < TEST_AGAIN_MS)) {
                    return;
                }
                try (Answer a = server.get(HomeSpeed.testPath(sparing))) {
                    final Future<?> limit = background.submit(() -> {
                        Thread.sleep((long) (TEST_ENDS * 1000));
                        a.cancel();
                        return null;
                    });
                    try {
                        if (a.status() == 200) {
                            speed.test(a.body(), stops);
                            testedAt = System.currentTimeMillis();
                        }
                    } finally {
                        limit.cancel(true);
                    }
                }
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (final Exception e) {
                // there is no answer now: the film's own pieces will tell
            } finally {
                testing.set(false);
            }
        });
    }

    private boolean loading() {
        return busy.get() > 0 || server.busy();
    }

    private synchronized boolean filmShowing() {
        for (final Showing s : showings.values()) {
            if (now() - s.heard < 20) {
                return true;
            }
        }
        return false;
    }

    public void shutdown() {
        next.drop();
        background.shutdownNow();
    }
}
