package npd;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonWriter;
import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.AudioTrackType;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.Stream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.SubtitlesStream;
import org.schabi.newpipe.extractor.stream.VideoStream;
import org.schabi.newpipe.streams.Mp4DashReader;
import org.schabi.newpipe.streams.Mp4FromDashWriter;
import org.schabi.newpipe.streams.OggFromWebMWriter;
import org.schabi.newpipe.streams.WebMReader;
import org.schabi.newpipe.streams.WebMWriter;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HexFormat;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Downloads like NewPipe's download dialog: a video at a chosen quality (YouTube keeps picture and
 * sound apart above 360p, so the two are fetched and joined with NewPipe's own muxers), the sound
 * alone (M4A, or Opus in an .opus file) or captions (SRT or WebVTT). Unfinished downloads keep
 * their parts and carry on where they stopped, also after NewPipe restarts.
 */
final class Downloads {
    interface InfoSource {
        StreamInfo get(String url, boolean fresh) throws Exception;
    }

    /** Home Media and Internet Archive items: files downloaded as they are. */
    interface FileSource {
        /** What can be downloaded: [{id, label, size, ext}]. */
        JsonArray choices(String url) throws Exception;

        /** Where one of those is now: {url, ext, size}. */
        JsonObject resolve(String url, String id) throws Exception;
    }

    /** Per request; YouTube serves ranges of a few MB at full speed and slows down longer ones. */
    private static final long CHUNK = 8L << 20;
    private static final int PARALLEL = 2;
    private static final Pattern CONTENT_RANGE = Pattern.compile("bytes \\d+-\\d+/(\\d+)");

    private final Path listFile;
    private final Path workDir;
    private final Settings settings;
    private final HttpDownloader downloader;
    private final InfoSource infos;
    private final FileSource files;
    private final Map<String, Job> jobs = new LinkedHashMap<>();   // guarded by this
    private final ExecutorService pool = Executors.newFixedThreadPool(PARALLEL, r -> {
        final Thread t = new Thread(r, "download");
        t.setDaemon(true);
        return t;
    });

    static final class Job {
        String id;
        String url;
        String title;
        String uploader;
        String thumbnail;
        String kind;          // video | audio | captions | file (Home Media, Internet Archive: as it is)
        String choice;        // video: "v:<itag>" (picture + sound) or "p:<itag>" (one file); audio: m4a | opus; captions: srt | vtt
        String track;         // audio track id (language), null = the preferred one
        int caption = -1;     // index in the video's subtitles
        String label;         // what was chosen, for the list
        String videoItag;     // the streams fixed at the start, so a resumed download continues them
        String audioItag;
        long videoSize;       // the size of the file each part is a piece of: YouTube can hand out a
        long audioSize;       // different encode under the same itag later, which must not be appended
        String videoUrl;      // where each part came from (valid for some hours): the same file on resume
        String audioUrl;
        String videoBlocks;   // which blocks of each part are downloaded (a bit set in hex)
        String audioBlocks;
        String file;          // where it was saved
        String status;        // queued | running | paused | failed | done
        String error;
        volatile String phase;   // while running: null (downloading), joining, converting
        long created;
        long finished;
        volatile long done;
        volatile long total;
        volatile double speed;
        volatile boolean stop;
        volatile boolean cancel;
        transient Future<?> task;
        transient long speedAt;
        transient long speedBytes;
    }

    /** Thrown inside a download when it was paused or cancelled. */
    private static final class Stopped extends IOException {
        Stopped() {
            super("stopped");
        }
    }

    Downloads(final Path dataDir, final Settings settings, final HttpDownloader downloader,
              final InfoSource infos, final FileSource files) {
        this.listFile = dataDir.resolve("downloads.json");
        this.workDir = dataDir.resolve("downloads");
        this.settings = settings;
        this.downloader = downloader;
        this.infos = infos;
        this.files = files;
        load();
    }

    // ------------------------------------------------------------------ choices for the dialog

