package org.schabi.newpipe.extractor.services.home;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;

import org.schabi.newpipe.extractor.Image;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.InfoItemExtractor;
import org.schabi.newpipe.extractor.InfoItemsCollector;
import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.linkhandler.LinkHandler;
import org.schabi.newpipe.extractor.localization.DateWrapper;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.Description;
import org.schabi.newpipe.extractor.stream.StreamExtractor;
import org.schabi.newpipe.extractor.stream.StreamInfoItemsCollector;
import org.schabi.newpipe.extractor.stream.StreamSegment;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.extractor.stream.SubtitlesStream;
import org.schabi.newpipe.extractor.stream.VideoStream;
import org.schabi.newpipe.extractor.utils.Utils;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URL;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.Consumer;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/**
 * One movie, episode, lesson or song. Qualities offered (NewPipe's quality menu):
 * <ul>
 *     <li>the original file, sent as it is (seekable, and the one NewPipe can download), when
 *     the phone can play it;</li>
 *     <li>smaller H.264 copies made on the fly by the server (HLS): 1080p, 720p, 480p, 360p,
 *     only those smaller than the original. For sound only, AAC at 128 kbit/s: of a song that is
 *     AAC itself only when the copy is clearly smaller.</li>
 * </ul>
 * Each stream's id says how many bits per second it needs ("original-2400000",
 * "h264-720-1960000"), which NewPipe Sync's Smart Play uses to plan playback. As its manifest,
 * each has the address of the film in all sizes at once ({@link HomeFilm}): the player goes from
 * one to another there as the connection changes ("Auto": NewPipe Sync's FilmPlay).
 */
public class HomeStreamExtractor extends StreamExtractor {
    /** Converted qualities: label, height, width, video bits per second. */
    private static final Object[][] LADDER = {
            {"1080p", 1080, 1920, 4_000_000},
            {"720p", 720, 1280, 1_800_000},
            {"480p", 480, 854, 1_000_000},
            {"360p", 360, 640, 600_000},
    };
    static final int AUDIO_BPS = 160_000;
    /** The converted sound-only copy. */
    private static final int SOUND_BPS = 128_000;
    /** How long an answer that was asked for early is good. */
    private static final long EARLY_NS = 10_000_000_000L;
    private static final Set<String> PHONE_VIDEO = Set.of("h264", "hevc", "av1", "vp9", "vp8");
    private static final Set<String> PHONE_AUDIO = Set.of(
            "aac", "mp3", "opus", "flac", "vorbis", "alac", "mp2");
    /**
     * Matroska (.mkv): NewPipe Sync adds it to NewPipe Extractor's formats (apply.py); null in
     * NewPipe Desktop's engine, whose extractor has none (its player can't open .mkv files).
     */
    static final MediaFormat MATROSKA = formatWithSuffix("mkv");

    /** What an app does as soon as a film's files are known: the rest of its page takes longer. */
    public interface Opened {
        /**
         * @param id          the server's
         * @param page        its address in the app
         * @param film        the address of the film in all its sizes (its streams' "manifest")
         * @param sizes       the same as streams to choose from
         * @param originalBps of its own file, or 0 when that can't be played as it is
         * @param stoppedAt   where you stopped watching it, on any device, in seconds, or 0
         * @param begun       when its page was asked for (System.nanoTime())
         */
        void film(String id, String page, String film, List<VideoStream> sizes, long originalBps,
                  long stoppedAt, long begun);
    }

    @Nullable
    private static volatile Opened opened;
    /** Hears of songs that were looked up; null while they come with their albums. */
    @Nullable
    private static volatile Consumer<String> songs;
    @Nullable
    private static volatile Early early;

    private JsonObject item;
    @Nullable
    private JsonObject source;
    private String base;
    /** The film in all its sizes, for the player to change between, or null. */
    @Nullable
    private String allSizes;

    public HomeStreamExtractor(final StreamingService service, final LinkHandler linkHandler) {
        super(service, linkHandler);
    }

    /** Another one takes the place of the one before. (Called on the thread that loads the page.) */
    public static void whenOpened(@Nonnull final Opened what) {
        opened = what;
    }

