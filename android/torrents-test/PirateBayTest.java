package org.schabi.newpipe.torrents;

import java.util.ArrayList;
import java.util.List;

/**
 * Sites built like The Pirate Bay (PirateBay.java), against the fake ones of server.py. Torrent
 * Finder reads these with qBittorrent's Pirate Bay plugin, so there is no answer of its own to
 * compare with: this checks the answers itself.
 *
 *     java ... org.schabi.newpipe.torrents.PirateBayTest BASE_URL
 */
public final class PirateBayTest {
    private static final List<String> PROBLEMS = new ArrayList<>();
    private static int checks;

    private PirateBayTest() {
    }

    private static void same(final String what, final Object expected, final Object actual) {
        checks++;
        if (expected == null ? actual != null : !expected.equals(actual)) {
            PROBLEMS.add(what + ": expected " + expected + ", got " + actual);
        }
    }

    public static void main(final String[] args) throws Exception {
        final String base = args[0].replaceAll("/+$", "");
        final String host = base.replaceFirst("^https?://", "");
        Web.setDelay(0);

        // 1. A copy whose script (on its own host) names its server and its trackers
        final Sources.Detected d = Sources.detectSearch(base + "/tpbclone/");
        same("clone: search address", base + "/tpbapi/q.php?q={query}&cat=", d.url);
        same("clone: name", host, d.name);
        same("clone: trackers (the commented-out ones left out)",
                "udp://tracker.clone.example:1337/announce\n"
                        + "http://private.clone.example/announce?passkey=abc123", d.trackers);
        same("clone: result page", base + "/tpbclone/description.php?id=", d.resultPage);

        final Sources.Source src = new Sources.Source();
        src.name = d.name;
        src.url = d.url;
        src.trackers = d.trackers;
        src.resultPage = d.resultPage;
        same("clone: kind", "Pirate Bay–style site", src.kind());
        final FinderSettings settings = new FinderSettings();
        final List<TorrentResult> found = Sources.search(src, "night of the living dead",
                settings);
        same("clone: results (no-hash and broken rows left out)", 3, found.size());
        if (found.size() == 3) {
            final TorrentResult a = found.get(0);
            same("clone #1 title", "Night of the Living Dead (1968) 1080p", a.title);
            same("clone #1 magnet", "magnet:?xt=urn:btih:ABCDEF0123456789ABCDEF0123456789ABCDEF01"
                    + "&dn=Night%20of%20the%20Living%20Dead%20%281968%29%201080p"
                    + "&tr=udp%3A%2F%2Ftracker.clone.example%3A1337%2Fannounce"
                    + "&tr=http%3A%2F%2Fprivate.clone.example%2Fannounce%3Fpasskey%3Dabc123",
                    a.magnet);
            same("clone #1 info hash", "abcdef0123456789abcdef0123456789abcdef01", a.infohash);
            same("clone #1 size", 2147483648L, a.size);
            same("clone #1 seeders", 345, a.seeders);
            same("clone #1 leechers", 12, a.leechers);
            same("clone #1 page", base + "/tpbclone/description.php?id=101", a.pageUrl);
            same("clone #1 date", "2023-11-14", a.date);
            final TorrentResult b = found.get(1);
            same("clone #2 numbers given as numbers: size", 734003200L, b.size);
            same("clone #2 seeders", 25, b.seeders);
            same("clone #2 leechers", 3, b.leechers);
            same("clone #2 no date", "", b.date);
            same("clone #3 title", "Night of the Living Dead Soundtrack", found.get(2).title);
        }
        same("clone: nothing found is no error", 0,
                Sources.search(src, "nothing like this", settings).size());

        // 2. A copy with its script in the page and its server on the site itself
        final Sources.Detected inline = Sources.detectSearch(base + "/tpbinline/");
        same("inline: search address", base + "/tpbinline/q.php?q={query}&cat=", inline.url);
        same("inline: no trackers of its own", "", inline.trackers);
        same("inline: result page", base + "/description.php?id=", inline.resultPage);
        final Sources.Source plain = new Sources.Source();
        plain.url = inline.url;
        final List<TorrentResult> two = Sources.search(plain, "night", settings);
        same("inline: results", 3, two.size());
        if (!two.isEmpty()) {
            same("inline: The Pirate Bay's trackers when the site names none", true,
                    two.get(0).magnet.contains("&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337&"));
        }

        // 3. An ordinary site is still set up from its search box
        same("ordinary site: unchanged", base + "/form/results?cat=0&safe=1&sort=seeds&q={query}",
                Sources.detectSearch(base + "/form/").url);

        if (!PROBLEMS.isEmpty()) {
            System.out.println(PROBLEMS.size() + " of " + checks + " Pirate Bay-style checks failed:");
            for (final String p : PROBLEMS) {
                System.out.println("  " + p);
            }
            System.exit(1);
        }
        System.out.println("Pirate Bay-style sites: " + checks + " checks passed.");
    }
}