    JsonObject options(final String url) throws Exception {
        if (!Services.isYouTube(url)) {
            final StreamInfo info = infos.get(url, false);
            return obj("url", info.getUrl(), "title", info.getName(), "live", false, "files", files.choices(info.getUrl()),
                    "videos", new JsonArray(), "audios", new JsonArray(), "tracks", new JsonArray(), "track", null,
                    "captions", new JsonArray(), "folder", folder().toString());
        }
        final StreamInfo info = infos.get(url, false);
        final String track = defaultTrack(info);
        final JsonArray videos = new JsonArray();
        final Map<String, VideoStream> best = new LinkedHashMap<>();
        for (final VideoStream v : info.getVideoOnlyStreams()) {
            if (!downloadable(v) || (v.getFormat() != MediaFormat.MPEG_4 && v.getFormat() != MediaFormat.WEBM)) {
                continue;
            }
            final String key = v.getResolution() + "|" + codecName(v.getCodec());
            final VideoStream had = best.get(key);
            if (had == null || v.getBitrate() > had.getBitrate()) {
                best.put(key, v);
            }
        }
        final List<VideoStream> list = new ArrayList<>(best.values());
        list.sort(Comparator.comparingInt(VideoStream::getHeight).reversed()
                .thenComparing(Comparator.comparingInt(VideoStream::getFps).reversed())
                .thenComparingInt(v -> codecRank(v.getCodec())));
        for (final VideoStream v : list) {
            final AudioStream a = bestAudio(info, v.getFormat() == MediaFormat.WEBM ? "opus" : "m4a", track);
            if (a == null) {
                continue;
            }
            final boolean webm = v.getFormat() == MediaFormat.WEBM;
            videos.add(obj("id", "v:" + v.getItag(),
                    "height", v.getWidth() > 0 ? Math.min(v.getWidth(), v.getHeight()) : v.getHeight(),
                    "codec", codecName(v.getCodec()), "container", webm ? "webm" : "mp4",
                    "label", v.getResolution() + " · " + (webm ? "WebM" : "MP4") + " (" + codecName(v.getCodec()) + ")",
                    "size", plus(size(v), size(a))));
        }
        for (final VideoStream v : info.getVideoStreams()) {
            if (downloadable(v) && v.getFormat() == MediaFormat.MPEG_4) {
                videos.add(obj("id", "p:" + v.getItag(), "height", v.getHeight(), "codec", "H.264",
                        "container", "mp4", "label", v.getResolution() + " · MP4, one file (fastest)",
                        "size", size(v)));
            }
        }
        final JsonArray audios = new JsonArray();
        for (final String format : new String[]{"m4a", "opus"}) {
            final AudioStream a = bestAudio(info, format, track);
            if (a != null) {
                final int kbps = Math.max(a.getAverageBitrate(), a.getBitrate()) / 1000;
                audios.add(obj("id", format, "label", ("m4a".equals(format) ? "M4A (AAC)" : "Opus")
                        + (kbps > 0 ? " · " + kbps + " kbps" : ""), "size", size(a)));
            }
        }
        final JsonArray tracks = new JsonArray();
        final List<String> seen = new ArrayList<>();
        for (final AudioStream a : info.getAudioStreams()) {
            if (a.getAudioTrackId() != null && !seen.contains(a.getAudioTrackId())) {
                seen.add(a.getAudioTrackId());
                tracks.add(obj("id", a.getAudioTrackId(), "name", a.getAudioTrackName() == null
                        ? a.getAudioTrackId() : a.getAudioTrackName()));
            }
        }
        // captions: named in English, the preferred language first, then made by people before automatic
        final JsonArray captions = new JsonArray();
        final List<SubtitlesStream> subs = info.getSubtitles();
        final String want = "original".equals(settings.str("audioLanguage")) ? "en" : settings.str("audioLanguage");
        final List<Integer> order = new ArrayList<>(Captions.pick(subs));
        order.sort(Comparator.<Integer>comparingInt(n -> want.equals(language(subs.get(n))) ? 0 : 1)
                .thenComparing(n -> subs.get(n).isAutoGenerated())
                .thenComparing(n -> captionName(subs.get(n))));
        for (final int n : order) {
            final SubtitlesStream s = subs.get(n);
            captions.add(obj("index", n, "label", captionName(s) + (s.isAutoGenerated() ? " (auto-generated)" : "")));
        }
        final boolean live = info.getStreamType() == org.schabi.newpipe.extractor.stream.StreamType.LIVE_STREAM
                || info.getStreamType() == org.schabi.newpipe.extractor.stream.StreamType.AUDIO_LIVE_STREAM;
        return obj("url", info.getUrl(), "title", info.getName(), "live", live, "videos", videos, "audios", audios,
                "tracks", tracks, "track", track, "captions", captions, "folder", folder().toString());
    }

    // ------------------------------------------------------------------ the list

    JsonObject add(final JsonObject spec) throws Exception {
        final StreamInfo info = infos.get(spec.getString("url"), false);   // outside the lock: may ask YouTube
        final Job j = new Job();
        j.id = UUID.randomUUID().toString().substring(0, 8);
        j.url = info.getUrl();
        j.title = info.getName();
        j.uploader = info.getUploaderName();
        j.thumbnail = Items.image(info.getThumbnails(), 320);
        j.kind = spec.getString("kind", "video");
        j.choice = spec.getString("choice", "");
        j.track = spec.getString("track", null);
        j.caption = spec.getInt("caption", -1);
        j.label = spec.getString("label", "");
        j.status = "queued";
        j.created = System.currentTimeMillis();
        final String name = spec.getString("name", "").isBlank() ? j.title : spec.getString("name");
        if (!List.of("video", "audio", "captions", "file").contains(j.kind)) {
            throw new IllegalArgumentException("unknown kind of download");
        }
        final String ext = "file".equals(j.kind) ? safeExt(files.resolve(j.url, j.choice).getString("ext", "bin"))
                : extension(j, info);
        j.file = folder().resolve(safeName(name) + "." + ext).toString();
        synchronized (this) {
            jobs.put(j.id, j);
            save();
            j.task = pool.submit(() -> run(j));
            return json(j);
        }
    }

    synchronized JsonObject list() {
        final JsonArray items = new JsonArray();
        final List<Job> all = new ArrayList<>(jobs.values());
        java.util.Collections.reverse(all);   // newest first
        for (final Job j : all) {
            items.add(json(j));
        }
        return obj("items", items, "folder", folder().toString(),
                "active", all.stream().filter(j -> "running".equals(j.status) || "queued".equals(j.status)).count());
    }

    /** The pages of everything in the list. */
    synchronized List<String> urls() {
        final List<String> urls = new ArrayList<>();
        for (final Job j : jobs.values()) {
            if (j.url != null) {
                urls.add(j.url);
            }
        }
        return urls;
    }

    synchronized void pause(final String id) {
        final Job j = need(id);
        j.stop = true;
        if ("queued".equals(j.status) && j.task != null && j.task.cancel(false)) {
            j.status = "paused";
            save();
        }
    }

    synchronized void resume(final String id) {
        final Job j = need(id);
        if ("paused".equals(j.status) || "failed".equals(j.status)) {
            j.stop = false;
            j.cancel = false;
            j.error = null;
            j.status = "queued";
            save();
            j.task = pool.submit(() -> run(j));
        }
    }

    /** Stop and forget a download; an unfinished one also loses its parts. */
    synchronized void remove(final String id) {
        final Job j = need(id);
        jobs.remove(id);
        if ("running".equals(j.status)) {
            j.cancel = true;
            j.stop = true;
        } else {
            if (j.task != null) {
                j.task.cancel(false);
            }
            if (!"done".equals(j.status)) {
                deleteParts(j);
            }
        }
        save();
    }

    synchronized void clearFinished() {
        jobs.values().removeIf(j -> "done".equals(j.status));
        save();
    }

    /** Show the file in Finder or File Explorer (or the folder in the Linux file manager), or open it. */
    void show(final String id, final boolean open) throws IOException {
        final Job j;
        synchronized (this) {
            j = need(id);
        }
        final Path f = Path.of(j.file);
        if (!Files.exists(f)) {
            throw new IllegalArgumentException("The file is not there any more.");
        }
        if (open) {
            Os.open(f);
        } else {
            Os.reveal(f);
        }
    }

