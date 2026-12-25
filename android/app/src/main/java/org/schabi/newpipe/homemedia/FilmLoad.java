package org.schabi.newpipe.homemedia;

import android.net.Uri;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.ParserException;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.upstream.BaseDataSource;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.DefaultLoadErrorHandlingPolicy;
import com.google.android.exoplayer2.upstream.HttpDataSource;

import org.schabi.newpipe.extractor.services.home.HomeFilm;
import org.schabi.newpipe.extractor.services.home.HomeFilms;
import org.schabi.newpipe.extractor.services.home.HomeMediaConfig;
import org.schabi.newpipe.extractor.services.home.HomePictures;
import org.schabi.newpipe.extractor.services.home.HomeSound;
import org.schabi.newpipe.extractor.services.home.HomeSpeed;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.Call;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.BufferedSource;
import okio.Okio;

/**
 * Home Media's films in "Auto" ({@link FilmPlay}) on their way from the server to ExoPlayer. The
 * lists of a film's sizes and pieces are made here ({@link HomeFilm}); the pieces come from
 * wherever the server is at the moment. How fast it sends is measured on them, and on everything
 * else that comes from it ({@link #meter}).
 *
 * <p>ExoPlayer gets each piece whole. As long as it has nothing of a piece, the piece can be left
 * for a smaller one ({@link FilmTrack}); once it has read the beginning, it can't.</p>
 */
public final class FilmLoad {
    private static final AtomicInteger NETWORK = new AtomicInteger();   // goes up when it changes
    private static final AtomicInteger PENDING = new AtomicInteger();   // asked for, no answer yet
    /** Films' pieces and tests on their way, and songs. */
    static final Set<Call> CALLS = ConcurrentHashMap.newKeySet();
    private static final ExecutorService LOADS = Executors.newCachedThreadPool(r -> {
        final Thread t = new Thread(r, "home-film");
        t.setDaemon(true);
        return t;
    });

    static final HomeSpeed SPEED = new HomeSpeed();
    static final HomeFilms FILMS = new HomeFilms(SPEED, new Server());
    private static final HomePictures PICTURES = new HomePictures();
    private static final HomeSound SOUND = new HomeSound();

    static {
        HomePictures.over(SPEED);
    }

