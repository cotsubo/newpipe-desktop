package org.schabi.newpipe.extractor.services.home;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;

import org.schabi.newpipe.extractor.utils.Utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.annotation.Nullable;

/**
 * A film the server converts while it plays, in several qualities the player can change between
 * at any moment, so the picture follows the connection instead of stopping to load.
 *
 * <p>The server cuts a converted film every three seconds, at the same pictures in every quality,
 * and converts any piece asked for. What it has no use for here is its own list of the pieces:
 * for a two-hour film that is a megabyte (each of 2,400 lines repeats the whole address), several
 * seconds of loading before anything plays, and it covers one quality. So the lists (HLS) are
 * made here, on the device, without asking anyone, and the player reads them at once.</p>
 *
 * <p>Everything is in the address, below the server's own {@code /Videos/<id>/}:</p>
 * <pre>
 * npd/FACTS/SESSION/film.m3u8     the qualities
 * npd/FACTS/SESSION/2.m3u8        the pieces of quality 2 (0 is the best)
 * npd/FACTS/SESSION/2/600.ts      one piece: {@link #serverPath} says where the server has it
 * </pre>
 * <p>The apps answer the lists themselves and pass the pieces on (NewPipe Sync: FilmPlay,
 * NewPipe Desktop: Server.homeProxy). Plain Java, no network.</p>
 */
public final class HomeFilm {
    /** One quality the server converts to. */
    public static final class Quality {
        /** "720p": the size it really comes in (see {@link #served}). */
        public final String label;
        /** The number in the label. */
        public final int lines;
        /** The size of the picture that comes, or 0. */
        public final int width;
        public final int height;
        private final int maxWidth;
        private final int maxHeight;
        private final int videoBps;
        private final int audioBps;
        private final long bps;

        private Quality(final int maxHeight, final int maxWidth, final int videoBps,
                        final int audioBps) {
            this(maxHeight, maxWidth, videoBps, audioBps, videoBps, maxWidth, maxHeight);
        }

        private Quality(final int maxHeight, final int maxWidth, final int videoBps,
                        final int audioBps, final long realBps, final int width,
                        final int height) {
            this.maxWidth = maxWidth;
            this.maxHeight = maxHeight;
            this.videoBps = videoBps;
            this.audioBps = audioBps;
            this.width = width;
            this.height = height;
            this.label = HomeFilm.label(width, height);
            this.lines = Integer.parseInt(label.replace("p", ""));
            this.bps = Math.round((realBps + audioBps) * 1.1) + 50_000;
        }

        /**
         * Bits per second on the way here: the picture and sound asked for, what the encoder
         * goes over that, and the wrapping of the pieces (measured on the server).
         */
        public long bps() {
            return bps;
        }
    }

    /**
     * The smallest picture: for a connection of 0.3 Mbit/s, where anything bigger stops to load
     * every few seconds.
     */
    private static final int SMALLEST = 144;
    /**
     * What is asked for, best first. The bits are chosen for what the server makes of them: it
     * makes the picture smaller than asked when it finds the bits too few ({@link #served}).
     * 1080p at 4 Mbit/s, which used to be on this list, came as 720p; at 6.5 it is 1080p, and
     * at 3 it is for films (24 pictures a second).
     */
    private static final Quality[] LADDER = {
            new Quality(1080, 1920, 6_500_000, 192_000),
            new Quality(1080, 1920, 3_000_000, 160_000),
            new Quality(720, 1280, 1_800_000, 160_000),
            new Quality(480, 854, 1_000_000, 128_000),
            new Quality(360, 640, 550_000, 128_000),
            new Quality(240, 426, 250_000, 64_000),
            new Quality(SMALLEST, 256, 120_000, 64_000),
    };
    /** The server's picture widths, and the most bits each is made for (30 pictures a second). */
    private static final int[][] SIZES = {{416, 365_000}, {640, 730_000}, {768, 1_100_000},
            {960, 3_000_000}, {1280, 6_000_000}, {1920, 13_500_000}, {2560, 28_000_000},
            {3840, 50_000_000}};
    /** The server's length of a piece, before {@link #pieceMicros} fits it to whole pictures. */
    private static final int PIECE_SECONDS = 3;
    /** The server begins no conversion nearer to the end (GetFastSeekCommandLineParameter). */
    private static final int END_SECONDS = 5;
    private static final Pattern ADDRESS = Pattern.compile("/Videos/([0-9a-fA-F]{32})/npd/"
            + "([0-9A-Za-z-]+)_(-?\\d+)_(\\d+)_([0-9.]+)_(\\d+)_(\\d+)_(\\d+)_([0-9a-z]*)/"
            + "([0-9A-Za-z-]+)/"
            + "(?:film\\.m3u8|(\\d)\\.m3u8|(\\d)/(\\d{1,6})\\.ts)$");