    void openFolder() throws IOException {
        final Path f = folder();
        Files.createDirectories(f);
        Os.open(f);
    }

    /** NewPipe is closing: stop what runs (it carries on next time) and keep the list. */
    synchronized void shutdown() {
        for (final Job j : jobs.values()) {
            j.stop = true;
        }
        pool.shutdownNow();
        for (final Job j : jobs.values()) {
            if ("running".equals(j.status) || "queued".equals(j.status)) {
                j.status = "paused";
            }
        }
        save();
    }

    // ------------------------------------------------------------------ doing a download

    private void run(final Job j) {
        synchronized (this) {
            if (!jobs.containsKey(j.id)) {
                return;
            }
            if (j.stop) {
                j.status = "paused";
                save();
                return;
            }
            j.status = "running";
            j.error = null;
            save();
        }
        try {
            if ("captions".equals(j.kind)) {
                captions(j);
            } else if ("file".equals(j.kind)) {
                file(j);
            } else {
                media(j);
            }
            synchronized (this) {
                j.status = "done";
                j.finished = System.currentTimeMillis();
                j.done = j.total;
                save();
            }
            deleteParts(j);
        } catch (final Stopped s) {
            synchronized (this) {
                if (j.cancel) {
                    deleteParts(j);
                } else {
                    j.status = "paused";
                    save();
                }
            }
        } catch (final Exception e) {
            synchronized (this) {
                if (j.stop) {
                    if (j.cancel) {
                        deleteParts(j);
                    } else {
                        j.status = "paused";
                        save();
                    }
                    return;
                }
                j.status = "failed";
                j.error = downloader.route().toBlame(e) ? downloader.route().words()
                        : e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                save();
            }
            System.err.println("download " + j.title + " failed: " + e);
        } finally {
            j.speed = 0;
            j.phase = null;
        }
    }

    private void media(final Job j) throws Exception {
        StreamInfo info = infos.get(j.url, false);
        final Path dir = workDir.resolve(j.id);
        Files.createDirectories(dir);
        // fix the streams at the start, so a resumed download continues the same ones
        if (j.videoItag == null && j.audioItag == null) {
            final String track = j.track != null ? j.track : defaultTrack(info);
            if ("video".equals(j.kind)) {
                final boolean single = j.choice.startsWith("p:");
                final VideoStream v = findVideo(info, j.choice.substring(2), single);
                if (v == null) {
                    throw new IOException("That quality is not offered for this video any more.");
                }
                j.videoItag = String.valueOf(v.getItag());
                if (!single) {
                    final AudioStream a = bestAudio(info, v.getFormat() == MediaFormat.WEBM ? "opus" : "m4a", track);
                    if (a == null) {
                        throw new IOException("This video has no sound to go with that quality.");
                    }
                    j.audioItag = String.valueOf(a.getItag());
                    j.track = a.getAudioTrackId();
                }
            } else {
                final AudioStream a = bestAudio(info, j.choice, track);
                if (a == null) {
                    throw new IOException("This video has no sound in that format.");
                }
                j.audioItag = String.valueOf(a.getItag());
                j.track = a.getAudioTrackId();
            }
            synchronized (this) {
                save();
            }
        }
        final boolean single = j.choice.startsWith("p:");
        final List<String[]> parts = new ArrayList<>();   // {name, itag, "v" | "a" | "p"}
        if (j.videoItag != null) {
            parts.add(new String[]{"video", j.videoItag, single ? "p" : "v"});
        }
        if (j.audioItag != null) {
            parts.add(new String[]{"audio", j.audioItag, "a"});
        }
        // sizes first, for one progress bar over all parts
        for (final String[] what : parts) {
            final Stream s = find(info, what, j.track);
            if (sizeOf(j, what) <= 0 && s != null && size(s) > 0) {
                setSize(j, what, size(s));
            }
        }
        long before = 0;
        for (final String[] what : parts) {
            info = fetch(j, info, what, dir.resolve(what[0]), before);
            before += Files.size(dir.resolve(what[0]));
        }
        j.total = Math.max(j.total, before);
        finish(j, info, dir);
    }

