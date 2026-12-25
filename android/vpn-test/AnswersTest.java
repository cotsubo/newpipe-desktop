import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException;
import org.schabi.newpipe.extractor.exceptions.ParsingException;
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException;
import org.schabi.newpipe.extractor.stream.StreamInfo;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the phone's extractor makes of YouTube's answers to an address that it refuses
 * (android/extractor/refused-addresses.patch), with a made-up YouTube that answers as the real one
 * answered GitHub's machines on 2026-12-25. Run: answers.sh
 */
public final class AnswersTest {
    private static final String ME_AT_THE_ZOO = "jNQXAC9IVRw";
    private static final String BOT = says("LOGIN_REQUIRED", "Sign in to confirm that you're not a bot");
    private static final String NOT_AVAILABLE = says("UNPLAYABLE", "This content isn't available.");
    private static final String LATER = says("UNPLAYABLE", "This content isn\u2019t available, try again later.");
    private static final String GONE = says("ERROR", "This video is unavailable");
    private static final String SORRY = "<html><head><meta http-equiv=\"content-type\" content=\"text/html; charset=utf-8\"/>"
            + "<title>Sorry...</title></head><body><h1>We're sorry...</h1><p>... but your computer or network may be sending"
            + " automated queries. To protect our users, we can't process your request right now.</p></body></html>";

    /** The videos asked for, in order. */
    private static final List<String> ASKED = new ArrayList<>();
    /** What its player answers of a video. */
    private static Function<String, Object> player;
    private static int checks;
    private static int failed;

    /** An answer that isn't a 200 with JSON; IOException: none. */
    private record Page(int status, String html) {
    }

    private static String says(final String status, final String reason) {
        return "{\"responseContext\":{},\"playabilityStatus\":{\"status\":\"" + status + "\",\"reason\":\"" + reason + "\"}}";
    }

    private static String video(final String id) {
        return "{\"responseContext\":{},\"playabilityStatus\":{\"status\":\"OK\"},\"streamingData\":{\"adaptiveFormats\":["
                + "{\"itag\":140,\"url\":\"https://rr1---sn-a.googlevideo.com/videoplayback?id=" + id + "&itag=140\","
                + "\"mimeType\":\"audio/mp4; codecs=\\\"mp4a.40.2\\\"\",\"bitrate\":130000,\"initRange\":{\"start\":\"0\",\"end\":\"631\"},"
                + "\"indexRange\":{\"start\":\"632\",\"end\":\"900\"},\"contentLength\":\"100000\",\"approxDurationMs\":\"60000\","
                + "\"quality\":\"tiny\",\"averageBitrate\":129000,\"audioSampleRate\":\"44100\",\"audioChannels\":2}]},"
                + "\"videoDetails\":{\"videoId\":\"" + id + "\",\"title\":\"A video\",\"lengthSeconds\":\"60\","
                + "\"channelId\":\"UCaaaaaaaaaaaaaaaaaaaaaa\",\"shortDescription\":\"\",\"thumbnail\":{\"thumbnails\":[]},"
                + "\"viewCount\":\"1\",\"author\":\"Somebody\",\"isLiveContent\":false}}";
    }

    private static final class YouTube extends Downloader {
        @Override
        public Response execute(final Request request) throws IOException {
            Object answer = "{\"responseContext\":{\"visitorData\":\"Cgtmb3ItYS10ZXN0\"},\"contents\":{}}";
            if (request.url().startsWith("https://youtubei.googleapis.com/youtubei/v1/player")) {
                final Matcher id = Pattern.compile("[?&]id=([\\w-]{11})").matcher(request.url());
                id.find();
                ASKED.add(id.group(1));
                answer = player.apply(id.group(1));
            } else if (request.url().endsWith("/sw.js_data")) {
                answer = ")]}'[[null,null,[[[null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,"
                        + "\"2.20261201.01.00\"]]]]]";
            }
            if (answer instanceof IOException e) {
                throw e;
            }
            final boolean page = answer instanceof Page;
            return new Response(page ? ((Page) answer).status : 200, "", Map.of("content-type",
                    List.of(page ? "text/html; charset=UTF-8" : "application/json; charset=UTF-8")),
                    page ? ((Page) answer).html : (String) answer, request.url());
        }
    }

    /** Looks a video up: how that ends, and what YouTube was asked for. */
    private static void check(final String what, final Function<String, Object> youTube, final Object end, final String... asked) {
        player = youTube;
        ASKED.clear();
        String got;
        try {
            got = "plays: " + StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=a-video-abc").getName();
        } catch (final Exception e) {
            got = end instanceof Class ? e.getClass().getName() : e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        final String wanted = end instanceof Class ? ((Class<?>) end).getName() : (String) end;
        checks++;
        if (!wanted.equals(got) || !ASKED.equals(List.of(asked))) {
            failed++;
            System.out.println("FAIL  " + what + ": " + got + " after asking for " + ASKED + ", not " + wanted + " after " + List.of(asked));
        }
    }

    public static void main(final String[] args) {
        NewPipe.init(new YouTube());
        final String one = "a-video-abc";
        final Class<?> refused = SignInConfirmNotBotException.class;
        check("it plays", AnswersTest::video, "plays: A video", one);
        check("the usual refusal", id -> BOT, refused, one);
        check("Google's page", id -> new Page(403, SORRY), refused, one);
        check("no video is available", id -> NOT_AVAILABLE, refused, one, ME_AT_THE_ZOO);
        check("no video is available, try again later", id -> LATER, refused, one, ME_AT_THE_ZOO);
        check("not available, and the other one is refused as usual", id -> id.equals(one) ? NOT_AVAILABLE : BOT, refused,
                one, ME_AT_THE_ZOO);
        check("not available, and the other one gets the page", id -> id.equals(one) ? NOT_AVAILABLE : new Page(403, SORRY),
                refused, one, ME_AT_THE_ZOO);
        check("only this video isn't available", id -> id.equals(one) ? NOT_AVAILABLE : video(id),
                "ContentNotAvailableException: Got error UNPLAYABLE: \"This content isn't available.\"", one, ME_AT_THE_ZOO);
        check("not available, then the line goes down", id -> id.equals(one) ? NOT_AVAILABLE : new IOException("down"),
                IOException.class, one, ME_AT_THE_ZOO);
        check("a video that is gone", id -> GONE, "ContentNotAvailableException: Got error ERROR: \"This video is unavailable\"", one);
        check("a private one", id -> "{\"playabilityStatus\":{\"status\":\"LOGIN_REQUIRED\",\"messages\":[\"This is a private video.\"],"
                + "\"reason\":\"Please sign in\"}}", "PrivateContentException: This video is private", one);
        // YouTube's own trouble isn't a refusal
        check("a page with an error of theirs", id -> new Page(500, SORRY.replace("Sorry", "Error 500")), ParsingException.class, one);
        check("nothing there", id -> new Page(404, SORRY), ContentNotAvailableException.class, one);
        System.out.println("YouTube's answers on the phone: " + (checks - failed) + " of " + checks + " checks passed");
        System.exit(failed == 0 ? 0 : 1);
    }
}
