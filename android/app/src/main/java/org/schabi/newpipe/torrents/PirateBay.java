package org.schabi.newpipe.torrents;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonParserException;

import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sites built like The Pirate Bay. Their pages draw the results with JavaScript, from a small
 * search service that answers in JSON: SERVER/q.php?q=WORDS&amp;cat=CATEGORIES (for The Pirate
 * Bay itself the server is apibay.org). Like qBittorrent's Pirate Bay search plugin,
 * Find torrents asks that service directly and makes each magnet from the info hash and the
 * trackers. The server's address, the trackers and where a result's own page is are read from
 * the site's script, so a copy of the site with a server of its own works the same way.
 */
final class PirateBay {
    /** The Pirate Bay's trackers (print_trackers in its main.js), for sites that name none. */
    static final List<String> TRACKERS = Arrays.asList(
            "udp://tracker.opentrackr.org:1337",
            "udp://open.stealth.si:80/announce",
            "udp://tracker.torrent.eu.org:451/announce",
            "udp://tracker.bittor.pw:1337/announce",
            "udp://public.popcorn-tracker.org:6969/announce",
            "udp://tracker.dler.org:6969/announce",
            "udp://exodus.desync.com:6969",
            "udp://open.demonii.com:1337/announce",
            "udp://glotorrents.pw:6969/announce",
            "udp://tracker.coppersurfer.tk:6969",
            "udp://torrent.gresille.org:80/announce",
            "udp://p4p.arenabg.com:1337",
            "udp://tracker.internetwarriors.net:1337");
    /** What the service sends back for "no results": one row with this info hash. */
    private static final String NO_HASH = "0000000000000000000000000000000000000000";
    private static final Pattern INFO_HASH =
            Pattern.compile("(?i)^(?:[0-9a-f]{40}|[a-z2-7]{32})$");
    /** A quoted address ending in /q.php (or just "/q.php"): 'https://x.org/q.php?q='. */
    private static final Pattern QUOTED_Q_PHP =
            Pattern.compile("(['\"`])([^'\"`\\s]*?)/q\\.php");
    /** name + '/q.php : the variable that holds the server's address. */
    private static final Pattern VAR_Q_PHP =
            Pattern.compile("([A-Za-z_$][\\w$]*)\\s*\\+\\s*(['\"`])/q\\.php");
    private static final Pattern TRACKER =
            Pattern.compile("(['\"`])((?:udp|https?|wss?)://[^'\"`\\s]+)\\1");
    private static final Pattern QUOTED_PAGE =
            Pattern.compile("(['\"`])([^'\"`\\s]*description\\.php\\?id=)");
    private static final int MOST_SCRIPTS = 4;
    /** Scripts that are someone else's library, not the site's own: not worth fetching. */
    private static final Pattern LIBRARY = Pattern.compile("(?i)jquery|bootstrap|analytics|gtag|"
            + "googletag|recaptcha|cloudflare|popper|tinysort|polyfill|fontawesome|/ads?[/.]");

    private PirateBay() {
    }

    /** What {@link #find} worked out about a site. */
    static final class Found {
        /** The search address, with {query} where the words go. */
        final String url;
        final List<String> trackers;
        /** A result's own page without the id, like https://site/description.php?id=. */
        final String resultPage;

        Found(final String url, final List<String> trackers, final String resultPage) {
            this.url = url;
            this.trackers = trackers;
            this.resultPage = resultPage;
        }
    }

    /**
     * If this page belongs to a site built like The Pirate Bay, its search service (checked with
     * a test search), its trackers and its result page address; otherwise null. Network.
     */
    static Found find(final Web.Page page, final Document doc) {
        final List<String> scripts = scripts(page, doc);
        final Set<String> servers = new LinkedHashSet<>();
        final List<String> trackers = new ArrayList<>();
        String resultPage = "";
        for (final String js : scripts) {
            if (!js.contains("q.php")) {
                continue;
            }
            for (final String s : serversIn(js)) {
                servers.add(resolve(page.url, s));
            }
            if (trackers.isEmpty()) {
                trackers.addAll(trackersIn(js));
            }
            if (resultPage.isEmpty()) {
                final Matcher m = QUOTED_PAGE.matcher(js);
                if (m.find()) {
                    resultPage = Web.join(page.url, m.group(2));
                }
            }
        }
        if (servers.isEmpty() && new String(page.body, StandardCharsets.UTF_8).contains("apibay")) {
            servers.add("https://apibay.org");   // The Pirate Bay's search page names its server
        }
        for (final String server : servers) {
            final String test = server + "/q.php?q=" + Web.quote("test") + "&cat=";
            try {
                final Web.Page answer = Web.fetch(test, 20_000, null, false);
                if (looksLikeApi(answer.body)) {
                    return new Found(server + "/q.php?q={query}&cat=", trackers,
                            resultPage.isEmpty() ? Web.join(page.url, "/description.php?id=")
                                    : resultPage);
                }
            } catch (final Web.FetchException | Web.MagnetRedirect ignored) {
                // try the next one
            }
        }
        return null;
    }

