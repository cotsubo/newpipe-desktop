package npd;

import org.schabi.newpipe.extractor.services.youtube.ItagItem;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.Stream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamType;

import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Spots YouTube playback sessions that may only play the first 60 seconds of a video.
 *
 * <p>Since late 2026 YouTube gives a share of the VISIONOS sessions NewPipe Extractor uses an
 * experiment (id 52227522) under which any request for media more than 60 seconds into the video
 * is answered with HTTP 403 ("plays for a minute, then stops": TeamNewPipe/NewPipe#13824). The
 * session is decided when the video is looked up, so the cure is to look it up again. Measured
 * on 2026-12-17: about 1 in 4 sessions restricted; the experiment id in the stream addresses and
 * a one-byte request 90 s in agreed in 16 of 16 sessions.</p>
 */
final class SessionCheck {
    static final String RESTRICTED_EXPERIMENT = "52227522";
    /** Sessions to try before giving up and playing what we have. */
    static final int MAX_SESSIONS = 6;

    private SessionCheck() {
    }

    /** True if this lookup's streams will stop being served about a minute in. */
    static boolean restricted(final StreamInfo info, final HttpClient client) {
        if (info.getStreamType() == StreamType.LIVE_STREAM
                || info.getStreamType() == StreamType.AUDIO_LIVE_STREAM
                || info.getDuration() > 0 && info.getDuration() < 75) {
            return false; // live, or the whole video fits in the free minute
        }
        final List<Stream> all = new ArrayList<>(info.getAudioStreams());
        all.addAll(info.getVideoOnlyStreams());
        all.addAll(info.getVideoStreams());
        for (final Stream s : all) {
            if (hasExperiment(s.getContent())) {
                return true;
            }
        }
        return probeRefused(info, client);
    }

    static boolean hasExperiment(final String url) {
        if (url == null) {
            return false;
        }
        final int q = url.indexOf('?');
        if (q < 0) {
            return false;
        }
        for (final String kv : url.substring(q + 1).split("&")) {
            if (kv.startsWith("fexp=")) {
                final String value = URLDecoder.decode(kv.substring(5), StandardCharsets.UTF_8);
                for (final String id : value.split(",")) {
                    if (id.trim().equals(RESTRICTED_EXPERIMENT)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Ask for one byte 90 seconds into the audio: a restricted session refuses it with 403. */
    private static boolean probeRefused(final StreamInfo info, final HttpClient client) {
        for (final AudioStream a : info.getAudioStreams()) {
            final ItagItem i = a.getItagItem();
            if (i == null || a.getDeliveryMethod() != DeliveryMethod.PROGRESSIVE_HTTP
                    || a.getContent() == null || i.getContentLength() <= 0 || i.getApproxDurationMs() <= 0) {
                continue;
            }
            final long durationMs = i.getApproxDurationMs();
            if (durationMs < 75_000) {
                return false;
            }
            final long atMs = Math.min(90_000, durationMs - 5_000);
            final long offset = i.getContentLength() * atMs / durationMs;
            try {
                final HttpResponse<Void> r = client.send(HttpRequest.newBuilder(URI.create(a.getContent()))
                        .timeout(Duration.ofSeconds(8))
                        .header("User-Agent", HttpDownloader.USER_AGENT)
                        .header("Range", "bytes=" + offset + "-" + offset)
                        .build(), HttpResponse.BodyHandlers.discarding());
                return r.statusCode() == 403;
            } catch (final Exception e) {
                return false; // can't tell; play it and let the proxy recover if needed
            }
        }
        return false;
    }
}
