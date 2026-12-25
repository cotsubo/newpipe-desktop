package org.schabi.newpipe.homemedia;

import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.Lifecycle;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.source.ProgressiveMediaSource;
import com.google.android.exoplayer2.upstream.BaseDataSource;
import com.google.android.exoplayer2.upstream.DataSourceException;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.HttpDataSource;
import com.google.android.exoplayer2.upstream.cache.CacheDataSource;
import com.google.android.exoplayer2.upstream.cache.ContentMetadata;
import com.google.android.exoplayer2.upstream.cache.ContentMetadataMutations;

import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.services.home.HomeMediaConfig;
import org.schabi.newpipe.extractor.services.home.HomeSongFile;
import org.schabi.newpipe.extractor.services.home.HomeStreamExtractor;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.Stream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.fragments.list.videos.RelatedItemsInfo;
import org.schabi.newpipe.music.QueueAhead;
import org.schabi.newpipe.player.mediaitem.MediaItemTag;
import org.schabi.newpipe.player.playback.PlaybackListener;
import org.schabi.newpipe.player.playqueue.PlayQueueItem;
import org.schabi.newpipe.util.InfoCache;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Response;

/**
 * A song is heard as soon as its first seconds are here. All else that it brings along comes
 * after them. With one from Home Media:
 *
 * <ul>
 *     <li>It is asked for when you tap it, before there is a player ({@link #tapped},
 *     {@link #found}).</li>
 *     <li>Looking it up asks for the song alone. The other songs of its album, for "Up next" and
 *     NewPipe's auto-queue, are looked up once it plays ({@link #upNext}, {@link #album}), as are
 *     the songs next to it in the queue (MediaSourceManager).</li>
 *     <li>Its file comes in the order the player needs it, without the cover that is inside
 *     ({@link HomeSongFile}). The player gets every byte when it arrives, and it is kept on the
 *     phone for the next time.</li>
 *     <li>Until some of it is loaded, it has the connection for itself ({@link #goesFirst}): the
 *     song before stops loading, and pictures wait. (Pictures also wait for a song from YouTube,
 *     and YouTube's for any song.) What the phone itself has to do and nobody sees comes later,
 *     too ({@link #onceHeard}).</li>
 * </ul>
 *
 * <p>({@link SmartPlay} hands the player nothing before it has a whole two megabytes, which is
 * most of a song. That is for a connection too slow for what plays: there it still does.)</p>
 *
 * <p>Wired in by {@link SmartPlay#buildMediaSource} and android/apply.py.</p>
 */
public final class SongPlay {
    private static final String TAG = "SongPlay";
    /** What a song begins with: so many seconds of it, but no more than that. */
    private static final int HEAD_SEC = 3;
    private static final int MOST_HEAD = 128 << 10;
    /** What is loaded of a song before the pictures come, and how long they wait for it at most. */
    private static final long ENOUGH_MS = 10_000;
    private static final long LONGEST_MS = 15_000;
    /** How long it may take until there is a player. */
    private static final long PLAYER_MS = 5_000;
    /** The next songs of the queue are loaded as well (music/QueueAhead). */
    private static final int SONGS = 6;
    /** What most songs take of the connection. */
    private static final int USUAL_BPS = 128_000;
    /** Where a song's index begins, as the phone's cache remembers it. */
    private static final String REST_ENDS = "npsync_rest_ends";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService LOADS = Executors.newCachedThreadPool(r -> {
        final Thread t = new Thread(r, "home-song");
        t.setDaemon(true);
        return t;
    });
    /** Songs' files that load, the oldest first. */
    private static final Deque<Song> SONGS_NOW = new ArrayDeque<>();
    /** The one that begins, before the player asks for it. */
    @Nullable
    private static Song early;
    @Nullable
    private static OkHttpClient client;

    private SongPlay() {
    }

    /** A song's file on the server that loads. */
    private static final class Song {
        final String id;
        final String address;
        final HomeSongFile file;

        Song(final String address, final int head) {
            this.id = SmartPlay.itemIdOf(address);
            this.address = address;
            this.file = new HomeSongFile(new Server(address), LOADS, head);
        }