    /**
     * A Home Media or Internet Archive file, as it is: one connection, carrying on from what is
     * already downloaded (the address is asked for again each time: the server's may change).
     */
    private void file(final Job j) throws Exception {
        final JsonObject f = files.resolve(j.url, j.choice);
        final Path dir = workDir.resolve(j.id);
        Files.createDirectories(dir);
        final Path part = dir.resolve("file");
        long have = Files.exists(part) ? Files.size(part) : 0;
        final long size = f.getLong("size", -1);
        if (size > 0) {
            j.total = size;
        }
        if (size > 0 && have == size) {
            place(j, part);
            return;
        }
        final HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(f.getString("url")))
                .timeout(Duration.ofSeconds(60)).header("User-Agent", HttpDownloader.USER_AGENT);
        if (have > 0) {
            b.header("Range", "bytes=" + have + "-");
        }
        final HttpResponse<InputStream> r = downloader.send(b.GET().build(),
                HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream in = r.body()) {
            if (r.statusCode() == 416 && size > 0 && have >= size) {
                place(j, part);
                return;
            }
            if (r.statusCode() >= 400) {
                throw new IOException("The server answered " + r.statusCode() + ".");
            }
            final boolean append = have > 0 && r.statusCode() == 206;
            if (!append) {
                have = 0;   // the server sent it from the start
            }
            final var m = CONTENT_RANGE.matcher(r.headers().firstValue("content-range").orElse(""));
            if (m.matches()) {
                j.total = Long.parseLong(m.group(1));
            } else if (!append) {
                final long len = r.headers().firstValueAsLong("content-length").orElse(-1);
                if (len > 0) {
                    j.total = len;
                }
            }
            try (OutputStream out = Files.newOutputStream(part, append
                    ? new java.nio.file.OpenOption[]{StandardOpenOption.CREATE, StandardOpenOption.APPEND}
                    : new java.nio.file.OpenOption[]{StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE})) {
                final byte[] buf = new byte[256 * 1024];
                for (int n; (n = in.read(buf)) > 0; ) {
                    if (j.stop) {
                        throw new Stopped();
                    }
                    out.write(buf, 0, n);
                    have += n;
                    progress(j, have);
                }
            }
        }
        if (j.total > 0 && have < j.total) {
            throw new IOException("The download broke off; resume it to carry on.");
        }
        j.total = Math.max(j.total, have);
        place(j, part);
    }

    private static String safeExt(final String ext) {
        final String e = ext == null ? "" : ext.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return e.isEmpty() || e.length() > 5 ? "bin" : e;
    }

    private static final String GONE = "YouTube no longer offers the chosen stream; start the download again.";

    /** YouTube now serves another encode under this itag: the part has to start over. */
    private static final class Changed extends IOException {
        final long size;
        final String url;

        Changed(final long size, final String url) {
            super("changed");
            this.size = size;
            this.url = url;
        }
    }

    /**
     * Download one stream into {@code file} in blocks of {@link #CHUNK}, a few connections at once as
     * NewPipe does (YouTube limits each connection). Finished blocks are kept, also across restarts,
     * as long as YouTube still serves the very same file.
     */
    private StreamInfo fetch(final Job j, final StreamInfo start, final String[] what, final Path file,
                             final long before) throws Exception {
        final Part p = new Part(j, what, file, before);
        p.info = start;
        Stream s = find(p.info, what, j.track);
        if (s == null) {
            p.info = infos.get(j.url, true);
            s = find(p.info, what, j.track);
            if (s == null) {
                throw new IOException(GONE);
            }
        }
        BitSet done = blocksOf(j, what);
        // carry on from the address the part came from while it works: the very same file
        final String url = !done.isEmpty() && urlOf(j, what) != null ? urlOf(j, what) : s.getContent();
        if (!url.equals(urlOf(j, what)) && !done.isEmpty() && size(s) > 0 && size(s) != sizeOf(j, what)) {
            done = restart(j, what, size(s));   // not the file these blocks are pieces of
        }
        setUrl(j, what, url);
        p.url = url;
        for (int attempt = 0; ; attempt++) {
            try {
                p.run(done);
                return p.info;
            } catch (final Changed c) {
                if (attempt >= 2) {
                    throw new IOException("YouTube keeps changing this video's file; try again later.");
                }
                done = restart(j, what, c.size);
                setUrl(j, what, c.url);
                p.url = c.url;
            }
        }
    }

    /** One stream being downloaded into one file. */
    private final class Part {
        private static final int CONNECTIONS = 3;

        final Job j;
        final String[] what;
        final Path file;
        final long before;          // bytes of the job's earlier parts, for its progress bar
        volatile StreamInfo info;
        volatile String url;
        long total;
        int refreshes;               // guarded by this
        volatile Exception failure;
        final AtomicLong bytes = new AtomicLong();
        FileChannel ch;

        Part(final Job j, final String[] what, final Path file, final long before) {
            this.j = j;
            this.what = what;
            this.file = file;
            this.before = before;
        }

        void run(final BitSet done) throws Exception {
            failure = null;
            total = sizeOf(j, what);
            if (total <= 0) {
                total = probe();
                if (total <= 0) {
                    whole();   // no size and no ranges: in one go
                    return;
                }
                setSize(j, what, total);
            }
            final int count = (int) ((total + CHUNK - 1) / CHUNK);
            final List<Integer> todo = new ArrayList<>();
            long have = 0;
            for (int b = 0; b < count; b++) {
                if (done.get(b)) {
                    have += blockEnd(b) - (long) b * CHUNK;
                } else {
                    todo.add(b);
                }
            }
            bytes.set(have);
            progress(j, before + have);
            try (FileChannel c = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.READ,
                    StandardOpenOption.WRITE)) {
                if (c.size() > total) {
                    c.truncate(total);
                }
                ch = c;
                final AtomicInteger next = new AtomicInteger();
                final Thread[] workers = new Thread[Math.min(CONNECTIONS, todo.size())];
                for (int i = 0; i < workers.length; i++) {
                    workers[i] = new Thread(() -> {
                        try {
                            for (int k; failure == null && (k = next.getAndIncrement()) < todo.size(); ) {
                                block(todo.get(k));
                            }
                        } catch (final Exception e) {
                            synchronized (this) {
                                if (failure == null || failure instanceof Stopped) {
                                    failure = e;
                                }
                            }
                        }
                    }, "download-block");
                    workers[i].setDaemon(true);
                    workers[i].start();
                }
                for (final Thread t : workers) {
                    while (t.isAlive()) {
                        try {
                            t.join();
                        } catch (final InterruptedException e) {
                            // NewPipe is closing: the workers see j.stop and end soon
                        }
                    }
                }
            }
            if (failure != null) {
                throw failure;
            }
        }

        private long blockEnd(final int b) {
            return Math.min(total, (long) (b + 1) * CHUNK);
        }

        /** Download block {@code b}, carrying on after a dropped connection. */
        private void block(final int b) throws Exception {
            final long from = (long) b * CHUNK;
            final long end = blockEnd(b);
            final long[] at = {from};
            int failures = 0;
            while (at[0] < end) {
                if (j.stop) {
                    throw new Stopped();
                }
                final String u = url;
                final HttpResponse<InputStream> resp;
                try {
                    resp = send(u, at[0], end - 1);
                } catch (final IOException e) {
                    if (Net.retryable(e) && ++failures <= 6) {
                        Net.pause(Math.min(failures, 2));
                        continue;
                    }
                    throw e;
                }
                final int code = resp.statusCode();
                if (code == 403 || code == 404 || code == 410) {
                    resp.body().close();
                    refresh(u, code);
                    continue;
                }
                if (code != 206) {
                    resp.body().close();
                    throw new IOException("YouTube answered with error " + code + ".");
                }
                final Matcher m = CONTENT_RANGE.matcher(resp.headers().firstValue("content-range").orElse(""));
                if (m.matches() && Long.parseLong(m.group(1)) != total) {
                    resp.body().close();
                    throw new Changed(Long.parseLong(m.group(1)), u);   // a different file than the other blocks
                }
                final long startedAt = at[0];
                try (InputStream in = resp.body()) {
                    Net.copy(in, new OutputStream() {
                        @Override
                        public void write(final int x) throws IOException {
                            write(new byte[]{(byte) x}, 0, 1);
                        }

                        @Override
                        public void write(final byte[] data, final int off, final int len) throws IOException {
                            if (j.stop) {
                                throw new Stopped();
                            }
                            if (failure != null) {
                                throw new IOException("stopped with the others");
                            }
                            final int n = (int) Math.min(len, end - at[0]);   // never past this block
                            final ByteBuffer buf = ByteBuffer.wrap(data, off, n);
                            while (buf.hasRemaining()) {
                                at[0] += ch.write(buf, at[0]);
                            }
                            progress(j, before + bytes.addAndGet(n));
                        }
                    });
                } catch (final Stopped st) {
                    throw st;
                } catch (final IOException e) {
                    if (failure != null) {
                        return;
                    }
                    if (Net.retryable(e) && ++failures <= 6) {
                        Net.pause(Math.min(failures, 2));
                        continue;
                    }
                    throw e;
                }
                if (at[0] > startedAt) {
                    failures = 0;
                } else if (++failures > 6) {
                    throw new IOException("The download stopped getting data.");
                }
            }
            markDone(j, what, b);
        }

        /** Stream addresses expire after some hours: ask YouTube for fresh ones (once for all connections). */
        private synchronized void refresh(final String old, final int code) throws Exception {
            if (!old.equals(url)) {
                return;   // another connection already did
            }
            if (++refreshes > 3) {
                throw new IOException("YouTube refused the download (HTTP " + code + ").");
            }
            if (refreshes == 2) {
                downloader.route().mediaRefused(old);   // a fresh address was refused as well: maybe the VPN's
            }
            info = infos.get(j.url, true);
            final Stream again = find(info, what, j.track);
            if (again == null) {
                throw new IOException(GONE);
            }
            if (total > 0 && size(again) > 0 && size(again) != total) {
                throw new Changed(size(again), again.getContent());
            }
            url = again.getContent();
            setUrl(j, what, url);
        }

        /** The size from the server, when YouTube did not list it. */
        private long probe() throws Exception {
            for (int failures = 0; ; ) {
                final String u = url;
                final HttpResponse<InputStream> resp;
                try {
                    resp = send(u, 0, 0);
                } catch (final IOException e) {
                    if (Net.retryable(e) && ++failures <= 6) {
                        Net.pause(Math.min(failures, 2));
                        continue;
                    }
                    throw e;
                }
                resp.body().close();
                if (resp.statusCode() == 403 || resp.statusCode() == 404 || resp.statusCode() == 410) {
                    refresh(u, resp.statusCode());
                    continue;
                }
                final Matcher m = CONTENT_RANGE.matcher(resp.headers().firstValue("content-range").orElse(""));
                return resp.statusCode() == 206 && m.matches() ? Long.parseLong(m.group(1)) : -1;
            }
        }

        private void whole() throws Exception {
            final HttpResponse<InputStream> resp = downloader.send(HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(40)).header("User-Agent", HttpDownloader.USER_AGENT).GET().build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            if (resp.statusCode() != 200) {
                resp.body().close();
                throw new IOException("YouTube answered with error " + resp.statusCode() + ".");
            }
            bytes.set(0);
            try (InputStream in = resp.body(); OutputStream out = Files.newOutputStream(file)) {
                Net.copy(in, new OutputStream() {
                    @Override
                    public void write(final int x) throws IOException {
                        write(new byte[]{(byte) x}, 0, 1);
                    }

                    @Override
                    public void write(final byte[] data, final int off, final int len) throws IOException {
                        if (j.stop) {
                            throw new Stopped();
                        }
                        out.write(data, off, len);
                        progress(j, before + bytes.addAndGet(len));
                    }
                });
            }
            setSize(j, what, Files.size(file));
        }

        private HttpResponse<InputStream> send(final String u, final long from, final long to) throws Exception {
            return downloader.send(HttpRequest.newBuilder(URI.create(u))
                    .timeout(Duration.ofSeconds(40))
                    .header("User-Agent", HttpDownloader.USER_AGENT)
                    .header("Range", "bytes=" + from + "-" + to)
                    .GET().build(), HttpResponse.BodyHandlers.ofInputStream());
        }
    }

    /** The blocks of a part that are downloaded (CHUNK each: changing CHUNK makes kept blocks invalid). */
    private synchronized BitSet blocksOf(final Job j, final String[] what) {
        final String hex = "audio".equals(what[0]) ? j.audioBlocks : j.videoBlocks;
        return hex == null || hex.isEmpty() ? new BitSet() : BitSet.valueOf(HexFormat.of().parseHex(hex));
    }

    private synchronized void markDone(final Job j, final String[] what, final int block) {
        final BitSet b = blocksOf(j, what);
        b.set(block);
        final String hex = HexFormat.of().formatHex(b.toByteArray());
        if ("audio".equals(what[0])) {
            j.audioBlocks = hex;
        } else {
            j.videoBlocks = hex;
        }
        save();
    }

    private long sizeOf(final Job j, final String[] what) {
        return "audio".equals(what[0]) ? j.audioSize : j.videoSize;
    }

    private void setSize(final Job j, final String[] what, final long size) {
        synchronized (this) {
            if ("audio".equals(what[0])) {
                j.audioSize = size;
            } else {
                j.videoSize = size;
            }
            j.total = Math.max(0, j.videoSize) + Math.max(0, j.audioSize);
            save();
        }
    }

    private static String urlOf(final Job j, final String[] what) {
        return "audio".equals(what[0]) ? j.audioUrl : j.videoUrl;
    }

    private void setUrl(final Job j, final String[] what, final String url) {
        synchronized (this) {
            if ("audio".equals(what[0])) {
                j.audioUrl = url;
            } else {
                j.videoUrl = url;
            }
            save();
        }
    }

    /** Forget a part that belongs to another file than YouTube serves now, and start it again. */
    private BitSet restart(final Job j, final String[] what, final long size) {
        System.err.println("download " + j.title + ": the " + what[0] + " changed on YouTube's side, starting it again");
        synchronized (this) {
            if ("audio".equals(what[0])) {
                j.audioBlocks = null;
            } else {
                j.videoBlocks = null;
            }
        }
        setSize(j, what, size);
        return new BitSet();
    }

    private void progress(final Job j, final long done) {
        synchronized (j) {
            progressLocked(j, done);
        }
    }

    private static void progressLocked(final Job j, final long done) {
        j.done = done;
        final long now = System.currentTimeMillis();
        if (j.speedAt == 0) {
            j.speedAt = now;
            j.speedBytes = done;
        } else if (now - j.speedAt >= 1000) {
            j.speed = (done - j.speedBytes) * 1000.0 / (now - j.speedAt);
            j.speedAt = now;
            j.speedBytes = done;
        }
    }

    /** Join or convert the parts into the file the person asked for. */
    private void finish(final Job j, final StreamInfo info, final Path dir) throws Exception {
        j.phase = "video".equals(j.kind) && j.audioItag != null ? "joining" : "converting";
        final Path out = dir.resolve("out");
        final Path video = dir.resolve("video");
        final Path audio = dir.resolve("audio");
        if ("video".equals(j.kind) && j.audioItag == null) {
            Files.move(video, out, StandardCopyOption.REPLACE_EXISTING);   // one file already
        } else if ("video".equals(j.kind)) {
            final boolean webm = j.file.endsWith(".webm");
            try (MuxFile v = MuxFile.read(video); MuxFile a = MuxFile.read(audio); MuxFile o = MuxFile.write(out)) {
                if (webm) {
                    final WebMWriter muxer = new WebMWriter(v, a);
                    muxer.parseSources();
                    muxer.selectTracks(trackOf(muxer, 0, WebMReader.TrackKind.Video), trackOf(muxer, 1, WebMReader.TrackKind.Audio));
                    muxer.build(o);
                } else {
                    final Mp4FromDashWriter muxer = new Mp4FromDashWriter(v, a);
                    muxer.parseSources();
                    muxer.selectTracks(0, 0);
                    muxer.build(o);
                }
            }
        } else if ("opus".equals(j.choice)) {
            try (MuxFile a = MuxFile.read(audio); MuxFile o = MuxFile.write(out)) {
                final OggFromWebMWriter demuxer = new OggFromWebMWriter(a, o, info);
                demuxer.parseSource();
                demuxer.selectTrack(0);
                demuxer.build();
            }
        } else if (isDash(audio)) {
            // YouTube's M4A is cut into DASH pieces that many players skip through badly
            try (MuxFile a = MuxFile.read(audio); MuxFile o = MuxFile.write(out)) {
                final Mp4FromDashWriter muxer = new Mp4FromDashWriter(a);
                muxer.setMainBrand(0x4D344120);   // "M4A "
                muxer.parseSources();
                muxer.selectTracks(0);
                muxer.build(o);
            }
        } else {
            Files.move(audio, out, StandardCopyOption.REPLACE_EXISTING);
        }
        if (j.stop) {
            throw new Stopped();
        }
        place(j, out);
    }

    private static int trackOf(final WebMWriter muxer, final int source, final WebMReader.TrackKind kind) {
        final WebMReader.WebMTrack[] tracks = muxer.getTracksFromSource(source);
        for (int i = 0; i < tracks.length; i++) {
            if (tracks[i].kind == kind) {
                return i;
            }
        }
        return 0;
    }

    private static boolean isDash(final Path file) throws IOException {
        try (MuxFile f = MuxFile.read(file)) {
            final Mp4DashReader reader = new Mp4DashReader(f);
            reader.parse();
            final int brand = reader.getBrands()[0];
            return brand == 0x64617368 || brand == 0x69736F35;   // "dash", "iso5"
        } catch (final RuntimeException e) {
            return false;
        }
    }

    private void captions(final Job j) throws Exception {
        final StreamInfo info = infos.get(j.url, false);
        final List<SubtitlesStream> subs = info.getSubtitles();
        if (j.caption < 0 || j.caption >= subs.size()) {
            throw new IOException("Those captions are not offered for this video any more.");
        }
        final String vtt = Captions.toVtt(downloader.get(subs.get(j.caption).getContent()).responseBody());
        final String text = "srt".equals(j.choice) ? toSrt(vtt) : vtt;
        final Path dir = workDir.resolve(j.id);
        Files.createDirectories(dir);
        final Path out = dir.resolve("out");
        Files.writeString(out, text, StandardCharsets.UTF_8);
        j.total = Files.size(out);
        place(j, out);
    }

    /** Move the finished file to the folder under a name that is still free. */
    private void place(final Job j, final Path out) throws IOException {
        final Path wanted = Path.of(j.file);
        Files.createDirectories(wanted.getParent());
        Path target = wanted;
        final String name = wanted.getFileName().toString();
        final int dot = name.lastIndexOf('.');
        for (int n = 2; Files.exists(target); n++) {
            target = wanted.resolveSibling(name.substring(0, dot) + " (" + n + ")" + name.substring(dot));
        }
        Files.move(out, target);
        synchronized (this) {
            j.file = target.toString();
        }
    }

    /** WebVTT cues as SubRip (numbered, comma before the milliseconds, no markup). */
    static String toSrt(final String vtt) {
        final StringBuilder b = new StringBuilder();
        int n = 0;
        for (final String block : vtt.replace("\r\n", "\n").split("\n\\s*\n")) {
            final String[] lines = block.strip().split("\n");
            int t = 0;
            while (t < lines.length && !lines[t].contains("-->")) {
                t++;
            }
            if (t == lines.length) {
                continue;   // the header, NOTE or STYLE
            }
            final String[] times = lines[t].split("-->");
            final String text = java.util.Arrays.stream(lines, t + 1, lines.length).map(String::strip)
                    .collect(java.util.stream.Collectors.joining("\n"))
                    .replaceAll("<[^>]+>", "").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").strip();
            if (text.isEmpty()) {
                continue;
            }
            b.append(++n).append('\n')
                    .append(srtTime(times[0])).append(" --> ").append(srtTime(times[1].strip().split("\\s+")[0])).append('\n')
                    .append(text).append("\n\n");
        }
        return b.toString();
    }

    private static String srtTime(final String vttTime) {
        String t = vttTime.strip();
        if (t.chars().filter(c -> c == ':').count() == 1) {
            t = "00:" + t;   // WebVTT may leave out the hours
        }
        return t.replace('.', ',');
    }

    // ------------------------------------------------------------------ choosing streams

    private static boolean downloadable(final Stream s) {
        return s.getDeliveryMethod() == DeliveryMethod.PROGRESSIVE_HTTP && s.getItagItem() != null
                && s.getContent() != null && s.isUrl();
    }

    /** A stream by itag; for sound also by audio track (every dubbed language has the same itags). */
    private static Stream find(final StreamInfo info, final String[] what, final String track) {
        final String itag = what[1];
        return switch (what[2]) {
            case "v" -> findVideo(info, itag, false);
            case "p" -> findVideo(info, itag, true);
            default -> info.getAudioStreams().stream().filter(a -> downloadable(a)
                    && String.valueOf(a.getItag()).equals(itag)
                    && (track == null || a.getAudioTrackId() == null || track.equals(a.getAudioTrackId())))
                    .findFirst().orElse(null);
        };
    }

    private static VideoStream findVideo(final StreamInfo info, final String itag, final boolean single) {
        final List<VideoStream> from = single ? info.getVideoStreams() : info.getVideoOnlyStreams();
        return from.stream().filter(v -> downloadable(v) && String.valueOf(v.getItag()).equals(itag))
                .findFirst().orElse(null);
    }

    /** The best sound in a format ("m4a" or "opus") in the given audio track. */
    private static AudioStream bestAudio(final StreamInfo info, final String format, final String track) {
        AudioStream best = null;
        for (final AudioStream a : info.getAudioStreams()) {
            if (!downloadable(a)) {
                continue;
            }
            final boolean ok = "m4a".equals(format) ? a.getFormat() == MediaFormat.M4A
                    : a.getFormat() == MediaFormat.WEBMA_OPUS || a.getFormat() == MediaFormat.WEBMA;
            if (!ok || (track != null && a.getAudioTrackId() != null && !track.equals(a.getAudioTrackId()))) {
                continue;
            }
            if (best == null || a.getAverageBitrate() > best.getAverageBitrate()) {
                best = a;
            }
        }
        return best;
    }

    /** The audio track to download: as in Settings (English by default), else the original. */
    private String defaultTrack(final StreamInfo info) {
        return trackFor(info, settings.str("audioLanguage"));
    }

    /**
     * The sound to load ahead of a video in the queue: in the language of Settings, in the format
     * that plays now ({@code itag}: this window's player can play it), else M4A, which plays
     * everywhere.
     */
    static AudioStream soundLike(final StreamInfo info, final String itag, final String lang) {
        final String track = trackFor(info, lang);
        for (final AudioStream a : info.getAudioStreams()) {
            if (Dash.usable(a) && downloadable(a) && String.valueOf(a.getItag()).equals(itag)
                    && (track == null || a.getAudioTrackId() == null || track.equals(a.getAudioTrackId()))) {
                return a;
            }
        }
        final AudioStream a = bestAudio(info, "m4a", track);
        return a != null && Dash.usable(a) ? a : null;
    }

    private static String trackFor(final StreamInfo info, final String lang) {
        AudioStream pick = null;
        int rank = Integer.MAX_VALUE;
        for (final AudioStream a : info.getAudioStreams()) {
            if (a.getAudioTrackId() == null) {
                continue;
            }
            final boolean sameLang = a.getAudioLocale() != null && !"original".equals(lang)
                    && a.getAudioLocale().getLanguage().equals(Locale.forLanguageTag(lang).getLanguage());
            final boolean original = a.getAudioTrackType() == null || a.getAudioTrackType() == AudioTrackType.ORIGINAL;
            final int r = sameLang && original ? 0 : sameLang && a.getAudioTrackType() == AudioTrackType.DUBBED ? 1
                    : sameLang && a.getAudioTrackType() != AudioTrackType.DESCRIPTIVE ? 2 : original ? 3 : 9;
            if (r < rank) {
                rank = r;
                pick = a;
            }
        }
        return pick == null ? null : pick.getAudioTrackId();
    }

    private static String language(final SubtitlesStream s) {
        return s.getLocale() == null ? "" : s.getLocale().getLanguage();
    }

    private static String captionName(final SubtitlesStream s) {
        final String name = s.getLocale() == null ? "" : s.getLocale().getDisplayName(Locale.ENGLISH);
        return name.isBlank() ? s.getDisplayLanguageName() : name;
    }

    private static long size(final Stream s) {
        return s.getItagItem() == null ? -1 : s.getItagItem().getContentLength();
    }

    private static long plus(final long a, final long b) {
        return a > 0 && b > 0 ? a + b : -1;
    }

    static String codecName(final String codec) {
        final String c = codec == null ? "" : codec.toLowerCase(Locale.ROOT);
        return c.startsWith("avc1") ? "H.264" : c.startsWith("av01") ? "AV1"
                : c.startsWith("vp9") || c.startsWith("vp09") ? "VP9" : c.isEmpty() ? "?" : codec;
    }

    /** H.264 first: it plays everywhere (QuickTime, phones, TVs). */
    private static int codecRank(final String codec) {
        return switch (codecName(codec)) {
            case "H.264" -> 0;
            case "AV1" -> 1;
            default -> 2;
        };
    }

    private static String extension(final Job j, final StreamInfo info) {
        return switch (j.kind) {
            case "audio" -> "opus".equals(j.choice) ? "opus" : "m4a";
            case "captions" -> "vtt".equals(j.choice) ? "vtt" : "srt";
            default -> {
                final VideoStream v = j.choice.length() > 2 ? findVideo(info, j.choice.substring(2), j.choice.startsWith("p:")) : null;
                if (v == null) {
                    throw new IllegalArgumentException("That quality is not offered for this video.");
                }
                yield v.getFormat() == MediaFormat.WEBM ? "webm" : "mp4";
            }
        };
    }

    static String safeName(final String name) {
        String s = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ").replaceAll("\\s+", " ").strip();
        while (s.startsWith(".")) {
            s = s.substring(1);
        }
        if (s.length() > 120) {
            s = s.substring(0, 120).strip();
        }
        return s.isEmpty() ? "video" : Os.reservedName(s) ? "_" + s : s;
    }

    Path folder() {
        final String chosen = settings.str("downloadFolder");
        if (chosen != null && !chosen.isBlank()) {
            final String home = System.getProperty("user.home");
            return Path.of(chosen.startsWith("~/") || chosen.startsWith("~\\") ? home + chosen.substring(1) : chosen);
        }
        return Server.downloadsFolder();
    }

    // ------------------------------------------------------------------ keeping the list

    private Job need(final String id) {
        final Job j = jobs.get(id);
        if (j == null) {
            throw new IllegalArgumentException("That download is not in the list any more.");
        }
        return j;
    }

    private long partBytes(final Job j) {
        long n = 0;
        final String[][] parts = {{"video", null, "v"}, {"audio", null, "a"}};
        for (final String[] what : parts) {
            final long size = sizeOf(j, what);
            n += Math.min(size > 0 ? size : Long.MAX_VALUE, (long) blocksOf(j, what).cardinality() * CHUNK);
        }
        return n;
    }

    private long fileBytes(final Job j) {
        try {
            final Path part = workDir.resolve(j.id).resolve("file");
            return Files.exists(part) ? Files.size(part) : 0;
        } catch (final IOException e) {
            return 0;
        }
    }

    private void deleteParts(final Job j) {
        final Path dir = workDir.resolve(j.id);
        try (var files = Files.exists(dir) ? Files.list(dir) : java.util.stream.Stream.<Path>empty()) {
            for (final Path p : files.toList()) {
                Files.deleteIfExists(p);
            }
            Files.deleteIfExists(dir);
        } catch (final IOException ignored) {
            // left for next time
        }
    }

    private JsonObject json(final Job j) {
        return obj("id", j.id, "url", j.url, "title", j.title, "uploader", j.uploader, "thumbnail", j.thumbnail,
                "kind", j.kind, "label", j.label, "file", j.file, "fileName", Path.of(j.file).getFileName().toString(),
                "status", j.status, "phase", j.phase, "error", j.error, "done", j.done, "total", j.total, "speed", Math.round(j.speed),
                "created", j.created, "finished", j.finished);
    }

    private void save() {
        final JsonArray a = new JsonArray();
        for (final Job j : jobs.values()) {
            a.add(obj("id", j.id, "url", j.url, "title", j.title, "uploader", j.uploader, "thumbnail", j.thumbnail,
                    "kind", j.kind, "choice", j.choice, "track", j.track, "caption", j.caption, "label", j.label,
                    "videoItag", j.videoItag, "audioItag", j.audioItag,
                    "videoSize", j.videoSize, "audioSize", j.audioSize,
                    "videoUrl", j.videoUrl, "audioUrl", j.audioUrl,
                    "videoBlocks", j.videoBlocks, "audioBlocks", j.audioBlocks, "file", j.file, "status", j.status,
                    "error", j.error, "done", j.done, "total", j.total, "created", j.created, "finished", j.finished));
        }
        try {
            final Path tmp = listFile.resolveSibling("downloads.json.tmp");
            Files.writeString(tmp, JsonWriter.string(a), StandardCharsets.UTF_8);
            Files.move(tmp, listFile, StandardCopyOption.REPLACE_EXISTING);
        } catch (final IOException e) {
            System.err.println("could not save the download list: " + e);
        }
    }

    private void load() {
        if (!Files.exists(listFile)) {
            return;
        }
        try {
            for (final Object o : JsonParser.array().from(Files.readString(listFile, StandardCharsets.UTF_8))) {
                final JsonObject x = (JsonObject) o;
                final Job j = new Job();
                j.id = x.getString("id");
                j.url = x.getString("url");
                j.title = x.getString("title");
                j.uploader = x.getString("uploader");
                j.thumbnail = x.getString("thumbnail");
                j.kind = x.getString("kind");
                j.choice = x.getString("choice", "");
                j.track = x.getString("track");
                j.caption = x.getInt("caption", -1);
                j.label = x.getString("label", "");
                j.videoItag = x.getString("videoItag");
                j.audioItag = x.getString("audioItag");
                j.videoSize = x.getLong("videoSize", 0);
                j.audioSize = x.getLong("audioSize", 0);
                j.videoUrl = x.getString("videoUrl");
                j.audioUrl = x.getString("audioUrl");
                j.videoBlocks = x.getString("videoBlocks");
                j.audioBlocks = x.getString("audioBlocks");
                j.file = x.getString("file");
                j.status = x.getString("status");
                j.error = x.getString("error");
                j.done = x.getLong("done");
                j.total = x.getLong("total");
                j.created = x.getLong("created");
                j.finished = x.getLong("finished");
                if ("running".equals(j.status) || "queued".equals(j.status)) {
                    j.status = "paused";   // NewPipe closed while it ran: carry on when asked
                }
                if (!"done".equals(j.status)) {
                    j.done = "file".equals(j.kind) ? fileBytes(j) : partBytes(j);   // what is on disk
                }
                jobs.put(j.id, j);
            }
        } catch (final Exception e) {
            System.err.println("download list unreadable: " + e);
        }
    }

    private static JsonObject obj(final Object... kv) {
        final JsonObject o = new JsonObject();
        for (int i = 0; i < kv.length; i += 2) {
            o.put((String) kv[i], kv[i + 1]);
        }
        return o;
    }
}
