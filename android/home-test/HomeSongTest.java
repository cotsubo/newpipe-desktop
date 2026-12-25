package org.schabi.newpipe.extractor.services.home;

import com.sun.net.httpserver.HttpServer;

import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.StreamExtractor;
import org.schabi.newpipe.extractor.stream.StreamInfo;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

/**
 * What the phone is offered of a song on the family's server: the file as it is, and a converted
 * copy only when that is clearly smaller or the file may not play. Of two AAC streams NewPipe
 * plays the one with more bits per second, so a copy "at 128" would win over a song at 127.
 * And what is asked for to look it up: on the phone, the song alone.
 * Run: bash android/home-test/run.sh
 */
public final class HomeSongTest {
    private static final String ITEM = "0123456789abcdef0123456789abcdef";
    private static final String ALBUM = "{\"Items\":["
            + "{\"Id\":\"1123456789abcdef0123456789abcdef\",\"Name\":\"First\",\"Type\":\"Audio\"},"
            + "{\"Id\":\"" + ITEM + "\",\"Name\":\"A Song\",\"Type\":\"Audio\"},"
            + "{\"Id\":\"2123456789abcdef0123456789abcdef\",\"Name\":\"Third\",\"Type\":\"Audio\"}],"
            + "\"TotalRecordCount\":3}";
    private static final List<String> ASKED = Collections.synchronizedList(new ArrayList<>());
    private static volatile String answer;
    private static volatile int code = 200;
    private static int failed;
    private static int passed;

    private HomeSongTest() {
    }

    public static void main(final String[] args) throws Exception {
        NewPipe.init(new npd.HttpDownloader());
        HomeNetwork.setAccess(new HomeNetwork.Computer());
        final HttpServer http = HttpServer.create(
                new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 50);
        http.createContext("/", ex -> {
            final String path = ex.getRequestURI().getPath();
            ASKED.add(path);
            final byte[] b = (path.startsWith("/Items/") ? answer : path.equals("/Items") ? ALBUM
                    : "{\"Id\":\"f1\",\"LocalAddress\":\"\"}").getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(path.startsWith("/Items/") ? code : 200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        http.start();
        final String base = "http://127.0.0.1:" + http.getAddress().getPort();
        HomeMediaConfig.configure(base, List.of(base), "token", "user", "device", "Test", "1");
        HomeMediaConfig.setServerId("f1");

        check("AAC at 127 (saved from YouTube): as it is", offered("Audio", "m4a", "aac", 127_000), "original-127000");
        check("AAC at 129: as it is", offered("Audio", "m4a", "aac", 129_500), "original-129500");
        check("AAC at 48: as it is", offered("Audio", "m4a", "aac", 48_000), "original-48000");
        check("AAC at 256: a smaller copy too", offered("Audio", "m4a", "aac", 256_000), "original-256000 aac-128000");
        check("FLAC: a copy too", offered("Audio", "flac", "flac", 900_000), "original-900000 aac-128000");
        check("MP3 at 128: a copy too", offered("Audio", "mp3", "mp3", 128_000), "original-128000 aac-128000");
        check("unknown bits per second: a copy too", offered("Audio", "m4a", "aac", 0), "original-1 aac-128000");
        check("a file the phone can't play: a copy", offered("Audio", "wma", "wmav2", 96_000), "aac-128000");
        check("a film's sound: a copy", offered("Movie", "mp4", "aac", 127_000), "aac-128000");

        // what comes next: with the song on the Mac; on the phone once it plays
        final HomeMediaService service = new HomeMediaService(9);
        final String page = HomeLinks.Stream.INSTANCE.fromId(ITEM).getUrl();
        offered("Audio", "m4a", "aac", 127_000);
        ASKED.clear();
        check("a song and its album", names(StreamInfo.getInfo(service, page).getRelatedItems()),
                "Third First");
        check("… take two questions", ASKED.toString(), "[/Items/" + ITEM + ", /Items]");
        final List<String> found = new ArrayList<>();
        HomeStreamExtractor.songsAlone(found::add);
        ASKED.clear();
        final StreamInfo alone = StreamInfo.getInfo(service, page);
        check("a song alone", names(alone.getRelatedItems()) + alone.getErrors(), "[]");
        check("… takes one", ASKED.toString(), "[/Items/" + ITEM + "]");
        check("… and is made known", found.toString(), "[" + ITEM + "]");
        ASKED.clear();
        HomeStreamExtractor.ask(ITEM);
        check("one that was tapped", StreamInfo.getInfo(service, page).getName(), "A Song");
        check("… is asked for once", ASKED.toString(), "[/Items/" + ITEM + "]");
        StreamInfo.getInfo(service, page);
        check("… and again the next time", ASKED.size() + "", "2");
        code = 404;
        ASKED.clear();
        HomeStreamExtractor.ask(ITEM);
        String said = "";
        try {
            StreamInfo.getInfo(service, page);
        } catch (final ExtractionException e) {
            said = e.getClass().getSimpleName();
        }
        check("one that is gone: it says so", said, "HomeMediaException");
        check("… after one question, too", ASKED.toString(), "[/Items/" + ITEM + "]");
        code = 200;
        final String file = alone.getAudioStreams().get(0).getContent();
        check("where its file is, before it is looked up",
                HomeStreamExtractor.fileOf(ITEM).replaceAll("PlaySessionId=\\w+", ""),
                file.replaceAll("PlaySessionId=\\w+", ""));
        check("its album, later", names(HomeStreamExtractor.album(service, page)), "Third First");
        offered("Video", "mp4", "aac", 127_000);
        check("a lesson of a course still comes with the others",
                names(StreamInfo.getInfo(service, page).getRelatedItems()), "Third First");
        check("… and has no album", names(HomeStreamExtractor.album(service, page)), "");

        http.stop(0);
        System.out.println("Home Media songs: " + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static String offered(final String type, final String container, final String codec,
                                  final int bps) throws Exception {
        answer = "{\"Id\":\"" + ITEM + "\",\"Name\":\"A Song\",\"Type\":\"" + type + "\","
                + "\"AlbumId\":\"a1\",\"ParentId\":\"a1\","
                + "\"RunTimeTicks\":1500000000,\"MediaSources\":[{\"Id\":\"" + ITEM + "\",\"Container\":\""
                + container + "\",\"Size\":2000000,\"MediaStreams\":[{\"Type\":\"Audio\",\"Index\":0,"
                + "\"Codec\":\"" + codec + "\"" + (bps == 0 ? "" : ",\"BitRate\":" + bps) + "}]}]}";
        final HomeMediaService service = new HomeMediaService(9);
        final StreamExtractor e = service.getStreamExtractor(HomeLinks.Stream.INSTANCE.fromId(ITEM));
        e.fetchPage();
        return e.getAudioStreams().stream().map(AudioStream::getId).collect(Collectors.joining(" "));
    }

    private static String names(final List<? extends InfoItem> items) {
        return items.stream().map(InfoItem::getName).collect(Collectors.joining(" "));
    }

    private static void check(final String what, final String got, final String wanted) {
        if (wanted.equals(got)) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL " + what + ": got " + got + ", wanted " + wanted);
        }
    }
}