    /**
     * From now on a song is looked up without the others of its album: hundreds, sometimes, and
     * all it takes to play this one waits for them. {@link #album} has them, for later.
     *
     * @param found gets the server's id of each when it is here (on the thread that loads it)
     */
    public static void songsAlone(@Nonnull final Consumer<String> found) {
        songs = found;
    }

    /** An item's page that was asked for before NewPipe did. */
    private static final class Early {
        final String id;
        final long at = System.nanoTime();
        final FutureTask<JsonObject> page;

        Early(final String id) {
            this.id = id;
            this.page = new FutureTask<>(() -> about(id));
        }
    }

    /** Looks up what NewPipe will look up in a moment: it gets that answer. (Network.) */
    public static void ask(@Nonnull final String id) {
        final Early e = new Early(id);
        early = e;
        e.page.run();
    }

    private static JsonObject page(final String id) throws IOException, ExtractionException {
        final Early e = early;
        if (e != null && e.id.equalsIgnoreCase(id) && System.nanoTime() - e.at < EARLY_NS) {
            early = null;
            try {
                return e.page.get();
            } catch (final InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("not wanted any more");
            } catch (final ExecutionException failed) {
                if (failed.getCause() instanceof IOException) {
                    throw (IOException) failed.getCause();
                } else if (failed.getCause() instanceof ExtractionException) {
                    throw (ExtractionException) failed.getCause();
                }
            }
        }
        return about(id);
    }

    /** Where the file of a song is, by its id alone. (Network.) */
    @Nonnull
    public static String fileOf(@Nonnull final String id) throws ExtractionException {
        return file(HomeMediaConfig.address(), id, id);
    }

    private static String file(final String base, final String id, final String source) {
        return base + "/Audio/" + id + "/stream?static=true&MediaSourceId=" + source + common();
    }

    /** What comes after a song on its album, then what came before; nothing for a film. */
    @Nonnull
    public static List<InfoItem> album(@Nonnull final StreamingService homeMedia,
                                       @Nonnull final String page)
            throws IOException, ExtractionException {
        final HomeStreamExtractor song = (HomeStreamExtractor) homeMedia.getStreamExtractor(page);
        song.fetchPage();
        return HomeItems.isAudio(song.item) ? new ArrayList<>(song.related().getItems())
                : new ArrayList<>();
    }

    @Override
    public void onFetchPage(@Nonnull final Downloader downloader)
            throws IOException, ExtractionException {
        final long begun = System.nanoTime();
        item = about();
        if (!HomeItems.isStream(item)) {
            throw new HomeMediaException("This is a folder, not something to play");
        }
        base = HomeMediaConfig.address();
        final JsonArray sources = item.getArray("MediaSources");
        source = sources == null || sources.isEmpty() ? null : sources.getObject(0);
        final JsonObject video = firstStream("Video");
        final Consumer<String> found = songs;
        if (found != null && HomeItems.isAudio(item)) {
            found.accept(getIdQuiet());
        }
        final HomeFilm film = source == null || HomeItems.isAudio(item) ? null
                : HomeFilm.of(item, source, video, defaultAudio());
        if (film == null) {
            return;
        }
        // (the player gives each playing of it a name of its own)
        allSizes = base + film.folder("any") + "film.m3u8";
        final Opened then = opened;
        if (then != null) {
            then.film(item.getString("Id"), getUrl(), allSizes, getVideoStreams(),
                    playsAsItIs(video) ? originalBps(video) : 0,
                    HomeMediaConfig.stoppedAt(item), begun);
        }
    }

    /** What the server says about it, its files included. (NewPipe Desktop knows it by then.) */
    JsonObject about() throws IOException, ExtractionException {
        return page(getId());
    }

    static JsonObject about(final String id) throws IOException, ExtractionException {
        return HomeMediaConfig.getJson("/Items/" + id + "?userId="
                + HomeMediaConfig.userId() + "&Fields=MediaSources,Overview,Genres,ParentId,"
                + "People,PremiereDate,ProductionYear,OfficialRating,Chapters,Studios"
                + "&EnableImageTypes=Primary,Thumb,Backdrop&ImageTypeLimit=1");
    }

