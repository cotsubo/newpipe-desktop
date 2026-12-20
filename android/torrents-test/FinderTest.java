package org.schabi.newpipe.torrents;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonWriter;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;

/**
 * Runs the test cases (cases.json) through Find torrents' engine against the fake sites of
 * server.py, and prints the results as JSON in the shape reference.py prints Torrent Finder's.
 *
 *     java ... org.schabi.newpipe.torrents.FinderTest CASES_JSON BASE_URL
 */
public final class FinderTest {
    private FinderTest() {
    }

    private static Object n(final Object o) {
        return o;
    }

    private static String base(final String s, final String base) {
        return s == null ? "" : s.replace(base, "BASE");
    }

    public static void main(final String[] args) throws Exception {
        final JsonObject cases = JsonParser.object().from(
                new String(Files.readAllBytes(Paths.get(args[0])), StandardCharsets.UTF_8));
        final String base = args[1].replaceAll("/+$", "");
        Web.setDelay(0);
        final JsonArray searches = new JsonArray();
        for (final Object o : cases.getArray("searches")) {
            final JsonObject c = (JsonObject) o;
            final Sources.Source src = new Sources.Source();
            src.name = c.getString("name");
            src.type = "web";
            src.url = base + c.getString("url");
            final FinderSettings s = new FinderSettings();
            s.minMatch = c.has("min_match") ? c.getDouble("min_match") : 1.0;
            s.minSeeders = c.has("min_seeders") ? c.getInt("min_seeders") : 0;
            s.preferWords = c.getString("prefer_words", "");
            s.excludeWords = c.getString("exclude_words", "");
            s.maxFollow = 8;
            final JsonObject out = new JsonObject();
            out.put("name", src.name);
            try {
                final List<TorrentResult> found = Sources.search(src, c.getString("query"), s);
                final Matching.Ranked ranked = Matching.rank(found, c.getString("query"), s);
                out.put("hidden", ranked.hidden);
                final JsonArray rows = new JsonArray();
                for (final TorrentResult r : ranked.results) {
                    final JsonObject row = new JsonObject();
                    row.put("title", r.title);
                    row.put("magnet", r.magnet);
                    row.put("torrent_url", base(r.torrentUrl, base));
                    row.put("page_url", base(r.pageUrl, base));
                    row.put("size", n(r.size));
                    row.put("seeders", n(r.seeders));
                    row.put("leechers", n(r.leechers));
                    row.put("infohash", r.infohash);
                    row.put("match", r.match);
                    row.put("eligible", r.eligible);
                    row.put("prefer", r.prefer);
                    rows.add(row);
                }
                out.put("results", rows);
            } catch (final Sources.SourceException e) {
                out.put("error", e.getMessage());
            }
            searches.add(out);
        }
        final JsonArray detect = new JsonArray();
        for (final Object o : cases.getArray("detect")) {
            final String path = (String) o;
            final JsonObject out = new JsonObject();
            out.put("path", path);
            try {
                final Sources.Detected d = Sources.detectSearch(base + path);
                out.put("url", base(d.url, base));
                out.put("name", d.name);
                out.put("note", d.note);
            } catch (final Sources.SourceException e) {
                out.put("error", e.getMessage());
            }
            detect.add(out);
        }
        final JsonArray torrents = new JsonArray();
        for (final Object o : cases.getArray("torrents")) {
            final String path = (String) o;
            final JsonObject out = new JsonObject();
            out.put("path", path);
            try {
                final Web.TorrentLink t = Web.fetchTorrent(base + path, null);
                if (t.magnet != null) {
                    out.put("magnet", t.magnet);
                } else {
                    final Web.TorrentMeta m = Web.torrentMeta(t.torrent);
                    out.put("infohash", m.infohash);
                    out.put("name", m.name);
                    out.put("made_magnet", Web.magnetFor(m, null));
                }
            } catch (final Web.FetchException e) {
                out.put("error", e.getMessage());
            }
            torrents.add(out);
        }
        final JsonObject all = new JsonObject();
        all.put("searches", searches);
        all.put("detect", detect);
        all.put("torrents", torrents);
        System.out.println(JsonWriter.indent(" ").string().value(all).done());
    }
}