        /** Whether that address (of another playing, say) is of the same file. */
        boolean isAt(final String other) {
            return Objects.equals(id, SmartPlay.itemIdOf(other)) && Objects.equals(
                    SmartPlay.param(address, "MediaSourceId"),
                    SmartPlay.param(other, "MediaSourceId"));
        }

        /** (It is the network: not on the main thread.) */
        void giveUp() {
            LOADS.execute(file::close);
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The song's file, for ExoPlayer
    //////////////////////////////////////////////////////////////////////////*/

    /** Whether that is a song (or an audiobook) as it is, and the connection is fast enough. */
    static boolean plays(@NonNull final Stream stream, @NonNull final StreamInfo info) {
        final double speed = FilmLoad.SPEED.bps();
        return info.getStreamType() == StreamType.AUDIO_STREAM
                && stream.getDeliveryMethod() == DeliveryMethod.PROGRESSIVE_HTTP
                && stream.getContent().contains("/Audio/")
                && (speed <= 0 || speed * SmartPlay.SAFETY >= SmartPlay.bitrateOf(stream)
                        || !HomeMedia.smartPlayOn(null));
    }

    /** @param usualKey the name for it in the phone's cache */
    @NonNull
    static MediaSource source(@NonNull final Stream stream, @NonNull final String usualKey,
                              @Nullable final Object tag) {
        final String address = stream.getContent();
        // Smart Play kept songs with their covers. What it has whole is good; parts don't mix.
        final String key = SmartPlay.isSaved(usualKey) ? usualKey : "song " + usualKey;
        final int head = (int) Math.max(HomeSongFile.HEAD,
                Math.min(MOST_HEAD, SmartPlay.bitrateOf(stream) / 8 * HEAD_SEC));
        final CacheDataSource.Factory read = new CacheDataSource.Factory()
                .setCache(SmartPlay.cache())
                .setUpstreamDataSourceFactory(() -> new Source(address, key, head))
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR);
        if (!HomeMedia.smartPlayOn(null)) {
            read.setCacheWriteDataSinkFactory(null);
        }
        return new ProgressiveMediaSource.Factory(read)
                .setContinueLoadingCheckIntervalBytes(256 * 1024)
                .createMediaSource(new MediaItem.Builder().setUri(Uri.parse(address))
                        .setCustomCacheKey(key).setTag(tag).build());
    }

    /** The player stopped: nothing more of what it was loading. (It stops before it begins, too.) */
    static void stop() {
        synchronized (SONGS_NOW) {
            SONGS_NOW.forEach(Song::giveUp);
            SONGS_NOW.clear();
        }
    }

    /** The player is gone. The same song may begin again; one that was just tapped still does. */
    static void released() {
        synchronized (SONGS_NOW) {
            turn = first ? turn : null;
        }
    }

    private static HomeSongFile open(final String address, final int head) {
        SmartPlay.stopDownload();                // a film's: the song needs the connection now
        final Song song;
        final boolean isNew;
        synchronized (SONGS_NOW) {
            isNew = early == null || !early.isAt(address) || early.file.isOver();
            song = isNew ? new Song(address, head) : early;
            if (early != null && Objects.equals(early.id, song.id)) {
                if (isNew) {
                    early.giveUp();
                }
                early = null;
            }
            SONGS_NOW.add(song);
            if (SONGS_NOW.size() > SONGS) {
                SONGS_NOW.remove().giveUp();
            }
        }
        return isNew ? song.file.begin() : song.file;
    }

    /** What the phone hasn't kept of a song yet. */
    private static final class Source extends BaseDataSource {
        private final String address;
        private final String key;
        private final int head;
        private final String id;
        @Nullable
        private HomeSongFile file;
        @Nullable
        private HomeSongFile.Part part;
        @Nullable
        private DataSpec spec;
        private long at;
        private long left;
        private boolean opened;

        Source(final String address, final String key, final int head) {
            super(true);
            this.address = address;
            this.key = key;
            this.head = head;
            this.id = SmartPlay.itemIdOf(address);
        }

