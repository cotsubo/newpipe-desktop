package npd;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;

import org.schabi.newpipe.extractor.services.home.HomeFilm;
import org.schabi.newpipe.extractor.services.home.HomeFilms;
import org.schabi.newpipe.extractor.services.home.HomeSpeed;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpResponse;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Home Media's films for the window, in whichever quality the connection carries at the moment
 * ({@link HomeFilms}, as on the phone). The window reports how much it has loaded, and does as it
 * is told (web/film.js); the pieces it loads come through this engine.
 */
final class Films {
    /** Asks the home media server for something (a path with its query), signed in. */
    interface Server {
        HttpResponse<InputStream> get(String path) throws Exception;
    }

    record Answer(HttpResponse<InputStream> http) implements HomeFilms.Answer {
        @Override
        public int status() {
            return http.statusCode();
        }

        @Override
        public long length() {
            return http.headers().firstValueAsLong("content-length").orElse(-1);
        }

        @Override
        public InputStream body() {
            return http.body();
        }

        @Override
        public void close() throws IOException {
            http.body().close();
        }
    }

    private final HomeSpeed speed;
    private final HomeFilms films;

    /**
     * @param stopConversion tells the server that a conversion (its play session) is over
     * @param busy           whether something was started that needs the connection for itself
     */
    Films(final HomeSpeed speed, final Server server, final Consumer<String> stopConversion,
          final BooleanSupplier busy) {
        this.speed = speed;
        films = new HomeFilms(speed, new HomeFilms.Server() {
            @Override
            public HomeFilms.Answer get(final String path) throws Exception {
                return new Answer(server.get(path));
            }

            @Override
            public void over(final String conversion) {
                stopConversion.accept(conversion);
            }

            @Override
            public boolean busy() {
                return busy.getAsBoolean();
            }
        });
    }

    /** What the server sends the window, measured on its way. */
    InputStream measure(final InputStream in) {
        return films.measure(in);
    }

    /** The server's address now: the speed is about the way there. */
    void goesTo(final String address) {
        films.goesTo(address);
    }

    /**
     * A film is about to play: {start: the quality to start in, enough: whether it can begin to
     * play with one piece loaded, qualities, piece: how long its pieces are, in seconds, pieces:
     * how many, speed: of the connection}.
     *
     * @param url   the address of its list
     * @param lines the size the person chose (720), or 0: whatever the connection carries
     */
    JsonObject begin(final String url, final int lines) {
        final HomeFilm.Asked asked = HomeFilm.asked(url);
        if (asked == null) {
            throw new IllegalArgumentException("That is no film of the home media server.");
        }
        final HomeFilms.Showing s = films.begin(asked, lines, 0);
        final JsonArray list = new JsonArray();
        for (final HomeFilm.Quality q : asked.film.qualities()) {
            list.add(JsonObject.builder().value("label", q.label).value("lines", q.lines).value("width", q.width)
                    .value("bps", q.bps()).done());
        }
        return JsonObject.builder().value("start", s.quality()).value("enough", s.enoughWithOne())
                .value("qualities", list).value("piece", s.piece()).value("pieces", asked.film.pieces())
                .value("speed", speed.bps()).done();
    }

    /**
     * What to load, given what the player has: {session, on: the quality it loads, most: the size of
     * the biggest picture it plays, at: where it is, ahead: seconds loaded ahead, plays: whether it
     * moves, rate: its speed, waited: seconds it has been waiting, fixed: it stays with that quality},
     * and what happens: {came: the piece it just got}, {loading: the piece it waits for} or {jumped:
     * true}, where it starts again in "jump" of the answer before.
     *
     * <p>Comes back with {to: the quality to load (the next piece, or this one instead), keep: how
     * many of the seconds ahead stay as they are when that changes, enough: whether it can begin to
     * play, jump: the quality to start in when it goes somewhere else, idle: seconds since it asked
     * for anything, first: whether it needs the connection for itself}.</p>
     */
    JsonObject next(final JsonObject j) {
        final HomeFilms.Showing s = films.showing(j.getString("session", ""));
        if (s == null) {
            return JsonObject.builder().value("over", true).done();
        }
        final int on = j.getInt("on", s.quality());
        final double at = j.getDouble("at", 0);
        final int came = j.getInt("came", -1);
        double until = at + Math.max(0, j.getDouble("ahead", 0));
        if (came >= 0 && came * s.piece() < until + 0.5) {
            until = Math.max(until, (came + 1) * s.piece());
        }
        if (j.getInt("most", 0) > 0) {
            s.atMost(j.getInt("most"));
        }
        s.stays(j.getBoolean("fixed", false));
        s.has(on, until - at, j.getBoolean("plays", false), j.getDouble("rate", 1));
        int to = on;
        if (j.getBoolean("jumped", false)) {
            s.started(s.film().pieceAt(at), on);
        } else if (came >= 0) {
            to = s.next(came + 1);
        } else {
            to = s.instead(j.getInt("loading", -1), on);
        }
        return JsonObject.builder().value("to", to).value("keep", s.keep(on))
                .value("enough", s.enough(j.getDouble("waited", 0))).value("jump", s.jump())
                .value("speed", speed.bps()).value("idle", s.idle()).value("first", films.goesFirst()).done();
    }

    /**
     * What the window tells the server about a film (start, progress, stop) goes there under the
     * name of the conversion that is going on: that is the one the server knows it by.
     */
    void reported(final JsonObject j) {
        final String session = j.getString("playSessionId", "");
        if (!"film".equals(j.getString("kind")) || session.isEmpty()) {
            return;
        }
        final String now = films.conversion(session);
        if (now != null) {
            j.put("playSessionId", now);
        }
        if ("stop".equals(j.getString("event"))) {
            films.stopped(session);
        }
    }

    /** The film is closed: nothing of it needs to be converted any more. */
    void end(final String session) {
        films.end(session);
    }

    /** A piece the window asked for, from the server; to be closed. */
    HomeFilms.Piece piece(final HomeFilm.Asked asked, final String deviceId) throws Exception {
        return films.piece(asked, deviceId);
    }

    /** Home Media was opened: finds out how fast the connection is. */
    void test() {
        films.test(false);
    }

    void shutdown() {
        films.shutdown();
    }
}
