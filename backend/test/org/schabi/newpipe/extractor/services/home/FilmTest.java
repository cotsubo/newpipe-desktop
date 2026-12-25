package org.schabi.newpipe.extractor.services.home;

import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.function.DoubleUnaryOperator;
import java.util.function.LongSupplier;

/**
 * Home Media's films in several qualities, without a server or a player: the lists HomeFilm makes,
 * what HomeSpeed measures, and films played with HomeQuality's rules over made-up connections
 * (how soon they start, whether they stop to load, how good the picture is).
 * Run: bash backend/test/run.sh, or with "table" to see every connection.
 */
public final class FilmTest {
    private static int failed;
    private static int passed;

    private FilmTest() {
    }

    public static void main(final String[] args) throws Exception {
        final Fast still = new Fast();
        still.stands = true;
        still.films.test(false);
        lists();
        sizes();
        places();
        speeds();
        opened();
        early();
        first();
        players();
        ending();
        slower();
        again(args.length > 0);
        pages();
        sound();
        films(args.length > 0);
        standing(still);
        System.out.println("films: " + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ------------------------------------------------------------------ the lists

    private static final String ID = "0123456789abcdef0123456789abcdef";

    private static HomeFilm film(final int width, final int height, final double fps, final String codec,
                                 final long bps, final double seconds) throws Exception {
        final JsonObject source = JsonParser.object().from("{\"Id\":\"" + ID + "\",\"RunTimeTicks\":"
                + Math.round(seconds * 1e7) + "}");
        final JsonObject video = JsonParser.object().from(String.format(Locale.ROOT, "{\"Codec\":\"%s\",\"Width\":%d,"
                + "\"Height\":%d,\"RealFrameRate\":%.6f,\"BitRate\":%d}", codec, width, height, fps, bps));
        return HomeFilm.of(source, source, video, JsonParser.object().from("{\"Index\":1}"));
    }

    private static String qualities(final HomeFilm f) {
        final StringBuilder s = new StringBuilder();
        for (final HomeFilm.Quality q : f.qualities()) {
            s.append(s.length() == 0 ? "" : " ").append(q.width).append('x').append(q.height).append('@')
                    .append(q.bps() / 1000);
        }
        return s.toString();
    }

    /** What the list says has to be what comes: read from the server's pieces for every shape of picture in the library (2026-12-25). */
    private static void sizes() throws Exception {
        for (final String[] came : new String[][] {
                {"1920x1080", "1280x720 852x480 640x360 426x240 256x144"},
                {"1920x818", "1280x544 854x364 640x272 426x180 256x108"},
                {"1920x800", "1280x532 854x356 640x266 426x178 256x106"},
                {"1920x798", "1280x532 854x354 640x266 426x176 256x106"},
                {"1728x1080", "1152x720 768x480 576x360 384x240 230x144"},
                {"720x404", "640x358 426x238 256x144"}}) {
            final int w = Integer.parseInt(came[0].split("x")[0]);
            final StringBuilder said = new StringBuilder();
            for (final HomeFilm.Quality q : film(w, Integer.parseInt(came[0].split("x")[1]), 23.976, "h264", 5_200_000, 600).qualities()) {
                said.append(q.width < w ? " " + q.width + "x" + q.height : "");
            }
            check("the sizes the server makes of " + came[0], said.toString().trim(), came[1]);
        }
    }

    private static void lists() throws Exception {
        final HomeFilm film = film(1920, 1080, 23.976025, "hevc", 5_200_000, 5940);
        check("a film's qualities", qualities(film), "1920x1080@7411 1920x1080@3526 1280x720@2206 852x480@1290 640x360@795 426x240@395 256x144@252");
        check("the server gives H.264 no more bits than it had", qualities(film(1920, 1080, 23.81, "h264", 5_200_000, 600)),
                "1920x1080@5981 1920x1080@3526 1280x720@2206 852x480@1290 640x360@795 426x240@395 256x144@252");
        check("sizes to choose from", film.sizes().toString(), "[1080, 720, 480, 360, 240, 144]");
        // 72 pictures: measured on the server, piece 617 starts at 1852.851 s
        check("a piece is a whole number of pictures", film.pieceMicros(617), 1_852_850_921L);
        check("pieces of a 99-minute film", film.pieces(), 1978);

        final HomeFilm.Asked all = HomeFilm.asked("https://home.example" + film.folder("s1") + "film.m3u8?x=1");
        check("the list of qualities is known by its address", all != null && all.quality == -1 && all.piece == -1, true);
        check("it names all of them", all.list().split("#EXT-X-STREAM-INF").length - 1, 7);
        check("with their size", all.list().contains("BANDWIDTH=2206000,RESOLUTION=1280x720,CODECS=\"avc1.640029,mp4a.40.2\",CLOSED-CAPTIONS=NONE\n2.m3u8"), true);
        check("for Apple's own player: the one to begin with first", all.list(3, 0).replaceAll("(?m)^#.*\n", ""),
                "3.m3u8\n0.m3u8\n1.m3u8\n2.m3u8\n4.m3u8\n5.m3u8\n6.m3u8\n");
        check("and only the size that was chosen", all.list(2, 1080).replaceAll("(?m)^#.*\n", ""), "0.m3u8\n1.m3u8\n");
        final String two = HomeFilm.asked(film.folder("s1") + "2.m3u8").list();
        check("a quality's list has every piece", two.split("#EXTINF").length - 1, 1978);
        check("at its place", two.contains("#EXTINF:3.003000,\n2/0.ts\n") || two.contains("#EXTINF:3.002997,\n2/0.ts\n"), true);
        double sum = 0;
        for (final String line : two.split("\n")) {
            sum += line.startsWith("#EXTINF:") ? Double.parseDouble(line.substring(8, line.length() - 1)) : 0;
        }
        check("the pieces are as long as the film", Math.abs(sum - 5940) < 0.5, true);
        check("a list is small", two.length() < 60_000, true);

        final HomeFilm.Asked piece = HomeFilm.asked(film.folder("s1") + "2/617.ts");
        check("a piece is known by its address", piece.quality + " " + piece.piece + " " + piece.session, "2 617 s1");
        final String at = film.serverPath(piece.quality, piece.piece, "s1q2", "my mac");
        check("where the server has it", at.startsWith("/Videos/" + ID + "/hls1/main/617.ts?"), true);
        check("  in this quality", at.contains("&VideoBitrate=1800000&") && at.contains("&MaxWidth=1280&MaxHeight=720&"), true);
        check("  from its own conversion", at.contains("&PlaySessionId=s1q2&") && at.contains("&DeviceId=my+mac&"), true);
        check("  at its time", at.contains("&runtimeTicks=18528509210&"), true);
        check("no such quality", HomeFilm.asked(film.folder("s1") + "9.m3u8") == null, true);
        check("no such piece", HomeFilm.asked(film.folder("s1") + "2/1978.ts") == null, true);
        check("not one of ours", HomeFilm.asked("/Videos/" + ID + "/main.m3u8?a=b") == null, true);

        // what the server makes of it (it shrinks a picture that has too few bits for its size)
        check("30 pictures a second: 1080p needs more", qualities(film(1920, 1080, 30.0025, "h264", 8_000_000, 600)),
                "1920x1080@7411 1280x720@3526 1280x720@2206 852x480@1290 640x360@795 426x240@395 256x144@252");
        check("not many more bits than the original has", qualities(film(1920, 1080, 23.81, "h264", 2_100_000, 600)),
                "1920x1080@3655 1280x720@2206 852x480@1290 640x360@795 426x240@395 256x144@252");
        check("a still picture has to be readable", qualities(film(1920, 1080, 30, "h264", 200_000, 600)),
                "1920x1080@520 426x240@395");
        check("a video with few bits stays as big as it is", qualities(film(1920, 1080, 30, "h264", 516_000, 600)),
                "1920x1080@1042 640x360@795 426x240@395 256x144@252");
        check("a lecture with a still picture: one quality, all of it", qualities(film(1920, 1080, 30, "h264", 60_000, 600)),
                "1920x1080@465");
        check("a wide film", qualities(film(1920, 800, 23.976, "h264", 2_600_000, 600)),
                "1920x800@4480 1920x800@3526 1280x532@2206 854x356@1290 640x266@795 426x178@395 256x106@252");
        check("a small old video", qualities(film(720, 404, 29.97, "h264", 900_000, 600)), "640x358@795 426x238@395 256x144@252");
        check("a tiny one", qualities(film(320, 240, 30, "h264", 300_000, 600)), "320x240@685 320x240@395 192x144@252");
        check("4K", film(3840, 2160, 24, "hevc", 20_000_000, 600).sizes().toString(), "[1080, 720, 480, 360, 240, 144]");
        check("a song is no film", HomeFilm.of(new JsonObject(), new JsonObject(), null, null) == null, true);

        // conversions on the server
        final long[] seconds = {0};
        final HomeFilm.Conversions c = new HomeFilm.Conversions(() -> seconds[0] * 1_000_000_000L);
        check("one conversion", ask(c, "a", 3, 10) + ", told of " + c.told("a"), "aq3 begins, over [], told of aq3");
        c.came(piece(film, "a", 3, 10), "aq3");
        check("it goes on", ask(c, "a", 3, 11), "aq3, over []");
        check("asked for once more, for it didn't come", ask(c, "a", 3, 11), "aq3, over []");
        c.came(piece(film, "a", 3, 11), "aq3");
        check("another quality: the old one goes on for a moment", ask(c, "a", 1, 12), "aq1 begins, over []");
        for (int n = 12; n < 15; n++) {
            c.came(piece(film, "a", 1, n), "aq1");
            check("  piece " + (n + 1), ask(c, "a", 1, n + 1), n < 14 ? "aq1, over []" : "aq1, over [aq3]");
        }
        check("only once", ask(c, "a", 1, 15), "aq1, over []");
        final HomeFilm.Conversions.From early = c.next("a", 3, 16);
        check("the first quality again: a new one, for the server deletes the old one's pieces", early.name + " " + early.begins, "aq3_1 true");
        check("  and that is the one the player gets", ask(c, "a", 3, 16), "aq3_1 begins, over []");
        c.came(piece(film, "a", 3, 16), "aq3_1");
        check("ahead: the same, which begins there", ask(c, "a", 3, 400), "aq3_1 begins, over []");
        c.came(piece(film, "a", 3, 400), "aq3_1");
        c.came(piece(film, "a", 3, 401), "aq3_1");
        check("back a little: it has that", ask(c, "a", 3, 400), "aq3_1, over []");
        check("back to before it: another one", ask(c, "a", 3, 399), "aq3_2 begins, over [aq3_1, aq1]");
        c.came(piece(film, "a", 3, 399), "aq3_2");
        seconds[0] += 45;
        check("a pause", ask(c, "a", 3, 400), "aq3_2, over []");
        c.came(piece(film, "a", 3, 400), "aq3_2");
        seconds[0] += 45;
        c.told("a");
        seconds[0] += 45;
        check("a longer one, but the server was told that this plays", ask(c, "a", 3, 401), "aq3_2, over []");
        c.came(piece(film, "a", 3, 401), "aq3_2");
        seconds[0] += 55;
        check("one that is too long: the server has deleted it all", ask(c, "a", 3, 402), "aq3_3 begins, over [aq3_2]");
        check("another film: the last one's are stopped", ask(c, "b", 2, 0), "bq2 begins, over [aq3_3]");
        check("  nothing more for the last one", c.next("a", 3, 403) == null, true);
        c.stop("a");
        check("not the film playing", c.over() + " " + c.told("a") + " " + c.told("b"), "[] null bq2");
        c.stop("b");
        check("the end", c.over() + " " + c.told("b"), "[bq2] null");
        check("it is played again: a new one", ask(c, "b", 2, 0), "bq2_1 begins, over []");
        check("back to the first film", ask(c, "a", 1, 0), "aq1_1 begins, over [bq2_1]");
        check("a jump before that came: the server would finish it first", ask(c, "a", 1, 200), "aq1_2 begins, over [aq1_1]");
        check("  and another one", ask(c, "a", 1, 500), "aq1_3 begins, over [aq1_2]");
        check("  that piece again", ask(c, "a", 1, 500), "aq1_3 begins, over []");
        c.came(piece(film, "a", 1, 500), "aq1_3");
        check("  the next one", ask(c, "a", 1, 501), "aq1_3, over []");
        check("a jump from there", ask(c, "a", 1, 900), "aq1_3 begins, over []");
        c.came(piece(film, "a", 1, 501), "aq1_3");
        check("  a piece from before it comes late: it still begins", ask(c, "a", 1, 900), "aq1_3 begins, over []");
        check("another jump", ask(c, "a", 1, 1200), "aq1_4 begins, over [aq1_3]");
        c.came(piece(film, "a", 1, 900), "aq1_3");
        check("  the last place comes late, from the one that is over", ask(c, "a", 1, 1200), "aq1_4 begins, over []");
        c.came(piece(film, "a", 1, 1200), "aq1_4");
        check("  the next piece", ask(c, "a", 1, 1201), "aq1_4, over []");
    }

    private static String ask(final HomeFilm.Conversions c, final String session, final int quality, final int n) {
        final HomeFilm.Conversions.From from = c.asked(session, quality, n);
        return from.name + (from.begins ? " begins" : "") + ", over " + c.over();
    }

    /** Where a film is played from, and which conversion its pieces come from. */
    private static void places() throws Exception {
        final HomeFilm film = film(1920, 1080, 23.976, "hevc", 5_200_000, 5940);
        final Fast server = new Fast();
        final HomeFilms.Showing s = server.films.play(any(film, "a1"), 0);
        for (final int n : new int[]{600, 601, 602, 601, 600, 601, 610, 1000, 1001}) {
            loads(server, film, "a1", 4, n);
        }
        check("on from there, back within that, and ahead: the same conversion", server.pieces().replaceAll("a1q4, ", ""),
                "600 601 602 601 600 601 610 1000 1001 over: []");
        loads(server, film, "a1", 4, 601);
        check("back before it: another one", server.pieces(1).replaceAll(".* 1001 ", ""), "a1q4, 601 a1q4_1, over: [a1q4]");
        loads(server, film, "a1", 4, 602);
        loads(server, film, "a1", 4, 1001);
        check("to where it was before: the conversion goes there", server.pieces(1).replaceAll(".* 601 ", ""),
                "a1q4_1, 602 a1q4_1, 1001 a1q4_1, over: [a1q4]");
        check("  that is its name now", server.films.conversion("a1"), "a1q4_1");
        // a piece from the old place is still coming
        try (HomeFilms.Piece old = server.films.piece(piece(film, "a1", 4, 1002), "phone")) {
            s.has(4, 3, true, 1);
            loads(server, film, "a1", 4, 300);
            while (old.body().read(new byte[100_000]) > 0) {
                // … until its end
            }
        }
        Thread.sleep(100);
        check("a jump: nothing more is asked for the old place", server.pieces(2).replaceAll(".* 1002 ", ""),
                "a1q4_1, 300 a1q4_2, over: [a1q4, a1q4_1]");
        jumps(film);
    }

    /** The slider is dragged, or a key is held: jump after jump, while the server still begins. */
    private static void jumps(final HomeFilm film) throws Exception {
        final Fast server = new Fast();
        server.films.play(any(film, "b1"), 0).has(4, 0, false, 1);
        loads(server, film, "b1", 4, 20);
        Thread.sleep(600);
        server.begins = 1500;
        final List<Thread> all = new ArrayList<>();
        final List<Integer> came = java.util.Collections.synchronizedList(new ArrayList<>());
        for (int n = 100; n <= 900; n += 100) {
            final int to = n;
            all.add(new Thread(() -> {
                if (loads(server, film, "b1", 4, to)) {
                    came.add(to);
                }
            }));
            all.get(all.size() - 1).start();
            Thread.sleep(100);
        }
        final long last = System.nanoTime();
        for (final Thread t : all) {
            t.join();
        }
        final double took = (System.nanoTime() - last) / 1e9 + 0.1;
        check("jump after jump: the server begins at the first place and at the last", came + " " + server.pieces(1),
                "[900] 20 b1q4, 100 b1q4, 900 b1q4_1, over: [b1q4]");
        check("  which takes half a second longer (" + round(took) + " s)", took > 1.9 && took < 2.5, true);
        final long one = System.nanoTime();
        loads(server, film, "b1", 4, 50);
        final double alone = (System.nanoTime() - one) / 1e9;
        check("  a jump alone doesn't (" + round(alone) + " s)", alone < 1.8, true);
        server.begins = 0;
        loads(server, film, "b1", 4, 400);
        final long next = System.nanoTime();
        loads(server, film, "b1", 5, 400);
        loads(server, film, "b1", 5, 401);
        final double smaller = (System.nanoTime() - next) / 1e9;
        check("  nor the same piece in another size, or the next one (" + round(smaller) + " s)", smaller < 0.2, true);
    }

    // ------------------------------------------------------------------ the speed

    /** A connection: bits per second at a time (seconds). Reading from it takes time. */
    private static final class Line {
        final DoubleUnaryOperator bps;
        double t;

        Line(final DoubleUnaryOperator bps) {
            this.bps = bps;
        }

        long nanos() {
            return Math.round(t * 1e9);
        }

        InputStream stream(final long size, final Runnable everyRead) {
            return new InputStream() {
                private long left = size;

                @Override
                public int read() {
                    throw new UnsupportedOperationException();
                }

                @Override
                public int read(final byte[] b, final int off, final int len) {
                    if (left <= 0) {
                        return -1;
                    }
                    // what comes in 20 ms, at least a packet, and at most 16 kB as Java's client hands it over
                    final double until = t + 0.02;
                    final long most = Math.min(Math.min(left, len), 16_384);
                    double came = 0;
                    while (came < Math.min(most, 1400) || t < until && came < most) {
                        final double rate = Math.max(bps.applyAsDouble(t), 1) / 8;
                        final double step = Math.min(0.01, (most - came) / rate + 1e-9);
                        came += rate * step;
                        t += step;
                        if (everyRead != null) {
                            everyRead.run();
                        }
                    }
                    final int n = (int) Math.min(Math.round(came), most);
                    left -= n;
                    return n;
                }
            };
        }
    }

    private static long read(final InputStream in, final Line line, final double pause) throws IOException {
        final byte[] b = new byte[16_384];
        long all = 0;
        for (int n; (n = in.read(b, 0, b.length)) > 0; ) {
            all += n;
            line.t += pause;
        }
        return all;
    }

    /** So many bytes are here already, the rest comes as {@code rest} does. */
    private static InputStream late(final int here, final InputStream rest) {
        return new java.io.SequenceInputStream(new java.io.ByteArrayInputStream(new byte[here]), rest);
    }

    private static void speeds() throws IOException {
        Line line = new Line(t -> 1_500_000);
        HomeSpeed speed = new HomeSpeed(line::nanos);
        check("nothing known", speed.bps() + " " + speed.known(), "0 false");
        speed.lastTime(3_000_000);
        check("last time's speed", speed.bps() + " " + speed.known(), "3000000 false");
        read(speed.measure(line.stream(400_000, null)), line, 0);
        near("1.5 Mbit/s", speed.bps(), 1_500_000);
        check("measured", speed.known(), true);
        line.t += 5;                          // the server thinks, or nothing is needed
        read(speed.measure(line.stream(400_000, null)), line, 0);
        near("pauses between pieces don't count", speed.bps(), 1_500_000);

        line = new Line(t -> 40_000_000);
        speed = new HomeSpeed(line::nanos);
        read(speed.measure(line.stream(4_000_000, null)), line, 0);
        near("40 Mbit/s", speed.bps(), 40_000_000);
        read(speed.measure(line.stream(4_000_000, null)), line, 0.03);
        check("a player that reads slowly doesn't make the connection slow", speed.bps() > 30_000_000, true);

        line = new Line(t -> t < 20 ? 4_000_000 : 800_000);
        speed = new HomeSpeed(line::nanos);
        read(speed.measure(line.stream(5_000_000, null)), line, 0);
        final double before = line.t;
        line.t = 20;
        read(speed.measure(line.stream(500_000, null)), line, 0);
        check("it gets slower: known after 5 seconds", speed.bps() < 2_000_000 && line.t - 20 < 5.1, true);
        check("  (4 Mbit/s before: " + Math.round(before) + " s)", before > 9 && before < 11, true);

        // it gets much faster, while a film loads small pieces: they take a moment each, and in a tenth of a
        // second comes now a lot and now little
        for (final double swings : new double[]{0, 0.9}) {
            line = new Line(t -> t < 30 ? 500_000 : 5_000_000 * (1 + swings * ((int) (t * 10) % 3 - 1)));
            speed = new HomeSpeed(line::nanos);
            while (line.t < 38) {
                read(speed.measure(line.stream(100_000, null)), line, 0);
                line.t += 0.4;
            }
            near("it gets ten times as fast: known after 8 seconds" + (swings > 0 ? ", also when it comes and goes" : ""),
                    speed.bps(), 5_000_000);
        }

        // a film's first piece is asked for early: part of it is here when the player reads it
        for (final long before1 : new long[]{0, 1_000_000}) {
            line = new Line(t -> 1_000_000);
            speed = new HomeSpeed(line::nanos);
            if (before1 > 0) {
                read(speed.measure(line.stream(400_000, null)), line, 0);
            }
            final long came = line.nanos();
            line.t += 2;
            read(speed.measure(late(250_000, line.stream(100_000, null)), came), line, 0);
            near("an answer that waited here" + (before1 > 0 ? "" : ", nothing known before"), speed.bps(), 1_000_000);
        }
        line = new Line(t -> 20_000_000);
        speed = new HomeSpeed(line::nanos);
        read(speed.measure(line.stream(4_000_000, null)), line, 0);
        final long came = line.nanos();
        line.t += 2;
        read(speed.measure(late(500_000, line.stream(800_000, null)), came), line, 0);
        near("  and there was no more room for it", speed.bps(), 20_000_000);

        // a test when Home Media is opened
        line = new Line(t -> t < 0.6 ? 300_000 : 2_000_000);
        speed = new HomeSpeed(line::nanos);
        speed.test(line.stream(10_000_000, null), speed.stops());
        near("a test leaves out how the connection gets going", speed.bps(), 2_000_000);
        check("a test takes 2.5 seconds", line.t < 2.7, true);
        for (final int pictures : new int[]{1, 6}) {     // (what is read by turns shares the line)
            line = new Line(t -> 2_000_000);
            speed = new HomeSpeed(line::nanos);
            final InputStream page = speed.measure(line.stream(10_000_000, null));
            speed.test(new java.io.FilterInputStream(line.stream(10_000_000, null)) {
                @Override
                public int read(final byte[] b) throws IOException {
                    for (int i = 0; i < pictures; i++) {
                        page.read(new byte[4096]);
                    }
                    return in.read(b, 0, 4096);
                }
            }, speed.stops());
            near("  the page's pictures come at the same time (" + pictures + ")", speed.bps(), 2_000_000);
        }
        line = new Line(t -> 900_000_000);
        speed = new HomeSpeed(line::nanos);
        speed.test(line.stream(10_000_000, null), speed.stops());
        check("at home it is over at once", line.t < 0.7 && speed.bps() > 100_000_000, true);
        speed.forget();
        check("another network: forgotten", speed.bps(), 0L);
    }

    // ------------------------------------------------------------------ opening Home Media

    /** A server that sends at once what it is asked for, and remembers that. */
    private static final class Fast implements HomeFilms.Server {
        final HomeSpeed speed = new HomeSpeed();
        final HomeFilms films = new HomeFilms(speed, this);
        final List<String> asked = new ArrayList<>();
        final List<String> over = new ArrayList<>();
        final java.util.concurrent.atomic.AtomicInteger closed = new java.util.concurrent.atomic.AtomicInteger();
        final long begun = System.nanoTime();
        volatile double busyFor;
        volatile boolean startsSomething;
        volatile int read;
        volatile long bps;               // what it sends in a second, or 0: all at once
        volatile boolean stands;         // nothing gets through, and nobody is told
        volatile long begins;            // how long it takes until it answers, in milliseconds

        @Override
        public HomeFilms.Answer get(final String path) throws InterruptedException {
            synchronized (this) {
                asked.add(path);
            }
            Thread.sleep(begins);
            if (startsSomething) {
                speed.stopTest();
            }
            final boolean never = stands;
            final int status;
            synchronized (this) {                            // (it makes nothing more of a conversion that is over)
                status = over.contains(path.replaceAll(".*PlaySessionId=(\\w+).*", "$1")) ? 500 : 200;
            }
            final java.util.concurrent.CountDownLatch gone = new java.util.concurrent.CountDownLatch(1);
            return new HomeFilms.Answer() {
                @Override
                public int status() {
                    return status;
                }

                @Override
                public long length() {
                    return 10_000_000;
                }

                @Override
                public InputStream body() {
                    return new InputStream() {
                        private long due = System.nanoTime();    // when its next bytes are there

                        @Override
                        public int read() {
                            return 0;
                        }

                        @Override
                        public int read(final byte[] b, final int off, final int len) throws IOException {
                            if (never) {
                                try {
                                    gone.await();
                                } catch (final InterruptedException e) {
                                    Thread.currentThread().interrupt();
                                }
                                throw new IOException("closed");
                            }
                            final int n = bps > 0 ? Math.min(len, 4000) : len;
                            if (bps > 0) {
                                due += n * 8_000_000_000L / bps;
                                java.util.concurrent.locks.LockSupport.parkNanos(due - System.nanoTime());
                            }
                            read += n;
                            return read > 10_000_000 ? -1 : n;
                        }
                    };
                }

                @Override
                public void close() {
                    closed.incrementAndGet();
                    gone.countDown();
                }
            };
        }

        @Override
        public synchronized void over(final String conversion) {
            over.add(conversion);
        }

        /** The pieces it was asked for ("0 a1q3": piece 0 of that conversion), and what isn't needed any more. */
        synchronized String pieces() {
            final StringBuilder s = new StringBuilder();
            for (final String path : asked) {
                s.append(path.replaceAll(".*/main/(\\d+)\\.ts.*PlaySessionId=(\\w+).*", "$1 $2, "));
            }
            return s + "over: " + over;
        }

        /** The same, once that many conversions are over: another thread sees to that. */
        String pieces(final int ended) throws InterruptedException {
            for (int i = 0; i < 1000; i++) {
                synchronized (this) {
                    if (over.size() >= ended) {
                        break;
                    }
                }
                Thread.sleep(5);
            }
            return pieces();
        }

        @Override
        public boolean busy() {
            return System.nanoTime() - begun < busyFor * 1e9;
        }

        synchronized String asked() {
            return asked.toString();
        }
    }

    private static void opened() throws Exception {
        final Fast usual = new Fast();
        final Fast sparing = new Fast();
        final Fast busy = new Fast();
        busy.busyFor = 1.2;
        final Fast started = new Fast();
        final Fast late = new Fast();
        late.startsSomething = true;
        for (final Fast f : List.of(usual, busy, started, late)) {
            f.films.test(false);
        }
        sparing.films.test(true);
        Thread.sleep(300);
        started.speed.stopTest();
        check("opening Home Media: its own pictures go first", usual.asked(), "[]");
        Thread.sleep(700);
        check("  then the speed is tested", usual.asked() + " " + usual.speed.known(),
                "[/Playback/BitrateTest?size=10000000] true");
        check("  with little where bytes cost money", sparing.asked(), "[/Playback/BitrateTest?size=2500000]");
        check("  not while something else loads", busy.asked(), "[]");
        check("  nor when something was started meanwhile", started.asked(), "[]");
        check("  or it ends at once", late.read + " " + late.speed.known(), "0 false");
        usual.films.test(false);
        Thread.sleep(1000);
        check("  but after that", busy.speed.known(), true);
        check("  and not again for a while", usual.asked(), "[/Playback/BitrateTest?size=10000000]");
    }

    // ------------------------------------------------------------------ a film is begun early

    private static void early() throws Exception {
        final HomeFilm film = film(1920, 1080, 23.976, "hevc", 5_200_000, 5940);
        final Fast server = new Fast();
        final HomeFilms.Showing s = server.films.early(any(film, "a1"), 0, 20, "phone");
        Thread.sleep(100);
        check("a film is opened: its first piece is asked for", server.pieces(), "20 a1q4, over: []");
        // the player is there: this phone shows 1080p, and it starts at that place
        s.atMost(1080);
        s.has(s.quality(), 0, false, 1);
        check("  the player takes that", s.from(20), 4);
        try (HomeFilms.Piece p = server.films.piece(piece(film, "a1", 4, 20), "phone")) {
            check("  … which isn't asked for again", p.answer().status() + " " + server.pieces(), "200 20 a1q4, over: []");
        }
        server.films.end("a1");
        Thread.sleep(100);
        check("  it is closed", server.pieces(1), "20 a1q4, over: [a1q4]");

        final Fast unused = new Fast();
        unused.films.early(any(film, "c1"), 0, 0, "phone");
        Thread.sleep(100);
        unused.films.end("c1");
        Thread.sleep(100);
        check("a film that isn't played after all", unused.pieces(1) + " " + unused.closed, "0 c1q4, over: [c1q4] 1");

        final Fast small = new Fast();
        final HomeFilms.Showing t = small.films.early(any(film, "d1"), 0, 0, "phone");
        Thread.sleep(100);
        t.atMost(240);
        check("a screen that is smaller than thought", t.from(0), 5);
        try (HomeFilms.Piece p = small.films.piece(piece(film, "d1", 5, 0), "phone")) {
            check("  the right one is asked for", p.answer().status() + " " + small.pieces(), "200 0 d1q4, 0 d1q5, over: []");
        }
        Thread.sleep(100);
        check("  and the other one closed", small.closed.get() >= 2, true);

        // its first piece takes a second, and the player goes back meanwhile: that is another conversion
        final Fast gone = new Fast();
        gone.begins = 1000;
        gone.films.early(any(film, "e1"), 0, 20, "phone");
        gone.films.play(any(film, "e1"), 0).has(4, 0, false, 1);
        final Thread first = new Thread(() -> loads(gone, film, "e1", 4, 20));
        first.start();
        Thread.sleep(100);
        check("the player goes back while that comes", loads(gone, film, "e1", 4, 5), true);
        first.join();
        check("  nothing more is asked for there", gone.pieces(), "20 e1q4, 5 e1q4_1, over: [e1q4]");
    }

    private static HomeFilm.Asked any(final HomeFilm film, final String session) {
        return HomeFilm.asked(film.folder(session) + "film.m3u8");
    }

    private static HomeFilm.Asked piece(final HomeFilm film, final String session, final int quality, final int n) {
        return HomeFilm.asked(film.folder(session) + quality + "/" + n + ".ts");
    }

    /** How long the connection is a film's alone, and the pictures on the app's pages wait. */
    private static void first() throws Exception {
        final HomeFilm film = film(1920, 1080, 23.976, "hevc", 5_200_000, 5940);
        final Fast server = new Fast();
        server.speed.lastTime(400_000);                  // a page of pictures takes ten seconds
        check("nothing plays: the pictures may come", server.films.goesFirst() + " " + server.films.begun(), "false 0");
        server.films.early(any(film, "a1"), 0, 20, "phone");
        check("a film is opened: they wait", server.films.goesFirst() + " " + server.films.begun(), "true 1");
        final HomeFilms.Showing s = server.films.play(any(film, "a1"), 0);
        s.has(6, 3, false, 1);
        check("  it begins: they still do", s.enough(4) + " " + server.films.goesFirst(), "true true");
        s.has(6, 21.5, true, 1);
        check("  until it has four pieces, and those ten seconds", server.films.goesFirst(), true);
        s.has(6, 22.5, true, 1);
        check("  now", server.films.goesFirst(), false);
        s.has(6, 30, true, 2);
        check("it plays twice as fast: that is less", server.films.goesFirst(), true);
        s.stays(true);
        check("a size was picked: only while it begins", server.films.goesFirst(), true);
        s.stays(false);
        loads(server, film, "a1", 6, film.pieces() - 1);
        s.has(6, 2, true, 1);
        check("its last piece is here: nothing more to wait for", server.films.goesFirst(), false);
        s.started(100, 6);
        s.has(6, 0, false, 1);
        check("a jump back: they wait again", server.films.goesFirst(), true);
        server.films.end("a1");
        check("it is closed", server.films.goesFirst() + " " + server.films.begun(), "false 1");
    }

    /** The player asks for a piece, as ExoPlayer does; whether it gets it. */
    private static boolean loads(final Fast server, final HomeFilm film, final String session, final int quality,
                                 final int n) {
        try (HomeFilms.Piece p = server.films.piece(piece(film, session, quality, n), "phone")) {
            return p.answer().status() == 200;
        } catch (final Exception e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ the end of a film

    /** The server can't begin a conversion in the last five seconds: it has to come there from an earlier piece. */
    private static void ending() throws Exception {
        final HomeFilm film = film(1920, 1080, 23.976, "hevc", 5_200_000, 5940);       // its last piece is no. 1977
        check("the last piece a conversion can begin with", film.lastToBegin() + " of " + film.pieces() + ", "
                + film(1920, 1080, 25, "h264", 5_200_000, 5).lastToBegin() + " " + film(1920, 1080, 25, "h264", 5_200_000, 8).lastToBegin(),
                "1976 of 1978, 0 1");
        Fast server = new Fast();
        HomeFilms.Showing s = server.films.play(any(film, "a1"), 0);
        loads(server, film, "a1", 4, 1975);
        loads(server, film, "a1", 4, 1976);
        loads(server, film, "a1", 4, 1977);
        check("a film played to its end", server.pieces(), "1975 a1q4, 1976 a1q4, 1977 a1q4, over: []");
        loads(server, film, "a1", 4, 100);
        loads(server, film, "a1", 4, 1977);
        check("a jump to the last seconds", server.pieces(1).replaceAll(".* 100 ", "100 "),
                "100 a1q4_1, 1976 a1q4_1, 1977 a1q4_1, over: [a1q4]");
        loads(server, film, "a1", 5, 1977);
        check("another quality there", server.pieces(1).replaceAll(".* 100 ", "100 "),
                "100 a1q4_1, 1976 a1q4_1, 1977 a1q4_1, 1976 a1q5, 1977 a1q5, over: [a1q4]");

        server = new Fast();
        server.films.early(any(film, "b1"), 0, 1977, "phone");
        s = server.films.play(any(film, "b1"), 0);
        check("begun early there", s.from(1977) + " " + loads(server, film, "b1", 4, 1977) + " " + server.pieces(),
                "4 true 1976 b1q4, 1977 b1q4, over: []");

        // plenty is loaded, and the connection carries the best quality: worth it, but not for the last piece
        server = new Fast();
        s = server.films.play(any(film, "c1"), 0);
        s.started(0, 4);
        server.speed.lastTime(200_000_000);
        s.has(4, 60, true, 1);
        check("a better quality is worth it", s.next(1900) < 4, true);
        s.started(0, 4);
        s.has(4, 60, true, 1);
        check("  not for the last piece", s.next(1977), 4);
    }

    /**
     * The way to the server is another one all at once (Wi-Fi to mobile data, say): what was on its way never comes,
     * and whoever reads it would wait for good.
     *
     * @param tested where a speed test stands still like that, since a while ago
     */
    private static void standing(final Fast tested) throws Exception {
        final HomeFilm film = film(1920, 1080, 23.976, "hevc", 5_200_000, 5940);
        final Fast server = new Fast();
        final HomeFilms.Showing s = server.films.play(any(film, "a1"), 0);
        s.has(4, 6, true, 1);
        loads(server, film, "a1", 4, 4);
        server.stands = true;
        final StringBuffer first = new StringBuffer();
        final Thread reader = new Thread(() -> {
            try (HomeFilms.Piece p = server.films.piece(piece(film, "a1", 4, 5), "phone")) {
                first.append(p.body().read(new byte[1000]));
            } catch (final Exception e) {
                first.append(e.getMessage());
            }
        });
        reader.start();
        Thread.sleep(200);
        server.stands = false;
        check("a piece never comes: the player asks for it again", loads(server, film, "a1", 4, 5), true);
        reader.join(1000);
        check("  nobody waits for the first answer any longer", first.toString() + " " + (s.idle() < 5), "closed true");
        check("  and the next one is asked for", loads(server, film, "a1", 4, 6), true);

        for (int i = 0; i < 100 && tested.closed.get() == 0; i++) {
            Thread.sleep(100);
        }
        tested.stands = false;
        tested.films.test(false);
        Thread.sleep(1000);
        check("a test that stands still is over after a while, and the next one tells", tested.speed.known(), true);
    }

    /**
     * Between the opening of a film's page and its start, NewPipe looks up the rest of the page, puts the film into
     * its player's queue, and makes a player: often two, of which it closes the first one again, at any point.
     */
    private static void players() throws Exception {
        final HomeFilm film = film(1920, 1080, 23.976, "hevc", 5_200_000, 5940);
        final HomeFilm other = film(1280, 720, 25, "mpeg4", 1_500_000, 2400);

        Fast server = new Fast();
        server.films.early(any(film, "a1"), 0, 20, "phone");
        Thread.sleep(100);
        check("the queue goes on with what was begun early", server.films.begunAs(film), "a1");
        check("  not with the same film once more", server.films.begunAs(film), null);
        server.films.endAll();
        check("  a player is closed that hadn't begun: the film goes on", server.films.begunAs(film), "a1");
        server.films.play(any(film, "a1"), 1080);
        server.films.endAll();
        check("  … nor when it had it by then", server.films.begunAs(film), "a1");
        HomeFilms.Showing s = server.films.play(any(film, "a1"), 1080);
        s.has(s.quality(), 0, false, 1);
        check("  the next player takes it", s.from(20) + " " + loads(server, film, "a1", 4, 20) + " " + server.pieces(),
                "4 true 20 a1q4, over: []");
        server.films.endAll();
        check("  … and is closed as well, with a piece of it", server.films.begunAs(film), "a1");
        s = server.films.play(any(film, "a1"), 1080);
        check("  a third one: from the same conversion", s.from(20) + " " + loads(server, film, "a1", 4, 20) + " "
                + server.pieces(), "4 true 20 a1q4, 20 a1q4, over: []");
        server.films.notEarly("a1");                  // the time for it is over: but the player has it
        Thread.sleep(100);
        check("  it still waits after a while: it isn't given up", server.pieces(), "20 a1q4, 20 a1q4, over: []");
        server.films.endAll();
        Thread.sleep(100);
        check("  closed now, it is over", server.pieces(1) + " " + server.films.begunAs(film),
                "20 a1q4, 20 a1q4, over: [a1q4] null");

        server = new Fast();
        server.films.early(any(film, "b1"), 0, 0, "phone");
        s = server.films.play(any(film, server.films.begunAs(film)), 1080);
        s.has(s.quality(), 0, false, 1);
        check("a film that begins to play", s.enough(1) + " " + s.from(0) + " " + loads(server, film, "b1", 4, 0), "false 4 true");
        s.has(4, 30, false, 1);
        check("  … does", s.enough(1), true);
        server.films.endAll();
        Thread.sleep(100);
        check("  and is closed: over at once", server.pieces(1) + " " + server.films.begunAs(film), "0 b1q4, over: [b1q4] null");

        server = new Fast();
        server.films.early(any(film, "c1"), 0, 0, "phone");
        server.films.begunAs(film);
        server.films.endAll();
        Thread.sleep(100);
        check("closed before it began", server.pieces(), "0 c1q4, over: []");
        server.films.notEarly("c0");
        Thread.sleep(100);
        check("  (the time is over for another one)", server.pieces(), "0 c1q4, over: []");
        server.films.notEarly("c1");
        Thread.sleep(100);
        check("  over when its time is", server.pieces(1) + " " + server.closed, "0 c1q4, over: [c1q4] 1");

        // another film plays, and gives way
        server = new Fast();
        s = server.films.play(any(other, "d1"), 720);
        s.has(s.quality(), 0, false, 1);
        s.from(100);
        final HomeFilms.Piece coming = server.films.piece(piece(other, "d1", s.quality(), 100), "phone");
        check("a film plays: its page is opened again", server.films.early(any(other, "d2"), 0, 0, "phone"), null);
        check("  nothing happens to it", coming.isCancelled(), false);
        server.films.early(any(film, "e1"), 0, 5, "phone");
        Thread.sleep(100);
        final String both = "100 d1q" + s.quality() + ", 5 e1q4, over: [d1q" + s.quality() + "]";
        check("another film's page is opened: that one gets the connection", coming.isCancelled() + " " + server.pieces(1), "true " + both);
        coming.close();
        check("  what played gets nothing more", loads(server, other, "d1", s.quality(), 101) + " " + server.pieces(1), "false " + both);
        server.films.begunAs(film);
        server.films.endAll();                        // the old player
        final HomeFilms.Showing next = server.films.play(any(film, "e1"), 1080);
        next.has(next.quality(), 0, false, 1);
        check("  its piece is still there when the old player is closed", next.from(5) + " " + loads(server, film, "e1", 4, 5)
                + " " + server.pieces(1), "4 true " + both);

        server = new Fast();
        s = server.films.play(any(other, "f1"), 720);
        server.films.early(any(film, "g1"), 0, 0, "phone");
        check("you go back to the film that played: it waits", loads(server, other, "f1", s.quality(), 7), false);
        server.films.notEarly(null);
        check("  until the other one is given up", loads(server, other, "f1", s.quality(), 7), true);

        server = new Fast();
        server.films.early(any(film, "h1"), 0, 0, "phone");
        s = server.films.play(any(other, "i1"), 720);
        Thread.sleep(100);
        check("something else plays instead, at once", loads(server, other, "i1", s.quality(), 0) + " " + server.pieces(1),
                "true 0 h1q4, 0 i1q" + s.quality() + ", over: [h1q4]");

        server = new Fast();
        server.films.early(any(film, "j1"), 0, 0, "phone");
        server.films.otherwise("another");
        server.films.otherwise(null);
        Thread.sleep(100);
        check("something else is looked up for the queue", server.pieces(), "0 j1q4, over: []");
        server.films.otherwise(ID.toUpperCase(Locale.ROOT));
        Thread.sleep(100);
        check("  the film itself plays, but not in pieces", server.pieces(1), "0 j1q4, over: [j1q4]");
    }

    /** The connection was fast a moment ago, and isn't now: the first piece of a film shows it. */
    private static void slower() throws Exception {
        final HomeFilm film = film(1920, 1080, 23.976, "hevc", 5_200_000, 5940);
        final Fast server = new Fast();
        server.speed.test(new Fast().get("").body(), 0);
        final HomeFilms.Showing s = server.films.begin(any(film, "k1"), 0, 0);
        check("a fast connection: a film starts in the best quality", s.quality(), 0);
        server.bps = 1_000_000;
        s.has(0, 0, false, 1);
        final byte[] b = new byte[16_384];
        try (HomeFilms.Piece p = server.films.piece(piece(film, "k1", 0, 0), "window")) {
            final long begun = System.nanoTime();
            while (System.nanoTime() - begun < 350_000_000L) {
                p.body().read(b, 0, b.length);
            }
            check("  it is slow now: that can't be told at once", s.instead(0, 0), 0);
            while (System.nanoTime() - begun < 1_100_000_000L) {
                p.body().read(b, 0, b.length);
            }
            check("  but soon: a smaller one instead", s.instead(0, 0), 5);
        }
        final long now = server.speed.bps();
        check("  what the connection gave before doesn't count any more (" + now + ")", now > 700_000 && now < 1_300_000, true);
        try (HomeFilms.Piece p = server.films.piece(piece(film, "k1", 5, 0), "window")) {
            for (int i = 0; i < 5; i++) {
                p.body().read(b, 0, b.length);
            }
            Thread.sleep(100);
            check("  the one after it doesn't take its share", server.pieces().contains("1 k1q5"), false);
        }
    }

    /**
     * The connection was slow for a while, and up to two minutes of a small picture are loaded: how soon a good one
     * is on the screen again, and that this isn't at the price of stops.
     */
    private static void again(final boolean table) throws Exception {
        final HomeFilm film = film(1920, 1080, 23.976025, "hevc", 5_200_000, 5940);
        for (final double[] c : new double[][]{{2, 480, 60}, {3, 720, 55}, {4, 480, 30}, {10, 720, 30}, {50, 1080, 25}}) {
            for (final int slow : new int[]{60, 240}) {
                final double back = 60 + slow;
                final Played p = play(film, t -> t > 60 && t < back ? 400_000 : c[0] * 1e6, -1, 1, 0.05, pictures -> 10);
                final double sharp = p.sharpAfter(back, (int) c[1]);
                if (table) {
                    System.out.printf(Locale.ROOT, "%s Mbit/s after %d s of 0.4: 480p again after %.0f s, 720p %s, 1080p %s%n", c[0], slow,
                            p.sharpAfter(back, 480), after(p.sharpAfter(back, 720)), after(p.sharpAfter(back, 1080)));
                }
                check(c[0] + " Mbit/s, " + slow + " s of 0.4: " + (int) c[1] + "p is back within " + c[2] + " s (" + round(sharp) + "), "
                        + p.stops + " stops", sharp < c[2] && p.stops == 0, true);
            }
            // … and a moment later there is none at all: that may stop it, but not for long
            for (final int moment : new int[]{10, 20, 30, 50}) {
                final double gone = 120 + moment;
                final Played p = play(film, t -> t > 60 && t < 120 ? 400_000 : t > gone && t < gone + 30 ? 1 : c[0] * 1e6, -1, 1, 0.05,
                        pictures -> 10);
                check(c[0] + " Mbit/s, back for " + moment + " s and then gone for 30: " + p.stops + " stops, " + round(p.stopped) + " s",
                        p.stopped < 12, true);
            }
        }
    }

    private static String after(final double seconds) {
        return seconds > 9999 ? "not" : Math.round(seconds) + " s";
    }

    // ------------------------------------------------------------------ the sound, where the quality changes

    /** The pictures on the app's pages: how many of them may be on their way at once. */
    private static void pages() {
        final double[] now = {0};
        final LongSupplier clock = () -> Math.round(now[0] * 1e9);
        final HomePictures pictures = new HomePictures(() -> 500_000, clock);
        final HomePictures.Turn first = pictures.turn();
        check("pictures over a slow connection: one", first != null && pictures.turn() == null, true);
        first.weighs(100_000);
        first.came(60_000);
        check("... and no other with 0.64 seconds of it to come", pictures.turn(), null);
        first.came(4_000);
        final HomePictures.Turn second = pictures.turn();
        check("... the next one with less than 0.6", second != null, true);
        first.done();
        check("... but no third", pictures.turn(), null);
        now[0] = 3.9;
        check("... nor while the second one may still come", pictures.turn(), null);
        now[0] = 4.1;
        check("... but it isn't waited for any longer when it hangs", pictures.turn() != null, true);
        second.weighs(-1);
        second.came(1_000);
        check("... until it goes on", pictures.turn(), null);
        final HomePictures unknown = new HomePictures(() -> 0, clock);
        final HomePictures.Turn one = unknown.turn();
        check("over one nobody knows: one", one != null && unknown.turn() == null, true);
        one.weighs(30_000);
        one.came(29_999);
        check("... until it is here", unknown.turn(), null);
        one.done();
        check("... then the next", unknown.turn() != null, true);
        for (final long[] c : new long[][]{{1_500_000, 2}, {2_000_000, 3}, {12_000_000, 4}, {Long.MAX_VALUE, 4}}) {
            final HomePictures p = new HomePictures(() -> c[0], clock);
            int n = 0;
            while (n < 9 && p.turn() != null) {
                n++;
            }
            check("at " + c[0] + " bits per second, so many at once", (long) n, c[1]);
        }
    }

    private static final int FRAME = 1920;             // 1,024 of 48,000 samples a second, on a clock of 90,000

    private static void packet(final java.io.ByteArrayOutputStream out, final int pid, final boolean first, final int count,
                               final byte[] data, final int from, final int size) {
        final byte[] p = new byte[188];
        java.util.Arrays.fill(p, (byte) 0xff);
        p[0] = 0x47;
        p[1] = (byte) ((first ? 0x40 : 0) | pid >> 8);
        p[2] = (byte) pid;
        p[3] = (byte) ((size < 184 ? 0x30 : 0x10) | count & 15);
        if (size < 184) {
            p[4] = (byte) (183 - size);
            if (size < 183) {
                p[5] = (byte) (first ? 0x40 : 0);
            }
        }
        System.arraycopy(data, from, p, 188 - size, size);
        out.write(p, 0, 188);
    }

    private static byte[] hex(final String s) {
        final byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        }
        return b;
    }

    /**
     * A piece as the server makes it: the frames of sound that a conversion which began with piece {@code since} has for
     * piece {@code n}, so many in one, each of that size and with its number in it, between packets of picture.
     */
    private static byte[] stream(final int n, final int since, final int inOne, final int size) {
        final long begins = 900_000 + since * 270_270L - 3930;
        final long from = 900_000 + n * 270_270L;
        final int first = n == since ? 0 : (int) Math.ceil((from - begins) / (double) FRAME);
        final int last = (int) Math.ceil((from + 270_270 - begins) / (double) FRAME);
        final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        final byte[] tables = hex("0000b00d0001c10000" + "0001f000" + "00000000");
        packet(out, 0, true, 0, tables, 0, tables.length);
        final byte[] table = hex("0002b0170001c10000" + "e100f000" + "1be100f000" + "0fe101f000" + "00000000");
        packet(out, 0x1000, true, 0, table, 0, table.length);
        int count = 0;
        for (int f = first; f < last; f += inOne) {
            packet(out, 0x100, false, f, new byte[184], 0, 184);
            final int here = Math.min(inOne, last - f);
            final byte[] pes = new byte[14 + here * size];
            final long at = begins + (long) f * FRAME;
            pes[2] = 1;
            pes[3] = (byte) 0xc0;
            pes[4] = (byte) (pes.length - 6 >> 8);
            pes[5] = (byte) (pes.length - 6);
            pes[6] = (byte) 0x80;
            pes[7] = (byte) 0x80;
            pes[8] = 5;
            pes[9] = (byte) (0x21 | at >> 29 & 0xe);
            pes[10] = (byte) (at >> 22);
            pes[11] = (byte) (at >> 14 | 1);
            pes[12] = (byte) (at >> 7);
            pes[13] = (byte) (at << 1 | 1);
            for (int k = 0; k < here; k++) {
                final int o = 14 + k * size;
                java.util.Arrays.fill(pes, o, o + size, (byte) (f + k));
                final byte[] head = {(byte) 0xff, (byte) 0xf1, 0x4c, (byte) (0x80 | size >> 11), (byte) (size >> 3),
                        (byte) (size << 5 | 0x1f), (byte) 0xfc};
                System.arraycopy(head, 0, pes, o, 7);
            }
            for (int o = 0; o < pes.length; o += 184) {
                packet(out, 0x101, o == 0, count++, pes, o, Math.min(184, pes.length - o));
                packet(out, 0x100, false, count, new byte[184], 0, 184);
            }
        }
        return out.toByteArray();
    }

    /** Which frames of sound are in a piece, when they begin, and where they end; or what is wrong with it. */
    private static final class Heard {
        final List<Long> times = new ArrayList<>();
        final List<Integer> numbers = new ArrayList<>();
        String wrong = "";

        Heard(final byte[] ts) {
            byte[] pes = null;
            int have = 0;
            int count = -1;
            for (int at = 0; at < ts.length; at += 188) {
                final int pid = (ts[at + 1] & 0x1f) << 8 | ts[at + 2] & 0xff;
                if (ts[at] != 0x47 || pid != 0x101) {
                    wrong += ts[at] != 0x47 ? " no packet at " + at : "";
                    continue;
                }
                if (count >= 0 && (count + 1 & 15) != (ts[at + 3] & 15)) {
                    wrong += " one missing at " + at;
                }
                count = ts[at + 3] & 15;
                final int from = 4 + ((ts[at + 3] & 0x20) == 0 ? 0 : 1 + (ts[at + 4] & 0xff));
                if ((ts[at + 1] & 0x40) != 0) {
                    read(pes, have);
                    pes = new byte[6 + ((ts[at + from + 4] & 0xff) << 8 | ts[at + from + 5] & 0xff)];
                    have = 0;
                }
                if (from >= 188 || have + 188 - from > pes.length) {
                    wrong += " too much at " + at;
                    continue;
                }
                System.arraycopy(ts, at + from, pes, have, 188 - from);
                have += 188 - from;
            }
            read(pes, have);
        }

        private void read(final byte[] pes, final int have) {
            if (pes == null) {
                return;
            }
            long at = (long) (pes[9] >> 1 & 7) << 30 | (pes[10] & 0xff) << 22 | (pes[11] & 0xfe) << 14 | (pes[12] & 0xff) << 7
                    | (pes[13] & 0xff) >> 1;
            wrong += have != pes.length || pes[0] != 0 || pes[2] != 1 ? " not whole" : "";
            for (int o = 14; o < pes.length; at += FRAME) {
                final int size = (pes[o + 3] & 3) << 11 | (pes[o + 4] & 0xff) << 3 | (pes[o + 5] & 0xff) >> 5;
                times.add(at);
                numbers.add((int) pes[o + 7] & 0xff);
                for (int k = 7; k < size; k++) {
                    wrong += pes[o + k] != pes[o + 7] ? " a frame is damaged" : "";
                }
                o += size;
            }
        }

        long end() {
            return times.get(times.size() - 1) + FRAME;
        }

        /** "3 to 142 at 1234, 0.5 ms": its frames, when they begin, and how long after {@code before}. */
        String after(final long before) {
            return numbers.get(0) + " to " + numbers.get(numbers.size() - 1) + " (" + numbers.size() + "), "
                    + String.format(Locale.ROOT, "%.1f ms", (times.get(0) - before) / 90.0) + wrong;
        }
    }

    private static void sound() {
        for (final int[] kind : new int[][]{{17, 171}, {8, 341}, {1, 171}, {2, 600}, {1, 20}}) {
            final String how = " (" + kind[0] + " frames of " + kind[1] + " bytes in one)";
            final HomeSound joins = new HomeSound();
            final byte[] first = stream(100, 100, kind[0], kind[1]);
            joins.join("a", 100, first);
            check("a film begins: its sound stays as it is" + how, java.util.Arrays.equals(first, stream(100, 100, kind[0], kind[1])), true);
            final byte[] same = stream(101, 100, kind[0], kind[1]);
            joins.join("a", 101, same);
            check("  in the same quality as well" + how, java.util.Arrays.equals(same, stream(101, 100, kind[0], kind[1])), true);
            final long before = new Heard(same).end();
            final byte[] other = stream(102, 102, kind[0], kind[1]);
            final int length = other.length;
            check("another quality: 53 ms are there twice" + how, new Heard(other).after(before), "0 to 142 (143), -52.7 ms");
            joins.join("a", 102, other);
            check("  … that go" + how, new Heard(other).after(before) + " " + (other.length - length), "2 to 142 (141), -10.0 ms 0");
            // the same piece comes in yet another quality, and what is after it goes on from there
            final byte[] better = stream(101, 101, kind[0], kind[1]);
            joins.join("a", 101, better);
            check("a piece that is loaded again" + how, new Heard(better).after(new Heard(first).end()), "2 to 142 (141), -5.0 ms");
            final byte[] next = stream(102, 101, kind[0], kind[1]);
            joins.join("a", 102, next);
            check("  and the one after it" + how, new Heard(next).after(new Heard(better).end()), "143 to 27 (141), 0.0 ms");
            final byte[] film = stream(102, 102, kind[0], kind[1]);
            joins.join("b", 102, film);
            check("  another film's" + how, new Heard(film).after(before), "0 to 142 (143), -52.7 ms");
        }

        // twenty changes, one after the other
        final HomeSound joins = new HomeSound();
        long late = 0;
        long most = 0;
        long end = 0;
        String wrong = "";
        for (int n = 200; n < 260; n++) {
            final byte[] ts = stream(n, n / 3 * 3, 9, 341);
            joins.join("c", n, ts);
            final Heard h = new Heard(ts);
            late += end == 0 ? 0 : end - h.times.get(0);
            most = Math.max(most, Math.abs(late));
            end = h.end();
            wrong += h.wrong;
        }
        check("twenty changes: the sound is never more than half a frame off" + wrong, most <= FRAME / 2, true);

        // what isn't understood stays as it is
        final byte[] good = stream(301, 301, 8, 341);
        final List<byte[]> odd = new ArrayList<>();
        final java.util.Random random = new java.util.Random(5);
        for (int i = 0; i < 400; i++) {
            final byte[] b = i % 4 == 0 ? new byte[random.nextInt(2000)] : java.util.Arrays.copyOf(good, i % 4 == 1 ? random.nextInt(good.length) : good.length);
            for (int k = 0; k < (i % 4 == 0 ? b.length : 1 + random.nextInt(40)) && b.length > 0; k++) {
                b[random.nextInt(b.length)] = (byte) random.nextInt(256);
            }
            odd.add(b);
        }
        String broke = "";
        for (final byte[] b : odd) {
            try {
                final HomeSound h = new HomeSound();
                h.join("d", 300, stream(300, 300, 8, 341));
                h.join("d", 301, b);
            } catch (final RuntimeException e) {
                broke += " " + e;
            }
        }
        check("damaged pieces do no harm", broke, "");
    }

    // ------------------------------------------------------------------ films

    /** How a film played. */
    private static final class Played {
        double start = -1;
        int stops;
        double stopped;
        double lastStop;
        double lines;
        double playing;
        int changes;
        double picture;
        final StringBuilder first = new StringBuilder();
        final List<double[]> shown = new ArrayList<>();     // from when on it was how big

        /** How many seconds after that time it shows so many lines, and no fewer any more. */
        double sharpAfter(final double time, final int least) {
            double since = time;
            for (int i = 0; i < shown.size(); i++) {
                if (shown.get(i)[1] < least) {
                    since = i + 1 < shown.size() ? shown.get(i + 1)[0] : Double.MAX_VALUE;
                }
            }
            return Math.max(0, since - time);
        }
    }

    /** So many bytes of a piece at most (as measured on the way to the family's server). */
    private static final int ON_ITS_WAY = 45_000;

    /**
     * Plays ten minutes of a film. The player asks for one piece after the other, up to two
     * minutes ahead; the server takes a moment for each, and longer for the first of a quality.
     * What is on its way of a piece that is given up still comes first.
     *
     * @param thought what is known of the speed: last time's (0: nothing), measured a moment ago
     *                (-1), or a minute ago, when it was -thought
     * @param pace    how many seconds of film the server makes in a second, in that size (1080)
     */
    private static Played play(final HomeFilm film, final DoubleUnaryOperator bps, final long thought,
                               final long seed, final double gap, final DoubleUnaryOperator pace) throws IOException {
        final Line line = new Line(thought >= -1 ? bps : t -> t < 10 ? -thought : bps.applyAsDouble(t - 70));
        final HomeSpeed speed = new HomeSpeed(line::nanos);
        if (thought < -1) {
            speed.test(line.stream(10_000_000, null), speed.stops());
            line.t = 70;
        } else if (thought < 0) {
            speed.test(line.stream(10_000_000, null), speed.stops());
            line.t += 1;
        } else {
            speed.lastTime(thought);
        }
        final Random random = new Random(seed);
        final HomeQuality rules = new HomeQuality(film, 0, 0, gap);
        final Played p = new Played();
        final List<Integer> loaded = new ArrayList<>();       // the quality of each piece ahead
        final double begin = line.t;
        // played of the first piece, the time then, playing (1; 0 not yet, 2 stopped), waiting since
        final double[] at = {0, line.t, 0, begin};
        final Runnable live = () -> {
            final double passed = line.t - at[1];
            at[1] = line.t;
            if (at[2] != 1 && rules.enough(loaded.size() * 3 - at[0], speed.bps(), line.t - at[3])) {
                p.start = at[2] == 0 ? line.t - begin : p.start;
                at[2] = 1;
                rules.plays();
            } else if (at[2] == 1) {
                if (loaded.isEmpty()) {
                    at[2] = 2;
                    at[3] = line.t;
                    p.stops++;
                    p.lastStop = line.t - begin;
                } else {
                    final int shows = film.qualities().get(loaded.get(0)).lines;
                    if (p.shown.isEmpty() || p.shown.get(p.shown.size() - 1)[1] != shows) {
                        p.shown.add(new double[]{line.t, shows});
                    }
                    p.lines += passed * shows;
                    p.playing += passed;
                    at[0] += passed;
                    if (at[0] >= 3) {
                        at[0] -= 3;
                        loaded.remove(0);
                    }
                }
            }
            if (at[2] == 2) {
                p.stopped += passed;
            }
        };
        int converting = -1;
        double made = 0;                                      // when the server had the last piece ready
        double free = 0;                                      // when the last one that was given up is through
        long came = Long.MAX_VALUE;                           // how fast the last piece did
        int quality = rules.startIn(speed.bps());
        rules.started(quality, line.t);
        while (line.t - begin < 600) {
            double ahead = loaded.size() * 3 - at[0];
            if (ahead > 117) {
                line.t += 0.05;
                live.run();
                continue;
            }
            if (!loaded.isEmpty()) {
                final int was = quality;
                quality = rules.next(ahead, speed.bps(), Math.min(speed.lately(), came), line.t);
                if (quality != was) {
                    p.changes++;
                    final double keep = rules.keep(was, ahead, speed.bps());
                    while (keep < ahead && loaded.size() * 3 - at[0] > keep + 3) {
                        loaded.remove(loaded.size() - 1);
                    }
                }
            }
            // the server's time, then the piece
            final double asked = line.t;
            final boolean goesOn = quality == converting;
            final double before = made;
            made = Math.max(asked + gap, (goesOn ? made : asked + 1) + 3 / pace.applyAsDouble(film.qualities().get(quality).lines));
            final double wait = Math.max(made, free) - asked;
            converting = quality;
            boolean over = false;
            came = Long.MAX_VALUE;
            while (line.t - asked < wait) {
                line.t += 0.05;
                live.run();
            }
            if (goesOn) {
                rules.made(wait > 1 ? made - before : 0);
            }
            final long size = Math.round(film.qualities().get(quality).bps() * 3 / 8.0 * (0.7 + random.nextDouble() * 0.5));
            final long[] got = {0};
            try (InputStream in = speed.measure(line.stream(size, live))) {
                final byte[] b = new byte[16_384];
                for (int n; (n = in.read(b, 0, b.length)) > 0; ) {
                    got[0] += n;
                    ahead = loaded.size() * 3 - at[0];
                    final double coming = line.t - asked - wait;
                    came = coming > 0.5 ? Math.round(got[0] * 8 / coming) : Long.MAX_VALUE;
                    if (at[2] != 1 && came == Long.MAX_VALUE) {
                        continue;                             // nothing can be told yet
                    }
                    final long comes = Math.min(speed.lately(), came);
                    final int other = rules.instead(ahead, got[0], size, line.t - asked, comes, line.t);
                    if (other != quality) {
                        speed.only(comes);
                        quality = other;
                        p.changes++;
                        over = true;
                        free = line.t;
                        for (double rest = Math.min(size - got[0], ON_ITS_WAY) * 8.0; rest > 0; free += 0.05) {
                            rest -= line.bps.applyAsDouble(free) * 0.05;
                        }
                        break;
                    }
                }
            }
            if (over) {
                continue;
            }
            rules.came(quality, size);
            loaded.add(quality);
            if (p.first.length() < 60) {
                p.first.append(film.qualities().get(quality).lines).append(' ');
            }
            live.run();
        }
        p.picture = p.playing > 0 ? p.lines / p.playing : 0;
        return p;
    }

    /** Speeds that change every second or three, between two ends, as on the way to the family's server. */
    private static DoubleUnaryOperator swinging(final double low, final double high, final long seed) {
        final Random r = new Random(seed);
        final double[] at = new double[700];
        double now = 0;
        double left = 0;
        for (int i = 0; i < at.length; i++) {
            if (left <= 0) {
                now = low * Math.pow(high / low, r.nextDouble());
                left = 1 + r.nextInt(3);
            }
            left--;
            at[i] = now;
        }
        return t -> at[(int) Math.min(t, at.length - 1)];
    }

    private static void films(final boolean table) throws Exception {
        final HomeFilm film = film(1920, 1080, 23.976025, "hevc", 5_200_000, 5940);
        final Object[][] lines = {
                {"steady 0.3 Mbit/s", (DoubleUnaryOperator) t -> 300_000, -1L, 5.0, 0, 144},
                {"steady 0.4 Mbit/s", (DoubleUnaryOperator) t -> 400_000, -1L, 5.0, 0, 210},
                {"steady 0.6 Mbit/s", (DoubleUnaryOperator) t -> 600_000, -1L, 5.0, 0, 230},
                {"steady 1 Mbit/s", (DoubleUnaryOperator) t -> 1_000_000, -1L, 5.0, 0, 300},
                {"steady 1.5 Mbit/s", (DoubleUnaryOperator) t -> 1_500_000, -1L, 5.0, 0, 360},
                {"steady 2.5 Mbit/s", (DoubleUnaryOperator) t -> 2_500_000, -1L, 5.0, 0, 480},
                {"steady 5 Mbit/s", (DoubleUnaryOperator) t -> 5_000_000, -1L, 5.0, 0, 800},
                {"steady 10 Mbit/s", (DoubleUnaryOperator) t -> 10_000_000, -1L, 5.0, 0, 1000},
                {"steady 50 Mbit/s", (DoubleUnaryOperator) t -> 50_000_000, -1L, 5.0, 0, 1070},
                {"8, then 0.8 for a minute and a half", (DoubleUnaryOperator) t -> t > 60 && t < 150 ? 800_000 : 8_000_000, -1L, 5.0, 0, 800},
                {"3, and nothing for 15 seconds", (DoubleUnaryOperator) t -> t > 100 && t < 115 ? 1 : 3_000_000, -1L, 5.0, 0, 500},
                {"taken for 6, really 0.8", (DoubleUnaryOperator) t -> 800_000, 6_000_000L, 5.0, 0, 230},
                {"10 a minute ago, 3 now", (DoubleUnaryOperator) t -> 3_000_000, -10_000_000L, 5.0, 0, 600},
                {"10 a minute ago, 1 now", (DoubleUnaryOperator) t -> 1_000_000, -10_000_000L, 5.0, 0, 300},
                {"10 a moment ago, 3 now", (DoubleUnaryOperator) t -> t < 3 ? 10_000_000 : 3_000_000, -1L, 5.0, 0, 600},
                {"12 a moment ago, 2 now", (DoubleUnaryOperator) t -> t < 3 ? 12_000_000 : 2_000_000, -1L, 5.0, 0, 450},
                {"12 a moment ago, 0.8 now", (DoubleUnaryOperator) t -> t < 3 ? 12_000_000 : 800_000, -1L, 5.0, 0, 230},
                {"1 a minute ago, 10 now", (DoubleUnaryOperator) t -> 10_000_000, -1_000_000L, 5.0, 0, 1000},
                {"unknown, really 0.7", (DoubleUnaryOperator) t -> 700_000, 0L, 5.0, 0, 220},
                {"1, then 5", (DoubleUnaryOperator) t -> t < 120 ? 1_000_000 : 5_000_000, -1L, 5.0, 0, 750},
                {"unknown, really 30", (DoubleUnaryOperator) t -> 30_000_000, 0L, 5.0, 0, 1000},
                {"taken for 0.7, really 20", (DoubleUnaryOperator) t -> 20_000_000, 700_000L, 5.0, 0, 1000},
        };
        for (final Object[] l : lines) {
            final Played p = play(film, (DoubleUnaryOperator) l[1], (Long) l[2], 1, 0.05, pictures -> 10);
            if (table) {
                show((String) l[0], p);
            }
            check(l[0] + ": starts within " + l[3] + " s (" + round(p.start) + ")", p.start > 0 && p.start < (Double) l[3], true);
            check(l[0] + ": stops to load", p.stops, (Integer) l[4]);
            check(l[0] + ": picture at least " + l[5] + " (" + Math.round(p.picture) + ")", p.picture >= (Integer) l[5], true);
        }
        // many evenings on a connection like the measured one
        for (final double[] ends : new double[][]{{0.25, 0.7, 0.05}, {0.55, 2.7, 0.05}, {0.55, 2.7, 0.35}, {1.0, 5, 0.05}, {3, 15, 0.05}}) {
            int stops = 0;
            int late = 0;
            int changes = 0;
            double worst = 0;
            double size = 0;
            final int evenings = 60;
            for (int i = 0; i < evenings; i++) {
                final Played p = play(film, swinging(ends[0] * 1e6, ends[1] * 1e6, i), -1, i, ends[2], pictures -> 10);
                stops += p.stops;
                late += p.start >= 5 ? 1 : 0;
                worst = Math.max(worst, p.start);
                changes += p.changes;
                size += p.picture / evenings;
                if (table && i < 4) {
                    show("  swinging " + ends[0] + " to " + ends[1], p);
                }
            }
            final String name = "swinging " + ends[0] + " to " + ends[1] + " Mbit/s, " + ends[2] + " s between pieces";
            if (table) {
                System.out.printf(Locale.ROOT, "%s: %d stops, %d late (slowest %.1f s), %.1f changes, %.0f lines in %d films%n",
                        name, stops, late, worst, changes / (double) evenings, size, evenings);
            }
            check(name + ": " + stops + " of " + evenings + " films stopped to load", stops <= 2, true);
            check(name + ": start in 5 seconds (" + round(worst) + ")", late <= 1, true);
        }
        // the connection changes right after it was measured: gives between so much of that and so much
        for (final double[] share : new double[][]{{1, 1, 4.2}, {0.6, 1, 5.5}, {0.35, 0.6, 6.5}, {0.1, 0.35, 6.5}, {1.5, 5, 4.2}}) {
            int stops = 0;
            double worst = 0;
            double all = 0;
            final int films = 80;
            for (int i = 0; i < films; i++) {
                final Random r = new Random(i * 7919L + 13);
                r.nextDouble();
                final double was = 600_000 * Math.pow(30, r.nextDouble());                   // up to 18 Mbit/s
                final double now = Math.max(330_000, was * (share[0] + (share[1] - share[0]) * r.nextDouble()));
                final Played p = play(film, t -> t < 3 ? was : now, -1, i, 0.05, pictures -> 10);
                stops += p.stops;
                worst = Math.max(worst, p.start);
                all += p.start / films;
            }
            final String name = share[0] + " to " + share[1] + " of what was measured";
            if (table) {
                System.out.printf(Locale.ROOT, "%s: %d stops, start %.1f s (slowest %.1f s) in %d films%n", name, stops, all, worst, films);
            }
            check(name + ": " + stops + " of " + films + " films stopped to load", stops <= 1, true);
            check(name + ": start within " + share[2] + " s (" + round(worst) + "), and " + round(all) + " on average",
                    worst < share[2] && all < 5, true);
        }
        // the connection is fast, but the server has so much to do that it makes 1080p, 720p and 480p this fast
        for (final double[] pace : new double[][]{{0.7, 1.5, 3, 2, 800}, {0.95, 1.9, 3, 1, 900}, {0.5, 0.8, 1.5, 4, 550}, {1.05, 2, 4, 0, 900}}) {
            final String name = "a server that makes 1080p at " + pace[0] + ", 720p at " + pace[1] + " and 480p at " + pace[2];
            final Played p = play(film, t -> 50_000_000, -1, 1, 0.05, pictures -> pictures > 720 ? pace[0] : pictures > 480 ? pace[1] : pace[2]);
            if (table) {
                show(name, p);
            }
            check(name + ": " + p.stops + " stops, " + round(p.stopped) + " s", p.stops <= pace[3], true);
            check(name + ": none once it is known, also when it tries again (" + round(p.lastStop) + " s)", p.lastStop < 30, true);
            check(name + ": picture at least " + Math.round(pace[4]) + " (" + Math.round(p.picture) + ")", p.picture >= pace[4], true);
        }
    }

    private static void show(final String name, final Played p) {
        System.out.printf(Locale.ROOT, "%-38s start %4.1f s, %d stops (%4.1f s), %4.0f lines, %2d changes | %s%n",
                name, p.start, p.stops, p.stopped, p.picture, p.changes, p.first);
    }

    private static String round(final double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    // ------------------------------------------------------------------ checks

    private static void near(final String what, final long is, final long wanted) {
        check(what + " (measured " + is / 1000 + " kbit/s)", Math.abs(is - wanted) < wanted * 0.12, true);
    }

    private static void check(final String what, final Object is, final Object wanted) {
        if (String.valueOf(is).equals(String.valueOf(wanted))) {
            passed++;
        } else {
            failed++;
            System.out.println("FAILED " + what + ": " + is + ", expected " + wanted);
        }
    }
}