        @Override
        public long open(@NonNull final DataSpec dataSpec) throws IOException {
            spec = dataSpec;
            at = dataSpec.position;
            left = dataSpec.length;
            transferInitializing(dataSpec);
            final ContentMetadata kept = SmartPlay.cache().getContentMetadata(key);
            final long size = ContentMetadata.getContentLength(kept);
            if (file != null && file.isOver()) {
                file = null;
            }
            try {
                while (first && !Objects.equals(id, turn)) {
                    Thread.sleep(50);            // the song before: another one begins now
                }
                if (file == null && size > 0 && left != C.LENGTH_UNSET
                        && at + left <= kept.get(REST_ENDS, 0L)) {
                    // The phone has its beginning and its index: only this is missing
                    part = new HomeSongFile.Part(new Server(address), at, at + left - 1, size);
                } else {
                    file = file == null ? SongPlay.open(address, head) : file;
                    final long now = file.size();
                    if (size > 0 && size != now) {
                        SmartPlay.cache().removeResource(key);
                        throw new HomeSongFile.Changed(now, size);
                    }
                    if (at > now) {
                        throw new DataSourceException(
                                PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE);
                    }
                    left = left == C.LENGTH_UNSET ? now - at : left;
                }
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw said(new InterruptedIOException("not wanted any more"),
                        HttpDataSource.HttpDataSourceException.TYPE_OPEN);
            } catch (final IOException e) {
                throw said(e, HttpDataSource.HttpDataSourceException.TYPE_OPEN);
            }
            opened = true;
            transferStarted(dataSpec);
            return left;
        }

        @Override
        public int read(@NonNull final byte[] buffer, final int offset, final int length)
                throws IOException {
            if (length == 0) {
                return 0;
            }
            int n = 0;
            try {
                while (n == 0 && left > 0) {
                    final int most = (int) Math.min(left, length);
                    if (part == null) {
                        n = file.read(at, buffer, offset, most);
                        if (n == 0) {
                            remember(file.restEnds());
                            part = file.rest(at);
                        }
                    }
                    if (n == 0) {
                        n = part.read(buffer, offset, most);
                    }
                    if (n < 0 && file != null && at < file.size()) {
                        part.close();             // now the index
                        part = null;
                        n = 0;
                    }
                }
            } catch (final IOException e) {
                throw said(e, HttpDataSource.HttpDataSourceException.TYPE_READ);
            }
            if (n <= 0) {
                return C.RESULT_END_OF_INPUT;
            }
            at += n;
            left -= n;
            bytesTransferred(n);
            return n;
        }

        private void remember(final long restEnds) {
            if (HomeMedia.smartPlayOn(null) && SmartPlay.cache().getContentMetadata(key)
                    .get(REST_ENDS, 0L) != restEnds) {
                try {
                    SmartPlay.cache().applyContentMetadataMutations(key,
                            new ContentMetadataMutations().set(REST_ENDS, restEnds));
                } catch (final IOException e) {
                    Log.w(TAG, "the cache doesn't take it", e);
                }
            }
        }

        /** In the words the player knows. */
        private IOException said(final IOException e, final int during) {
            for (Throwable t = e; t != null; t = t.getCause()) {
                if (t instanceof DataSourceException) {
                    return (IOException) t;
                }
            }
            return HttpDataSource.HttpDataSourceException.createForIOException(e, spec, during);
        }

        @Nullable
        @Override
        public Uri getUri() {
            return opened && spec != null ? spec.uri : null;
        }