    private final String id;
    private final String sourceId;
    private final int audioIndex;
    private final long ticks;
    private final double fps;
    private final int width;
    private final int height;
    private final long sourceBps;
    private final String codec;
    private final List<Quality> qualities;

    private HomeFilm(final String id, final String sourceId, final int audioIndex,
                     final long ticks, final double fps, final int width, final int height,
                     final long sourceBps, final String codec) {
        this.id = id;
        this.sourceId = sourceId;
        this.audioIndex = audioIndex;
        this.ticks = ticks;
        this.fps = fps;
        this.width = width;
        this.height = height;
        this.sourceBps = sourceBps;
        this.codec = codec;
        this.qualities = allQualities();
    }

    /** The server's. */
    public String id() {
        return id;
    }

    /**
     * The film in {@code item} (the server's description of it), or null when it can't be made
     * into pieces: a song, or one whose length the server doesn't know.
     */
    @Nullable
    public static HomeFilm of(final JsonObject item, final JsonObject source,
                              @Nullable final JsonObject video,
                              @Nullable final JsonObject audio) {
        if (video == null) {
            return null;
        }
        final long ticks = source.getLong("RunTimeTicks", item.getLong("RunTimeTicks", 0));
        final String id = item.getString("Id", "");
        final String sourceId = source.getString("Id", id);
        if (ticks < 10_000_000L || !id.matches("[0-9a-fA-F]{32}")
                || !sourceId.matches("[0-9A-Za-z-]+")) {
            return null;
        }
        double fps = video.getDouble("RealFrameRate", 0);
        if (!(fps > 0)) {
            fps = video.getDouble("AverageFrameRate", 0);
        }
        final long bits = video.getLong("BitRate", 0);       // as the server knows it
        return new HomeFilm(id, sourceId, audio == null ? -1 : audio.getInt("Index", -1), ticks,
                fps, video.getInt("Width", 0), video.getInt("Height", 0),
                bits > 0 ? bits : pictureBps(item, source, video),
                video.getString("Codec", "").toLowerCase(Locale.ROOT).replaceAll("[^0-9a-z]", ""));
    }