    /** Whether the phone can play the file itself. */
    private boolean playsAsItIs(final JsonObject video) {
        final JsonObject audio = defaultAudio();
        return containerFormat() != null
                && PHONE_VIDEO.contains(lower(video.getString("Codec", "")))
                && (audio == null || PHONE_AUDIO.contains(lower(audio.getString("Codec", ""))));
    }

    /** What the file itself takes of the connection. */
    private long originalBps(final JsonObject video) {
        return sourceVideoBitrate(video) + (defaultAudio() == null ? 0 : AUDIO_BPS);
    }

    @Nonnull
    @Override
    public String getName() {
        return item.getString("Name", "");
    }

    @Nonnull
    @Override
    public List<Image> getThumbnails() {
        return HomeItems.images(item, true);
    }

    @Nonnull
    @Override
    public Description getDescription() {
        final StringBuilder sb = new StringBuilder(item.getString("Overview", ""));
        final JsonArray genres = item.getArray("Genres");
        final List<String> cast = new ArrayList<>();
        final JsonArray people = item.getArray("People");
        if (people != null) {
            for (final Object o : people) {
                final JsonObject p = (JsonObject) o;
                if ("Actor".equals(p.getString("Type")) && cast.size() < 6) {
                    cast.add(p.getString("Name", ""));
                }
            }
        }
        if (genres != null && !genres.isEmpty()) {
            sb.append(sb.length() > 0 ? "\n\n" : "").append(join(genres));
        }
        if (!cast.isEmpty()) {
            sb.append(sb.length() > 0 ? "\n" : "").append("Starring ")
                    .append(String.join(", ", cast));
        }
        return Description.of(sb.toString(), Description.Type.PLAIN_TEXT);
    }

    @Override
    public long getLength() {
        return HomeItems.seconds(item);
    }

    @Override
    public long getViewCount() {
        return -1;
    }

    @Nonnull
    @Override
    public String getUploaderUrl() {
        return "";
    }

    @Nonnull
    @Override
    public String getUploaderName() {
        return HomeItems.byline(item, null);
    }

    @Nullable
    @Override
    public String getTextualUploadDate() {
        if (!"Episode".equals(item.getString("Type")) || !item.has("PremiereDate")) {
            return null;    // a movie's year is in the line under its title already
        }
        return item.getString("PremiereDate", "").split("T")[0];
    }

    @Nullable
    @Override
    public DateWrapper getUploadDate() {
        final String date = getTextualUploadDate();
        if (date == null) {
            return null;
        }
        try {
            return new DateWrapper(OffsetDateTime.parse(item.getString("PremiereDate")));
        } catch (final RuntimeException e) {
            return null;
        }
    }