    @Nullable
    private static OkHttpClient client;
    private static volatile String address = "";
    /** What goes wrong with films whose last piece didn't come, by their sessions. */
    private static final Map<String, Trouble> TROUBLE = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<String, Trouble> eldest) {
            return size() > 8;
        }
    };

    private static final class Trouble {
        private final long since = SystemClock.elapsedRealtime();
        private int refusals;                // how often the server answered, and had no piece
    }

    private FilmLoad() {
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The server
    //////////////////////////////////////////////////////////////////////////*/

    private static synchronized OkHttpClient client() {
        if (client == null) {
            client = HomeHttpDataSource.client().newBuilder()
                    .readTimeout(15, TimeUnit.SECONDS).build();
        }
        return client;
    }

    private static final class Server implements HomeFilms.Server {
        @Override
        public HomeFilms.Answer get(final String path) throws Exception {
            final String base = HomeMediaConfig.address();
            address = base;
            FILMS.goesTo(base + "#" + NETWORK.get());
            final Call call = client().newCall(new Request.Builder()
                    .url(base + path + "&ApiKey=" + HomeMediaConfig.token())
                    .header("User-Agent", HomeMedia.USER_AGENT)
                    .header("Accept-Encoding", "identity")
                    .tag(HomeFilms.class, FILMS)
                    .build());
            CALLS.add(call);
            try {
                return new Answer(call, call.execute());
            } catch (final IOException e) {
                CALLS.remove(call);
                if (!call.isCanceled()) {
                    HomeMediaConfig.lost();          // looks for the server at the next try
                }
                throw e;
            }
        }

        @Override
        public void over(final String conversion) {
            HomeMediaConfig.stopConversion(conversion);
        }

        @Override
        public boolean busy() {
            return PENDING.get() > 0;
        }
    }

    private static final class Answer implements HomeFilms.Answer {
        private final Call call;
        private final Response response;

        Answer(final Call call, final Response response) {
            this.call = call;
            this.response = response;
        }

        @Override
        public int status() {
            return response.code();
        }

        @Override
        public long length() {
            return response.body().contentLength();
        }

        @Override
        public InputStream body() {
            return response.body().byteStream();
        }

        @Override
        public void cancel() {
            call.cancel();
        }

        @Override
        public void close() {
            CALLS.remove(call);
            response.close();
        }
    }

    /**
     * The phone went over to another network: what is on its way over the old one won't come, and
     * is asked for again at once. How fast the old one was says nothing about this one.
     */
    static void moved() {
        final int now = NETWORK.incrementAndGet();
        final OkHttpClient c;
        synchronized (FilmLoad.class) {
            c = client;
        }
        if (c != null) {
            c.connectionPool().evictAll();
        }
        if (!address.isEmpty()) {
            FILMS.goesTo(address + "#" + now);
        } else if (SPEED.known()) {
            SPEED.forget();                  // (else it is last time's: better than nothing)
        }
        for (final Call call : CALLS) {
            call.cancel();
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // How fast it sends (NewPipe's own HTTP client: DownloaderImpl)
    //////////////////////////////////////////////////////////////////////////*/

    /** Measures what NewPipe loads from the home media server: lists, pictures, whole files. */
    public static Interceptor meter() {
        return chain -> {
            final Request request = chain.request();
            if (request.tag(HomeFilms.class) != null             // (measured already)
                    || !HomeMediaConfig.isSignedIn()
                    || !HomeMediaConfig.isOurs(request.url().toString())) {
                return chain.proceed(request);
            }
            final Response response;
            PENDING.incrementAndGet();
            try {
                response = chain.proceed(request);
            } finally {
                PENDING.decrementAndGet();
            }
            return response.newBuilder().body(new Metered(response.body())).build();
        };
    }

    /**
     * A film goes before the pictures on the server's pages ({@link HomeFilms#goesFirst}), and a
     * song before those and YouTube's ({@link SongPlay#goesFirst}): they wait, and those that are
     * on their way when it begins are given up, and asked for again. Over a slow connection the
     * server's come one after the other ({@link HomePictures}).
     */
    public static Interceptor pictures() {
        return chain -> {
            final Request request = chain.request();
            final boolean ours = request.url().encodedPath().contains("/Images/")
                    && HomeMediaConfig.isOurs(request.url().toString());
            if (!ours && !SongPlay.isPictures(request.url().host())) {
                return chain.proceed(request);
            }
            while (true) {
                HomePictures.Turn turn = null;
                while (!chain.call().isCanceled() && (SongPlay.goesFirst() || ours
                        && (FILMS.goesFirst() || (turn = PICTURES.turn()) == null))) {
                    SystemClock.sleep(50);
                }
                final int begun = FILMS.begun() + SongPlay.begun();
                try (Response response = chain.proceed(request)) {
                    final Buffer picture = new Buffer();
                    if (turn != null) {
                        turn.weighs(response.body().contentLength());
                    }
                    long n = 0;
                    while (n >= 0 && begun == FILMS.begun() + SongPlay.begun()) {
                        n = response.body().source().read(picture, 8192);
                        if (n > 0 && turn != null) {
                            turn.came(n);
                        }
                    }
                    if (n < 0) {
                        return response.newBuilder().body(ResponseBody.create(
                                picture.readByteArray(), response.body().contentType())).build();
                    }
                } finally {
                    if (turn != null) {
                        turn.done();
                    }
                }
            }
        };
    }

    private static final class Metered extends ResponseBody {
        private final ResponseBody body;
        @Nullable
        private BufferedSource source;

        Metered(final ResponseBody body) {
            this.body = body;
        }

        @Nullable
        @Override
        public MediaType contentType() {
            return body.contentType();
        }

        @Override
        public long contentLength() {
            return body.contentLength();
        }

        @NonNull
        @Override
        public synchronized BufferedSource source() {
            if (source == null) {
                source = Okio.buffer(Okio.source(FILMS.measure(body.byteStream())));
            }
            return source;
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // A film's lists and pieces, for ExoPlayer
    //////////////////////////////////////////////////////////////////////////*/

    static final class Source extends BaseDataSource {
        @Nullable
        private Uri uri;
        private byte[] bytes = new byte[0];
        private int at;
        private int end;
        private boolean opened;

        Source() {
            // Not the network, as far as ExoPlayer is concerned: what it could measure here is
            // how fast this phone's memory is.
            super(false);
        }

        @Override
        public long open(@NonNull final DataSpec spec) throws IOException {
            uri = spec.uri;
            transferInitializing(spec);
            final HomeFilm.Asked asked = HomeFilm.asked(spec.uri.toString());
            if (asked == null) {
                throw new HttpDataSource.HttpDataSourceException("No film's address", spec,
                        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
                        HttpDataSource.HttpDataSourceException.TYPE_OPEN);
            }
            final String list = asked.list();
            bytes = list != null ? list.getBytes(StandardCharsets.UTF_8) : whole(asked, spec);
            at = (int) Math.min(spec.position, bytes.length);
            end = spec.length == C.LENGTH_UNSET ? bytes.length
                    : (int) Math.min(spec.position + spec.length, bytes.length);
            opened = true;
            transferStarted(spec);
            return end - at;
        }

        @Override
        public int read(@NonNull final byte[] buffer, final int offset, final int length) {
            if (length == 0) {
                return 0;
            }
            final int n = Math.min(length, end - at);
            if (n <= 0) {
                return C.RESULT_END_OF_INPUT;
            }
            System.arraycopy(bytes, at, buffer, offset, n);
            at += n;
            bytesTransferred(n);
            return n;
        }

        @Nullable
        @Override
        public Uri getUri() {
            return uri;
        }

        @Override
        public void close() {
            bytes = new byte[0];
            at = 0;
            end = 0;
            if (opened) {
                opened = false;
                transferEnded();
            }
        }
    }

    /** A piece, all of it. (ExoPlayer interrupts this thread when it doesn't want it any more.) */
    private static byte[] whole(final HomeFilm.Asked asked, final DataSpec spec)
            throws IOException {
        final Load load = new Load(asked);
        final Future<byte[]> coming = LOADS.submit(load);
        try {
            final byte[] all = coming.get();
            SOUND.join(asked.session, asked.piece, all);
            synchronized (TROUBLE) {
                TROUBLE.remove(asked.session);
            }
            return all;
        } catch (final InterruptedException e) {
            load.cancel();
            throw new InterruptedIOException("not wanted any more");
        } catch (final ExecutionException e) {
            final Throwable why = e.getCause();
            final boolean refused = why instanceof Refused && !((Refused) why).isAway();
            synchronized (TROUBLE) {
                Trouble t = TROUBLE.get(asked.session);
                if (t == null) {
                    t = new Trouble();
                    TROUBLE.put(asked.session, t);
                }
                t.refusals += refused ? 1 : 0;
            }
            if (refused) {
                throw new HttpDataSource.InvalidResponseCodeException(((Refused) why).status,
                        null, null, Map.of(), spec, new byte[0]);
            }
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                    new IOException(why), spec, HttpDataSource.HttpDataSourceException.TYPE_OPEN);
        }
    }

    private static final class Refused extends IOException {
        private final int status;

        Refused(final int status) {
            super("The home media server answered " + status);
            this.status = status;
        }

        /** Whether it only starts, or what stands before it finds no server: that passes. */
        boolean isAway() {
            return status >= 502 && status <= 504;
        }
    }

    /** One piece on its way. */
    private static final class Load implements Callable<byte[]> {
        private final HomeFilm.Asked asked;
        private volatile boolean cancelled;

        Load(final HomeFilm.Asked asked) {
            this.asked = asked;
        }

        @Override
        public byte[] call() throws Exception {
            try (HomeFilms.Piece piece = FILMS.piece(asked, HomeMediaConfig.deviceId())) {
                final int status = piece.answer().status();
                if (status != 200) {
                    throw new Refused(status);
                }
                try {
                    return read(piece.body(), piece.answer().length());
                } catch (final IOException e) {
                    if (!cancelled && !piece.isCancelled()) {
                        HomeMediaConfig.lost();      // it broke off: maybe the way there is gone
                    }
                    throw e;
                }
            }
        }

        private byte[] read(final InputStream in, final long length) throws IOException {
            byte[] all = new byte[length > 0 ? (int) length : 512 * 1024];
            int got = 0;
            while (length <= 0 || got < length) {
                if (cancelled) {
                    throw new InterruptedIOException("cancelled");
                }
                if (got == all.length) {
                    all = Arrays.copyOf(all, got * 2);
                }
                final int n = in.read(all, got, all.length - got);
                if (n < 0) {
                    break;
                }
                got += n;
            }
            if (got == 0 || got < length) {
                throw new EOFException("The piece broke off after " + got + " of " + length);
            }
            return got == all.length ? all : Arrays.copyOf(all, got);
        }

        void cancel() {
            cancelled = true;
            final HomeFilms.Showing showing = FILMS.showing(asked.session);
            if (showing != null) {
                showing.cancel(asked.piece);
            }
        }
    }

    /** How often in a row the server had no piece of this film. */
    static int refused(final HomeFilm.Asked film) {
        synchronized (TROUBLE) {
            final Trouble t = TROUBLE.get(film.session);
            return t == null ? 0 : t.refusals;
        }
    }

    /** The server's name for what it converts for this film now. */
    static String conversionOf(final HomeFilm.Asked film) {
        final String now = FILMS.conversion(film.session);
        return now != null ? now : HomeFilm.Asked.playSession(film.session, 0, 0);
    }

    /** For how many milliseconds no piece of this film came, asked for again and again. */
    static long failing(final HomeFilm.Asked film) {
        synchronized (TROUBLE) {
            final Trouble t = TROUBLE.get(film.session);
            return t == null ? 0 : SystemClock.elapsedRealtime() - t.since;
        }
    }

    /**
     * A film waits for its server: a connection that is gone for a while, or a phone that goes
     * from one network to the next, is no reason to give it up. There may be minutes of it to
     * play until then. Once it stands still, it waits for ten more; a server that answers, and
     * has no piece, isn't asked for that long.
     */
    static final class Patience extends DefaultLoadErrorHandlingPolicy {
        private static final int TRIES = 10;
        private static final double REFUSED_SEC = 15;
        private static final double GONE_SEC = 600;
        @Nullable
        @Override
        public FallbackSelection getFallbackSelectionFor(@NonNull final FallbackOptions options,
                                                         @NonNull final LoadErrorInfo info) {
            return null;                    // which size to load is decided in FilmTrack
        }

        @Override
        public long getRetryDelayMsFor(@NonNull final LoadErrorInfo info) {
            final boolean over = info.exception instanceof ParserException ? info.errorCount > 3
                    : info.errorCount > TRIES && FilmPlay.waited() > (info.exception
                            instanceof HttpDataSource.InvalidResponseCodeException
                            ? REFUSED_SEC : GONE_SEC);
            return over ? C.TIME_UNSET : Math.min(300L * info.errorCount, 3000);
        }

        @Override
        public int getMinimumLoadableRetryCount(final int dataType) {
            return Integer.MAX_VALUE;       // until then, the player doesn't hear of it
        }
    }
}
