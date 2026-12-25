package org.schabi.newpipe.extractor.services.home;

import com.sun.net.httpserver.HttpServer;

import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.ListExtractor.InfoItemsPage;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.playlist.PlaylistInfo;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Lists longer than the 100 items the family's server is asked for at a time, read to their end
 * the way both apps do it: every page after the first from a new extractor, which has read
 * nothing itself. And the sizes of their pictures. Run: bash android/home-test/run.sh
 */
public final class HomeListTest {
    private static final String PLAYLIST = "a".repeat(32);
    private static final String COURSE = "b".repeat(32);
    private static final String UNOPENED = "c".repeat(32);
    private static final Pattern START = Pattern.compile("[?&]StartIndex=(\\d+)");
    private static final Pattern LIMIT = Pattern.compile("[?&]Limit=(\\d+)");
    private static final List<String> ASKED = Collections.synchronizedList(new ArrayList<>());
    private static int failed;
    private static int passed;

    private HomeListTest() {
    }

    public static void main(final String[] args) {
        try {
            run();
        } catch (final Exception e) {
            failed++;                 // (and an end: the made-up server would go on for good)
            e.printStackTrace(System.out);
        }
        System.out.println("Home Media lists: " + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void run() throws Exception {
        NewPipe.init(new npd.HttpDownloader());
        HomeNetwork.setAccess(new HomeNetwork.Computer());
        final HttpServer http = HttpServer.create(
                new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 50);
        http.createContext("/", ex -> {
            final byte[] b = answer(ex.getRequestURI().getPath(),
                    "?" + ex.getRequestURI().getQuery()).getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        http.start();
        final String base = "http://127.0.0.1:" + http.getAddress().getPort();
        HomeMediaConfig.configure(base, List.of(base), "token", "user", "device", "Test", "1");
        HomeMediaConfig.setServerId("f1");
        final HomeMediaService service = new HomeMediaService(9);

        final List<StreamInfoItem> songs = all(service, PLAYLIST);
        check("a playlist of 250 songs", songs.size(), 250);
        check("... in its order", names(songs), names(250));
        check("... each with its own artist", uploaders(songs), "An Artist");

        ASKED.clear();
        final List<StreamInfoItem> lessons = all(service, COURSE);
        check("a course of 130 lessons", lessons.size(), 130);
        check("... in its order", names(lessons), names(130));
        check("... under the course's name, also past the first page", uploaders(lessons), "A Course");
        check("... with one question to the server for the second page", ASKED.size(), 4);

        // the app was restarted while the list was open: nothing is remembered of it
        final InfoItemsPage<StreamInfoItem> later = PlaylistInfo.getMoreItems(service, url(UNOPENED),
                new Page("/Items?ParentId=" + UNOPENED + "&Limit=100&StartIndex=100"));
        check("a later page of a list this app hasn't opened", later.getItems().size(), 30);
        check("... under its name too", uploaders(later.getItems()), "A Course");

        pictures();
        http.stop(0);
    }

    /** What the server is asked for as a small, a middling and a big picture. */
    private static void pictures() throws Exception {
        final String usual = "LOW quality=85&tag=t&fillWidth=320, MEDIUM quality=85&tag=t&fillWidth=720, "
                + "HIGH quality=85&tag=t&fillWidth=1280";
        check("a picture's sizes", sizes(), usual);
        final HomeSpeed before = new HomeSpeed();
        before.lastTime(500_000);
        HomePictures.over(before);
        check("... the same when the connection was slow the last time", sizes(), usual);
        HomePictures.over(measured(20_000_000));
        check("... and over a fast one", sizes(), usual);
        HomePictures.over(measured(500_000));
        check("over a slow one they are smaller", sizes(), "LOW quality=75&format=Webp&tag=t&fillWidth=320, "
                + "MEDIUM quality=75&format=Webp&tag=t&fillWidth=480, HIGH quality=75&format=Webp&tag=t&fillWidth=720");
    }

    private static String sizes() {
        return HomeItems.sizes(PLAYLIST, "Thumb", "t").stream()
                .map(i -> i.getEstimatedResolutionLevel() + " " + i.getUrl().substring(i.getUrl().indexOf('?') + 1))
                .collect(Collectors.joining(", "));
    }

    /** What was found out about a connection that gives so many bits per second. */
    private static HomeSpeed measured(final long bps) throws Exception {
        final long[] now = {0};
        final HomeSpeed speed = new HomeSpeed(() -> now[0]);
        try (InputStream in = speed.measure(new ByteArrayInputStream(new byte[200_000]) {
            @Override
            public synchronized int read(final byte[] b, final int off, final int len) {
                final int n = super.read(b, off, Math.min(len, 8192));
                now[0] += Math.max(0, n) * 8_000_000_000L / bps;
                return n;
            }
        })) {
            in.readAllBytes();
        }
        return speed;
    }

    private static String url(final String id) throws Exception {
        return new HomeMediaService(9).getPlaylistLHFactory().fromId(id).getUrl();
    }

    /** As the apps read a list: its page, then the next ones until there are no more. */
    private static List<StreamInfoItem> all(final HomeMediaService service, final String id)
            throws Exception {
        final PlaylistInfo info = PlaylistInfo.getInfo(service, url(id));
        final List<StreamInfoItem> out = new ArrayList<>(info.getRelatedItems());
        Page next = info.getNextPage();
        while (Page.isValid(next) && out.size() < 1000) {
            final InfoItemsPage<StreamInfoItem> more =
                    PlaylistInfo.getMoreItems(service, url(id), next);
            out.addAll(more.getItems());
            next = more.getNextPage();
        }
        return out;
    }

    private static String answer(final String path, final String query) {
        ASKED.add(path);
        if (path.startsWith("/Items/")) {
            final String id = path.substring(7);
            return "{\"Id\":\"" + id + "\",\"Name\":\"" + (id.equals(PLAYLIST) ? "A Playlist" : "A Course")
                    + "\",\"Type\":\"" + (id.equals(PLAYLIST) ? "Playlist" : "Folder") + "\"}";
        }
        final boolean playlist = path.equals("/Playlists/" + PLAYLIST + "/Items");
        if (!playlist && !path.equals("/Items")) {
            return "{\"Id\":\"f1\",\"LocalAddress\":\"\"}";
        }
        final int size = playlist ? 250 : 130;
        final int from = number(START, query, 0);
        final int to = Math.min(size, from + number(LIMIT, query, size));
        return "{\"TotalRecordCount\":" + size + ",\"Items\":[" + IntStream.range(from, to)
                .mapToObj(i -> "{\"Id\":\"" + String.format("%032x", i + 1) + "\",\"Name\":\"Item " + i
                        + "\",\"Type\":\"" + (playlist ? "Audio" : "Video") + "\",\"MediaType\":\""
                        + (playlist ? "Audio" : "Video") + "\",\"Artists\":[\"An Artist\"],"
                        + "\"RunTimeTicks\":1500000000}")
                .collect(Collectors.joining(",")) + "]}";
    }

    private static int number(final Pattern p, final String query, final int otherwise) {
        final Matcher m = p.matcher(query);
        return m.find() ? Integer.parseInt(m.group(1)) : otherwise;
    }

    private static String names(final int count) {
        return IntStream.range(0, count).mapToObj(i -> "Item " + i).collect(Collectors.joining(","));
    }

    private static String names(final List<StreamInfoItem> items) {
        return items.stream().map(InfoItem::getName).collect(Collectors.joining(","));
    }

    private static String uploaders(final List<StreamInfoItem> items) {
        return items.stream().map(StreamInfoItem::getUploaderName).distinct()
                .collect(Collectors.joining(","));
    }

    private static void check(final String what, final Object got, final Object wanted) {
        if (wanted.equals(got)) {
            passed++;
        } else {
            failed++;
            final String g = String.valueOf(got);
            System.out.println("FAIL " + what + ": got " + g.substring(0, Math.min(200, g.length()))
                    + ", wanted " + wanted);
        }
    }
}