    @Override
    public StreamType getStreamType() {
        return HomeItems.isAudio(item) ? StreamType.AUDIO_STREAM : StreamType.VIDEO_STREAM;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Streams
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public List<VideoStream> getVideoStreams() {
        if (source == null || HomeItems.isAudio(item)) {
            return List.of();
        }
        final JsonObject video = firstStream("Video");
        if (video == null) {
            return List.of();
        }
        final JsonObject audio = defaultAudio();
        final String label = label(video.getInt("Width", 0), video.getInt("Height", 0));
        final int labelHeight = Integer.parseInt(label.replace("p", ""));
        final long sourceBps = sourceVideoBitrate(video);
        final boolean original = playsAsItIs(video);

        final List<VideoStream> list = new ArrayList<>();
        if (original) {
            list.add(new VideoStream.Builder()
                    .setId("original-" + originalBps(video))
                    .setContent(base + "/Videos/" + getIdQuiet() + "/stream?static=true&MediaSourceId="
                            + source.getString("Id") + common(), true)
                    .setMediaFormat(containerFormat())
                    .setDeliveryMethod(DeliveryMethod.PROGRESSIVE_HTTP)
                    .setManifestUrl(allSizes)
                    .setResolution(label)
                    .setIsVideoOnly(false)
                    .build());
        }
        for (final Object[] rung : LADDER) {
            final String rungLabel = (String) rung[0];
            final int height = (int) rung[1];
            final int bps = (int) rung[3];
            if (height > Math.max(labelHeight, 360)
                    || original && (rungLabel.equals(label) || bps >= sourceBps * 0.9)) {
                continue;   // no bigger than the original, and one entry per quality
            }
            list.add(new VideoStream.Builder()
                    .setId("h264-" + height + "-" + (bps + AUDIO_BPS))
                    .setContent(base + "/Videos/" + getIdQuiet() + "/master.m3u8?MediaSourceId="
                            + source.getString("Id") + "&VideoCodec=h264&AudioCodec=aac"
                            + audioIndex(audio) + "&VideoBitrate=" + bps + "&AudioBitrate="
                            + AUDIO_BPS + "&MaxWidth=" + rung[2] + "&MaxHeight=" + height
                            + "&TranscodingMaxAudioChannels=2&SegmentContainer=ts&MinSegments=1"
                            + "&BreakOnNonKeyFrames=True" + common(), true)
                    .setMediaFormat(MediaFormat.MPEG_4)
                    .setDeliveryMethod(DeliveryMethod.HLS)
                    .setManifestUrl(allSizes)
                    .setResolution(rungLabel)
                    .setIsVideoOnly(false)
                    .build());
        }
        return list;
    }

    @Override
    public List<VideoStream> getVideoOnlyStreams() {
        return List.of();
    }

    @Override
    public List<AudioStream> getAudioStreams() {
        if (source == null) {
            return List.of();
        }
        final List<AudioStream> list = new ArrayList<>();
        final JsonObject audio = defaultAudio();
        boolean copy = audio != null;
        if (HomeItems.isAudio(item) && audio != null) {
            final String codec = lower(audio.getString("Codec", ""));
            final MediaFormat format = audioFormat(lower(source.getString("Container", "")), codec);
            if (format != null) {      // a song or audiobook file the phone plays as it is
                list.add(new AudioStream.Builder()
                        .setId("original-" + Math.max(audio.getInt("BitRate", 0), 1))
                        .setContent(file(base, getIdQuiet(), source.getString("Id")), true)
                        .setMediaFormat(format)
                        .setDeliveryMethod(DeliveryMethod.PROGRESSIVE_HTTP)
                        .setAverageBitrate(audio.getInt("BitRate", 0) / 1000)
                        .build());
                // NewPipe plays the one with more bits: a song saved from YouTube has 127 kbit/s,
                // and the server would convert it to 128 each time, for nothing.
                final int bps = audio.getInt("BitRate", 0);
                copy = format != MediaFormat.M4A || !"aac".equals(codec)
                        || bps <= 0 || SOUND_BPS < bps * 0.9;
            }
        }
        if (copy) {                    // sound only (background play), converted to AAC
            list.add(new AudioStream.Builder()
                    .setId("aac-" + SOUND_BPS)
                    .setContent(base + "/Audio/" + getIdQuiet() + "/master.m3u8?MediaSourceId="
                            + source.getString("Id") + "&AudioCodec=aac" + audioIndex(audio)
                            + "&AudioBitrate=" + SOUND_BPS + "&TranscodingMaxAudioChannels=2"
                            + "&SegmentContainer=ts" + common(), true)
                    .setMediaFormat(MediaFormat.M4A)
                    .setDeliveryMethod(DeliveryMethod.HLS)
                    .setAverageBitrate(SOUND_BPS / 1000)
                    .build());
        }
        return list;
    }

    @Nonnull
    @Override
    public List<SubtitlesStream> getSubtitlesDefault() throws ExtractionException {
        final List<SubtitlesStream> list = new ArrayList<>();
        if (source == null) {
            return list;
        }
        for (final Object o : streams()) {
            final JsonObject s = (JsonObject) o;
            if (!"Subtitle".equals(s.getString("Type")) || !s.getBoolean("IsTextSubtitleStream")) {
                continue;
            }
            final int index = s.getInt("Index");
            final String lang = s.getString("Language", "und");
            list.add(new SubtitlesStream.Builder()
                    .setId("sub-" + index)
                    .setContent(base + "/Videos/" + getIdQuiet() + "/" + source.getString("Id")
                            + "/Subtitles/" + index + "/0/Stream.vtt?ApiKey="
                            + HomeMediaConfig.token(), true)
                    .setMediaFormat(MediaFormat.VTT)
                    .setDeliveryMethod(DeliveryMethod.PROGRESSIVE_HTTP)
                    .setLanguageCode(Utils.isNullOrEmpty(lang) ? "und" : lang)
                    .setName(s.getString("DisplayTitle", null))
                    .setAutoGenerated(false)
                    .build());
        }
        return list;
    }

    /** What comes next: the next lessons of a course, episodes of a show, songs of an album. */
    @Nullable
    @Override
    public InfoItemsCollector<? extends InfoItem, ? extends InfoItemExtractor> getRelatedItems()
            throws IOException, ExtractionException {
        return songs != null && HomeItems.isAudio(item) ? null : related();
    }

    private StreamInfoItemsCollector related() throws IOException, ExtractionException {
        final StreamInfoItemsCollector collector = new StreamInfoItemsCollector(getServiceId());
        final String uid = HomeMediaConfig.userId();
        final String type = item.getString("Type", "");
        if ("Episode".equals(type) && item.has("SeriesId")) {
            final JsonArray eps = HomeMediaConfig.items(HomeMediaConfig.getJson("/Shows/"
                    + item.getString("SeriesId") + "/Episodes?userId=" + uid + "&StartItemId="
                    + getId() + "&Limit=25&" + HomeItems.FIELDS));
            HomeItems.collectStreams(collector, after(eps), null);
        } else if ("Movie".equals(type)) {
            HomeItems.collectStreams(collector, HomeMediaConfig.items(HomeMediaConfig.getJson(
                    "/Items/" + getId() + "/Similar?userId=" + uid + "&Limit=12&"
                            + HomeItems.FIELDS)), null);
        } else if (item.has("ParentId") || item.has("AlbumId")) {
            final boolean song = HomeItems.isAudio(item) && item.has("AlbumId");
            final String parent = song ? item.getString("AlbumId") : item.getString("ParentId");
            final JsonArray siblings = HomeMediaConfig.items(HomeMediaConfig.getJson(
                    "/Items?userId=" + uid + "&ParentId=" + parent + "&IsFolder=false"
                            + "&SortBy=" + (song ? "ParentIndexNumber,IndexNumber,SortName"
                            : "SortName") + "&Limit=400&"
                            // (the film waits for this: without the long descriptions)
                            + HomeItems.FIELDS.replace("Overview,", "")));
            HomeItems.collectStreams(collector, after(siblings),
                    song ? null : HomeMediaConfig.parentName(parent));
        }
        return collector;
    }

    /** The items after this one, then those before it (so "next" is the next lesson). */
    private JsonArray after(final JsonArray list) {
        final JsonArray later = new JsonArray();
        final JsonArray earlier = new JsonArray();
        boolean seen = false;
        for (final Object o : list) {
            final JsonObject i = (JsonObject) o;
            if (getIdQuiet().equalsIgnoreCase(i.getString("Id", ""))) {
                seen = true;
            } else if (seen) {
                later.add(i);
            } else {
                earlier.add(i);
            }
        }
        later.addAll(earlier);
        return later;
    }

    private String getIdQuiet() {
        return item.getString("Id", "");
    }

    @Nonnull
    @Override
    public String getCategory() {
        final JsonArray genres = item.getArray("Genres");
        return genres == null ? "" : join(genres);
    }

    @Nonnull
    @Override
    public List<String> getTags() {
        final List<String> tags = new ArrayList<>();
        final JsonArray genres = item.getArray("Genres");
        if (genres != null) {
            for (final Object g : genres) {
                tags.add(String.valueOf(g));
            }
        }
        return tags;
    }

    @Nonnull
    @Override
    public String getHost() {
        try {
            return new URL(base).getHost();
        } catch (final Exception e) {
            return "";
        }
    }

    @Nonnull
    @Override
    public Privacy getPrivacy() {
        return Privacy.PRIVATE;
    }

    @Nonnull
    @Override
    public List<StreamSegment> getStreamSegments() {
        final List<StreamSegment> segments = new ArrayList<>();
        final JsonArray chapters = item.getArray("Chapters");
        if (chapters == null || chapters.size() < 2) {
            return segments;
        }
        for (final Object o : chapters) {
            final JsonObject c = (JsonObject) o;
            segments.add(new StreamSegment(c.getString("Name", ""),
                    (int) (c.getLong("StartPositionTicks", 0) / 10_000_000L)));
        }
        return segments;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Helpers
    //////////////////////////////////////////////////////////////////////////*/

    private JsonArray streams() {
        final JsonArray s = source == null ? null : source.getArray("MediaStreams");
        return s == null ? new JsonArray() : s;
    }

    @Nullable
    private JsonObject firstStream(final String type) {
        for (final Object o : streams()) {
            final JsonObject s = (JsonObject) o;
            if (type.equals(s.getString("Type"))) {
                return s;
            }
        }
        return null;
    }

    @Nullable
    private JsonObject defaultAudio() {
        final int wanted = source == null ? -1 : source.getInt("DefaultAudioStreamIndex", -1);
        for (final Object o : streams()) {
            final JsonObject s = (JsonObject) o;
            if ("Audio".equals(s.getString("Type")) && s.getInt("Index", -2) == wanted) {
                return s;
            }
        }
        return firstStream("Audio");
    }

    private static String audioIndex(@Nullable final JsonObject audio) {
        return audio == null ? "" : "&AudioStreamIndex=" + audio.getInt("Index", 0);
    }

    /** Who is asking, a fresh play session, and the sign-in. */
    private static String common() {
        return "&DeviceId=" + Utils.encodeUrlUtf8(HomeMediaConfig.deviceId())
                + "&PlaySessionId=" + UUID.randomUUID().toString().replace("-", "")
                + "&ApiKey=" + HomeMediaConfig.token();
    }

    /** A 1920×800 widescreen movie is "1080p" with the black bars trimmed: name by width. */
    static String label(final int width, final int height) {
        if (width >= 3800) {
            return "2160p";
        } else if (width >= 1900) {
            return "1080p";
        } else if (width >= 1260) {
            return "720p";
        } else if (width >= 840) {
            return "480p";
        } else if (height > 0) {
            return height + "p";
        }
        return "360p";
    }

    /** The original's video bits per second: file size over length, less its audio. */
    private long sourceVideoBitrate(final JsonObject video) {
        final long seconds = HomeItems.seconds(item);
        final long fromSize = seconds > 0 ? source.getLong("Size", 0) * 8 / seconds : 0;
        final long total = Math.max(fromSize, source.getLong("Bitrate", 0));
        long audioBps = 0;
        for (final Object o : streams()) {
            final JsonObject s = (JsonObject) o;
            if ("Audio".equals(s.getString("Type"))) {
                audioBps += s.getLong("BitRate", 0);
            }
        }
        final long estimate = total > 0 ? total - audioBps : video.getLong("BitRate", 0);
        return Math.max(Math.max(estimate, video.getLong("BitRate", 0)), 100_000);
    }

    @Nullable
    private MediaFormat containerFormat() {
        final String c = lower(source.getString("Container", ""));
        for (final String part : c.split(",")) {
            switch (part.trim()) {
                case "mp4":
                case "m4v":
                case "mov":
                    return MediaFormat.MPEG_4;
                case "webm":
                    return MediaFormat.WEBM;
                case "mkv":
                case "matroska":
                    return MATROSKA;
                default:
                    break;
            }
        }
        return null;
    }

    /** The extractor's format for files ending in {@code suffix}, or null when it has none. */
    @Nullable
    static MediaFormat formatWithSuffix(final String suffix) {
        for (final MediaFormat f : MediaFormat.values()) {
            if (suffix.equals(f.getSuffix())) {
                return f;
            }
        }
        return null;
    }

    @Nullable
    private static MediaFormat audioFormat(final String container, final String codec) {
        switch (codec) {
            case "mp3":
                return MediaFormat.MP3;
            case "flac":
                return MediaFormat.FLAC;
            case "aac":
            case "alac":
                return container.contains("m4a") || container.contains("mp4")
                        || container.contains("m4b") ? MediaFormat.M4A : null;
            case "opus":
                return container.contains("ogg") ? MediaFormat.OPUS : null;
            case "vorbis":
                return container.contains("ogg") ? MediaFormat.OGG : null;
            default:
                return null;
        }
    }

    private static String lower(final String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }

    private static String join(final JsonArray array) {
        final List<String> parts = new ArrayList<>();
        for (final Object o : array) {
            parts.add(String.valueOf(o));
        }
        return String.join(", ", parts);
    }
}
