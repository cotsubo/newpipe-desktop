package npd;

import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * The Mac's own part of Find torrents (Torrents.java): its sources, the rules for picking the best
 * match and what it refuses, kept in torrents.json. No network and no server (the search engine
 * itself is the phone's, checked against fake sites by android/torrents-test/run.sh).
 * Run: bash backend/test/run.sh
 */
public final class TorrentsTest {
    private static int failed;
    private static int passed;

    private TorrentsTest() {
    }

    public static void main(final String[] args) throws Exception {
        final Path dir = Files.createTempDirectory("npd-torrents-test");
        try {
            run(dir);
        } finally {
            try (Stream<Path> files = Files.walk(dir)) {
                files.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
        System.out.println("Torrents: " + passed + " passed, " + failed + " failed");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void run(final Path dir) throws Exception {
        final HomeSaves saves = new HomeSaves(dir, new HomeMedia(dir, new HttpDownloader()));
        Torrents t = new Torrents(dir, saves);

        // to begin with: the Internet Archive alone, as on the phone
        check("first source", names(t.sourcesJson()), "Internet Archive (on)");
        check("kinds of Archive items", t.sourcesJson().getArray("mediatypes").size(), 7);

        // a site needs a search address
        check("no address refused", refuses(() -> t.putSource(-1, obj("{\"type\":\"web\",\"name\":\"X\",\"url\":\"\"}"))),
                "Type the search address first (it starts with http:// or https://).");
        t.putSource(-1, obj("{\"type\":\"web\",\"name\":\"\",\"url\":\"https://example.org/search?q={query}\"}"));
        t.putSource(-1, obj("{\"type\":\"web\",\"name\":\"Feed\",\"url\":\"https://example.net/rss\",\"pages\":40}"));
        check("added", names(t.sourcesJson()), "Internet Archive (on), example.org (on), Feed (on)");
        check("pages kept to 10", t.sourcesJson().getArray("sources").getObject(2).getInt("pages"), 10);
        t.moveSource(2, -1);
        t.enableSource(0, false);
        check("moved and off", names(t.sourcesJson()), "Internet Archive (off), Feed (on), example.org (on)");
        final String feedId = t.sourcesJson().getArray("sources").getObject(1).getString("id");
        t.putSource(1, obj("{\"type\":\"web\",\"name\":\"Feed 2\",\"url\":\"https://example.net/rss\"}"));
        check("changed in place", names(t.sourcesJson()), "Internet Archive (off), Feed 2 (on), example.org (on)");
        check("same id after a change", t.sourcesJson().getArray("sources").getObject(1).getString("id"), feedId);
        t.deleteSource(2);
        t.moveSource(0, -1); // nothing above the first
        check("kept in torrents.json", names(new Torrents(dir, saves).sourcesJson()), "Internet Archive (off), Feed 2 (on)");

        // the rules: as typed, within bounds
        check("rules to begin with", new TreeMap<>(t.settingsJson()), new TreeMap<>(obj("{\"minMatch\":1.0,\"minSeeders\":1,"
                + "\"maxSizeGb\":0.0,\"preferWords\":\"\",\"excludeWords\":\"\",\"skipDownloaded\":true,\"requestDelay\":1.0,"
                + "\"maxFollow\":8}")));
        t.setSettings(obj("{\"minSeeders\":\"10\",\"maxFollow\":99,\"requestDelay\":-3,\"preferWords\":\"1080p, 720p\",\"other\":1}"));
        final JsonObject s = new Torrents(dir, saves).settingsJson();
        check("seeders typed as text", s.getInt("minSeeders"), 10);
        check("result pages at most 30", s.getInt("maxFollow"), 30);
        check("no negative delay", s.getDouble("requestDelay"), 0.0);
        check("preferred words", s.getString("preferWords"), "1080p, 720p");
        check("unknown rules dropped", s.containsKey("other"), false);

        // what it refuses
        check("nothing to look for", refuses(() -> t.start("  \n ", null)), "Type what to look for first.");
        check("saving by itself needs Home Media", refuses(() -> t.start("Sherlock Jr 1924", "movie")),
                "Sign in to Home Media first (Settings → Home Media).");
        check("an unknown search", refuses(() -> t.job("nope")), "That search is over. Search again.");
        check("history to begin with", t.history().size(), 0);

        // a torrent can be saved as any kind, as on the phone
        check("torrent kinds", kinds(HomeSaves.choices("magnet:?", false, false)), "movie,show,video,song,audiobook,ebook,files");
    }

    private static String names(final JsonObject sources) {
        final StringBuilder b = new StringBuilder();
        for (final Object o : sources.getArray("sources")) {
            final JsonObject x = (JsonObject) o;
            b.append(b.length() == 0 ? "" : ", ").append(x.getString("displayName"))
                    .append(x.getBoolean("enabled") ? " (on)" : " (off)");
        }
        return b.toString();
    }

    private static String kinds(final JsonObject choices) {
        final StringBuilder b = new StringBuilder();
        for (final Object o : choices.getArray("kinds")) {
            b.append(b.length() == 0 ? "" : ",").append(((JsonObject) o).getString("kind"));
        }
        return b.toString();
    }

    private interface Call {
        Object run() throws Exception;
    }

    private static String refuses(final Call c) {
        try {
            c.run();
            return "(accepted)";
        } catch (final Exception e) {
            return e.getMessage();
        }
    }

    private static JsonObject obj(final String json) throws Exception {
        return JsonParser.object().from(json);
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