    /**
     * The page's own scripts: inline ones, then up to a few it loads from its own host (and from
     * other hosts too when the page itself mentions q.php or apibay).
     */
    private static List<String> scripts(final Web.Page page, final Document doc) {
        final List<String> out = new ArrayList<>();
        final List<String> own = new ArrayList<>();
        final List<String> other = new ArrayList<>();
        final String host = Web.host(page.url);
        final String html = new String(page.body, StandardCharsets.UTF_8);
        final boolean hinted = html.contains("q.php") || html.contains("apibay");
        for (final Element s : doc.getElementsByTag("script")) {
            final String src = s.attr("src").trim();
            if (src.isEmpty()) {
                out.add(s.data());
                continue;
            }
            final String url = Web.join(page.url, src);
            if (!url.startsWith("http") || LIBRARY.matcher(url).find()) {
                continue;
            }
            if (host.equals(Web.host(url))) {
                own.add(url);
            } else if (hinted) {
                other.add(url);
            }
        }
        final List<String> load = new ArrayList<>(own);
        load.addAll(other);
        int fetched = 0;
        for (final String url : load) {
            if (fetched++ >= MOST_SCRIPTS) {
                break;
            }
            try {
                out.add(new String(Web.fetch(url, 10_000, null, true).body,
                        StandardCharsets.UTF_8));
            } catch (final Web.FetchException | Web.MagnetRedirect ignored) {
                // a script that doesn't load can't tell us anything
            }
        }
        return out;
    }

    /** Server addresses a script searches with: "" means the site itself. */
    static List<String> serversIn(final String js) {
        final String code = withoutComments(js);
        final List<String> out = new ArrayList<>();
        Matcher m = VAR_Q_PHP.matcher(code);
        while (m.find()) {
            final Matcher assign = Pattern.compile("(?<![\\w$.])" + Pattern.quote(m.group(1))
                    + "\\s*=\\s*(['\"`])([^'\"`]*)\\1").matcher(code);
            if (assign.find() && !out.contains(assign.group(2))) {
                out.add(assign.group(2));
            }
        }
        m = QUOTED_Q_PHP.matcher(code);
        while (m.find()) {
            if (!out.contains(m.group(2))) {
                out.add(m.group(2));
            }
        }
        if (out.isEmpty()) {
            out.add("");
        }
        return out;
    }

    /** Where a script defines print_trackers (not where it calls it). */
    private static final Pattern PRINT_TRACKERS = Pattern.compile(
            "function\\s+print_trackers\\s*\\(|print_trackers\\s*=\\s*(?:function\\b|\\()");

    /** The trackers a script puts in its magnets (print_trackers when it has one). */
    static List<String> trackersIn(final String js) {
        String code = withoutComments(js);
        final Matcher def = PRINT_TRACKERS.matcher(code);
        if (def.find()) {
            final int open = code.indexOf('{', def.end());
            final int ret = open < 0 ? -1 : code.indexOf("return", open);
            if (open >= 0 && ret > open) {
                code = code.substring(open, ret);
            }
        }
        final Set<String> out = new LinkedHashSet<>();
        final Matcher m = TRACKER.matcher(code);
        while (m.find()) {
            final String t = m.group(2);
            if (t.startsWith("udp://") || t.startsWith("ws") || t.contains("announce")) {
                out.add(t);
            }
        }
        return new ArrayList<>(out);
    }

