package org.schabi.newpipe.homemedia;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.database.StandaloneDatabaseProvider;
import com.google.android.exoplayer2.source.CompositeSequenceableLoader;
import com.google.android.exoplayer2.source.MediaPeriod;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.source.MergingMediaSource;
import com.google.android.exoplayer2.source.ProgressiveMediaSource;
import com.google.android.exoplayer2.source.SequenceableLoader;
import com.google.android.exoplayer2.source.SingleSampleMediaSource;
import com.google.android.exoplayer2.source.TrackGroupArray;
import com.google.android.exoplayer2.source.hls.HlsMediaSource;
import com.google.android.exoplayer2.source.hls.playlist.HlsMediaPlaylist;
import com.google.android.exoplayer2.source.hls.playlist.HlsMultivariantPlaylist;
import com.google.android.exoplayer2.source.hls.playlist.HlsPlaylist;
import com.google.android.exoplayer2.source.hls.playlist.HlsPlaylistParser;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DataSourceInputStream;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.TransferListener;
import com.google.android.exoplayer2.upstream.cache.CacheDataSource;
import com.google.android.exoplayer2.upstream.cache.CacheWriter;
import com.google.android.exoplayer2.upstream.cache.ContentMetadata;
import com.google.android.exoplayer2.upstream.cache.ContentMetadataMutations;
import com.google.android.exoplayer2.upstream.cache.LeastRecentlyUsedCacheEvictor;
import com.google.android.exoplayer2.upstream.cache.SimpleCache;
import com.google.android.exoplayer2.util.UriUtil;

