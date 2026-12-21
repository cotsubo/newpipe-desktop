package org.schabi.newpipe.extractor.services.archive;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonParserException;

import org.schabi.newpipe.extractor.Image;
import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.exceptions.ParsingException;
import org.schabi.newpipe.extractor.services.home.HomeMediaException;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.SubtitlesStream;
import org.schabi.newpipe.extractor.stream.VideoStream;
import org.schabi.newpipe.extractor.utils.Utils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Talks to the Internet Archive (archive.org): its search, its item descriptions, and where an
 * item's files are. An item (a film, an audiobook, a radio series) is made of parts: each original
 * file with the copies archive.org made of it (an MPEG-2 film and its MP4s, a chapter's MP3s).
 */
final class ArchiveApi {
    static final String SITE = "https://archive.org";
    /** archive.org's own public-domain film collections. */
    static final String PD_FILMS =
            "feature_films OR silent_films OR classic_tv OR animationandcartoons OR prelinger";
    /** … and its audiobooks (LibriVox) and old-time radio. */
    static final String PD_ALL = PD_FILMS + " OR librivoxaudio OR oldtimeradio";
    /** Items of these collections are books and series of episodes: shown as playlists. */
    static final Set<String> SERIES = Set.of("librivoxaudio", "oldtimeradio");
    static final Set<String> PD_COLLECTIONS = Set.of(PD_ALL.split(" OR "));
    /** Items with files (archive.org keeps some entries whose files are gone). */
    static final String HAS_FILES = "item_size:[1000000 TO 100000000000000]";
    /**
     * Leaves out the catch-alls where anyone's uploads land (copyrighted films among them), empty
     * entries, and anything tagged as exploitation or nudity.
     */
    static final String CLEAN = "NOT collection:(feature_films_unsorted OR animation_unsorted) AND "
            + HAS_FILES + " AND NOT subject:(sexploitation OR exploitation OR nudity OR nude"
            + " OR erotic OR erotica)";
    /** Films from 1978 on are practically never public domain in the US. */
    static final String OLD_FILMS = "NOT year:[1978 TO 2100]";
    /** archive.org's public-domain films, audiobooks and radio, cleaned up as above. */
    static final String PUBLIC_DOMAIN = "((mediatype:movies AND collection:(" + PD_FILMS + ") AND "
            + OLD_FILMS + ") OR (mediatype:audio AND collection:(librivoxaudio OR oldtimeradio)))"
            + " AND " + CLEAN;
    static final int ROWS = 50;
    private static final String[] FIELDS = {"identifier", "title", "creator", "year", "date",
            "downloads", "mediatype", "collection", "runtime"};
    private static final Pattern PAGE = Pattern.compile("&page=(\\d+)");
    private static final Pattern MINUTES = Pattern.compile("^(\\d+)\\s*min");
    private static final Pattern LEADING_NUMBER = Pattern.compile("^\\d+");
    private static final Pattern CC = Pattern.compile("licenses/([a-z-]+)/");
    private static final Set<String> VIDEO = Set.of("mp4", "m4v", "mkv", "webm");
    private static final Set<String> AUDIO = Set.of("mp3", "ogg", "m4a", "m4b", "opus");
    private static final Set<String> SOURCE = Set.of("mpeg", "mpg", "avi", "ogv", "flac", "wav",
            "aiff", "wma", "wmv", "flv", "mov", "ts", "vob", "m2ts", "3gp", "dv");
    private static final Set<String> SUBTITLES = Set.of("srt", "vtt");
    private static final int CACHE_SIZE = 24;
    private static final Map<String, JsonObject> CACHE = Collections.synchronizedMap(
            new LinkedHashMap<String, JsonObject>(CACHE_SIZE, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(final Map.Entry<String, JsonObject> e) {
                    return size() > CACHE_SIZE;
                }
            });

    private ArchiveApi() {
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Fetching
    //////////////////////////////////////////////////////////////////////////*/

    static JsonObject getJson(final String url) throws IOException, ExtractionException {
        final Response r = NewPipe.getDownloader().get(url);
        if (r.responseCode() >= 400) {
            throw new ExtractionException("archive.org answered " + r.responseCode());
        }
        try {
            return JsonParser.object().from(r.responseBody());
        } catch (final JsonParserException e) {
            throw new ParsingException("archive.org sent something unreadable", e);
        }
    }

    /** An item's description and list of files (kept for a while: pages ask more than once). */
    static JsonObject item(final String id) throws IOException, ExtractionException {
        final JsonObject cached = CACHE.get(id);
        if (cached != null) {
            return cached;
        }
        final JsonObject json = getJson(SITE + "/metadata/" + Utils.encodeUrlUtf8(id));
        if (!(json.get("metadata") instanceof JsonObject) || json.getBoolean("is_dark", false)) {
            throw new HomeMediaException("This is no longer on archive.org.");
        }
        CACHE.put(id, json);
        return json;
    }

    static JsonObject meta(final JsonObject item) {
        final Object m = item.get("metadata");
        return m instanceof JsonObject ? (JsonObject) m : new JsonObject();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Searching
    //////////////////////////////////////////////////////////////////////////*/

    static String searchUrl(final String query, final String sort, final int page) {
        final StringBuilder sb = new StringBuilder(SITE).append("/advancedsearch.php?q=")
                .append(Utils.encodeUrlUtf8(query));
        for (final String f : FIELDS) {
            sb.append("&fl%5B%5D=").append(f);
        }
        if (sort != null) {
            sb.append("&sort%5B%5D=").append(Utils.encodeUrlUtf8(sort));
        }
        return sb.append("&rows=").append(ROWS).append("&page=").append(page)
                .append("&output=json").toString();
    }

    static int pageOf(final String url) {
        final Matcher m = PAGE.matcher(url);
        return m.find() ? Integer.parseInt(m.group(1)) : 1;
    }

    static String withPage(final String url, final int page) {
        return PAGE.matcher(url).replaceFirst("&page=" + page);
    }

    static boolean hasMore(final String url, final JsonObject json) {
        final long found = response(json).getLong("numFound", 0);
        return (long) pageOf(url) * ROWS < found;
    }

    static JsonArray docs(final JsonObject json) {
        final Object docs = response(json).get("docs");
        return docs instanceof JsonArray ? (JsonArray) docs : new JsonArray();
    }

    private static JsonObject response(final JsonObject json) {
        final Object r = json.get("response");
        return r instanceof JsonObject ? (JsonObject) r : new JsonObject();
    }

    /** The words of a search, made safe for archive.org's query language. */
    static List<String> words(final String query) {
        final String cleaned = query.toLowerCase(Locale.ROOT)
                .replaceAll("[+\\-&|!(){}\\[\\]^\"~*?:\\\\/]", " ").trim();
        final List<String> out = new ArrayList<>();
        if (!cleaned.isEmpty()) {
            Collections.addAll(out, cleaned.split("\\s+"));
        }
        return out;
    }

    /** Every word in the title or the creator ("calvin institutes" finds Calvin's Institutes). */
    static String titleOrCreator(final List<String> words) {
        final StringBuilder sb = new StringBuilder();
        for (final String w : words) {
            if (sb.length() > 0) {
                sb.append(" AND ");
            }
            sb.append("(title:(").append(w).append(") OR creator:(").append(w).append("))");
        }
        return sb.toString();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Values
    //////////////////////////////////////////////////////////////////////////*/

    /** A metadata value that may be text or a list of texts: the first one. */
    static String text(final JsonObject o, final String key) {
        final Object v = o.get(key);
        if (v instanceof JsonArray) {
            final JsonArray a = (JsonArray) v;
            return a.isEmpty() || a.get(0) == null ? "" : String.valueOf(a.get(0)).trim();
        }
        return v == null ? "" : String.valueOf(v).trim();
    }

    static List<String> texts(final JsonObject o, final String key) {
        final List<String> out = new ArrayList<>();
        final Object v = o.get(key);
        if (v instanceof JsonArray) {
            for (final Object x : (JsonArray) v) {
                if (x != null) {
                    out.add(String.valueOf(x).trim());
                }
            }
        } else if (v != null) {
            out.add(String.valueOf(v).trim());
        }
        return out;
    }

    /** "4646.42", "77:26" or "1:17:26" in seconds; -1 when unknown. */
    static long seconds(final String length) {
        if (Utils.isNullOrEmpty(length)) {
            return -1;
        }
        final String t = length.trim();
        try {
            if (t.contains(":")) {
                double total = 0;
                for (final String piece : t.split(":")) {
                    total = total * 60 + Double.parseDouble(piece.trim());
                }
                return Math.round(total);
            }
            final Matcher m = MINUTES.matcher(t);
            if (m.find()) {
                return Long.parseLong(m.group(1)) * 60;
            }
            return Math.round(Double.parseDouble(t));
        } catch (final NumberFormatException e) {
            return -1;
        }
    }

    static List<Image> images(final String id) {
        return List.of(new Image(SITE + "/services/img/" + Utils.encodeUrlUtf8(id),
                Image.HEIGHT_UNKNOWN, Image.WIDTH_UNKNOWN, Image.ResolutionLevel.LOW));
    }

    static String detailsUrl(final String id) {
        return SITE + "/details/" + id;
    }

    static String partUrl(final String id, final String file) {
        return SITE + "/details/" + id + "/" + encodePath(file);
    }

    static String listUrl(final String id) {
        return SITE + "/download/" + id;
    }

    static String fileUrl(final String id, final String file) {
        return SITE + "/download/" + id + "/" + encodePath(file);
    }

    static String encodePath(final String path) {
        final StringBuilder sb = new StringBuilder();
        for (final String segment : path.split("/", -1)) {
            if (sb.length() > 0) {
                sb.append('/');
            }
            sb.append(Utils.encodeUrlUtf8(segment).replace("+", "%20"));
        }
        return sb.toString();
    }

    /** "Public domain", "Creative Commons BY-NC-ND", the rights text, or "". */
    static String licence(final JsonObject meta) {
        final String url = text(meta, "licenseurl").toLowerCase(Locale.ROOT);
        if (url.contains("publicdomain")) {
            return "Public domain";
        }
        if (url.contains("creativecommons.org/licenses/")) {
            final Matcher m = CC.matcher(url);
            return "Creative Commons" + (m.find() ? " " + m.group(1).toUpperCase(Locale.ROOT) : "");
        }
        final String rights = text(meta, "rights");
        return rights.length() > 300 ? rights.substring(0, 300) + "…" : rights;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Parts
    //////////////////////////////////////////////////////////////////////////*/

    /** One thing to play: an original file and the copies made of it. */
    static final class Part {
        final String key;
        String file = "";
        String title = "";
        long track = Long.MAX_VALUE;
        long seconds = -1;
        final List<JsonObject> videos = new ArrayList<>();
        final List<JsonObject> audios = new ArrayList<>();
        final List<JsonObject> subtitles = new ArrayList<>();
        final Set<String> names = new HashSet<>();

        Part(final String key) {
            this.key = key;
        }

        boolean isVideo() {
            return !videos.isEmpty();
        }

        boolean isWholeBook() {      // LibriVox: the chapters again, as one M4B file
            if (isVideo() || audios.isEmpty()) {
                return false;
            }
            for (final JsonObject a : audios) {
                if (!"m4b".equals(ext(a.getString("name", "")))) {
                    return false;
                }
            }
            return true;
        }
    }

    static String ext(final String name) {
        final int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    static String stem(final String name) {
        final int dot = name.lastIndexOf('.');
        return dot < 0 ? name : name.substring(0, dot);
    }

    /** The parts of an item, in order (track number, then name). Same grouping as the laptop. */
    static List<Part> parts(final JsonObject item) {
        final Map<String, Part> byKey = new LinkedHashMap<>();
        final Object files = item.get("files");
        final List<JsonObject> subtitles = new ArrayList<>();
        if (files instanceof JsonArray) {
            for (final Object o : (JsonArray) files) {
                if (!(o instanceof JsonObject)) {
                    continue;
                }
                final JsonObject f = (JsonObject) o;
                final String name = f.getString("name", "");
                final String ext = ext(name);
                final boolean original = !"derivative".equals(f.getString("source", ""));
                if (SUBTITLES.contains(ext)) {
                    if (original) {
                        subtitles.add(f);       // made by a person, not archive.org's guesses
                    }
                    continue;
                }
                if (!VIDEO.contains(ext) && !AUDIO.contains(ext) && !SOURCE.contains(ext)) {
                    continue;
                }
                final String from = original ? name : f.getString("original", name);
                final Part part = byKey.computeIfAbsent(stem(from), Part::new);
                part.names.add(name);
                if (original) {
                    if (part.file.isEmpty()) {
                        part.file = name;
                    }
                    if (part.title.isEmpty()) {
                        part.title = f.getString("title", "").trim();
                    }
                    final Matcher m = LEADING_NUMBER.matcher(f.getString("track", ""));
                    if (m.find()) {
                        try {
                            part.track = Math.min(part.track, Long.parseLong(m.group()));
                        } catch (final NumberFormatException ignored) {
                            // a track number too long to be one
                        }
                    }
                }
                if (part.seconds < 0) {
                    part.seconds = seconds(f.getString("length", ""));
                }
                if (VIDEO.contains(ext)) {
                    part.videos.add(f);
                } else if (AUDIO.contains(ext)) {
                    part.audios.add(f);
                }
            }
        }
        final List<Part> out = new ArrayList<>();
        boolean chapters = false;
        for (final Part p : byKey.values()) {
            if (p.isVideo() || !p.audios.isEmpty()) {
                out.add(p);
                chapters |= !p.isWholeBook();
            }
        }
        if (chapters) {
            out.removeIf(Part::isWholeBook);
        }
        for (final Part p : out) {
            if (p.file.isEmpty()) {
                p.file = (p.isVideo() ? p.videos : p.audios).get(0).getString("name", "");
            }
            if (p.title.isEmpty()) {
                final String base = p.file.substring(p.file.lastIndexOf('/') + 1);
                p.title = stem(base);
            }
        }
        for (final JsonObject s : subtitles) {      // "film.srt" or "film.en.srt" goes with "film"
            final String name = s.getString("name", "");
            for (final Part p : out) {
                if (name.startsWith(p.key + ".") && p.isVideo()) {
                    p.subtitles.add(s);
                    break;
                }
            }
        }
        out.sort(Comparator.<Part>comparingLong(p -> p.track)
                .thenComparing((a, b) -> naturalCompare(a.key, b.key)));
        return out;
    }

    /** The part a link to the whole item plays: the film itself rather than its trailer. */
    static Part mainPart(final List<Part> parts) {
        final Part first = parts.get(0);
        if (!first.isVideo()) {
            return first;
        }
        Part longest = first;
        for (final Part p : parts) {
            if (p.isVideo() && p.seconds > longest.seconds) {
                longest = p;
            }
        }
        return longest.seconds > 2 * Math.max(first.seconds, 0) ? longest : first;
    }

    static int naturalCompare(final String a, final String b) {
        final String[] x = a.split("(?<=\\d)(?=\\D)|(?<=\\D)(?=\\d)");
        final String[] y = b.split("(?<=\\d)(?=\\D)|(?<=\\D)(?=\\d)");
        for (int i = 0; i < Math.min(x.length, y.length); i++) {
            final int c;
            if (!x[i].isEmpty() && !y[i].isEmpty() && Character.isDigit(x[i].charAt(0))
                    && Character.isDigit(y[i].charAt(0)) && x[i].length() < 18 && y[i].length() < 18) {
                c = Long.compare(Long.parseLong(x[i]), Long.parseLong(y[i]));
            } else {
                c = x[i].compareToIgnoreCase(y[i]);
            }
            if (c != 0) {
                return c;
            }
        }
        return Integer.compare(x.length, y.length);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Streams
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * Matroska (.mkv): NewPipe Sync adds it to NewPipe Extractor's formats (apply.py); null in
     * NewPipe Desktop's engine, whose extractor has none.
     */
    private static final MediaFormat MATROSKA = formatWithSuffix("mkv");

    private static MediaFormat formatWithSuffix(final String suffix) {
        for (final MediaFormat f : MediaFormat.values()) {
            if (suffix.equals(f.getSuffix())) {
                return f;
            }
        }
        return null;
    }

    static List<VideoStream> videoStreams(final String id, final Part part) {
        final List<JsonObject> files = new ArrayList<>(part.videos);
        // archive.org's own H.264 copies play everywhere: offer them first
        files.sort(Comparator.comparingInt(f -> f.getString("format", "").startsWith("h.264")
                ? 0 : "derivative".equals(f.getString("source", "")) ? 1 : 2));
        final Map<String, VideoStream> byLabel = new LinkedHashMap<>();
        for (final JsonObject f : files) {
            final String name = f.getString("name", "");
            final int height = number(f.getString("height", ""));
            final String label = height > 0 ? height + "p"
                    : "512Kb MPEG4".equals(f.getString("format", "")) ? "240p" : "480p";
            if (byLabel.containsKey(label)) {
                continue;
            }
            final MediaFormat format;
            switch (ext(name)) {
                case "mkv":
                    format = MATROSKA;
                    break;
                case "webm":
                    format = MediaFormat.WEBM;
                    break;
                default:
                    format = MediaFormat.MPEG_4;
            }
            if (format == null) {
                continue;       // .mkv where the extractor has no such format (NewPipe Desktop)
            }
            byLabel.put(label, new VideoStream.Builder()
                    .setId("ia-" + label + "-" + ext(name))
                    .setContent(fileUrl(id, name), true)
                    .setMediaFormat(format)
                    .setDeliveryMethod(DeliveryMethod.PROGRESSIVE_HTTP)
                    .setResolution(label)
                    .setIsVideoOnly(false)
                    .build());
        }
        return new ArrayList<>(byLabel.values());
    }

    static List<AudioStream> audioStreams(final String id, final Part part) {
        final Map<String, AudioStream> byKey = new LinkedHashMap<>();
        for (final JsonObject f : part.audios) {
            final String name = f.getString("name", "");
            final MediaFormat format;
            switch (ext(name)) {
                case "mp3":
                    format = MediaFormat.MP3;
                    break;
                case "ogg":
                    format = MediaFormat.OGG;
                    break;
                case "opus":
                    format = MediaFormat.OPUS;
                    break;
                default:
                    format = MediaFormat.M4A;
            }
            final int kbps = kbps(f, part.seconds);
            final String key = format.name() + "-" + kbps;
            if (!byKey.containsKey(key)) {
                byKey.put(key, new AudioStream.Builder()
                        .setId("ia-" + key)
                        .setContent(fileUrl(id, name), true)
                        .setMediaFormat(format)
                        .setDeliveryMethod(DeliveryMethod.PROGRESSIVE_HTTP)
                        .setAverageBitrate(kbps)
                        .build());
            }
        }
        return new ArrayList<>(byKey.values());
    }

    static List<SubtitlesStream> subtitles(final String id, final Part part, final String language)
            throws ParsingException {
        final List<SubtitlesStream> out = new ArrayList<>();
        for (final JsonObject f : part.subtitles) {
            final String name = f.getString("name", "");
            out.add(new SubtitlesStream.Builder()
                    .setId("ia-sub-" + out.size())
                    .setContent(fileUrl(id, name), true)
                    .setMediaFormat("vtt".equals(ext(name)) ? MediaFormat.VTT : MediaFormat.SRT)
                    .setDeliveryMethod(DeliveryMethod.PROGRESSIVE_HTTP)
                    .setLanguageCode(language)
                    .setAutoGenerated(false)
                    .build());
        }
        return out;
    }

    /** Kilobits per second: from the format's name, else from the size and length. */
    private static int kbps(final JsonObject f, final long seconds) {
        final String format = f.getString("format", "");
        final int named = number(format.replaceAll("(?i)kbps.*", "").replaceAll("\\D", ""));
        if (format.toLowerCase(Locale.ROOT).contains("kbps") && named > 0) {
            return named;
        }
        final long size = longNumber(f.getString("size", ""));
        final long length = seconds(f.getString("length", "")) > 0
                ? seconds(f.getString("length", "")) : seconds;
        return size > 0 && length > 0 ? (int) (size * 8 / length / 1000) : AudioStream.UNKNOWN_BITRATE;
    }

    static int number(final String text) {
        return (int) Math.min(longNumber(text), Integer.MAX_VALUE);
    }

    static long longNumber(final String text) {
        try {
            return Math.round(Double.parseDouble(text.trim()));
        } catch (final NumberFormatException | NullPointerException e) {
            return 0;
        }
    }
}
