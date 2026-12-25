package org.schabi.newpipe.homemedia;

import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.upstream.BaseDataSource;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DataSourceException;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.HttpDataSource;

import org.schabi.newpipe.DownloaderImpl;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.services.home.HomeMediaConfig;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Reads Home Media's video and sound from wherever the server is now. A film's addresses are made
 * when it is opened; if the way to the server changes while it plays (the internet goes out, or
 * you leave the house), the next piece comes over the new way and the film goes on. To the player
 * the address stays the one it asked for.
 */
final class HomeHttpDataSource extends BaseDataSource {
    @Nullable
    private static OkHttpClient client;

    private final String userAgent;
    @Nullable
    private DataSpec spec;
    @Nullable
    private Response response;
    @Nullable
    private InputStream in;
    private long left;
    private boolean opened;

    private HomeHttpDataSource(final String userAgent) {
        super(true);
        this.userAgent = userAgent;
    }

    static DataSource.Factory factory(final String userAgent) {
        return () -> new HomeHttpDataSource(userAgent);
    }

    /**
     * NewPipe's own client, so its sockets too go over the Wi-Fi when they should (LanRoute), and
     * what comes is measured ({@link FilmLoad#meter}).
     */
    static synchronized OkHttpClient client() {
        if (client == null) {
            client = DownloaderImpl.getInstance().getClient().newBuilder()
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(30, TimeUnit.SECONDS).build();
        }
        return client;
    }

    /** The size of the file at one of the server's addresses, or -1. */
    static long length(final String url, final String userAgent) throws IOException {
        try (Response r = ask(client(), url, userAgent, null, true, call -> { })) {
            final String size = r.header("Content-Length");
            return r.code() != 200 || size == null ? C.LENGTH_UNSET : Long.parseLong(size);
        } catch (final NumberFormatException e) {
            return C.LENGTH_UNSET;
        }
    }

    /**
     * Asks the server where it is now, and once more elsewhere when it is no longer there.
     *
     * @param asks gets each call before it is made, to give it up
     */
    static Response ask(final OkHttpClient with, final String url, final String userAgent,
                        @Nullable final String range, final boolean head,
                        final Consumer<Call> asks) throws IOException {
        for (int attempt = 0; ; attempt++) {
            final String now;
            try {
                now = HomeMediaConfig.current(url);
            } catch (final ExtractionException e) {
                throw new IOException(e.getMessage(), e);
            }
            final Request.Builder b = new Request.Builder().url(now)
                    .header("User-Agent", userAgent)
                    .header("Accept-Encoding", "identity");
            if (range != null) {
                b.header("Range", range);
            }
            if (head) {
                b.head();
            }
            final Call call = with.newCall(b.build());
            asks.accept(call);
            try {
                return call.execute();
            } catch (final IOException e) {
                if (attempt > 0 || call.isCanceled() || Thread.currentThread().isInterrupted()) {
                    throw e;                  // (or the player moved on)
                }
                HomeMediaConfig.lost();       // it isn't there, or takes too long
            }
        }
    }

    @Override
    public long open(@NonNull final DataSpec dataSpec)
            throws HttpDataSource.HttpDataSourceException {
        spec = dataSpec;
        transferInitializing(dataSpec);
        final long from = dataSpec.position;
        String range = null;
        if (from != 0 || dataSpec.length != C.LENGTH_UNSET) {
            range = "bytes=" + from + "-" + (dataSpec.length == C.LENGTH_UNSET ? ""
                    : from + dataSpec.length - 1);
        }
        try {
            final Response r = ask(client(), dataSpec.uri.toString(), userAgent, range, false,
                    call -> { });
            response = r;
            if (r.code() == 416) {
                if (!("bytes */" + from).equals(r.header("Content-Range"))) {
                    throw new DataSourceException(
                            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE);
                }
                left = 0;                            // asked from exactly the end: nothing more
                opened = true;
                transferStarted(dataSpec);
                return dataSpec.length == C.LENGTH_UNSET ? 0 : dataSpec.length;
            }
            if (!r.isSuccessful()) {
                throw new HttpDataSource.InvalidResponseCodeException(r.code(), r.message(),
                        null, r.headers().toMultimap(), dataSpec, new byte[0]);
            }
            in = r.body().byteStream();
            long size = r.body().contentLength();
            if (r.code() == 200 && from > 0) {       // it sent the file from the beginning
                skip(from);
                size = size < 0 ? size : size - from;
            }
            left = dataSpec.length != C.LENGTH_UNSET ? dataSpec.length
                    : size >= 0 ? size : C.LENGTH_UNSET;
        } catch (final HttpDataSource.HttpDataSourceException e) {
            shut();
            throw e;
        } catch (final IOException e) {
            shut();
            throw HttpDataSource.HttpDataSourceException.createForIOException(e, dataSpec,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN);
        }
        opened = true;
        transferStarted(dataSpec);
        return left;
    }

    private void skip(final long bytes) throws IOException {
        final byte[] buf = new byte[64 * 1024];
        long todo = bytes;
        while (todo > 0) {
            final int n = in.read(buf, 0, (int) Math.min(buf.length, todo));
            if (n < 0) {
                throw new DataSourceException(
                        PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE);
            }
            todo -= n;
        }
    }

    @Override
    public int read(@NonNull final byte[] buffer, final int offset, final int length)
            throws HttpDataSource.HttpDataSourceException {
        if (length == 0) {
            return 0;
        }
        if (left == 0) {
            return C.RESULT_END_OF_INPUT;
        }
        final int n;
        try {
            n = in.read(buffer, offset, left == C.LENGTH_UNSET ? length
                    : (int) Math.min(left, length));
        } catch (final IOException e) {
            if (!(e instanceof InterruptedIOException)) {
                HomeMediaConfig.lost();       // broke off: the player asks again, from here
            }
            throw HttpDataSource.HttpDataSourceException.createForIOException(e, spec,
                    HttpDataSource.HttpDataSourceException.TYPE_READ);
        }
        if (n < 0) {
            return C.RESULT_END_OF_INPUT;
        }
        if (left != C.LENGTH_UNSET) {
            left -= n;
        }
        bytesTransferred(n);
        return n;
    }

    /** The address asked for, not where it was read: segments are found by it (SmartPlay). */
    @Nullable
    @Override
    public Uri getUri() {
        return spec == null || response == null ? null : spec.uri;
    }

    @NonNull
    @Override
    public Map<String, List<String>> getResponseHeaders() {
        return response == null ? Map.of() : response.headers().toMultimap();
    }

    @Override
    public void close() {
        shut();
        if (opened) {
            opened = false;
            transferEnded();
        }
    }

    private void shut() {
        if (response != null) {
            response.close();
        }
        response = null;
        in = null;
    }
}
