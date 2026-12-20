package org.schabi.newpipe.torrents;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonParserException;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

/**
 * Searching torrent sites directly: Torrent Finder's sources.py.
 *
 * <p>Source types: {@code web}, any website or feed (an address with {query}, and optionally
 * {page}): HTML pages are scanned for magnet and .torrent links, RSS, Atom and Torznab
 * (Jackett, Prowlarr) feeds are read as feeds; without {query} a listing page is read and
 * filtered by your words. {@code archive}, the Internet Archive (every item has a web-seeded
 * torrent).</p>
 */
public final class Sources {
    private Sources() {
    }

    /** A place to search, as set up on the Sources screen. */
    public static final class Source {
        public String id = "";
        public String name = "";
        /** "web" or "archive". */
        public String type = "web";
        public boolean enabled = true;
        public String url = "";
        public int pages = 1;
        /** Open result links whose address contains (or matches) this; blank = work it out. */
        public String follow = "";
        /** Most result pages to open; null = the setting. */
        public Integer maxFollow;
        /** Internet Archive: "", "movies", "audio", "etree", "texts", "software", "image". */
        public String mediatype = "";
        /** Sites built like The Pirate Bay: the trackers for its magnets, one per line. */
        public String trackers = "";
        /** Sites built like The Pirate Bay: a result's own page, without its id. */
        public String resultPage = "";

        public String displayName() {
            if (name != null && !name.trim().isEmpty()) {
                return name.trim();
            }
            if ("archive".equals(type)) {
                return "Internet Archive";
            }
            final String h = Web.host(url == null ? "" : url);
            return h.isEmpty() ? "Site" : h;
        }

        /** What kind it is, as the Sources screen shows it. */
        public String kind() {
            if ("archive".equals(type)) {
                return "Internet Archive";
            }
            if (url != null && TORZNAB.matcher(url).find()) {
                return "Torznab";
            }
            if (url != null && url.contains("/q.php")) {
                return "Pirate Bay–style site";
            }
            return "Website or feed";
        }
    }

    /** Why a source found nothing, said so a person understands it. */
    public static final class SourceException extends Exception {
        public SourceException(final String message) {
            super(message);
        }
    }

    static final Pattern TORZNAB = Pattern.compile("[?&]t=search|torznab", Pattern.CASE_INSENSITIVE);

