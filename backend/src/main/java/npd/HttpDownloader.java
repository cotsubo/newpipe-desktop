package npd;

import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * The engine's network access, done the way NewPipe's own DownloaderImpl does it. Everything the
 * engine asks of the internet goes through {@link #send}, which knows the way out (Route).
 */
public final class HttpDownloader extends Downloader {
    public static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0";

    // Headers java.net.http refuses to let callers set.
    private static final Set<String> RESTRICTED =
            Set.of("connection", "content-length", "expect", "host", "upgrade");

    private static final int ATTEMPTS = 3;
    private static final int REDIRECTS = 5;        // as many as Java's client follows

    private final Route route;

    private volatile String restrictedModeCookie;

    /** Sends everything as the system does. */
    public HttpDownloader() {
        this(new Route(null));
    }

    HttpDownloader(final Route route) {
        this.route = route;
    }

    Route route() {
        return route;
    }

    /**
     * Sends a request, YouTube's the way YouTube's go now. No second tries, but for one: when the
     * way past a VPN turns out to be closed, it goes as everything else does.
     */
    <T> HttpResponse<T> send(final HttpRequest req, final HttpResponse.BodyHandler<T> answer)
            throws IOException, InterruptedException {
        final Route.Way way = route.way(req.uri());
        try {
            return send(way, req, answer, REDIRECTS);
        } catch (final IOException e) {
            if (!route.closed(way)) {
                throw e;
            }
            return send(route.way(req.uri()), req, answer, REDIRECTS);
        }
    }

    /** Past a VPN goes only what is YouTube's: where YouTube sends a request on to, too. */
    private <T> HttpResponse<T> send(final Route.Way way, final HttpRequest req, final HttpResponse.BodyHandler<T> answer,
                                     final int redirects) throws IOException, InterruptedException {
        final boolean follow = way.own() && redirects > 0;     // (else Java's client does)
        final HttpResponse<T> r = route.client(way).send(req, info ->
                follow && next(req.uri(), info.statusCode(), info.headers()) != null
                        ? HttpResponse.BodySubscribers.replacing(null) : answer.apply(info));
        final URI next = follow ? next(req.uri(), r.statusCode(), r.headers()) : null;
        if (next == null) {
            return r;
        }
        final HttpRequest.Builder b = HttpRequest.newBuilder(req, (name, value) -> true).uri(next);
        if (r.statusCode() == 303 && !req.method().equals("HEAD") || r.statusCode() < 303 && req.method().equals("POST")) {
            b.GET();
        }
        return send(Route.isYouTube(next) ? way : Route.SYSTEM, b.build(), answer, redirects - 1);
    }

    /** Where an answer sends a request on to, null: nowhere (or somewhere that isn't followed). */
    private static URI next(final URI from, final int status, final HttpHeaders headers) {
        final String to = status >= 301 && status <= 303 || status == 307 || status == 308
                ? headers.firstValue("location").orElse(null) : null;
        try {
            final URI next = to == null ? null : from.resolve(to);
            return next != null && next.getHost() != null && "https".equals(next.getScheme()) ? next : null;
        } catch (final IllegalArgumentException e) {
            return null;
        }
    }

    public void setRestrictedMode(final boolean on) {
        restrictedModeCookie = on ? "PREF=f2=8000000" : null;
    }

    @Override
    public Response execute(final Request request) throws IOException, ReCaptchaException {
        final byte[] body = request.dataToSend();
        final HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(request.url()))
                .timeout(Duration.ofSeconds(30))
                .method(request.httpMethod(), body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofByteArray(body));
        b.setHeader("User-Agent", USER_AGENT);
        b.setHeader("Accept-Encoding", "gzip");
        if (restrictedModeCookie != null && request.url().contains("youtube.com")) {
            b.setHeader("Cookie", restrictedModeCookie);
        }
        for (final Map.Entry<String, List<String>> h : request.headers().entrySet()) {
            if (RESTRICTED.contains(h.getKey().toLowerCase())) {
                continue;
            }
            boolean first = true;
            for (final String v : h.getValue()) {
                if (first) {
                    b.setHeader(h.getKey(), v);
                    first = false;
                } else {
                    b.header(h.getKey(), v);
                }
            }
        }
        // A dropped or stale connection (common on VPNs) fails at once with "connection reset"
        // or never answers; try again like NewPipe's own HTTP client does.
        final HttpRequest req = b.build();
        Route.Way way = route.way(req.uri());
        boolean otherWay = false;
        for (int attempt = 1; ; attempt++) {
            try {
                return once(way, req, request);
            } catch (final ReCaptchaException e) {
                // too much from this address: a VPN's many people. (A video's lookup starts over
                // the other way as a whole: see Server.lookUp.)
                if (route.inLookup() || !Route.isYouTube(req.uri())) {
                    throw e;
                }
                if (otherWay) {
                    route.bothRefused();
                    throw e;
                }
                final Route.Way other = route.other(way);
                if (other == null) {
                    throw e;
                }
                otherWay = true;
                way = other;
            } catch (final IOException e) {
                // (a lookup starts over as a whole, as after a refusal)
                if (attempt >= ATTEMPTS || (route.closed(way) ? route.inLookup() : !Net.retryable(e))) {
                    throw e;
                }
                Net.pause(attempt);
                way = route.way(req.uri());
            }
        }
    }

    private Response once(final Route.Way way, final HttpRequest req, final Request request)
            throws IOException, ReCaptchaException {
        final HttpResponse<InputStream> r;
        try {
            r = send(way, req, HttpResponse.BodyHandlers.ofInputStream(), REDIRECTS);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted", e);
        }
        if (r.statusCode() == 429 || Route.sorry(req.uri(), r.statusCode(), r.headers())) {
            r.body().close();
            throw new ReCaptchaException("reCaptcha Challenge requested", request.url());
        }
        final ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try (InputStream s = r.body()) {
            Net.copy(s, raw);
        }
        InputStream in = new java.io.ByteArrayInputStream(raw.toByteArray());
        if ("gzip".equalsIgnoreCase(r.headers().firstValue("Content-Encoding").orElse(""))) {
            in = new GZIPInputStream(in);
        }
        final String text;
        try (InputStream s = in) {
            text = new String(s.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        return new Response(r.statusCode(), "", r.headers().map(), text, r.uri().toString());
    }
}
