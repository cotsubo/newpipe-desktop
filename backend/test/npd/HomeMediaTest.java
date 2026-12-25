package npd;

import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;

import java.util.Set;

/**
 * What the Mac's player is offered of a Home Media item (HomeMedia.sources): the qualities that
 * follow the connection, the file as it is when the Mac plays it, else the picture repackaged (no
 * quality lost), then each size the server makes; and which to start with (HomeMedia.start).
 * Made-up items, no server.
 * Run: bash backend/test/run.sh
 */
public final class HomeMediaTest {
    private static int failed;
    private static int passed;

    private HomeMediaTest() {
    }

    public static void main(final String[] args) throws Exception {
        // an MP4 with H.264 and AAC: played as it is, smaller copies below it
        JsonObject o = HomeMedia.sources(video("mp4", "h264", "aac", 1920, 1080, 4_000_000_000L, 3600), Set.of(), "dev");
        check("mp4 h264/aac: automatic, the original, smaller copies", ids(o), "auto,original,h264-720,h264-480,h264-360,h264-240,h264-144");
        check("mp4 h264/aac: automatic is a list made here", first(o).getString("url").matches(
                "hm/Videos/0123456789abcdef0123456789abcdef/npd/ms1_1_36000000000_0\\.000000_1920_1080_\\d+_h264/\\{session}/film\\.m3u8"), true);
        check("mp4 h264/aac: plain file", whole(o).getString("url").contains("/stream?static=true"), true);
        check("mp4 h264/aac: sound alone is AAC from the server", o.getObject("audio").getString("mime"), "application/x-mpegurl");

        // an MKV with H.264 and DTS: the Mac can't open the file, the picture is copied as it is
        o = HomeMedia.sources(video("mkv", "h264", "dts", 1920, 800, 6_000_000_000L, 7200), Set.of("hevc"), "dev");
        check("mkv h264/dts: repackaged", ids(o), "auto,remux,h264-720,h264-480,h264-360,h264-240,h264-144");
        check("mkv h264/dts: picture copied", whole(o).getString("url").contains("VideoCodec=h264&AudioCodec=aac&")
                && whole(o).getString("url").contains("AllowVideoStreamCopy=true"), true);
        check("mkv h264/dts: named by width", whole(o).getString("label"), "1080p · original");

        // an MKV with HEVC and E-AC-3 on a Mac that plays both: copied, sound too
        o = HomeMedia.sources(video("mkv", "hevc", "eac3", 3840, 2160, 20_000_000_000L, 7200), Set.of("hevc", "eac3"), "dev");
        check("mkv hevc/eac3: repackaged", ids(o).startsWith("auto,remux,"), true);
        check("mkv hevc/eac3: HEVC and E-AC-3 kept", whole(o).getString("url").contains("VideoCodec=hevc&AudioCodec=aac,eac3&"), true);
        check("mkv hevc/eac3: pieces the Mac plays HEVC in", whole(o).getString("url").contains("SegmentContainer=mp4"), true);
        check("4K: 1080p copy offered too", ids(o), "auto,remux,h264-1080,h264-720,h264-480,h264-360,h264-240,h264-144");

        // HEVC on a Mac that can't decode it: only converted copies
        o = HomeMedia.sources(video("mkv", "hevc", "aac", 1920, 1080, 4_000_000_000L, 3600), Set.of(), "dev");
        check("hevc, no hevc here: converted only", ids(o), "auto,h264-1080,h264-720,h264-480,h264-360,h264-240,h264-144");

        // an MP4 with HEVC and AAC on a Mac that plays HEVC: as it is
        o = HomeMedia.sources(video("mov,mp4,m4a,3gp,3g2,mj2", "hevc", "aac", 1920, 1080, 3_000_000_000L, 3600), Set.of("hevc"), "dev");
        check("mp4 hevc: as it is", ids(o).startsWith("auto,original,"), true);

        // an MP4 whose sound the Mac doesn't play (DTS): repackaged
        o = HomeMedia.sources(video("mp4", "h264", "dts", 1280, 720, 1_000_000_000L, 3600), Set.of(), "dev");
        check("mp4 h264/dts: repackaged", ids(o).startsWith("auto,remux"), true);

        // a small video: no copies bigger than it
        o = HomeMedia.sources(video("mp4", "h264", "aac", 640, 360, 200_000_000L, 1800), Set.of(), "dev");
        check("360p video", ids(o), "auto,original,h264-360,h264-240");

        // the server doesn't know how long it is: one copy, cut by the server
        final JsonObject endless = video("mkv", "mpeg2video", "aac", 1920, 1080, 0, 0);
        check("length unknown", ids(HomeMedia.sources(endless, Set.of(), "dev")), "h264");
        final JsonObject both = video("mp4", "h264", "aac", 1920, 1080, 0, 0);
        both.getArray("MediaSources").getObject(0).getArray("MediaStreams").getObject(0).put("BitRate", 4_000_000);
        o = HomeMedia.sources(both, Set.of(), "dev");
        check("  and a file that could be played as it is", ids(o), "original,h264");
        check("  on a slow connection: the copy", HomeMedia.start(o, 2_500_000), "h264");
        check("  at home, or not known yet: the file", HomeMedia.start(o, 100_000_000) + " " + HomeMedia.start(o, 0), "original original");

        // songs
        o = HomeMedia.sources(song("flac", "flac"), Set.of("flac"), "dev");
        check("flac song on a Mac that plays FLAC: the file", o.getObject("audio").getString("mime"), "audio/flac");
        check("flac song: one source", ids(o), "audio");
        o = HomeMedia.sources(song("flac", "flac"), Set.of(), "dev");
        check("flac song elsewhere: AAC from the server", o.getObject("audio").getString("mime"), "application/x-mpegurl");
        o = HomeMedia.sources(song("mp3", "mp3"), Set.of(), "dev");
        check("mp3 song: AAC from the server (WebKit stops MP3 files at once)", o.getObject("audio").getString("mime"),
                "application/x-mpegurl");
        o = HomeMedia.sources(song("m4b", "aac"), Set.of(), "dev");
        check("m4b audiobook: the file", o.getObject("audio").getString("mime"), "audio/mp4");

        // where you stopped elsewhere
        final JsonObject resumed = video("mp4", "h264", "aac", 1920, 1080, 4_000_000_000L, 3600);
        resumed.put("UserData", JsonParser.object().from("{\"PlaybackPositionTicks\": 6000000000}"));
        check("resume point from the server", HomeMedia.sources(resumed, Set.of(), "dev").getLong("serverResumeMs"), 600_000L);

        // which to start with
        o = HomeMedia.sources(video("mp4", "h264", "aac", 1920, 1080, 4_000_000_000L, 3600), Set.of(), "dev");
        check("at home: the original", HomeMedia.start(o, 100_000_000), "original");
        check("not twice as fast as it needs: automatic", HomeMedia.start(o, 15_000_000), "auto");
        check("speed unknown: automatic", HomeMedia.start(o, 0), "auto");
        o = HomeMedia.sources(video("mp4", "h264", "aac", 1920, 1080, 300_000_000L, 7200), Set.of(), "dev");
        check("few bits, but a long index to load first: automatic", HomeMedia.start(o, 3_000_000), "auto");
        check("a song", HomeMedia.start(HomeMedia.sources(song("m4b", "aac"), Set.of(), "dev"), 0), "audio");

        // Home Media links
        check("item id from a link", HomeMedia.itemId("https://media.example/web/#/details?id=0123456789ABCDEF0123456789abcdef"),
                "0123456789abcdef0123456789abcdef");
        check("Home Media link", Services.idOf("https://media.example/web/#/details?id=0123456789abcdef0123456789abcdef"), Services.HOME);
        check("archive.org link", Services.idOf("https://archive.org/details/TheGoat"), Services.ARCHIVE);
        check("YouTube link", Services.idOf("https://www.youtube.com/watch?v=dQw4w9WgXcQ"), Services.YOUTUBE);

        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static JsonObject video(final String container, final String vcodec, final String acodec, final int w,
                                    final int h, final long size, final long seconds) throws Exception {
        return JsonParser.object().from("{\"Id\":\"0123456789abcdef0123456789abcdef\",\"Type\":\"Movie\","
                + "\"RunTimeTicks\":" + seconds * 10_000_000L + ",\"MediaSources\":[{\"Id\":\"ms1\",\"Container\":\""
                + container + "\",\"Size\":" + size + ",\"DefaultAudioStreamIndex\":1,\"MediaStreams\":["
                + "{\"Type\":\"Video\",\"Index\":0,\"Codec\":\"" + vcodec + "\",\"Width\":" + w + ",\"Height\":" + h + "},"
                + "{\"Type\":\"Audio\",\"Index\":1,\"Codec\":\"" + acodec + "\",\"BitRate\":640000}]}]}");
    }

    private static JsonObject song(final String container, final String codec) throws Exception {
        return JsonParser.object().from("{\"Id\":\"fedcba9876543210fedcba9876543210\",\"Type\":\"Audio\","
                + "\"RunTimeTicks\":2400000000,\"MediaSources\":[{\"Id\":\"ms2\",\"Container\":\"" + container
                + "\",\"Size\":30000000,\"MediaStreams\":[{\"Type\":\"Audio\",\"Index\":0,\"Codec\":\"" + codec
                + "\",\"BitRate\":900000}]}]}");
    }

    private static String ids(final JsonObject o) {
        final StringBuilder b = new StringBuilder();
        for (final Object x : o.getArray("sources")) {
            b.append(b.length() == 0 ? "" : ",").append(((JsonObject) x).getString("id"));
        }
        return b.toString();
    }

    private static JsonObject first(final JsonObject o) {
        return o.getArray("sources").getObject(0);
    }

    /** The original, as it is or repackaged. */
    private static JsonObject whole(final JsonObject o) {
        return o.getArray("sources").getObject(1);
    }

    private static void check(final String what, final Object got, final Object want) {
        if (String.valueOf(got).equals(String.valueOf(want))) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL " + what + ": got " + got + ", want " + want);
        }
    }
}