        @Override
        public void close() {
            if (part != null) {
                part.close();
                part = null;
            }
            // Interrupted: the player went elsewhere, to another song or within this one. For
            // that, the phone has kept what it needs.
            if (file != null && Thread.currentThread().isInterrupted()) {
                file.close();
                file = null;
            }
            if (opened) {
                opened = false;
                transferEnded();
            }
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The server
    //////////////////////////////////////////////////////////////////////////*/

    private static synchronized OkHttpClient client() {
        if (client == null) {
            client = HomeHttpDataSource.client().newBuilder()
                    .readTimeout(10, TimeUnit.SECONDS).build();
        }
        return client;
    }

    private static final class Server implements HomeSongFile.Server {
        private final String address;
        private final Set<Call> calls = ConcurrentHashMap.newKeySet();
        private volatile boolean closed;

        Server(final String address) {
            this.address = address;
        }

        @Override
        public HomeSongFile.Answer open(final long from, final long to) throws IOException {
            final Call[] call = new Call[1];
            try {
                final Response r = HomeHttpDataSource.ask(client(), address, HomeMedia.USER_AGENT,
                        "bytes=" + from + "-" + to, false, asked -> {
                            forget(call[0]);
                            call[0] = asked;
                            calls.add(asked);
                            FilmLoad.CALLS.add(asked);
                            if (closed) {
                                asked.cancel();
                            }
                        });
                final Answer answer = new Answer(call[0], r, to + 1 - from);
                if (!r.isSuccessful() || answer.size < 0) {
                    answer.close();
                    throw new HttpDataSource.InvalidResponseCodeException(r.code(), r.message(),
                            null, r.headers().toMultimap(),
                            new DataSpec(Uri.parse(address), from, to + 1 - from), new byte[0]);
                }
                if (r.code() == 200 && from > 0) {      // it sends the file from the beginning
                    answer.skip(from);
                }
                return answer;
            } catch (final IOException e) {
                forget(call[0]);
                throw e;
            }
        }

        private void forget(@Nullable final Call call) {
            if (call != null) {
                calls.remove(call);
                FilmLoad.CALLS.remove(call);
            }
        }

        @Override
        public void close() {
            closed = true;
            for (final Call call : calls) {
                call.cancel();
            }
        }

        private final class Answer implements HomeSongFile.Answer {
            private final Call call;
            private final Response response;
            private final long size;
            private final InputStream in;
            private long left;

            Answer(final Call call, final Response response, final long asked) {
                this.call = call;
                this.response = response;
                this.size = sizeOf(response);
                this.in = response.body().byteStream();
                this.left = asked;
            }

            @Override
            public long size() {
                return size;
            }

            @Override
            public int read(final byte[] b, final int off, final int len) throws IOException {
                try {
                    final int n = in.read(b, off, len);
                    left -= n;
                    return n;
                } catch (final IOException e) {
                    if (!call.isCanceled() && !Thread.currentThread().isInterrupted()) {
                        HomeMediaConfig.lost();         // looks for the server at the next try
                    }
                    throw e;
                }
            }

            private void skip(final long bytes) throws IOException {
                final byte[] b = new byte[16 * 1024];
                for (long n, todo = bytes; todo > 0; todo -= n) {
                    n = in.read(b, 0, (int) Math.min(b.length, todo));
                    if (n < 0) {
                        throw new InterruptedIOException("the file is shorter than that");
                    }
                }
            }

            @Override
            public void close() {
                if (left > 0) {
                    call.cancel();                      // (else the connection is used again)
                }
                forget(call);
                response.close();
            }
        }
    }

    /** What the whole file has, or -1. */
    private static long sizeOf(final Response r) {
        final String range = r.header("Content-Range");        // "bytes 0-49151/2490999"
        if (r.code() != 206 || range == null) {
            return r.code() == 200 ? r.body().contentLength() : -1;
        }
        try {
            return Long.parseLong(range.substring(range.indexOf('/') + 1).trim());
        } catch (final NumberFormatException e) {
            return -1;
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The song that begins goes first
    //////////////////////////////////////////////////////////////////////////*/

    /** Whose turn it is in the player's queue: the server's id of it, or its page elsewhere. */
    @Nullable
    private static volatile String turn;
    private static volatile long turnAt;
    private static volatile boolean first;       // it is a song, of which there isn't enough yet
    private static volatile int begun;

    /** A screen of the music player opens: what a song needs from the phone is ready by the tap. */
    public static void ready() {
        if (HomeMediaConfig.isSignedIn()) {
            LOADS.execute(() -> {
                SmartPlay.cache();
                client();
            });
        }
    }

    /** You tapped a song, which will play now (the music player). */
    public static void tapped(@NonNull final PlayQueueItem item) {
        final String now = nameOf(item.getServiceId(), item.getUrl());
        if (!begins(now) || item.getServiceId() != ServiceList.HomeMedia.getServiceId()
                || item.getStreamType() != StreamType.AUDIO_STREAM) {
            return;
        }
        if (InfoCache.getInstance().getFromKey(item.getServiceId(), item.getUrl(),
                InfoCache.Type.STREAM) == null) {
            LOADS.execute(() -> HomeStreamExtractor.ask(now));
        }
        askEarly(now);
    }

    /** It is this one's turn, says MediaSourceManager. (Main thread.) */
    public static void turnOf(@NonNull final PlaybackListener player,
                              @NonNull final PlayQueueItem item) {
        final String now = nameOf(item.getServiceId(), item.getUrl());
        if (now.equals(turn)) {
            return;
        }
        if (QueueAhead.isSound(player, item) && !isLoaded(SmartPlay.player(), now)) {
            begins(now);
        } else {
            synchronized (SONGS_NOW) {
                turn = now;
                first = false;
                notEarly();
            }
        }
    }

    /** A song was looked up; its file is asked for at once if it is to play now. */
    static void found(final String id) {
        final String now = id.toLowerCase(Locale.ROOT);
        if (now.equals(turn) || FilmPlay.opensNow(now)) {
            begins(now);
            if (first) {
                askEarly(now);
            }
        }
    }

    /** @return whether that is news */
    private static boolean begins(final String now) {
        synchronized (SONGS_NOW) {
            if (now.equals(turn)) {
                return false;
            }
            turn = now;
            turnAt = SystemClock.elapsedRealtime();
            first = true;
            begun++;
            notEarly();
            for (final Song song : new ArrayList<>(SONGS_NOW)) {
                if (!now.equals(song.id)) {
                    SONGS_NOW.remove(song);
                    song.giveUp();
                }
            }
        }
        SmartPlay.downloadOnly(now);
        MAIN.removeCallbacks(LOOK);
        MAIN.postDelayed(LOOK, 100);
        return true;
    }

    /** It plays another way (Smart Play), says the player. */
    static void otherwise(@Nullable final String id) {
        synchronized (SONGS_NOW) {
            if (early != null && early.id.equals(id)) {
                notEarly();
            }
        }
    }

    private static void notEarly() {
        synchronized (SONGS_NOW) {
            if (early != null) {
                early.giveUp();
                early = null;
            }
        }
    }

    /** Asks for a song's file before the player does, unless the phone has some of it. */
    private static void askEarly(final String id) {
        LOADS.execute(() -> {
            final double speed = FilmLoad.SPEED.bps();
            if (speed > 0 && speed * SmartPlay.SAFETY < USUAL_BPS || isKept(id)) {
                return;
            }
            final Song song;
            try {
                song = new Song(HomeStreamExtractor.fileOf(id), HomeSongFile.HEAD);
            } catch (final ExtractionException e) {
                return;                          // the player says so
            }
            synchronized (SONGS_NOW) {
                if (!first || !id.equals(turn) || early != null
                        || SONGS_NOW.stream().anyMatch(s -> id.equals(s.id))) {
                    return;
                }
                early = song;
            }
            song.file.begin();
        });
    }

    private static boolean isKept(final String id) {
        for (final String key : SmartPlay.cache().getKeys()) {
            if (key.toLowerCase(Locale.ROOT).contains(id)) {
                return true;
            }
        }
        return false;
    }

    private static final Runnable LOOK = new Runnable() {
        @Override
        public void run() {
            final long since = SystemClock.elapsedRealtime() - turnAt;
            final ExoPlayer exo = SmartPlay.player();
            if (first && since < (exo == null ? PLAYER_MS : LONGEST_MS) && !isLoaded(exo, turn)) {
                MAIN.postDelayed(this, 100);
            } else if (first) {
                first = false;
                notEarly();
                Log.i(TAG, "enough of the song after " + since + " ms");
            }
        }
    };

    /**
     * When a player starts, NewPipe makes its whole page of what plays, for the bar at the bottom of
     * its main screen. That keeps the main thread from starting the song, so as long as nobody sees
     * that screen (it is behind the music player) it comes once the song is heard. (Main thread.)
     */
    public static void onceHeard(@NonNull final Lifecycle screen, @NonNull final Runnable what) {
        final ExoPlayer exo = SmartPlay.player();
        if (!screen.getCurrentState().isAtLeast(Lifecycle.State.RESUMED)
                && SystemClock.elapsedRealtime() - turnAt < LONGEST_MS && (first || exo != null
                && exo.getPlayWhenReady() && exo.getPlaybackState() == Player.STATE_BUFFERING)) {
            MAIN.postDelayed(() -> onceHeard(screen, what), 100);
        } else {
            what.run();
        }
    }

    private static String nameOf(final int serviceId, final String page) {
        final String id = serviceId == ServiceList.HomeMedia.getServiceId()
                ? SmartPlay.itemIdOf(page) : null;
        return id == null ? page : id;
    }

    /** Whether the player has got to that one, and has enough of it. (Main thread.) */
    private static boolean isLoaded(@Nullable final ExoPlayer exo, @Nullable final String name) {
        final MediaItemTag now = exo == null || name == null ? null
                : MediaItemTag.from(exo.getCurrentMediaItem()).orElse(null);
        return now != null && (name.equals(nameOf(now.getServiceId(), now.getStreamUrl()))
                        || now.getMaybeStreamInfo().filter(i -> name.contains(i.getId())).isPresent())
                && (exo.getTotalBufferedDuration() >= ENOUGH_MS || exo.getDuration() > 0
                        && exo.getBufferedPosition() >= exo.getDuration() - 500);
    }

    /** Whether a song needs the connection for itself ({@link FilmLoad#pictures}). */
    static boolean goesFirst() {
        return first;
    }

    /** Whether nothing but YouTube's pictures come from there. */
    static boolean isPictures(@NonNull final String host) {
        return host.endsWith(".ytimg.com") || host.endsWith(".ggpht.com")
                || host.equals("yt3.googleusercontent.com");
    }

    /** Goes up when one begins: what is on its way for less is given up. */
    static int begun() {
        return begun;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The other songs of its album
    //////////////////////////////////////////////////////////////////////////*/

    /** Songs (NewPipe's infos of them) whose albums were asked for. Main thread only. */
    private static final Set<StreamInfo> ASKED = Collections.newSetFromMap(new WeakHashMap<>());

    /** "Up next" on a song's page, which NewPipe fills from what it looked up. (Network.) */
    @NonNull
    public static RelatedItemsInfo upNext(@NonNull final RelatedItemsInfo list) {
        if (list.getServiceId() == ServiceList.HomeMedia.getServiceId()
                && list.getRelatedItems().isEmpty()) {
            list.setRelatedItems(albumOf(list.getUrl()));
        }
        return list;
    }

    /**
     * What NewPipe's auto-queue plays after the last song of the queue comes from its album.
     *
     * @param then runs on the main thread when that is there, if it wasn't yet
     */
    public static void album(@NonNull final StreamInfo info, @NonNull final Runnable then) {
        if (info.getServiceId() != ServiceList.HomeMedia.getServiceId()
                || info.getStreamType() != StreamType.AUDIO_STREAM
                || !info.getRelatedItems().isEmpty() || !ASKED.add(info)) {
            return;
        }
        LOADS.execute(() -> {
            final List<InfoItem> songs = albumOf(info.getUrl());
            MAIN.post(() -> {
                if (!songs.isEmpty()) {
                    info.setRelatedItems(songs);
                    then.run();
                }
            });
        });
    }

    /** What comes after a song on its album, then what came before. (Network.) */
    private static List<InfoItem> albumOf(final String page) {
        while (first) {
            SystemClock.sleep(100);
        }
        try {
            return HomeStreamExtractor.album(ServiceList.HomeMedia, page);
        } catch (final Exception e) {
            Log.w(TAG, "no album: " + e);
            return new ArrayList<>();
        }
    }
}
