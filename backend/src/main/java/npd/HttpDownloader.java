package npd;

import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/** The engine's network access, done the way NewPipe's own DownloaderImpl does it. */
public final class HttpDownloader extends Downloader {
    public static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0";

    // Headers java.net.http refuses to let callers set.
    private static final Set<String> RESTRICTED =
            Set.of("connection", "content-length", "expect", "host", "upgrade");

    private final HttpClient client = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(20))
            .build();

    private volatile String restrictedModeCookie;

    public HttpClient client() {
        return client;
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
        final HttpResponse<InputStream> r;
        try {
            r = client.send(b.build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted", e);
        }
        if (r.statusCode() == 429) {
            r.body().close();
            throw new ReCaptchaException("reCaptcha Challenge requested", request.url());
        }
        InputStream in = r.body();
        if ("gzip".equalsIgnoreCase(r.headers().firstValue("Content-Encoding").orElse(""))) {
            in = new GZIPInputStream(in);
        }
        final String text;
        try (InputStream s = in) {
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            s.transferTo(out);
            text = out.toString(java.nio.charset.StandardCharsets.UTF_8);
        }
        return new Response(r.statusCode(), "", r.headers().map(), text, r.uri().toString());
    }
}