import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.services.home.HomeFilm;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.Stream;
import org.schabi.newpipe.extractor.stream.StreamInfo;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Smart Play for Home Media, for a size you picked yourself: download ahead of the player into a
 * cache on the phone, and start (or carry on after a stall) only when the download will stay
 * ahead all the way to the end, so a movie never pauses to buffer. The player reads only what is
 * already downloaded. (In "Auto" a film starts at once instead, and its picture follows the
 * connection: {@link FilmPlay}, which plays a film's own file through here, without the waiting.
 * And a song starts at once: {@link SongPlay}.)
 *
 * <p>The rule (the same as the Smart Play web app's planner): with r = seconds of downloading
 * per second of video (bitrate / (85% of the measured speed)), keep LEAD seconds downloaded
 * ahead of playback, and when r &gt; 1 wait until the rest of the download will finish before
 * playback reaches the end.</p>
 *
 * <p>Wired into NewPipe in four places (android/apply.py): {@code PlaybackResolver} builds Home
 * Media sources here; {@code VideoPlaybackResolver} asks {@link FilmPlay#pick}, and that
 * {@link #pickQuality} for what isn't a film; {@code Player} hands over its ExoPlayer
 * ({@link #attach}: Smart Play pauses it while the download gets far enough ahead, and presses
 * play when it is safe); {@code LoadController} stops the download when the player stops.</p>
 */
public final class SmartPlay {
    private static final String TAG = "SmartPlay";
    static final double SAFETY = 0.85;
    static final double LEAD_SEC = 30;
    /**
     * The same for a video's sound alone, in the background: that is a small part of what a
     * connection carries, and until then you hear nothing.
     */
    static final double LEAD_SOUND_SEC = 8;
    /** Keep the player's reading this far behind the end of what is downloaded. */
    private static final long READ_MARGIN_BYTES = 4L << 20;
    private static final int CHUNK_BYTES = 2 << 20;
    /** The first ones, when the player starts without waiting. */
    private static final int FIRST_CHUNK_BYTES = 256 << 10;
    private static final long MIN_CACHE = 1L << 30;
    private static final long MAX_CACHE = 8L << 30;

    private static SimpleCache cache;
    private static String userAgent = "NewPipe Sync";
    @Nullable
    private static volatile Prefetch active;
    private static volatile long lastToastAt;
    private static Context appContext;

    private SmartPlay() {
    }

    /** Called once from the app's start-up. */
    public static synchronized void init(@NonNull final Context context, final String agent) {
        appContext = context.getApplicationContext();
        userAgent = agent;
    }

    static synchronized SimpleCache cache() {
        if (cache == null) {
            final File dir = new File(appContext.getCacheDir(), "home-media");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            long size = MIN_CACHE;
            try {
                size = Math.max(MIN_CACHE, Math.min(MAX_CACHE,
                        (long) (new StatFs(dir.getPath()).getAvailableBytes() * 0.3)));
            } catch (final RuntimeException ignored) {
                // keep the minimum
            }
            cache = new SimpleCache(dir, new LeastRecentlyUsedCacheEvictor(size),
                    new StandaloneDatabaseProvider(appContext));
        }
        return cache;
    }

    /** Bytes of Home Media video kept on the phone. */
    public static long cachedBytes() {
        return appContext == null ? 0 : cache().getCacheSpace();
    }

    public static void clearCache() {
        stop();
        final SimpleCache c = cache();
        for (final String key : c.getKeys()) {
            c.removeResource(key);
        }
    }

    /** From wherever the server is now, also when that changes during the video. */
    private static DataSource.Factory http() {
        return HomeHttpDataSource.factory(userAgent);
    }

    /**
     * Where a video's subtitles are read from: Home Media's like its video, anything else's as
     * NewPipe does (VideoPlaybackResolver).
     */
    @NonNull
    public static SingleSampleMediaSource.Factory subtitles(
            @NonNull final StreamInfo info, @NonNull final SingleSampleMediaSource.Factory usual) {
        return info.getServiceId() == ServiceList.HomeMedia.getServiceId()
                ? new SingleSampleMediaSource.Factory(http()) : usual;
    }

    /**
     * A video and its subtitles (and sound) as one, for the player (VideoPlaybackResolver). Home
     * Media's videos don't wait for their subtitles, which show once they are here: when they are
     * inside a film's file, the server has to read all of it to get them, the first time.
     */
    @NonNull
    public static MediaSource together(@NonNull final StreamInfo info,
                                       @NonNull final List<MediaSource> parts) {
        final MediaSource[] all = parts.toArray(new MediaSource[0]);
        return info.getServiceId() == ServiceList.HomeMedia.getServiceId()
                ? new MergingMediaSource(true, false, SmartPlay::loading, all)
                : new MergingMediaSource(true, all);
    }

    /** What loads of a video, for ExoPlayer: how far, by everything but the subtitles. */
    private static SequenceableLoader loading(final SequenceableLoader... parts) {
        final SequenceableLoader[] all = new SequenceableLoader[parts.length];
        for (int i = 0; i < parts.length; i++) {
            final TrackGroupArray groups = parts[i] instanceof MediaPeriod
                    ? ((MediaPeriod) parts[i]).getTrackGroups() : TrackGroupArray.EMPTY;
            all[i] = groups.length == 1 && groups.get(0).type == C.TRACK_TYPE_TEXT
                    ? new Subtitles(parts[i]) : parts[i];
        }
        return new CompositeSequenceableLoader(all);
    }

    /** Subtitles that load: nothing has to wait for them. */
    private static final class Subtitles implements SequenceableLoader {
        private final SequenceableLoader text;

        Subtitles(final SequenceableLoader text) {
            this.text = text;
        }

        @Override
        public long getBufferedPositionUs() {
            return C.TIME_END_OF_SOURCE;
        }

        @Override
        public long getNextLoadPositionUs() {
            return text.getNextLoadPositionUs();
        }

        @Override
        public boolean continueLoading(final long positionUs) {
            return text.continueLoading(positionUs);
        }

        @Override
        public boolean isLoading() {
            return text.isLoading();
        }

        @Override
        public void reevaluateBuffer(final long positionUs) {
            text.reevaluateBuffer(positionUs);
        }
    }

    /** Whether it is a video from Home Media, whose sound also comes alone (in the background). */
    public static boolean hasSoundAlone(@NonNull final StreamInfo info) {
        return info.getServiceId() == ServiceList.HomeMedia.getServiceId()
                && !info.getVideoStreams().isEmpty() && !info.getAudioStreams().isEmpty();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Media sources (PlaybackResolver)
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * The player's media source for a Home Media stream. It reads through the Smart Play cache
     * (reading never writes; the download below does), and remembers what it reads so the
     * download follows the player, also after a seek.
     */
    @NonNull
    public static MediaSource buildMediaSource(@NonNull final Stream stream,
                                               @NonNull final StreamInfo info,
                                               @NonNull final String cacheKey,
                                               @Nullable final Object tag,
                                               @Nullable final TransferListener listener) {
        FilmLoad.SPEED.stopTest();             // the connection is for what is about to play
        final MediaItem film = FilmPlay.item(stream, tag);
        if (film != null) {
            rememberStream(info.getUrl(), film.localConfiguration.uri.toString());
            return FilmPlay.source(film);
        }
        FilmLoad.FILMS.otherwise(itemIdOf(info.getUrl()));
        if (SongPlay.plays(stream, info)) {
            rememberStream(info.getUrl(), stream.getContent());
            return SongPlay.source(stream, cacheKey, tag);
        }
        SongPlay.otherwise(itemIdOf(info.getUrl()));
        final Uri uri = Uri.parse(stream.getContent());
        final boolean hls = stream.getDeliveryMethod() == DeliveryMethod.HLS;
        final long durationMs = info.getDuration() * 1000;
        final String key = FilmPlay.isFree(stream.getContent())
                ? FilmPlay.keyOfOwnFile(info, cacheKey) : cacheKey;
        final DataSource.Factory read = () -> {
            final CacheDataSource source = new CacheDataSource.Factory()
                    .setCache(cache())
                    .setUpstreamDataSourceFactory(http())
                    .setCacheWriteDataSinkFactory(null)      // the player only reads
                    .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                    .createDataSource();
            if (listener != null) {
                source.addTransferListener(listener);
            }
            return new Tracking(source, uri.toString(), info.getUrl(), key, hls, durationMs,
                    bitrateOf(stream));
        };
        rememberStream(info.getUrl(), stream.getContent());
        final MediaItem item = new MediaItem.Builder().setUri(uri).setCustomCacheKey(key)
                .setTag(tag).build();
        if (hls) {
            return new HlsMediaSource.Factory(read).setAllowChunklessPreparation(true)
                    .createMediaSource(item);
        }
        return new ProgressiveMediaSource.Factory(read)
                .setContinueLoadingCheckIntervalBytes(256 * 1024).createMediaSource(item);
    }

    /** Whether a file that is kept under that key is on the phone, all of it. */
    static boolean isSaved(final String key) {
        final long length = ContentMetadata.getContentLength(cache().getContentMetadata(key));
        return length > 0 && cache().isCached(key, 0, length);
    }

    /** Bits per second the extractor wrote into the stream's id ("h264-720-1960000"). */
    static long bitrateOf(final Stream stream) {
        final String id = stream.getId();
        final int dash = id.lastIndexOf('-');
        try {
            return dash >= 0 ? Long.parseLong(id.substring(dash + 1)) : 0;
        } catch (final NumberFormatException e) {
            return 0;
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Choosing the quality (VideoPlaybackResolver)
    //////////////////////////////////////////////////////////////////////////*/

    private static final double PATIENCE_SEC = 60;

    /**
     * Smart Play's choice when you haven't picked a quality, for what has no "Auto"
     * ({@link FilmPlay#pick}): the best one that can start within about a minute on this
     * connection. On mobile data it never goes above NewPipe's own choice (your data limit).
     * Without a measurement yet, NewPipe's own choice.
     *
     * @param streams highest quality first, as NewPipe sorts them
     */
    public static int pickQuality(@NonNull final StreamInfo info,
                                  @NonNull final List<? extends Stream> streams,
                                  final int newPipeChoice) {
        final double speed = FilmLoad.SPEED.bps();
        if (info.getServiceId() != org.schabi.newpipe.extractor.ServiceList.HomeMedia
                .getServiceId() || !HomeMedia.smartPlayOn(appContext) || speed <= 0
                || streams.isEmpty() || info.getDuration() <= 0) {
            return newPipeChoice;
        }
        final int from = metered() ? Math.max(0, newPipeChoice) : 0;
        for (int i = from; i < streams.size(); i++) {
            final long bitrate = bitrateOf(streams.get(i));
            if (bitrate > 0 && plan(info.getDuration(), 0, 0, bitrate, speed, false, LEAD_SEC)
                    .waitSec <= PATIENCE_SEC) {
                return i;
            }
        }
        return streams.size() - 1;
    }

    static boolean metered() {
        try {
            final android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                    appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
            return cm == null || cm.isActiveNetworkMetered();
        } catch (final RuntimeException e) {
            return true;
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The gate: pause while the download gets far enough ahead (like the web app)
    //////////////////////////////////////////////////////////////////////////*/
    //
    // ExoPlayer can't simply be held in "buffering": it starts anyway once its own (memory)
    // buffer is full, and fails ("stuck buffering") if told not to load with nothing buffered.
    // So Smart Play pauses the player instead, says how long it waits, and presses play itself
    // when it is safe. If you press play during the wait, it lets you.

    @Nullable
    private static Handler mainHandler;   // made on first use (keeps the planner testable off Android)

    private static synchronized Handler main() {
        if (mainHandler == null) {
            mainHandler = new Handler(Looper.getMainLooper());
        }
        return mainHandler;
    }
    private static java.lang.ref.WeakReference<com.google.android.exoplayer2.ExoPlayer> player =
            new java.lang.ref.WeakReference<>(null);
    private static boolean autoPaused;          // main thread only
    private static boolean pausedForStall;
    private static boolean resuming;
    @Nullable
    private static String userPlaysAnyway;      // the item you pressed play on during a wait

    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            try {
                tick();
            } catch (final RuntimeException e) {
                Log.w(TAG, "tick", e);
            }
            main().postDelayed(this, 1000);
        }
    };

    /**
     * From NewPipe's Player, right after it makes its ExoPlayer (main thread).
     *
     * @param again looks up what plays anew, and goes on from where it is ({@link FilmPlay})
     */
    public static void attach(@NonNull final com.google.android.exoplayer2.ExoPlayer exoPlayer,
                              @NonNull final Runnable again) {
        player = new java.lang.ref.WeakReference<>(exoPlayer);
        autoPaused = false;
        FilmPlay.attach(exoPlayer, again);
        exoPlayer.addListener(new com.google.android.exoplayer2.Player.Listener() {
            @Override
            public void onPlayWhenReadyChanged(final boolean playWhenReady, final int reason) {
                if (playWhenReady && autoPaused && !resuming) {
                    autoPaused = false;             // you pressed play: play now
                    final Prefetch p = active;
                    userPlaysAnyway = p == null ? null : p.uri;
                }
            }
        });
        main().removeCallbacks(TICK);
        main().post(TICK);
    }

    private static void tick() {
        final com.google.android.exoplayer2.ExoPlayer exo = player.get();
        final Prefetch p = active;
        if (exo == null) {
            main().removeCallbacks(TICK);
            return;
        }
        reportPlayback(exo);
        FilmPlay.tick(exo);
        if (p == null || !HomeMedia.smartPlayOn(appContext) || FilmPlay.isFree(p.uri)
                || !p.isFor(currentItem(exo)) || p.uri.equals(userPlaysAnyway)) {
            if (autoPaused && (p == null || FilmPlay.isFree(p.uri)
                    || !p.isFor(currentItem(exo)))) {
                // Nothing to wait for any more: the download goes on to another item only when
                // this one is here whole (music/QueueAhead loads the next songs). Or a film in
                // "Auto" plays now, which doesn't wait.
                resume(exo);
            }
            return;
        }
        p.positionUs = Math.max(0, exo.getCurrentPosition()) * 1000;
        final Plan plan = p.plan();
        if (autoPaused) {
            if (plan.ok) {
                resume(exo);
            } else {
                toast(plan.waitSec, pausedForStall);
            }
        } else if (exo.getPlayWhenReady() && !plan.ok) {
            final boolean starting = exo.getPlaybackState()
                    != com.google.android.exoplayer2.Player.STATE_READY || !p.started;
            // Starting: wait until it can play to the end. Playing: pause early, once, when the
            // download is falling behind (rather than stutter later); a few seconds is noise.
            if (starting || plan.waitSec >= 10) {
                pausedForStall = p.started;
                autoPaused = true;
                exo.setPlayWhenReady(false);
                toast(plan.waitSec, pausedForStall);
            }
        }
        if (exo.isPlaying()) {
            p.started = true;
        }
    }

    private static void resume(final com.google.android.exoplayer2.ExoPlayer exo) {
        autoPaused = false;
        resuming = true;
        try {
            exo.setPlayWhenReady(true);
        } finally {
            resuming = false;
        }
    }

    /** The one NewPipe plays with, or null. */
    @Nullable
    static com.google.android.exoplayer2.ExoPlayer player() {
        return player.get();
    }

    @Nullable
    static String currentItem(final com.google.android.exoplayer2.ExoPlayer exo) {
        final MediaItem item = exo.getCurrentMediaItem();
        final MediaItem.LocalConfiguration local = item == null ? null : item.localConfiguration;
        return local == null ? null : local.uri.toString();
    }

    /** It is this one's turn: whatever else was downloading stops. */
    static void downloadOnly(@Nullable final String item) {
        final Prefetch p = active;
        if (p != null && !Objects.equals(item, itemIdOf(p.uri))) {
            stopDownload();
        }
    }

    /** Something else plays now, which needs the connection for itself. */
    static void stopDownload() {
        final Prefetch p = active;
        active = null;
        if (p != null) {
            p.cancel();
        }
    }

    /** The player was released (its thread; the main one waits for it). */
    public static void released() {
        stop();
        SongPlay.released();
        FilmPlay.released();
    }

    /** The player stopped or was released: stop downloading, and tell the server where. */
    public static void stop() {
        stopDownload();
        SongPlay.stop();
        FilmLoad.FILMS.endAll();
        if (Looper.myLooper() == Looper.getMainLooper()) {
            reportStopped();
        } else {
            main().post(SmartPlay::reportStopped);
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Telling the server where you are (Continue watching, the TV, other phones)
    //////////////////////////////////////////////////////////////////////////*/

    private static final java.util.concurrent.ExecutorService NET =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private static final Map<String, String> STREAM_OF = new java.util.LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<String, String> eldest) {
            return size() > 30;
        }
    };
    // main thread only:
    @Nullable
    private static String reportingItem;
    private static String reportBase = "";
    private static long reportedAt;
    private static boolean reportedPaused;
    private static long positionTicks;

    private static synchronized void rememberStream(final String pageUrl, final String streamUrl) {
        STREAM_OF.put(keyOf(pageUrl), streamUrl);
    }

    private static synchronized String streamOf(final String pageUrl) {
        return STREAM_OF.get(keyOf(pageUrl));
    }

    /** The same for a page under any of the server's addresses (an old one in a playlist, say). */
    private static String keyOf(final String pageUrl) {
        final String id = itemIdOf(pageUrl);
        return id == null ? pageUrl : id;
    }

    /**
     * The address that is played for an item of the player's queue, which has either that or the
     * page it is from; null when it isn't known.
     */
    @Nullable
    static String playedAt(@Nullable final String item) {
        return item == null || item.contains("/Videos/") || item.contains("/Audio/") ? item
                : streamOf(item);
    }

    /** The Jellyfin item id in a Home Media page or stream link, or null. */
    @Nullable
    static String itemIdOf(@Nullable final String url) {
        if (url == null) {
            return null;
        }
        final java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?:details\\?id=|/(?:Videos|Audio)/)([0-9a-fA-F]{32})").matcher(url);
        return m.find() ? m.group(1).toLowerCase(Locale.ROOT) : null;
    }

    @Nullable
    static String param(final String url, final String key) {
        final java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("[?&]" + key + "=([^&#]+)").matcher(url);
        return m.find() ? m.group(1) : null;
    }

    /** What the server is told about what plays from that address, each time. */
    private static String about(final String id, final String stream) {
        final HomeFilm.Asked film = HomeFilm.asked(stream);
        final String source = film != null ? film.film.sourceId()
                : param(stream, "MediaSourceId");
        final String session = film != null ? FilmLoad.conversionOf(film)
                : param(stream, "PlaySessionId");
        return "\"ItemId\":\"" + id + "\",\"CanSeek\":true,\"PlayMethod\":\""
                + (stream.contains("static=true") ? "DirectPlay" : "Transcode") + "\""
                + (source == null ? "" : ",\"MediaSourceId\":\"" + source + "\"")
                + (session == null ? "" : ",\"PlaySessionId\":\"" + session + "\"");
    }

    private static void reportPlayback(final com.google.android.exoplayer2.ExoPlayer exo) {
        final String current = currentItem(exo);
        final String id = itemIdOf(current);
        if (id == null || exo.getPlaybackState() == com.google.android.exoplayer2.Player.STATE_IDLE) {
            if (reportingItem != null) {
                reportStopped();
            }
            return;
        }
        positionTicks = Math.max(0, exo.getCurrentPosition()) * 10_000L;
        final long now = System.currentTimeMillis();
        final boolean paused = !exo.isPlaying();
        final String stream = playedAt(current);
        if (!id.equals(reportingItem)) {
            if (reportingItem != null) {
                reportStopped();
            }
            if (stream == null) {
                return;
            }
            reportBase = about(id, stream);
            reportingItem = id;
            reportedAt = now;
            reportedPaused = paused;
            send("/Sessions/Playing", positionTicks, paused);
            resumeFromElsewhere(exo, id);
        } else if (now - reportedAt > 15_000 || paused != reportedPaused) {
            if (stream != null) {
                reportBase = about(id, stream);      // (a film changes its size)
            }
            reportedAt = now;
            reportedPaused = paused;
            send("/Sessions/Playing/Progress", positionTicks, paused);
        }
    }

    private static void reportStopped() {
        if (reportingItem != null) {
            send("/Sessions/Playing/Stopped", positionTicks, true);
        }
        reportingItem = null;
    }

    private static void send(final String path, final long ticks, final boolean paused) {
        final String json = "{" + reportBase + ",\"PositionTicks\":" + ticks + ",\"IsPaused\":"
                + paused + "}";
        NET.execute(() -> {
            try {
                org.schabi.newpipe.extractor.services.home.HomeMediaConfig.report(path, json);
            } catch (final Exception e) {
                Log.d(TAG, "report " + path + ": " + e);
            }
        });
    }

    /**
     * Started from the beginning here, but stopped part-way on another device (the TV, say):
     * pick up there, as Prime Video does. NewPipe's own resume point wins when it has one. (A
     * film whose page was opened just now began there: {@link FilmPlay#goes}.)
     */
    private static void resumeFromElsewhere(final com.google.android.exoplayer2.ExoPlayer exo,
                                            final String id) {
        final long known = FilmPlay.stoppedAt(id);
        if (known >= 0) {
            pickUp(exo, id, known);
            return;
        }
        NET.execute(() -> {
            final long seconds;
            try {
                seconds = org.schabi.newpipe.extractor.services.home.HomeMediaConfig
                        .resumeSeconds(id);
            } catch (final Exception e) {
                return;
            }
            main().post(() -> pickUp(exo, id, seconds));
        });
    }

    private static void pickUp(final com.google.android.exoplayer2.ExoPlayer exo,
                               final String id, final long seconds) {
        final long durationMs = exo.getDuration();
        if (!id.equals(reportingItem) || seconds < 30 || exo.getCurrentPosition() > 5000
                || durationMs > 0 && seconds * 1000 > durationMs - 60_000) {
            return;
        }
        FilmPlay.begins(exo, seconds);
        sayPickedUp(seconds);
    }

    static void sayPickedUp(final long seconds) {
        if (appContext != null) {
            Toast.makeText(appContext, String.format(Locale.ROOT,
                    "Picking up at %d:%02d, where you stopped last time.", seconds / 60,
                    seconds % 60), Toast.LENGTH_LONG).show();
        }
    }

    private static void toast(final double waitSec, final boolean slowedDown) {
        final long now = System.currentTimeMillis();
        if (Double.isInfinite(waitSec) || waitSec < 3 || now - lastToastAt < 60_000
                || appContext == null) {
            return;     // nothing measured yet, or said a minute ago
        }
        lastToastAt = now;
        final String text = (slowedDown ? "The connection slowed down. Smart Play is waiting "
                : "Smart Play: starting in ") + wait(waitSec)
                + (slowedDown ? " so the rest plays without pausing."
                : " so it plays to the end without pausing. Auto starts sooner (the quality "
                + "button), or press play to start now.");
        main().post(() -> Toast.makeText(appContext, text, Toast.LENGTH_LONG).show());
    }

    static String wait(final double sec) {
        if (sec < 60) {
            return "about " + Math.max(5, Math.round(sec / 5) * 5) + " seconds";
        }
        final long min = Math.round(sec / 60);
        if (min < 60) {
            return "about " + min + (min == 1 ? " minute" : " minutes");
        }
        return String.format(Locale.ROOT, "about %d h %d min", min / 60, min % 60);
    }

    /** The planner's answer. */
    static final class Plan {
        final boolean ok;
        final double waitSec;

        Plan(final boolean ok, final double waitSec) {
            this.ok = ok;
            this.waitSec = waitSec;
        }
    }

    /**
     * The Smart Play rule. Seconds and bits per second.
     *
     * @param downloadedSec how far, from the playback position on, the download has got
     *                      (as a position in the video)
     * @param leadSec       how far ahead of playback it is to be
     */
    static Plan plan(final double durationSec, final double positionSec,
                     final double downloadedSec, final double bitrateBps, final double speedBps,
                     final boolean done, final double leadSec) {
        if (done || downloadedSec >= durationSec - 0.5) {
            return new Plan(true, 0);
        }
        final double eff = speedBps * SAFETY;
        if (!(eff > 0) || !(bitrateBps > 0)) {
            return new Plan(false, Double.POSITIVE_INFINITY);
        }
        final double r = bitrateBps / eff;
        final double remainingPlay = Math.max(durationSec - positionSec, 0);
        final double margin = Math.min(leadSec, Math.min(remainingPlay,
                (durationSec - downloadedSec) * r + 5));
        final double ahead = downloadedSec - positionSec;
        final double waitLead = (margin - ahead) * r;
        final double waitEnd = r > 1
                ? (durationSec - downloadedSec) * r - (remainingPlay - margin)
                : Double.NEGATIVE_INFINITY;
        final double waitSec = Math.max(0, Math.max(waitLead, waitEnd));
        return new Plan(waitSec <= 0, waitSec);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Reading: follow what the player reads
    //////////////////////////////////////////////////////////////////////////*/

    /** Wraps the player's data source: reports which item and where the player is reading. */
    private static final class Tracking implements DataSource {
        private final CacheDataSource inner;
        private final String uri;
        private final String pageUrl;
        private final String cacheKey;
        private final boolean hls;
        private final long durationMs;
        private final long bitrate;
        private Prefetch prefetch;
        private long readOffset;

        Tracking(final CacheDataSource inner, final String uri, final String pageUrl,
                 final String cacheKey, final boolean hls, final long durationMs,
                 final long bitrate) {
            this.inner = inner;
            this.uri = uri;
            this.pageUrl = pageUrl;
            this.cacheKey = cacheKey;
            this.hls = hls;
            this.durationMs = durationMs;
            this.bitrate = bitrate;
        }

        @Override
        public void addTransferListener(@NonNull final TransferListener transferListener) {
            inner.addTransferListener(transferListener);
        }

        @Override
        public long open(@NonNull final DataSpec dataSpec) throws IOException {
            if (HomeMedia.smartPlayOn(appContext) && durationMs > 0) {
                prefetch = Prefetch.forItem(uri, pageUrl, cacheKey, hls, durationMs, bitrate);
                prefetch.playerOpened(dataSpec);
            }
            readOffset = dataSpec.position;
            if (prefetch != null) {
                prefetch.awaitStart(dataSpec);      // read what's downloaded, not the network
            }
            return inner.open(dataSpec);
        }

        @Override
        public int read(@NonNull final byte[] buffer, final int offset, final int length)
                throws IOException {
            final int allowed = prefetch != null && !hls
                    ? prefetch.awaitBytes(readOffset, length) : length;
            final int n = inner.read(buffer, offset, allowed);
            if (n > 0) {
                readOffset += n;
                if (prefetch != null && !hls) {
                    prefetch.readerAt = readOffset;
                }
            }
            return n;
        }

        @Nullable
        @Override
        public Uri getUri() {
            return inner.getUri();
        }

        @NonNull
        @Override
        public Map<String, List<String>> getResponseHeaders() {
            return inner.getResponseHeaders();
        }

        @Override
        public void close() throws IOException {
            inner.close();
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Downloading ahead
    //////////////////////////////////////////////////////////////////////////*/

    /** Downloads one video ahead of the player into the cache, in order from where it plays. */
    private static final class Prefetch implements Runnable {
        final String uri;
        final String pageUrl;
        final String cacheKey;
        final boolean hls;
        final long durationMs;
        final long nominalBitrate;
        private final Thread thread;
        private volatile boolean cancelled;
        private volatile CacheWriter writer;

        /** Progressive: the file's length and the byte the player reads at. */
        volatile long contentLength = C.LENGTH_UNSET;
        volatile long readerAt;
        /** HLS: the segments (absolute URIs), where each starts, and the next one to fetch. */
        private volatile List<String> segments;
        private volatile long[] segmentStartUs;
        private volatile long[] segmentLength;
        private volatile int readerSegment;

        volatile long positionUs;
        volatile boolean started;                  // has played (so a pause is for a stall)
        private volatile long progressAt = System.currentTimeMillis();
        private volatile long wantFrom;            // byte or segment to download from
        private volatile boolean wantMoved;
        private volatile double speedBps;          // measured, smoothed
        private volatile boolean done;
        private volatile boolean failed;

        private Prefetch(final String uri, final String pageUrl, final String cacheKey,
                         final boolean hls, final long durationMs, final long nominalBitrate) {
            this.uri = uri;
            this.pageUrl = pageUrl;
            this.cacheKey = cacheKey;
            this.hls = hls;
            this.durationMs = durationMs;
            this.nominalBitrate = nominalBitrate;
            thread = new Thread(this, "smart-play");
            thread.setPriority(Thread.MIN_PRIORITY + 1);
        }

        static synchronized Prefetch forItem(final String uri, final String pageUrl,
                                             final String cacheKey, final boolean hls,
                                             final long durationMs, final long bitrate) {
            final Prefetch current = active;
            if (current != null && current.uri.equals(uri) && !current.cancelled) {
                return current;
            }
            if (current != null) {
                current.cancel();
            }
            final Prefetch p = new Prefetch(uri, pageUrl, cacheKey, hls, durationMs, bitrate);
            active = p;
            p.thread.start();
            return p;
        }

        /** Our stream's address, or the page link NewPipe's queue reports for it. */
        boolean isFor(@Nullable final String itemUri) {
            return itemUri == null || itemUri.equals(uri) || itemUri.equals(pageUrl);
        }

        void cancel() {
            cancelled = true;
            final CacheWriter w = writer;
            if (w != null) {
                w.cancel();
            }
            thread.interrupt();
        }

        /** The player opened part of this video: download from there if it is not saved yet. */
        void playerOpened(final DataSpec spec) {
            if (hls) {
                final List<String> segs = segments;
                if (segs == null) {
                    return;
                }
                final int i = segs.indexOf(spec.uri.toString());
                if (i >= 0) {
                    readerSegment = i;
                    if (!segmentCached(i)) {
                        moveTo(i);
                    }
                }
            } else {
                readerAt = spec.position;
                if (cache().getCachedLength(cacheKey, spec.position, CHUNK_BYTES) <= 0) {
                    moveTo(spec.position);
                }
            }
        }

        private void moveTo(final long from) {
            wantFrom = from;
            wantMoved = true;
            final CacheWriter w = writer;
            if (w != null) {
                w.cancel();
            }
        }

        /** Give up waiting (and read from the network) when the download is stuck or over. */
        private boolean waiting(final long since) {
            return !(done || failed || cancelled
                    || System.currentTimeMillis() - Math.max(since, progressAt) > 45_000);
        }

        private static void pause100ms() throws InterruptedIOException {
            try {
                Thread.sleep(100);
            } catch (final InterruptedException e) {
                throw new InterruptedIOException("cancelled");
            }
        }

        /** Before the player opens part of the video: wait until that part is downloaded. */
        void awaitStart(final DataSpec spec) throws InterruptedIOException {
            final long since = System.currentTimeMillis();
            if (!hls) {
                awaitBytes(spec.position, 1);
                return;
            }
            while (waiting(since)) {
                final List<String> segs = segments;
                if (segs != null) {
                    final int i = segs.indexOf(spec.uri.toString());
                    if (i < 0 || segmentCached(i)) {
                        return;     // a playlist, or a downloaded segment
                    }
                }
                pause100ms();
            }
        }

        /** How many of {@code length} bytes at {@code position} may be read now (waits for 1). */
        int awaitBytes(final long position, final int length) throws InterruptedIOException {
            final long since = System.currentTimeMillis();
            while (true) {
                if (contentLength > 0 && position >= contentLength) {
                    return length;
                }
                final long cached = cache().getCachedLength(cacheKey, position, length);
                if (cached > 0) {
                    return (int) Math.min(length, cached);
                }
                if (!waiting(since)) {
                    return length;
                }
                pause100ms();
            }
        }

        Plan plan() {
            if (failed) {
                return new Plan(true, 0);      // play as usual if downloading ahead failed
            }
            final double duration = durationMs / 1000.0;
            final double position = positionUs / 1e6;
            final double downloaded = downloadedUntilSec(position);
            final double bitrate = bitrateBps();
            return SmartPlay.plan(duration, position, downloaded, bitrate, speedBps, done,
                    uri.contains("/Audio/") ? LEAD_SOUND_SEC : LEAD_SEC);
        }

        private double bitrateBps() {
            if (!hls && contentLength > 0 && durationMs > 0) {
                return contentLength * 8.0 / (durationMs / 1000.0);
            }
            return nominalBitrate > 0 ? nominalBitrate : 2_000_000;
        }

        /** How far (a position in the video) the download reaches from {@code position} on. */
        private double downloadedUntilSec(final double position) {
            if (hls) {
                final List<String> segs = segments;
                final long[] starts = segmentStartUs;
                if (segs == null || starts == null) {
                    return position;
                }
                int i = 0;
                while (i + 1 < starts.length && starts[i + 1] <= position * 1e6) {
                    i++;
                }
                while (i < segs.size() && segmentCached(i)) {
                    i++;
                }
                return i >= segs.size() ? durationMs / 1000.0 : starts[i] / 1e6;
            }
            if (contentLength <= 0) {
                return position;
            }
            final double bytesPerSec = contentLength / (durationMs / 1000.0);
            final long from = (long) (position * bytesPerSec);
            final long cached = Math.max(0, cache().getCachedLength(cacheKey, from,
                    Long.MAX_VALUE));
            return Math.min(durationMs / 1000.0, (from + cached) / bytesPerSec);
        }

        private boolean segmentCached(final int i) {
            final List<String> segs = segments;
            final long[] lengths = segmentLength;
            if (segs == null || i < 0 || i >= segs.size()) {
                return true;
            }
            final long length = lengths == null ? 0 : lengths[i];
            final String key = segs.get(i);
            if (length > 0) {
                return cache().isCached(key, 0, length);
            }
            final long total = ContentMetadata.getContentLength(cache().getContentMetadata(key));
            return total > 0 && cache().isCached(key, 0, total);
        }

        private void measured(final long bytes, final long nanos) {
            if (bytes <= 0 || nanos <= 0) {
                return;
            }
            final double bps = bytes * 8.0 / (nanos / 1e9);
            speedBps = speedBps <= 0 ? bps : speedBps * 0.7 + bps * 0.3;
            progressAt = System.currentTimeMillis();
        }

        private CacheDataSource writeSource() {
            return new CacheDataSource.Factory().setCache(cache())
                    .setUpstreamDataSourceFactory(http())
                    .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                    .createDataSource();
        }

        @Override
        public void run() {
            try {
                if (hls) {
                    runHls();
                } else {
                    runProgressive();
                }
            } catch (final InterruptedIOException | InterruptedException e) {
                // cancelled
            } catch (final IOException | RuntimeException e) {
                Log.w(TAG, "downloading ahead stopped", e);
                failed = true;
            }
        }

        private void runProgressive() throws IOException, InterruptedException {
            final byte[] buffer = new byte[CacheWriter.DEFAULT_BUFFER_SIZE_BYTES];
            if (ContentMetadata.getContentLength(cache().getContentMetadata(cacheKey)) <= 0) {
                final long length = probeLength();
                if (length > 0) {
                    final ContentMetadataMutations m = new ContentMetadataMutations();
                    ContentMetadataMutations.setContentLength(m, length);
                    cache().applyContentMetadataMutations(cacheKey, m);
                }
            }
            // What the player can read is what has been written whole: small chunks at first,
            // when it doesn't wait for more anyway.
            final int first = FilmPlay.isFree(uri) ? FIRST_CHUNK_BYTES : CHUNK_BYTES;
            int most = first;
            long position = readerAt;
            while (!cancelled) {
                if (wantMoved) {
                    wantMoved = false;
                    position = wantFrom;
                    most = first;
                }
                // skip what is saved already
                final long have = cache().getCachedLength(cacheKey, position, Long.MAX_VALUE);
                if (have > 0) {
                    position += have;
                }
                final long length = ContentMetadata.getContentLength(
                        cache().getContentMetadata(cacheKey));
                if (length > 0) {
                    contentLength = length;
                    if (position >= length) {
                        if (cache().isCached(cacheKey, 0, length)) {
                            done = true;
                            return;
                        }
                        position = 0;    // fill a gap left behind by a seek
                        continue;
                    }
                }
                final long chunk = length > 0 ? Math.min(most, length - position) : most;
                final DataSpec spec = new DataSpec.Builder().setUri(uri).setKey(cacheKey)
                        .setPosition(position).setLength(chunk).build();
                final long start = System.nanoTime();
                final long[] got = new long[1];
                writer = new CacheWriter(writeSource(), spec, buffer,
                        (requestLength, bytesCached, newBytesCached) -> got[0] += newBytesCached);
                try {
                    writer.cache();
                } catch (final InterruptedIOException e) {
                    if (cancelled) {
                        throw e;
                    }
                    continue;    // moved to a new place: go on from there
                }
                measured(got[0], System.nanoTime() - start);
                position += got[0];
                most = Math.min(most * 2, CHUNK_BYTES);
                if (got[0] == 0) {
                    Thread.sleep(500);
                }
            }
        }

        private void runHls() throws IOException, InterruptedException {
            final HlsMediaPlaylist media = loadMediaPlaylist();
            final List<String> segs = new ArrayList<>();
            final long[] starts = new long[media.segments.size()];
            final long[] lengths = new long[media.segments.size()];
            if (!media.segments.isEmpty() && media.segments.get(0).initializationSegment != null) {
                final HlsMediaPlaylist.Segment init = media.segments.get(0).initializationSegment;
                fetch(UriUtil.resolve(media.baseUri, init.url), init.byteRangeOffset,
                        init.byteRangeLength);
            }
            for (int i = 0; i < media.segments.size(); i++) {
                final HlsMediaPlaylist.Segment s = media.segments.get(i);
                segs.add(UriUtil.resolve(media.baseUri, s.url));
                starts[i] = s.relativeStartTimeUs;
                lengths[i] = s.byteRangeLength == C.LENGTH_UNSET ? 0 : s.byteRangeLength;
            }
            segmentStartUs = starts;
            segmentLength = lengths;
            readerSegment = segmentAt(starts, positionUs);
            segments = segs;
            int i = readerSegment;
            while (!cancelled) {
                if (wantMoved) {
                    wantMoved = false;
                    i = (int) wantFrom;
                }
                while (i < segs.size() && segmentCached(i)) {
                    i++;
                }
                if (i >= segs.size()) {
                    int gap = 0;
                    while (gap < segs.size() && segmentCached(gap)) {
                        gap++;
                    }
                    if (gap >= segs.size()) {
                        done = true;
                        return;
                    }
                    i = gap;    // fill a gap left behind by a seek
                    continue;
                }
                final long start = System.nanoTime();
                final long got;
                try {
                    got = fetch(segs.get(i), 0, lengths[i] > 0 ? lengths[i] : C.LENGTH_UNSET);
                } catch (final InterruptedIOException e) {
                    if (cancelled) {
                        throw e;
                    }
                    continue;
                }
                measured(got, System.nanoTime() - start);
                i++;
            }
        }

        /** The file's size, from a HEAD request. */
        private long probeLength() throws IOException {
            return HomeHttpDataSource.length(uri, userAgent);
        }

        private int segmentAt(final long[] starts, final long us) {
            int i = 0;
            while (i + 1 < starts.length && starts[i + 1] <= us) {
                i++;
            }
            return i;
        }

        private long fetch(final String segmentUri, final long offset, final long length)
                throws IOException {
            final DataSpec spec = new DataSpec.Builder().setUri(segmentUri).setPosition(offset)
                    .setLength(length).build();
            final long[] got = new long[1];
            writer = new CacheWriter(writeSource(), spec, null,
                    (requestLength, bytesCached, newBytesCached) -> got[0] += newBytesCached);
            writer.cache();
            return got[0];
        }

        private HlsMediaPlaylist loadMediaPlaylist() throws IOException {
            HlsPlaylist playlist = parse(Uri.parse(uri));
            if (playlist instanceof HlsMultivariantPlaylist) {
                final HlsMultivariantPlaylist multi = (HlsMultivariantPlaylist) playlist;
                if (multi.variants.isEmpty()) {
                    throw new IOException("The video's playlist lists no streams");
                }
                playlist = parse(multi.variants.get(0).url);
            }
            if (!(playlist instanceof HlsMediaPlaylist)) {
                throw new IOException("Not a media playlist");
            }
            return (HlsMediaPlaylist) playlist;
        }

        private HlsPlaylist parse(final Uri playlistUri) throws IOException {
            final DataSource source = http().createDataSource();
            final DataSourceInputStream in = new DataSourceInputStream(source,
                    new DataSpec(playlistUri));
            try {
                in.open();
                return new HlsPlaylistParser().parse(source.getUri() != null
                        ? source.getUri() : playlistUri, in);
            } finally {
                in.close();
            }
        }
    }
}