    /** The script without its // and block comments (trackers turned off stay off). */
    private static String withoutComments(final String js) {
        final StringBuilder sb = new StringBuilder(js.length());
        char quote = 0;
        for (int i = 0; i < js.length(); i++) {
            final char c = js.charAt(i);
            final char next = i + 1 < js.length() ? js.charAt(i + 1) : 0;
            if (quote != 0) {
                sb.append(c);
                if (c == '\\' && next != 0) {
                    sb.append(next);
                    i++;
                } else if (c == quote || c == '\n') {
                    quote = 0;
                }
            } else if (c == '\'' || c == '"' || c == '`') {
                quote = c;
                sb.append(c);
            } else if (c == '/' && next == '/' && (i == 0 || js.charAt(i - 1) != ':')) {
                while (i < js.length() && js.charAt(i) != '\n') {
                    i++;
                }
                sb.append('\n');
            } else if (c == '/' && next == '*') {
                final int end = js.indexOf("*/", i + 2);
                i = end < 0 ? js.length() : end + 1;
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** A server address as a script writes it, made absolute ("" = the site). No trailing /. */
    private static String resolve(final String pageUrl, final String server) {
        String s = server.trim();
        if (s.isEmpty()) {
            s = "/";
        }
        String url = Web.join(pageUrl, s.startsWith("/") || s.contains("://") ? s : "/" + s);
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    /** Whether this is what the search service answers: a JSON list of torrents (or none). */
    static boolean looksLikeApi(final byte[] body) {
        final String text = new String(body, StandardCharsets.UTF_8).trim();
        if (!text.startsWith("[")) {
            return false;
        }
        try {
            final JsonArray rows = JsonParser.array().from(text);
            if (rows.isEmpty()) {
                return true;
            }
            final Object first = rows.get(0);
            return first instanceof JsonObject && ((JsonObject) first).has("info_hash")
                    && ((JsonObject) first).has("name");
        } catch (final JsonParserException e) {
            return false;
        }
    }

    /** The service's answer as results, each with a magnet (info hash, name and trackers). */
    static List<TorrentResult> parse(final byte[] body, final Sources.Source src,
                                     final String sourceName) {
        final List<TorrentResult> out = new ArrayList<>();
        final JsonArray rows;
        try {
            rows = JsonParser.array().from(new String(body, StandardCharsets.UTF_8).trim());
        } catch (final JsonParserException e) {
            return out;
        }
        final List<String> trackers = new ArrayList<>();
        for (final String t : (src.trackers == null ? "" : src.trackers).split("\n")) {
            if (!t.trim().isEmpty()) {
                trackers.add(t.trim());
            }
        }
        if (trackers.isEmpty()) {
            trackers.addAll(TRACKERS);
        }
        String resultPage = src.resultPage == null ? "" : src.resultPage.trim();
        if (resultPage.isEmpty() && "apibay.org".equals(Web.host(src.url == null ? "" : src.url))) {
            resultPage = "https://thepiratebay.org/description.php?id=";
        }
        final SimpleDateFormat day = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
        day.setTimeZone(TimeZone.getTimeZone("UTC"));
        for (final Object o : rows) {
            if (!(o instanceof JsonObject)) {
                continue;
            }
            final JsonObject row = (JsonObject) o;
            final String hash = string(row, "info_hash");
            if (!INFO_HASH.matcher(hash).matches() || NO_HASH.equals(hash)) {
                continue;
            }
            final String name = string(row, "name");
            final StringBuilder magnet = new StringBuilder("magnet:?xt=urn:btih:").append(hash);
            if (!name.isEmpty()) {
                magnet.append("&dn=").append(Web.quote(name));
            }
            for (final String t : trackers) {
                magnet.append("&tr=").append(Web.quote(t));
            }
            final TorrentResult r = new TorrentResult(sourceName);
            r.title = name;
            r.magnet = magnet.toString();
            final Long size = number(row, "size");
            r.size = size == null ? null : Matching.parseSize(size);
            final Long seeders = number(row, "seeders");
            final Long leechers = number(row, "leechers");
            r.seeders = seeders == null ? null : (int) Math.min(seeders, Integer.MAX_VALUE);
            r.leechers = leechers == null ? null : (int) Math.min(leechers, Integer.MAX_VALUE);
            final String id = string(row, "id");
            if (!resultPage.isEmpty() && !id.isEmpty()) {
                r.pageUrl = resultPage + Web.quote(id);
            }
            final Long added = number(row, "added");
            if (added != null && added > 0) {
                r.date = day.format(new Date(added * 1000L));
            }
            out.add(Matching.finish(r));
        }
        return out;
    }

    private static String string(final JsonObject row, final String key) {
        final Object v = row.get(key);
        return v == null ? "" : String.valueOf(v).trim();
    }

    private static Long number(final JsonObject row, final String key) {
        final Object v = row.get(key);
        if (v instanceof Number) {
            return ((Number) v).longValue();
        }
        try {
            return v == null ? null : Long.parseLong(String.valueOf(v).trim());
        } catch (final NumberFormatException e) {
            return null;
        }
    }
}