    private static final Set<String> GENERIC_TEXT = new HashSet<>(Arrays.asList(
            "", "download", "magnet", "magnet link", "torrent", "download torrent", ".torrent",
            "torrent file", "details", "info", "comments", "dl", "get", "link", "here",
            "click here", "view", "more", "open", "mirror"));
    private static final Set<String> ROW_TAGS = new HashSet<>(Arrays.asList(
            "tr", "li", "article", "dd", "dt"));
    private static final Set<String> STOP_TAGS = new HashSet<>(Arrays.asList(
            "table", "tbody", "thead", "ul", "ol", "body", "html", "#root", "main", "form", "dl"));
    private static final Set<String> BREAK_TAGS = new HashSet<>(Arrays.asList(
            "br", "td", "th", "div", "p", "li", "tr"));
    private static final Set<String> SKIP_TAGS = new HashSet<>(Arrays.asList(
            "script", "style", "template"));
    private static final Set<String> BUTTON_TAGS = new HashSet<>(Arrays.asList(
            "button", "a", "span", "i", "img", "input", "div", "td", "li"));
    private static final Set<String> BUTTON_TEXT_TAGS = new HashSet<>(Arrays.asList(
            "button", "a", "span", "i", "img", "input"));
    private static final Pattern ROWISH_CLASS = Pattern.compile(
            "(result|item|row|torrent|entry|card|post|listing|record)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SEED_HINT = Pattern.compile("seed|^s$|^se$|↑",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern LEECH_HINT = Pattern.compile("leech|peer|^l$|^le$|↓",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SIZE_HINT = Pattern.compile("size", Pattern.CASE_INSENSITIVE);
    private static final Pattern SEED_CLASS = Pattern.compile("seed", Pattern.CASE_INSENSITIVE);
    private static final Pattern LEECH_CLASS = Pattern.compile("leech|peer",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern LETTER = Pattern.compile("[A-Za-z]");
    private static final Pattern WS = Pattern.compile("\\s+");

    /** A whole magnet link anywhere in a page; ones cut off with "..." have no full hash. */
    private static final Pattern MAGNET_IN_TEXT = Pattern.compile(
            "magnet:\\?[^\\s\"'<>`]*?xt=urn:btih:(?:[0-9a-fA-F]{40}|[A-Za-z2-7]{32})"
                    + "(?![0-9A-Za-z])[^\\s\"'<>`]*", Pattern.CASE_INSENSITIVE);
    private static final Pattern MAGNET_LOOSE = Pattern.compile("magnet:\\?\\S*",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern HASH_IN_VALUE =
            Pattern.compile("(?<![0-9A-Za-z])([0-9a-fA-F]{40})(?![0-9A-Za-z])");
    /** "magnet:" in base64. */
    private static final Pattern B64_MAGNET = Pattern.compile("bWFnbmV0[A-Za-z0-9+/_-]{20,}={0,2}");
    private static final Pattern MAGNET_WORDS = Pattern.compile("hash|btih|magnet",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SEED_TEXT = Pattern.compile(
            "\\bseed(?:er)?s?\\b\\s*[:=]?\\s*(\\d[\\d,]*)", Pattern.CASE_INSENSITIVE);
    private static final Pattern LEECH_TEXT = Pattern.compile(
            "\\b(?:leech(?:er)?s?|peers?)\\b\\s*[:=]?\\s*(\\d[\\d,]*)", Pattern.CASE_INSENSITIVE);

    /*//////////////////////////////////////////////////////////////////////////
    // Templates
    //////////////////////////////////////////////////////////////////////////*/

    /** The search address with your words (and page) in it. */
    static String fillTemplate(final String tmpl, final String query, final int page) {
        final int qpos = tmpl.indexOf("{query}");
        final boolean inQs = tmpl.contains("?") && qpos > tmpl.indexOf('?');
        final String enc = inQs ? Web.quotePlus(query) : Web.quote(query);
        return tmpl.replace("{query}", enc).replace("{page}", String.valueOf(page))
                .replace("{page0}", String.valueOf(page - 1));
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The page as a tree: what Torrent Finder's htmldom gives
    //////////////////////////////////////////////////////////////////////////*/

    /** All descendants (not the element itself), in document order, optionally of one tag. */
    static List<Element> descendants(final Element e, final String tag) {
        final List<Element> out = new ArrayList<>();
        final List<Element> all = tag == null ? e.getAllElements() : e.getElementsByTag(tag);
        for (final Element x : all) {
            if (x != e) {
                out.add(x);
            }
        }
        return out;
    }

    /** Its words: text with a space for each cell, line or block, without scripts. */
    static String text(final Element e) {
        final StringBuilder sb = new StringBuilder();
        final Deque<Node> stack = new ArrayDeque<>();
        final List<Node> kids = e.childNodes();
        for (int i = kids.size() - 1; i >= 0; i--) {
            stack.push(kids.get(i));
        }
        while (!stack.isEmpty()) {
            final Node n = stack.pop();
            if (n instanceof TextNode) {
                sb.append(((TextNode) n).getWholeText());
            } else if (n instanceof Element) {
                final Element el = (Element) n;
                if (SKIP_TAGS.contains(el.tagName())) {
                    continue;
                }
                if (BREAK_TAGS.contains(el.tagName())) {
                    sb.append(' ');
                }
                final List<Node> c = el.childNodes();
                for (int i = c.size() - 1; i >= 0; i--) {
                    stack.push(c.get(i));
                }
            }
        }
        return WS.matcher(sb).replaceAll(" ").trim();
    }

    private static List<Element> ancestors(final Element e) {
        final List<Element> out = new ArrayList<>();
        Element p = e.parent();
        while (p != null) {
            out.add(p);
            p = p.parent();
        }
        return out;
    }

    private static String tag(final Element e) {
        return e.tagName().toLowerCase(Locale.ROOT);
    }

    static Document parseHtml(final Web.Page page) {
        try {
            return Jsoup.parse(new ByteArrayInputStream(page.body), charset(page.contentType),
                    page.url);
        } catch (final IOException | RuntimeException e) {
            return Jsoup.parse(new String(page.body, StandardCharsets.UTF_8), page.url);
        }
    }

    private static String charset(final String contentType) {
        final Matcher m = Pattern.compile("charset=([A-Za-z0-9_\\-]+)", Pattern.CASE_INSENSITIVE)
                .matcher(contentType == null ? "" : contentType);
        return m.find() ? m.group(1) : null; // null: Jsoup reads the page's own <meta charset>
    }

    /*//////////////////////////////////////////////////////////////////////////
    // HTML scanning
    //////////////////////////////////////////////////////////////////////////*/

    private static boolean isTorrentUrl(final String url, final String type, final String hint) {
        final String scheme = Web.scheme(url);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return false;
        }
        final String path = Web.path(url).toLowerCase(Locale.ROOT);
        final String query = Web.query(url).toLowerCase(Locale.ROOT);
        if (path.endsWith(".torrent") || query.contains(".torrent")) {
            return true;
        }
        if (type.toLowerCase(Locale.ROOT).contains("bittorrent")) {
            return true;
        }
        return hint.toLowerCase(Locale.ROOT).contains("torrent")
                && (path.contains("download") || path.contains("/dl/")
                || query.contains("download"));
    }

    private static boolean isTorrentUrl(final String url, final Element a) {
        return isTorrentUrl(url, a.attr("type"),
                a.attr("title") + " " + a.attr("class") + " " + text(a));
    }

    static boolean goodText(final String s) {
        final String t = s == null ? "" : s.trim();
        return t.length() >= 3 && !GENERIC_TEXT.contains(t.toLowerCase(Locale.ROOT))
                && LETTER.matcher(t).find();
    }

    private static List<String> findAll(final Pattern p, final String s) {
        final List<String> out = new ArrayList<>();
        final Matcher m = p.matcher(s);
        while (m.find()) {
            out.add(m.group(m.groupCount() > 0 && p == HASH_IN_VALUE ? 1 : 0));
        }
        return out;
    }

    /** Magnet links inside an attribute's value, also %-encoded or base64-encoded ones. */
    private static List<String> magnetsInValue(final String v) {
        final List<String> out = new ArrayList<>();
        final String low = v.toLowerCase(Locale.ROOT);
        if (low.contains("magnet:")) {
            out.addAll(findAll(MAGNET_IN_TEXT, v));
        }
        if (low.contains("magnet%3a")) {
            String dec = Web.unquote(v);
            if (dec.toLowerCase(Locale.ROOT).contains("magnet%3a")) {
                dec = Web.unquote(dec);
            }
            out.addAll(findAll(MAGNET_IN_TEXT, dec));
        }
        if (v.contains("bWFnbmV0")) {
            for (final String b : findAll(B64_MAGNET, v)) {
                for (final boolean urlSafe : new boolean[]{false, true}) {
                    final byte[] raw = Base64Lite.decode(b, urlSafe);
                    if (raw == null) {
                        continue;
                    }
                    final List<String> hits = findAll(MAGNET_IN_TEXT,
                            new String(raw, StandardCharsets.UTF_8));
                    if (!hits.isEmpty()) {
                        out.addAll(hits);
                        break;
                    }
                }
            }
        }
        return out;
    }

    /** A button or link that only keeps the info hash (the page builds the magnet on a click). */
    private static boolean looksLikeMagnetButton(final Element node) {
        final String t = tag(node);
        if (!BUTTON_TAGS.contains(t)) {
            return false;
        }
        for (final Attribute a : node.attributes()) {
            if (MAGNET_WORDS.matcher(a.getKey()).find()) {
                return true;
            }
        }
        final StringBuilder hint = new StringBuilder();
        for (final String k : new String[]{"class", "id", "title", "aria-label", "alt", "name"}) {
            hint.append(node.attr(k)).append(' ');
        }
        if (BUTTON_TEXT_TAGS.contains(t)) {
            final String tx = text(node);
            hint.append(' ').append(tx, 0, Math.min(60, tx.length()));
        }
        return hint.toString().toLowerCase(Locale.ROOT).contains("magnet");
    }

    private static String magnetKey(final String uri) {
        final String h = Matching.infohashFromMagnet(uri);
        return h != null ? h : uri.split("&")[0].toLowerCase(Locale.ROOT);
    }

    /** A magnet or .torrent link found on the page, and the element it is on. */
    private static final class Link {
        final boolean magnet;
        final String href;
        final Element node;

        Link(final boolean magnet, final String href, final Element node) {
            this.magnet = magnet;
            this.href = href;
            this.node = node;
        }
    }

    private static List<Link> torrentLinks(final Document doc, final String base) {
        final List<Link> links = new ArrayList<>();
        final Set<String> seen = new HashSet<>();
        for (final Element a : descendants(doc, "a")) {
            final String href = a.attr("href").trim();
            if (href.isEmpty()) {
                continue;
            }
            if (href.toLowerCase(Locale.ROOT).startsWith("magnet:")) {
                seen.add(magnetKey(href));
                links.add(new Link(true, href, a));
                continue;
            }
            final String full = Web.join(base, href);
            if (isTorrentUrl(full, a)) {
                links.add(new Link(false, full, a));
            }
        }
        // magnets that aren't ordinary links: printed as text, in buttons or data attributes,
        // maybe %-encoded or base64-encoded, or kept only as the torrent's info hash
        for (final Element node : descendants(doc, null)) {
            final List<String> found = new ArrayList<>();
            for (final Attribute at : node.attributes()) {
                final String v = at.getValue();
                if (v == null || v.isEmpty() || "a".equals(tag(node)) && "href".equals(at.getKey())
                        && v.toLowerCase(Locale.ROOT).startsWith("magnet:")) {
                    continue;
                }
                found.addAll(magnetsInValue(v));
            }
            if (!SKIP_TAGS.contains(tag(node))) {
                for (final TextNode tn : node.textNodes()) {
                    final String s = tn.getWholeText();
                    if (s.toLowerCase(Locale.ROOT).contains("magnet:")) {
                        found.addAll(findAll(MAGNET_IN_TEXT, s));
                    }
                }
            }
            if (found.isEmpty() && looksLikeMagnetButton(node)) {
                for (final Attribute at : node.attributes()) {
                    for (final String hsh : findAll(HASH_IN_VALUE, at.getValue())) {
                        found.add("magnet:?xt=urn:btih:" + hsh);
                    }
                }
            }
            for (String uri : found) {
                uri = rstrip(uri, ".,;)]}");
                final String key = magnetKey(uri);
                if (seen.add(key)) {
                    links.add(new Link(true, uri, node));
                }
            }
        }
        return links;
    }

    private static String rstrip(final String s, final String chars) {
        int end = s.length();
        while (end > 0 && chars.indexOf(s.charAt(end - 1)) >= 0) {
            end--;
        }
        return s.substring(0, end);
    }

    private static String strip(final String s, final String chars) {
        int start = 0;
        int end = s.length();
        while (start < end && chars.indexOf(s.charAt(start)) >= 0) {
            start++;
        }
        while (end > start && chars.indexOf(s.charAt(end - 1)) >= 0) {
            end--;
        }
        return s.substring(start, end);
    }

    /** Which column holds seeders, leechers and size, from the table's header row. */
    private static Map<String, Integer> headerMap(final Element table,
                                                  final Map<Element, Map<String, Integer>> cache) {
        final Map<String, Integer> hit = cache.get(table);
        if (hit != null) {
            return hit;
        }
        List<Element> header = null;
        final List<Element> rows = descendants(table, "tr");
        if (!rows.isEmpty()) {
            final Element tr = rows.get(0);
            final List<Element> cells = cells(tr);
            boolean anyTh = false;
            for (final Element c : cells) {
                anyTh |= "th".equals(tag(c));
            }
            if (anyTh) {
                header = cells;
            } else if (!cells.isEmpty()) {
                boolean magnetRow = false;
                for (final Element a : descendants(tr, "a")) {
                    magnetRow |= a.attr("href").startsWith("magnet:");
                }
                if (!magnetRow) {
                    final StringBuilder labels = new StringBuilder();
                    for (final Element c : cells) {
                        labels.append(text(c)).append(' ');
                    }
                    if (SEED_HINT.matcher(labels.toString().trim()).find()
                            || SIZE_HINT.matcher(labels).find()) {
                        header = cells;
                    }
                }
            }
        }
        final Map<String, Integer> cols = new HashMap<>();
        if (header != null) {
            for (int i = 0; i < header.size(); i++) {
                final Element c = header.get(i);
                final StringBuilder label = new StringBuilder(text(c)).append(' ')
                        .append(c.attr("title")).append(' ');
                for (final Element n : descendants(c, null)) {
                    label.append(n.attr("alt")).append(' ').append(n.attr("title")).append(' ')
                            .append(n.attr("class")).append(' ');
                }
                final String l = label.toString().trim();
                if (!cols.containsKey("seed") && SEED_HINT.matcher(l).find()) {
                    cols.put("seed", i);
                } else if (!cols.containsKey("leech") && LEECH_HINT.matcher(l).find()) {
                    cols.put("leech", i);
                } else if (!cols.containsKey("size") && SIZE_HINT.matcher(l).find()) {
                    cols.put("size", i);
                }
            }
        }
        cache.put(table, cols);
        return cols;
    }

    private static List<Element> cells(final Element tr) {
        final List<Element> out = new ArrayList<>();
        for (final Element c : tr.children()) {
            if ("td".equals(tag(c)) || "th".equals(tag(c))) {
                out.add(c);
            }
        }
        return out;
    }

    /** Size, seeders and leechers of one result row. */
    static Object[] rowStats(final Element container,
                             final Map<Element, Map<String, Integer>> headerCache) {
        Long size = null;
        Integer seeds = null;
        Integer leech = null;
        if ("tr".equals(tag(container))) {
            Element table = null;
            for (final Element p : ancestors(container)) {
                if ("table".equals(tag(p))) {
                    table = p;
                    break;
                }
            }
            if (table != null) {
                final Map<String, Integer> cols = headerMap(table, headerCache);
                final List<Element> cells = cells(container);
                if (cols.containsKey("seed") && cols.get("seed") < cells.size()) {
                    seeds = Matching.toInt(text(cells.get(cols.get("seed"))));
                }
                if (cols.containsKey("leech") && cols.get("leech") < cells.size()) {
                    leech = Matching.toInt(text(cells.get(cols.get("leech"))));
                }
                if (cols.containsKey("size") && cols.get("size") < cells.size()) {
                    size = Matching.parseSize(text(cells.get(cols.get("size"))));
                }
            }
        }
        if (seeds == null || leech == null) {
            for (final Element n : descendants(container, null)) {
                final String hint = n.attr("class") + " " + n.attr("title");
                if (hint.trim().isEmpty()) {
                    continue;
                }
                if (seeds == null && SEED_CLASS.matcher(hint).find()) {
                    seeds = Matching.toInt(text(n));
                } else if (leech == null && LEECH_CLASS.matcher(hint).find()) {
                    leech = Matching.toInt(text(n));
                }
            }
        }
        final String t = text(container);
        if (size == null) {
            size = Matching.parseSize(t);
        }
        if (seeds == null) {
            final Matcher m = SEED_TEXT.matcher(t);
            seeds = m.find() ? Matching.toInt(m.group(1)) : null;
        }
        if (leech == null) {
            final Matcher m = LEECH_TEXT.matcher(t);
            leech = m.find() ? Matching.toInt(m.group(1)) : null;
        }
        return new Object[]{size, seeds, leech};
    }

    /** Magnet hashes and .torrent links under an element: more than one result means a list. */
    private static final class Count {
        final Set<String> magnets = new HashSet<>();
        int torrents;

        boolean several() {
            return magnets.size() > 1 || torrents > 2;
        }
    }

    /** The row a link belongs to (a table row, list item, or a div that looks like a result). */
    private static Element containerOf(final Element a, final Map<Element, Count> counts) {
        final List<Element> chain = new ArrayList<>();
        if (!"a".equals(tag(a))) {
            chain.add(a);
        }
        chain.addAll(ancestors(a));
        for (final Element anc : chain) {
            if (STOP_TAGS.contains(tag(anc))) {
                break;
            }
            final Count c = counts.get(anc);
            if (c != null && c.several()) {
                break; // wraps several results: too big to be one row
            }
            if (ROW_TAGS.contains(tag(anc))) {
                return anc;
            }
            if (("div".equals(tag(anc)) || "section".equals(tag(anc)))
                    && ROWISH_CLASS.matcher(anc.attr("class")).find()) {
                return anc;
            }
        }
        Element node = a.parent();
        for (int i = 0; i < 3; i++) {
            if (node == null || STOP_TAGS.contains(tag(node))) {
                break;
            }
            final Count c = counts.get(node);
            if (c != null && c.several()) {
                break;
            }
            boolean namedLink = false;
            for (final Element x : descendants(node, "a")) {
                if (x != a && goodText(text(x))) {
                    namedLink = true;
                    break;
                }
            }
            if (namedLink || text(node).length() > 40) {
                return node;
            }
            node = node.parent();
        }
        return a.parent() != null ? a.parent() : a;
    }

    /** The row's link with the longest meaningful text (most likely the name). */
    private static Element[] titleAnchor(final Element container, final Set<Element> linkNodes,
                                         final String[] titleOut) {
        Element best = null;
        int bestLen = 0;
        for (final Element x : descendants(container, "a")) {
            if (linkNodes.contains(x)) {
                continue;
            }
            final String href = x.attr("href");
            if (href.isEmpty() || href.startsWith("#") || href.startsWith("javascript:")) {
                continue;
            }
            final String xt = text(x);
            final String t = x.attr("title").length() > xt.length() ? x.attr("title") : xt;
            if (goodText(t) && t.length() > bestLen) {
                best = x;
                bestLen = t.length();
                titleOut[0] = t;
            }
        }
        return best == null ? null : new Element[]{best};
    }

    /** Every result on an HTML page: one per row that has a magnet or .torrent link. */
    static List<TorrentResult> extractFromHtml(final Document doc, final String base,
                                               final String sourceName) {
        final List<Link> links = torrentLinks(doc, base);
        if (links.isEmpty()) {
            return new ArrayList<>();
        }
        final Set<Element> linkNodes = Collections.newSetFromMap(new IdentityHashMap<>());
        for (final Link l : links) {
            linkNodes.add(l.node);
        }
        final Map<Element, Count> counts = new IdentityHashMap<>();
        for (final Link l : links) {
            for (final Element anc : ancestors(l.node)) {
                final Count c = counts.computeIfAbsent(anc, k -> new Count());
                if (l.magnet) {
                    c.magnets.add(l.href.split("&")[0].toLowerCase(Locale.ROOT));
                } else {
                    c.torrents++;
                }
            }
        }
        final Map<Element, List<Link>> groups = new LinkedHashMap<>();
        final Map<Element, Element> canonical = new IdentityHashMap<>();
        for (final Link l : links) {
            final Element cont = containerOf(l.node, counts);
            final Element key = canonical.computeIfAbsent(cont, k -> k);
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(l);
        }
        final Map<Element, Map<String, Integer>> headerCache = new IdentityHashMap<>();
        final List<TorrentResult> results = new ArrayList<>();
        for (final Map.Entry<Element, List<Link>> g : groups.entrySet()) {
            final Element cont = g.getKey();
            final TorrentResult r = new TorrentResult(sourceName);
            for (final Link l : g.getValue()) {
                if (l.magnet && r.magnet.isEmpty()) {
                    r.magnet = l.href;
                } else if (!l.magnet && r.torrentUrl.isEmpty()) {
                    r.torrentUrl = l.href;
                }
            }
            final String[] taText = new String[1];
            final Element[] ta = titleAnchor(cont, linkNodes, taText);
            if (ta != null) {
                r.pageUrl = Web.join(base, ta[0].attr("href"));
            }
            final String dn = r.magnet.isEmpty() ? "" : Matching.magnetName(r.magnet);
            if (goodText(dn)) {
                r.title = dn;
            } else if (ta != null && !(taText[0].replaceAll("\\s+$", "").endsWith("...")
                    || taText[0].replaceAll("\\s+$", "").endsWith("…"))) {
                r.title = taText[0];
            } else {
                for (final Link l : g.getValue()) {
                    final String t = !l.node.attr("title").isEmpty() ? l.node.attr("title")
                            : "a".equals(tag(l.node)) ? text(l.node) : "";
                    if (goodText(t) && !t.toLowerCase(Locale.ROOT).contains("magnet:")) {
                        r.title = t;
                        break;
                    }
                }
                if (r.title.isEmpty() && ta != null) {
                    r.title = taText[0];
                }
                if (r.title.isEmpty()) {
                    r.title = rowTextTitle(cont);
                }
            }
            final Object[] stats = rowStats(cont, headerCache);
            r.size = (Long) stats[0];
            r.seeders = (Integer) stats[1];
            r.leechers = (Integer) stats[2];
            if (!r.magnet.isEmpty() && !r.magnet.contains("dn=") && !r.title.isEmpty()) {
                r.magnet = r.magnet + "&dn=" + Web.quotePlus(r.title);
            }
            results.add(Matching.finish(r));
        }
        return results;
    }

    /** A name for a row with no named link: its longest piece of plain text. */
    private static String rowTextTitle(final Element cont) {
        final List<String> pieces = new ArrayList<>();
        if (cont.children().isEmpty()) {
            pieces.add(text(cont));
        } else {
            for (final Element c : cont.children()) {
                pieces.add(text(c));
            }
        }
        String best = "";
        for (final String piece : pieces) {
            final String p = strip(MAGNET_LOOSE.matcher(piece).replaceAll(""), " -|:·");
            if (goodText(p) && goodText(Matching.SIZE.matcher(p).replaceAll(""))
                    && p.length() > best.length()) {
                best = p;
            }
        }
        if (best.isEmpty()) {
            best = MAGNET_LOOSE.matcher(text(cont)).replaceAll("").trim();
        }
        return best.length() > 200 ? best.substring(0, 200) : best;
    }

    private static boolean patternMatch(final String pattern, final String url) {
        try {
            return Pattern.compile(pattern).matcher(url).find();
        } catch (final PatternSyntaxException e) {
            return url.contains(pattern);
        }
    }

    /** A result link to open: its address, the link on the listing, and its text. */
    private static final class Candidate {
        final String url;
        final Element a;
        final String text;

        Candidate(final String url, final Element a, final String text) {
            this.url = url;
            this.a = a;
            this.text = text;
        }
    }

    private static List<Candidate> detailCandidates(final Document doc, final String base,
                                                    final String query, final String pattern,
                                                    final int limit, final double minMatch) {
        final String host = Web.host(base);
        final List<Candidate> out = new ArrayList<>();
        final Set<String> seen = new HashSet<>();
        for (final Element a : descendants(doc, "a")) {
            final String href = a.attr("href").trim();
            if (href.isEmpty() || href.startsWith("#") || href.startsWith("javascript:")
                    || href.startsWith("mailto:") || href.startsWith("magnet:")) {
                continue;
            }
            String full = Web.join(base, href);
            final int hash = full.indexOf('#');
            if (hash >= 0) {
                full = full.substring(0, hash);
            }
            if (seen.contains(full) || rstrip(full, "/").equals(rstrip(base, "/"))) {
                continue;
            }
            final String at = text(a);
            final String text = a.attr("title").length() > at.length() ? a.attr("title") : at;
            if (!pattern.isEmpty()) {
                if (!patternMatch(pattern, full)) {
                    continue;
                }
            } else {
                if (!Web.host(full).equals(host) || !goodText(text)) {
                    continue;
                }
                if (query.isEmpty()
                        || Matching.matchScore(query, text) < Math.max(minMatch, 0.5)) {
                    continue;
                }
            }
            seen.add(full);
            out.add(new Candidate(full, a, text));
            if (out.size() >= limit) {
                break;
            }
        }
        return out;
    }

    private static Element listingContainer(final Element a) {
        for (final Element anc : ancestors(a)) {
            if (ROW_TAGS.contains(tag(anc))) {
                return anc;
            }
            if (STOP_TAGS.contains(tag(anc))) {
                break;
            }
        }
        final Element p = a.parent();
        return p != null && p.parent() != null ? p.parent() : a;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Feeds
    //////////////////////////////////////////////////////////////////////////*/

    private static String local(final org.w3c.dom.Element e) {
        final String n = e.getNodeName();
        final int c = n.indexOf(':');
        return (c >= 0 ? n.substring(c + 1) : n).toLowerCase(Locale.ROOT);
    }

    /** What ElementTree calls .text: the text before the first child, trimmed. */
    private static String elText(final org.w3c.dom.Element e) {
        final StringBuilder sb = new StringBuilder();
        for (org.w3c.dom.Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() == org.w3c.dom.Node.ELEMENT_NODE) {
                break;
            }
            if (n.getNodeType() == org.w3c.dom.Node.TEXT_NODE
                    || n.getNodeType() == org.w3c.dom.Node.CDATA_SECTION_NODE) {
                sb.append(n.getNodeValue());
            }
        }
        return sb.toString().trim();
    }

    static boolean looksLikeFeed(final byte[] body, final String contentType) {
        final String ct = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        if (ct.contains("xml") && !ct.contains("html")) {
            return true;
        }
        String head = new String(body, 0, Math.min(600, body.length), StandardCharsets.UTF_8);
        head = head.replaceFirst("^[\\uFEFF \\t\\r\\n]+", "").toLowerCase(Locale.ROOT);
        return head.startsWith("<?xml") || head.startsWith("<rss") || head.startsWith("<feed");
    }

    static org.w3c.dom.Document parseXml(final byte[] body) throws SourceException {
        try {
            final DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(false);
            f.setExpandEntityReferences(false);
            for (final String feature : new String[]{
                    "http://xml.org/sax/features/external-general-entities",
                    "http://xml.org/sax/features/external-parameter-entities",
                    "http://apache.org/xml/features/nonvalidating/load-external-dtd"}) {
                try {
                    f.setFeature(feature, false);
                } catch (final ParserConfigurationException | RuntimeException ignored) {
                    // this parser doesn't have the switch (Android's doesn't fetch them anyway)
                }
            }
            final DocumentBuilder b = f.newDocumentBuilder();
            b.setErrorHandler(null);
            return b.parse(new ByteArrayInputStream(body));
        } catch (final Exception e) {
            throw new SourceException("The feed isn't valid XML (" + e.getMessage() + ")");
        }
    }

    /** Every item of an RSS, Atom or Torznab feed that has a magnet or .torrent link. */
    static List<TorrentResult> parseFeed(final byte[] body, final String sourceName)
            throws SourceException {
        final org.w3c.dom.Element root = parseXml(body).getDocumentElement();
        if ("error".equals(local(root))) {
            String why = root.getAttribute("description");
            if (why.isEmpty()) {
                why = root.getAttribute("code");
            }
            throw new SourceException("Indexer error: " + (why.isEmpty() ? "unknown" : why));
        }
        final List<TorrentResult> results = new ArrayList<>();
        final NodeList all = root.getElementsByTagName("*");
        for (int i = 0; i < all.getLength(); i++) {
            final org.w3c.dom.Element item = (org.w3c.dom.Element) all.item(i);
            final String it = local(item);
            if (!"item".equals(it) && !"entry".equals(it)) {
                continue;
            }
            final TorrentResult r = new TorrentResult(sourceName);
            final Map<String, String> attrs = new HashMap<>();
            final List<String> links = new ArrayList<>();
            String enclosure = null;
            final NodeList parts = item.getElementsByTagName("*");
            for (int j = 0; j < parts.getLength(); j++) {
                final org.w3c.dom.Element e = (org.w3c.dom.Element) parts.item(j);
                final String t = local(e);
                final String txt = elText(e);
                switch (t) {
                    case "title":
                        if (r.title.isEmpty()) {
                            r.title = txt;
                        }
                        break;
                    case "link":
                        final String href = !e.getAttribute("href").isEmpty()
                                ? e.getAttribute("href") : txt;
                        if (!href.isEmpty()) {
                            if ("enclosure".equals(e.getAttribute("rel"))
                                    || e.getAttribute("type").contains("bittorrent")) {
                                enclosure = enclosure != null ? enclosure : href;
                            } else {
                                links.add(href);
                            }
                        }
                        break;
                    case "enclosure":
                        if (enclosure == null && !e.getAttribute("url").isEmpty()) {
                            enclosure = e.getAttribute("url");
                        }
                        if (!e.getAttribute("length").isEmpty() && r.size == null) {
                            r.size = Matching.parseSize(e.getAttribute("length"));
                        }
                        break;
                    case "comments":
                        if (txt.startsWith("http")) {
                            r.pageUrl = txt;
                        }
                        break;
                    case "guid":
                        if (txt.startsWith("magnet:")) {
                            r.magnet = txt;
                        }
                        break;
                    case "attr":
                        attrs.put(e.getAttribute("name").toLowerCase(Locale.ROOT),
                                e.getAttribute("value"));
                        break;
                    case "magneturi":
                    case "magneturl":
                        if (r.magnet.isEmpty()) {
                            r.magnet = txt;
                        }
                        break;
                    case "infohash":
                        r.infohash = txt.isEmpty() ? null : txt.toLowerCase(Locale.ROOT);
                        break;
                    case "seeds":
                    case "seeders":
                        r.seeders = Matching.toInt(txt);
                        break;
                    case "leechers":
                    case "leechs":
                    case "leeches":
                        r.leechers = Matching.toInt(txt);
                        break;
                    case "peers":
                        if (r.leechers == null) {
                            r.leechers = Matching.toInt(txt);
                        }
                        break;
                    case "contentlength":
                    case "size":
                        if (r.size == null) {
                            r.size = Matching.parseSize(txt);
                        }
                        break;
                    case "pubdate":
                    case "published":
                    case "updated":
                        if (r.date.isEmpty()) {
                            r.date = txt;
                        }
                        break;
                    default:
                        break;
                }
            }
            if (!attrs.isEmpty()) {
                if (attrs.get("magneturl") != null && !attrs.get("magneturl").isEmpty()
                        && r.magnet.isEmpty()) {
                    r.magnet = attrs.get("magneturl");
                }
                if (attrs.get("infohash") != null && !attrs.get("infohash").isEmpty()) {
                    r.infohash = attrs.get("infohash").toLowerCase(Locale.ROOT);
                }
                if (attrs.containsKey("seeders")) {
                    r.seeders = Matching.toInt(attrs.get("seeders"));
                }
                if (attrs.containsKey("peers") && r.seeders != null) {
                    final Integer peers = Matching.toInt(attrs.get("peers"));
                    if (peers != null) {
                        r.leechers = Math.max(0, peers - r.seeders);
                    }
                }
                if (attrs.get("size") != null && !attrs.get("size").isEmpty() && r.size == null) {
                    r.size = Matching.parseSize(attrs.get("size"));
                }
            }
            final List<Object[]> candidates = new ArrayList<>();
            if (enclosure != null) {
                candidates.add(new Object[]{true, enclosure});
            }
            for (final String h : links) {
                candidates.add(new Object[]{false, h});
            }
            for (final Object[] c : candidates) {
                final boolean isEnclosure = (Boolean) c[0];
                final String href = (String) c[1];
                if (href.toLowerCase(Locale.ROOT).startsWith("magnet:")) {
                    if (r.magnet.isEmpty()) {
                        r.magnet = href;
                    }
                } else if (r.torrentUrl.isEmpty() && (isEnclosure || !attrs.isEmpty()
                        || isTorrentUrl(href, "", ""))) {
                    r.torrentUrl = href;
                } else if (r.pageUrl.isEmpty()) {
                    r.pageUrl = href;
                }
            }
            if (!r.magnet.isEmpty() || !r.torrentUrl.isEmpty()) {
                results.add(Matching.finish(r));
            }
        }
        return results;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Searching
    //////////////////////////////////////////////////////////////////////////*/

    static List<TorrentResult> searchWeb(final Source src, final String query,
                                         final FinderSettings s) throws SourceException {
        final String tmpl = src.url == null ? "" : src.url.trim();
        if (tmpl.isEmpty()) {
            throw new SourceException("No address set for this source");
        }
        final int pages = Math.max(1, Math.min(src.pages, 10));
        final String pattern = src.follow == null ? "" : src.follow.trim();
        final int maxFollow = src.maxFollow != null && src.maxFollow > 0 ? src.maxFollow
                : s.maxFollow > 0 ? s.maxFollow : 8;
        final String name = src.displayName();
        final List<TorrentResult> results = new ArrayList<>();
        for (int page = 1; page <= pages; page++) {
            final String url = fillTemplate(tmpl, query, page);
            final Web.Page p;
            try {
                p = Web.fetch(url);
            } catch (final Web.FetchException e) {
                if (page == 1) {
                    throw new SourceException(e.getMessage());
                }
                break;
            } catch (final Web.MagnetRedirect m) {
                final TorrentResult r = new TorrentResult(name);
                r.magnet = m.uri;
                results.add(Matching.finish(r));
                break;
            }
            if (looksLikeFeed(p.body, p.contentType)) {
                results.addAll(parseFeed(p.body, name));
            } else if (PirateBay.looksLikeApi(p.body)) {
                results.addAll(PirateBay.parse(p.body, src, name));
            } else if (p.contentType.toLowerCase(Locale.ROOT).contains("json")) {
                throw new SourceException("This address returns JSON data, which isn't "
                        + "supported. Use the site's normal search page, or an RSS/Torznab feed.");
            } else {
                final Document doc = parseHtml(p);
                final List<TorrentResult> found = extractFromHtml(doc, p.url, name);
                if (!pattern.isEmpty() || found.isEmpty()) {
                    found.addAll(followDetails(doc, p.url, query, pattern, maxFollow,
                            s.minMatch, name));
                }
                results.addAll(found);
            }
            if (!tmpl.contains("{page")) {
                break;
            }
        }
        return results;
    }

    /** Sites that only show the magnet on each result's own page: open the matching ones. */
    private static List<TorrentResult> followDetails(final Document doc, final String base,
                                                     final String query, final String pattern,
                                                     final int limit, final double minMatch,
                                                     final String name) {
        final List<TorrentResult> out = new ArrayList<>();
        final Map<Element, Map<String, Integer>> headerCache = new IdentityHashMap<>();
        for (final Candidate c : detailCandidates(doc, base, query, pattern, limit, minMatch)) {
            List<TorrentResult> found;
            try {
                final Web.Page p = Web.fetch(c.url);
                found = extractFromHtml(parseHtml(p), p.url, name);
            } catch (final Web.FetchException e) {
                continue;
            } catch (final Web.MagnetRedirect m) {
                final TorrentResult r = new TorrentResult(name);
                r.magnet = m.uri;
                found = new ArrayList<>(Collections.singletonList(Matching.finish(r)));
            }
            if (found.isEmpty()) {
                continue;
            }
            final TorrentResult r = found.get(0);
            if (r.magnet.isEmpty() || !goodText(Matching.magnetName(r.magnet))) {
                final String t = c.text.replaceAll("\\s+$", "");
                if (goodText(c.text) && !t.endsWith("...") && !t.endsWith("…")) {
                    r.title = c.text;
                }
            }
            r.pageUrl = c.url;
            final Object[] stats = rowStats(listingContainer(c.a), headerCache);
            r.size = r.size != null ? r.size : (Long) stats[0];
            r.seeders = stats[1] != null ? (Integer) stats[1] : r.seeders;
            r.leechers = stats[2] != null ? (Integer) stats[2] : r.leechers;
            out.add(Matching.finish(r));
        }
        return out;
    }

    private static final String ARCHIVE_EXCLUDE = " AND NOT mediatype:collection AND NOT "
            + "collection:(inlibrary OR printdisabled OR lendinglibrary)";

    static List<TorrentResult> searchArchive(final Source src, final String query)
            throws SourceException {
        String q = "title:(" + query + ")" + ARCHIVE_EXCLUDE;
        final String mt = src.mediatype == null ? "" : src.mediatype.trim();
        if (!mt.isEmpty()) {
            q += " AND mediatype:(" + mt + ")";
        }
        final List<String[]> params = new ArrayList<>();
        params.add(new String[]{"q", q});
        for (final String fl : new String[]{"identifier", "title", "item_size", "mediatype",
                "downloads"}) {
            params.add(new String[]{"fl[]", fl});
        }
        params.add(new String[]{"sort[]", "downloads desc"});
        params.add(new String[]{"rows", "50"});
        params.add(new String[]{"page", "1"});
        params.add(new String[]{"output", "json"});
        final String url = "https://archive.org/advancedsearch.php?" + Web.urlencode(params);
        final JsonObject data;
        try {
            data = JsonParser.object().from(new String(Web.fetch(url).body,
                    StandardCharsets.UTF_8));
        } catch (final Web.FetchException e) {
            throw new SourceException(e.getMessage());
        } catch (final Web.MagnetRedirect | JsonParserException e) {
            throw new SourceException("Internet Archive sent back something unexpected");
        }
        final List<TorrentResult> results = new ArrayList<>();
        final JsonObject response = data.getObject("response");
        final JsonArray docs = response == null ? new JsonArray() : response.getArray("docs");
        for (final Object o : docs == null ? new JsonArray() : docs) {
            if (!(o instanceof JsonObject)) {
                continue;
            }
            final JsonObject d = (JsonObject) o;
            final String ident = d.getString("identifier");
            if (ident == null || ident.isEmpty()) {
                continue;
            }
            String title = ident;
            final Object t = d.get("title");
            if (t instanceof String && !((String) t).isEmpty()) {
                title = (String) t;
            } else if (t instanceof JsonArray && !((JsonArray) t).isEmpty()) {
                title = String.valueOf(((JsonArray) t).get(0));
            }
            final String id = Web.quote(ident);
            final TorrentResult r = new TorrentResult(
                    src.name == null || src.name.isEmpty() ? "Internet Archive" : src.name);
            r.title = title;
            r.torrentUrl = "https://archive.org/download/" + id + "/" + id + "_archive.torrent";
            r.pageUrl = "https://archive.org/details/" + id;
            final Object size = d.get("item_size");
            r.size = size instanceof Number ? Matching.parseSize(((Number) size).longValue())
                    : size instanceof String ? Matching.parseSize((String) size) : null;
            r.webseed = true;
            results.add(Matching.finish(r));
        }
        return results;
    }

    public static List<TorrentResult> search(final Source src, final String query,
                                             final FinderSettings s) throws SourceException {
        if ("archive".equals(src.type)) {
            return searchArchive(src, query);
        }
        if ("web".equals(src.type)) {
            return searchWeb(src, query, s);
        }
        throw new SourceException("Unknown kind of source: " + src.type);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Setting up a site: finding its search address
    //////////////////////////////////////////////////////////////////////////*/

    /** What {@link #detectSearch} found: the search address, the site's name, and a note. */
    public static final class Detected {
        public final String url;
        public final String name;
        public final String note;
        /** Sites built like The Pirate Bay: their trackers (one per line) and result page. */
        public final String trackers;
        public final String resultPage;

        Detected(final String url, final String name, final String note) {
            this(url, name, note, "", "");
        }

        Detected(final String url, final String name, final String note, final String trackers,
                 final String resultPage) {
            this.url = url;
            this.name = name;
            this.note = note;
            this.trackers = trackers;
            this.resultPage = resultPage;
        }
    }

    private static final Set<String> COMMON_SEARCH_NAMES = new HashSet<>(Arrays.asList(
            "q", "query", "search", "s", "keyword", "keywords", "term", "k", "search_query",
            "what"));

    /** Given a site's address, works out its search address (OpenSearch, then its search box). */
    public static Detected detectSearch(final String address) throws SourceException {
        String url = address.trim();
        if (!url.matches("(?i)^https?://.*")) {
            url = "https://" + url;
        }
        final Web.Page page;
        try {
            page = Web.fetch(url, 20_000, null, false);
        } catch (final Web.FetchException e) {
            throw new SourceException(e.getMessage());
        } catch (final Web.MagnetRedirect m) {
            throw new SourceException("That address leads to a magnet link, not a site.");
        }
        if (looksLikeFeed(page.body, page.contentType)) {
            return new Detected(page.url, "",
                    "That address is a feed. It will be read and filtered by your search words.");
        }
        final Document doc = parseHtml(page);
        String siteName = "";
        final Element title = doc.selectFirst("title");
        if (title != null) {
            siteName = text(title).split("\\s[-|–—:]\\s")[0];
            if (siteName.length() > 40) {
                siteName = siteName.substring(0, 40);
            }
        }
        // 1. a site built like The Pirate Bay: its search service, which its pages read with
        //    JavaScript (their search box leads to a page with no results in it)
        final PirateBay.Found tpb = PirateBay.find(page, doc);
        if (tpb != null) {
            final StringBuilder trackers = new StringBuilder();
            for (final String t : tpb.trackers) {
                trackers.append(trackers.length() == 0 ? "" : "\n").append(t);
            }
            final String host = Web.host(page.url).replaceFirst("^www\\.", "");
            return new Detected(tpb.url, host, "This site works like The Pirate Bay: its pages "
                    + "fill in their results with JavaScript, so its search service ("
                    + Web.host(tpb.url) + ") is read directly"
                    + (tpb.trackers.isEmpty() ? "." : ", with the site's own trackers."),
                    trackers.toString(), tpb.resultPage);
        }
        // 2. its OpenSearch description
        for (final Element link : descendants(doc, "link")) {
            if (!link.attr("type").toLowerCase(Locale.ROOT).contains("opensearchdescription")
                    || link.attr("href").isEmpty()) {
                continue;
            }
            try {
                final Web.Page osd = Web.fetch(Web.join(page.url, link.attr("href")), 20_000,
                        null, false);
                final org.w3c.dom.Element root = parseXml(osd.body).getDocumentElement();
                final List<org.w3c.dom.Element> els = new ArrayList<>();
                els.add(root);
                final NodeList all = root.getElementsByTagName("*");
                for (int i = 0; i < all.getLength(); i++) {
                    els.add((org.w3c.dom.Element) all.item(i));
                }
                for (final org.w3c.dom.Element u : els) {
                    final String type = u.getAttribute("type").isEmpty() ? "text/html"
                            : u.getAttribute("type");
                    if (!"url".equals(local(u)) || !type.contains("html")) {
                        continue;
                    }
                    String tmpl = u.getAttribute("template");
                    if (tmpl.contains("{searchTerms}")) {
                        tmpl = tmpl.replace("{searchTerms}", "{query}");
                        tmpl = tmpl.replaceAll("\\{startPage\\??\\}", "{page}");
                        tmpl = tmpl.replaceAll("[&?][^&?=]+=\\{[^}]+\\?\\}", "");
                        return new Detected(tmpl, siteName, "Found the site's search address.");
                    }
                }
            } catch (final Exception ignored) {
                // try the next one, then the search box
            }
        }
        // 3. its search box
        Element bestForm = null;
        Element bestInput = null;
        List<Element> bestInputs = null;
        int bestScore = -1;
        for (final Element form : descendants(doc, "form")) {
            final List<Element> inputs = new ArrayList<>();
            for (final Element i : descendants(form, "input")) {
                if (!i.attr("name").isEmpty()) {
                    inputs.add(i);
                }
            }
            for (final Element inp : inputs) {
                final String type = inp.attr("type").toLowerCase(Locale.ROOT);
                if (!type.isEmpty() && !"text".equals(type) && !"search".equals(type)) {
                    continue;
                }
                int score = 0;
                if ("search".equals(type)) {
                    score += 3;
                }
                if (COMMON_SEARCH_NAMES.contains(inp.attr("name").toLowerCase(Locale.ROOT))) {
                    score += 2;
                }
                if ((form.attr("action") + form.attr("id") + form.attr("class") + form.attr("role"))
                        .toLowerCase(Locale.ROOT).contains("search")) {
                    score += 2;
                }
                if ((inp.attr("placeholder") + inp.attr("id")).toLowerCase(Locale.ROOT)
                        .contains("search")) {
                    score += 1;
                }
                if (score > bestScore) {
                    bestForm = form;
                    bestInput = inp;
                    bestInputs = inputs;
                    bestScore = score;
                }
            }
        }
        if (bestForm == null) {
            throw new SourceException("Couldn't find a search box on that page. Search for "
                    + "something on the site, then paste the results page address here with "
                    + "{query} where your words go.");
        }
        if ("post".equalsIgnoreCase(bestForm.attr("method"))) {
            throw new SourceException("That site's search uses a form type this app can't drive. "
                    + "Search on the site, and if the results page address contains your words, "
                    + "paste it here with {query} in their place.");
        }
        final String action = Web.join(page.url, bestForm.attr("action").isEmpty() ? page.url
                : bestForm.attr("action"));
        final List<String[]> extra = new ArrayList<>();
        for (final Element i : bestInputs) {
            if (i == bestInput) {
                continue;
            }
            final String typ = i.attr("type").isEmpty() ? "text"
                    : i.attr("type").toLowerCase(Locale.ROOT);
            if ("hidden".equals(typ) || ("checkbox".equals(typ) || "radio".equals(typ))
                    && i.hasAttr("checked")) {
                extra.add(new String[]{i.attr("name"), i.attr("value")});
            }
        }
        for (final Element sel : descendants(bestForm, "select")) {
            if (sel.attr("name").isEmpty()) {
                continue;
            }
            Element opt = null;
            final List<Element> options = descendants(sel, "option");
            for (final Element o : options) {
                if (o.hasAttr("selected")) {
                    opt = o;
                    break;
                }
            }
            if (opt == null && !options.isEmpty()) {
                opt = options.get(0);
            }
            if (opt != null) {
                extra.add(new String[]{sel.attr("name"),
                        opt.hasAttr("value") ? opt.attr("value") : text(opt)});
            }
        }
        final String qs = Web.urlencode(extra);
        final String sep = action.contains("?") ? "&" : "?";
        final String tmpl = action + sep + (qs.isEmpty() ? "" : qs + "&")
                + Web.quote(bestInput.attr("name")) + "={query}";
        return new Detected(tmpl, siteName, "Found the site's search box.");
    }

    /** base64 without java.util.Base64 (Android 8+ only; NewPipe runs on 6). */
    static final class Base64Lite {
        private Base64Lite() {
        }

        static byte[] decode(final String in, final boolean urlSafe) {
            String s = in;
            while (s.length() % 4 != 0) {
                s += "=";
            }
            final String alphabet = urlSafe
                    ? "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
                    : "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
            final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            int buffer = 0;
            int bits = 0;
            for (final char c : s.toCharArray()) {
                if (c == '=') {
                    break;
                }
                final int v = alphabet.indexOf(c);
                if (v < 0) {
                    return null;
                }
                buffer = buffer << 6 | v;
                bits += 6;
                if (bits >= 8) {
                    bits -= 8;
                    out.write(buffer >> bits & 0xff);
                }
            }
            return out.toByteArray();
        }
    }
}