    /** What an address below {@code npd/} asks for, or null when it is no such address. */
    @Nullable
    public static Asked asked(final String url) {
        final int query = url.indexOf('?');
        final Matcher m = ADDRESS.matcher(query < 0 ? url : url.substring(0, query));
        if (!m.find()) {
            return null;
        }
        try {
            final HomeFilm film = new HomeFilm(m.group(1), m.group(2),
                    Integer.parseInt(m.group(3)), Long.parseLong(m.group(4)),
                    Double.parseDouble(m.group(5)), Integer.parseInt(m.group(6)),
                    Integer.parseInt(m.group(7)), Long.parseLong(m.group(8)), m.group(9));
            final String quality = m.group(11) != null ? m.group(11) : m.group(12);
            final int q = quality == null ? -1 : Integer.parseInt(quality);
            final int piece = m.group(13) == null ? -1 : Integer.parseInt(m.group(13));
            return q >= film.qualities.size() || piece >= film.pieces()
                    ? null : new Asked(film, m.group(10), q, piece);
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    /** One request below {@code npd/}. */
    public static final class Asked {
        public final HomeFilm film;
        public final String session;
        /** -1: all of them. */
        public final int quality;
        /** -1: a list. */
        public final int piece;

        private Asked(final HomeFilm film, final String session, final int quality,
                      final int piece) {
            this.film = film;
            this.session = session;
            this.quality = quality;
            this.piece = piece;
        }

        /** The list asked for, or null: a piece was. */
        @Nullable
        public String list() {
            return list(0, 0);
        }

        /**
         * As {@link #list()}, for a player that chooses by itself (Apple's): it begins with the
         * quality that is named first, and has those of the size the person chose (0: any).
         */
        @Nullable
        public String list(final int start, final int lines) {
            return piece >= 0 ? null : quality < 0 ? film.master(start, lines)
                    : film.pieces(quality);
        }

        /**
         * The server's name for a conversion of this film. Each quality is one of its own, or
         * several, one after the other ({@link Conversions}): it keeps their pieces apart by it.
         */
        public static String playSession(final String session, final int quality,
                                         final int number) {
            return session + "q" + quality + (number == 0 ? "" : "_" + number);
        }
    }

    /**
     * The qualities worth having of this original: none bigger than it, none with many more bits
     * than it has (half of the saved lectures are a still picture: a few bits make a perfect
     * copy), and no two that weigh nearly the same (the bigger picture is the better one then).
     */
    private List<Quality> allQualities() {
        final int top = Math.max(Integer.parseInt(
                HomeStreamExtractor.label(width, height).replace("p", "")), 360);
        final long enough = Math.max(Math.round(sourceBps * finer() * 1.5), 250_000);
        final List<Quality> list = new ArrayList<>();
        for (final Quality q : LADDER) {
            // (the smallest is no help for a still picture with a voice, which takes next to
            // nothing in its full size, and has to be readable)
            if (q.maxHeight > top
                    || q.maxHeight == SMALLEST && sourceBps * finer() <= 250_000) {
                continue;
            }
            final Quality s = served(q.videoBps <= enough ? q : new Quality(q.maxHeight,
                    q.maxWidth, (int) enough, Math.min(q.audioBps, 128_000)));
            if (list.isEmpty() || s.bps * 1.2 < list.get(list.size() - 1).bps) {
                list.add(s);
            }
        }
        return Collections.unmodifiableList(list);
    }

    /** How many bits H.264 takes for what one bit of the original shows, as the server sees it. */
    private double finer() {
        return "hevc".equals(codec) || "h265".equals(codec) || "vp9".equals(codec) ? 1 / 0.6
                : "av1".equals(codec) ? 2 : 1;
    }

    /**
     * What comes when {@code q} is asked for. The server (Jellyfin 12.4: EncodingHelper,
     * ResolutionNormalizer) gives a picture no more bits than the original has, with some room
     * for small ones and older codecs, and no more points than the bits are enough for.
     */
    private Quality served(final Quality q) {
        long bits = Math.min(q.videoBps, sourceBps <= 2_000_000 ? sourceBps * 5 / 2
                : sourceBps <= 3_000_000 ? sourceBps * 2 : sourceBps);
        bits = Math.min(q.videoBps, Math.round(bits * Math.max(finer(), few(bits))));
        int widest = q.maxWidth;
        int highest = q.maxHeight;
        if (bits < sourceBps) {
            final double rate = fps > 0 ? fps : 30;
            final double enoughFor = bits * few(bits)
                    * (rate <= 30 ? 30 / rate : 1 / Math.sqrt(rate / 30));
            for (final int[] size : SIZES) {
                if (enoughFor <= size[1]) {
                    if (size[0] < widest) {
                        widest = size[0];
                        highest = Integer.MAX_VALUE;
                    }
                    break;
                }
            }
        }
        if (width <= 0 || height <= 0) {
            return new Quality(q.maxHeight, q.maxWidth, q.videoBps, q.audioBps, bits, q.maxWidth,
                    q.maxHeight);
        }
        final double scale = Math.min(1, Math.min(widest / (double) width,
                highest / (double) height));
        return new Quality(q.maxHeight, q.maxWidth, q.videoBps, q.audioBps, bits,
                even(width * scale), even(height * scale));
    }

    /** The server counts few bits for more than they are. */
    private static double few(final long bits) {
        return bits <= 500_000 ? 4 : bits <= 1_000_000 ? 3 : bits <= 2_000_000 ? 2.5
                : bits <= 3_000_000 ? 2 : 1;
    }

    /** What a picture of this size is called ("720p"), wide films too. */
    public static String label(final int width, final int height) {
        return width >= 840 ? HomeStreamExtractor.label(width, height)
                : width >= 600 || height >= 330 ? "360p"
                : width >= 330 || height >= 190 ? "240p" : SMALLEST + "p";
    }

    /** The server's name for the file (of a film with several). */
    public String sourceId() {
        return sourceId;
    }

    /** How long it is. */
    public long seconds() {
        return ticks / 10_000_000L;
    }

    /** Best first. */
    public List<Quality> qualities() {
        return qualities;
    }

    /** The sizes to choose from in a menu, best first ("1080p"): the numbers in the labels. */
    public List<Integer> sizes() {
        final List<Integer> list = new ArrayList<>();
        for (final Quality q : qualities) {
            if (!list.contains(q.lines)) {
                list.add(q.lines);
            }
        }
        return list;
    }

    /** Where this film is, below the server's address: append "film.m3u8" or "2.m3u8". */
    public String folder(final String session) {
        return "/Videos/" + id + "/npd/" + facts() + "/" + session + "/";
    }

    private String facts() {
        return sourceId + "_" + audioIndex + "_" + ticks + "_"
                + String.format(Locale.ROOT, "%.6f", fps) + "_" + width + "_" + height + "_"
                + sourceBps + "_" + codec;
    }

    /**
     * When piece {@code n} starts, in millionths of a second. The server starts a piece at a
     * whole number of pictures: 72 of them for a film with 23.976 a second, which is 3.003 s and
     * not 3. Taken for 3, the last pieces of a long film would be off by seconds, and the picture
     * would jump whenever the quality changes.
     */
    public long pieceMicros(final int n) {
        if (!(fps > 1 && fps < 1000)) {
            return n * PIECE_SECONDS * 1_000_000L;
        }
        final double pictures = Math.ceil(PIECE_SECONDS * fps - 1e-4);
        return Math.round(n * (pictures / fps) * 1e6);
    }

    /** The place in the film to start at for {@code seconds}: the beginning of its piece. */
    public int pieceAt(final double seconds) {
        final int n = (int) Math.floor(seconds * 1e6 / pieceMicros(1) + 1e-6);
        return Math.max(0, Math.min(n, pieces() - 1));
    }

    /** How many there are. (Half a second of leftover at the very end is not worth asking for.) */
    public int pieces() {
        final long micros = Math.max(ticks / 10 - 500_000, 1);
        final long piece = pieceMicros(1);
        return (int) ((micros + piece - 1) / piece);
    }

    /**
     * The last piece the server can begin a conversion with. Asked for a later one, it begins
     * {@value #END_SECONDS} seconds before the end all the same: so there would be seconds that
     * were there already, and the last ones would be missing.
     */
    public int lastToBegin() {
        return pieceAt(ticks / 1e7 - END_SECONDS);
    }

    /** The qualities, as an HLS list. */
    private String master(final int start, final int lines) {
        final StringBuilder m = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:6\n"
                + "#EXT-X-INDEPENDENT-SEGMENTS\n");
        final int first = Math.max(0, Math.min(start, qualities.size() - 1));
        for (int n = 0; n < qualities.size(); n++) {
            final int i = n == 0 ? first : n <= first ? n - 1 : n;
            final Quality q = qualities.get(i);
            if (lines > 0 && q.lines != lines) {
                continue;
            }
            m.append("#EXT-X-STREAM-INF:BANDWIDTH=").append(q.bps());
            if (width > 0 && height > 0) {
                m.append(",RESOLUTION=").append(q.width).append('x').append(q.height);
            }
            // (one name for all of them, H.264 High up to 1080p: they are played by one decoder;
            // and without a word on captions, players look for some in the first piece)
            m.append(",CODECS=\"avc1.640029").append(audioIndex < 0 ? "" : ",mp4a.40.2")
                    .append("\",CLOSED-CAPTIONS=NONE\n").append(i).append(".m3u8\n");
        }
        return m.toString();
    }

    /** The server rounds to a whole number, and takes one off an odd one (GetFixedOutputSize). */
    private static int even(final double size) {
        return Math.max(2, (int) Math.round(size) / 2 * 2);
    }

    /** One quality's pieces, as an HLS list. */
    private String pieces(final int quality) {
        final int count = pieces();
        final StringBuilder m = new StringBuilder(count * 32 + 200)
                .append("#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-PLAYLIST-TYPE:VOD\n")
                .append("#EXT-X-TARGETDURATION:").append((pieceMicros(1) + 999_999) / 1_000_000)
                .append("\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-INDEPENDENT-SEGMENTS\n");
        for (int n = 0; n < count; n++) {
            final long from = pieceMicros(n);
            final long to = n + 1 < count ? pieceMicros(n + 1)
                    : Math.max(from + 100_000, Math.min(ticks / 10, pieceMicros(n + 1)));
            final String micros = String.valueOf(1_000_000 + (to - from) % 1_000_000);
            m.append("#EXTINF:").append((to - from) / 1_000_000).append('.')
                    .append(micros, 1, 7).append(",\n")
                    .append(quality).append('/').append(n).append(".ts\n");
        }
        return m.append("#EXT-X-ENDLIST\n").toString();
    }

    /**
     * Where the server has a piece (without the sign-in).
     *
     * @param conversion the name of the one it comes from ({@link Conversions#asked})
     */
    public String serverPath(final int quality, final int piece, final String conversion,
                             final String deviceId) {
        final Quality q = qualities.get(quality);
        // (never the original's own picture or sound copied into the pieces: it is cut at other
        // places than the converted ones, and a change of quality would not fit)
        return "/Videos/" + id + "/hls1/main/" + piece + ".ts?MediaSourceId=" + sourceId
                + "&DeviceId=" + Utils.encodeUrlUtf8(deviceId)
                + "&PlaySessionId=" + conversion
                + "&VideoCodec=h264&AudioCodec=aac"
                + (audioIndex < 0 ? "" : "&AudioStreamIndex=" + audioIndex)
                + "&VideoBitrate=" + q.videoBps + "&AudioBitrate=" + q.audioBps
                + "&MaxWidth=" + q.maxWidth + "&MaxHeight=" + q.maxHeight
                + "&TranscodingMaxAudioChannels=2&SegmentContainer=ts&SegmentLength="
                + PIECE_SECONDS + "&MinSegments=1&BreakOnNonKeyFrames=True"
                + "&AllowVideoStreamCopy=false&AllowAudioStreamCopy=false"
                + "&runtimeTicks=" + pieceMicros(piece) * 10
                + "&actualSegmentLengthTicks=" + (pieceMicros(piece + 1) - pieceMicros(piece)) * 10;
    }

    /**
     * The conversions the server does for the player now. Each quality played is one; after a
     * change the old one would go on converting the rest of the film for a minute.
     *
     * <p>To go back to a place before the one that a conversion began at takes a new one, under
     * another name. Asked under the old name, the server sends what it still has of that place
     * from the last time. But for the last of those pieces it waits until the conversion, which
     * is somewhere else by now, has come by there again: that takes minutes
     * (GetDynamicSegment).</p>
     */
    public static final class Conversions {
        /** The server ends one that it has heard nothing of for a minute. */
        private static final long KEPT_MS = 50_000;

        private static final class One {
            private final String name;
            private int from;                    // the piece it began with
            private int last;                    // the last one that came (first: the one before)
            private long heard;                  // when something was asked of it, or told of it

            One(final String name, final int from) {
                this.name = name;
                begins(from);
            }

            private void begins(final int piece) {
                from = piece;
                last = piece - 1;
            }

            /** Whether nothing came from there yet. */
            private boolean isBeginning() {
                return last < from;
            }

            /** For that piece: whether it has to begin there, or comes to it by itself. */
            private From at(final int piece) {
                return new From(name, isBeginning() || piece > last + 1);
            }

            /**
             * Whether it is of no use for that piece: it began further on; or it still begins
             * somewhere else, and the server would finish that first (several jumps in a row).
             */
            private boolean isElsewhere(final int piece) {
                return piece < from || piece > from && isBeginning();
            }
        }

        /** Which conversion a piece comes from. */
        public static final class From {
            /** The server's name for it (play session). */
            public final String name;
            /** Whether it has to begin (anew) for that piece. */
            public final boolean begins;

            private From(final String name, final boolean begins) {
                this.name = name;
                this.begins = begins;
            }
        }

        private final LongSupplier clock;        // nanoseconds
        private String session = "";
        private int now = -1;
        private int piecesOfNow;
        private final Map<Integer, One> running = new LinkedHashMap<>();    // by their qualities
        private final List<String> over = new ArrayList<>();
        // How many there have been, by the name of the first one. (A name isn't used again: the
        // server deletes what it has under it, a moment after that conversion is over.)
        private final Map<String, Integer> begun = new LinkedHashMap<String, Integer>() {
            @Override
            protected boolean removeEldestEntry(final Map.Entry<String, Integer> eldest) {
                return size() > 50;
            }
        };

        public Conversions() {
            this(System::nanoTime);
        }

        Conversions(final LongSupplier clock) {
            this.clock = clock;
        }

        private One of(final int quality, final int piece) {
            final long time = clock.getAsLong();
            One one = running.get(quality);
            if (one == null || one.isElsewhere(piece)
                    || time - one.heard > KEPT_MS * 1_000_000) {
                if (one != null) {
                    over.add(one.name);
                }
                final String first = Asked.playSession(session, quality, 0);
                final Integer number = begun.get(first);
                begun.put(first, number == null ? 1 : number + 1);
                one = new One(Asked.playSession(session, quality, number == null ? 0 : number),
                        piece);
                running.put(quality, one);
            }
            one.heard = time;
            return one;
        }

        /** The player asks for a piece: it comes from the one that is running, or a new one. */
        public synchronized From asked(final String ofSession, final int quality,
                                       final int piece) {
            if (!ofSession.equals(session)) {
                stop();
                session = ofSession;
            }
            if (quality != now) {
                now = quality;
                piecesOfNow = 0;
            }
            final One one = of(quality, piece);
            final From from = one.at(piece);
            if (piece > one.last + 1) {
                one.begins(piece);               // (it may have begun anew there)
            }
            if (++piecesOfNow >= 4 && running.size() > 1) {
                running.remove(quality);
                stopRunning();
                running.put(quality, one);
            }
            return from;
        }

        /**
         * The same for the piece after the one that is coming, which is asked for early. Null:
         * that film isn't the one playing any more.
         */
        @Nullable
        public synchronized From next(final String ofSession, final int quality,
                                      final int piece) {
            return ofSession.equals(session) ? of(quality, piece).at(piece) : null;
        }

        /** That piece came, from the conversion of that name. (It may be over, or elsewhere.) */
        public synchronized void came(final Asked piece, final String name) {
            final One one = piece.session.equals(session) ? running.get(piece.quality) : null;
            if (one != null && one.name.equals(name) && piece.piece >= one.from) {
                one.last = piece.piece;
                one.heard = clock.getAsLong();
            }
        }

        /** The one that the server is told about, for this is what plays; or null. */
        @Nullable
        public synchronized String told(final String ofSession) {
            final One one = ofSession.equals(session) ? running.get(now) : null;
            if (one == null) {
                return null;
            }
            one.heard = clock.getAsLong();
            return one.name;
        }

        /**
         * Those that aren't needed any more, once: of another film, or from another place, and
         * once a quality has gone on for a few pieces, the other qualities'.
         */
        public synchronized List<String> over() {
            final List<String> those = new ArrayList<>(over);
            over.clear();
            return those;
        }

        private void stopRunning() {
            for (final One one : running.values()) {
                over.add(one.name);
            }
            running.clear();
        }

        private void stop() {
            stopRunning();
            now = -1;
            piecesOfNow = 0;
        }

        /** The film was stopped, if it is the one playing: all of its conversions are over. */
        public synchronized void stop(final String ofSession) {
            if (ofSession.equals(session)) {
                stop();
            }
        }
    }

    /** The original's bits per second for its picture: file size over length, less its sound. */
    public static long pictureBps(final JsonObject item, final JsonObject source,
                                  final JsonObject video) {
        final long seconds = item.getLong("RunTimeTicks", 0) / 10_000_000L;
        final long fromSize = seconds > 0 ? source.getLong("Size", 0) * 8 / seconds : 0;
        final long total = Math.max(fromSize, source.getLong("Bitrate", 0));
        long audioBps = 0;
        final JsonArray streams = source.getArray("MediaStreams");
        if (streams != null) {
            for (final Object o : streams) {
                if (o instanceof JsonObject && "Audio".equals(
                        ((JsonObject) o).getString("Type"))) {
                    audioBps += ((JsonObject) o).getLong("BitRate", 0);
                }
            }
        }
        final long estimate = total > 0 ? total - audioBps : video.getLong("BitRate", 0);
        return Math.max(Math.max(estimate, video.getLong("BitRate", 0)), 100_000);
    }
}
