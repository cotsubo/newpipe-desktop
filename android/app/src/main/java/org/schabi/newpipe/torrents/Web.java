package org.schabi.newpipe.torrents;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * Reading sites: browser-like requests, a polite pause between requests to the same site, a
 * five-minute cache, and redirects to magnet links caught (Jackett's /dl/ links). Torrent
 * Finder's fetch.py, plus small address helpers.
 */
public final class Web {
    static final String UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) "
            + "Chrome/131.0 Safari/537.36";
    private static final int MAX_BYTES = 12 * 1024 * 1024;
    private static final long CACHE_MS = 300_000;
    private static final int MAX_REDIRECTS = 8;

    private static volatile long delayMs = 1000;
    private static final Map<String, Object> HOST_LOCKS = new ConcurrentHashMap<>();
    private static final Map<String, Long> HOST_LAST = new ConcurrentHashMap<>();
    private static final Map<String, Cached> CACHE = new LinkedHashMap<>();
    private static final CookieManager COOKIES =
            new CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER);

    private Web() {
    }

    /** A fetched page: where it ended up, its bytes and its content type. */
    public static final class Page {
        public final String url;
        public final byte[] body;
        public final String contentType;

        Page(final String url, final byte[] body, final String contentType) {
            this.url = url;
            this.body = body;
            this.contentType = contentType == null ? "" : contentType;
        }
    }

    private static final class Cached {
        final long at;
        final Page page;

        Cached(final long at, final Page page) {
            this.at = at;
            this.page = page;
        }
    }

    /** Something went wrong reading a site, said so a person understands it. */
    public static final class FetchException extends Exception {
        public FetchException(final String message) {
            super(message);
        }
    }

    /** The address sent us to a magnet link instead of a page or a file. */
    public static final class MagnetRedirect extends Exception {
        public final String uri;

        MagnetRedirect(final String uri) {
            super(uri);
            this.uri = uri;
        }
    }

    static void setDelay(final double seconds) {
        delayMs = (long) (Math.max(0, seconds) * 1000);
    }

    private static void waitTurn(final String host) throws FetchException {
        final Object lock = HOST_LOCKS.computeIfAbsent(host, h -> new Object());
        synchronized (lock) {
            final long last = HOST_LAST.getOrDefault(host, 0L);
            final long wait = last + delayMs - System.currentTimeMillis();
            if (wait > 0) {
                try {
                    Thread.sleep(wait);
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new FetchException("Stopped");
                }
            }
            HOST_LAST.put(host, System.currentTimeMillis());
        }
    }

    public static Page fetch(final String url) throws FetchException, MagnetRedirect {
        return fetch(url, 20_000, null, true);
    }

    /** Fetches a page (following redirects). Throws MagnetRedirect when one leads to a magnet. */
    public static Page fetch(final String url, final int timeoutMs,
                             final Map<String, String> headers, final boolean useCache)
            throws FetchException, MagnetRedirect {
        if (useCache) {
            synchronized (CACHE) {
                final Cached hit = CACHE.get(url);
                if (hit != null && System.currentTimeMillis() - hit.at < CACHE_MS) {
                    return hit.page;
                }
            }
        }
        String current = url;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            final URL u;
            try {
                u = new URL(current);
            } catch (final MalformedURLException e) {
                throw new FetchException("Not a web address: " + current);
            }
            final String scheme = u.getProtocol().toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                throw new FetchException("Not a web address: " + current);
            }
            final String host = u.getHost();
            waitTurn(host);
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) u.openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(timeoutMs);
                c.setReadTimeout(timeoutMs);
                c.setRequestProperty("User-Agent", UA);
                c.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;"
                        + "q=0.9,application/json;q=0.8,*/*;q=0.7");
                c.setRequestProperty("Accept-Language", "en-US,en;q=0.8");
                c.setRequestProperty("Accept-Encoding", "gzip, deflate");
                if (headers != null) {
                    for (final Map.Entry<String, String> h : headers.entrySet()) {
                        c.setRequestProperty(h.getKey(), h.getValue());
                    }
                }
                addCookies(c, u);
                final int code = c.getResponseCode();
                keepCookies(c, u);
                if (code >= 300 && code < 400) {
                    final String loc = c.getHeaderField("Location");
                    if (loc == null || loc.isEmpty()) {
                        throw new FetchException("HTTP " + code + " from " + host);
                    }
                    if (loc.toLowerCase(Locale.ROOT).startsWith("magnet:")) {
                        throw new MagnetRedirect(loc);
                    }
                    current = join(current, loc);
                    continue;
                }
                if (code == 403 || code == 429 || code == 503) {
                    throw new FetchException("The site refused the request (HTTP " + code
                            + "). It may be behind bot protection such as Cloudflare. Adding it "
                            + "through Jackett or Prowlarr (with FlareSolverr) usually works.");
                }
                if (code >= 400) {
                    throw new FetchException("HTTP " + code + " from " + host);
                }
                final byte[] body = decode(read(c.getInputStream()),
                        c.getHeaderField("Content-Encoding"));
                final Page page = new Page(c.getURL().toString(), body, c.getContentType());
                if (useCache) {
                    synchronized (CACHE) {
                        if (CACHE.size() > 200) {
                            CACHE.clear();
                        }
                        CACHE.put(url, new Cached(System.currentTimeMillis(), page));
                    }
                }
                return page;
            } catch (final UnknownHostException e) {
                throw new FetchException("Couldn't reach " + host + ": no such site (or no "
                        + "internet)");
            } catch (final SocketTimeoutException e) {
                throw new FetchException(host + " took too long to answer");
            } catch (final IOException e) {
                throw new FetchException("Network error talking to " + host + ": "
                        + e.getMessage());
            } finally {
                if (c != null) {
                    c.disconnect();
                }
            }
        }
        throw new FetchException("Too many redirects from " + url);
    }

    private static void addCookies(final HttpURLConnection c, final URL u) {
        try {
            final Map<String, List<String>> got = COOKIES.get(u.toURI(),
                    Collections.<String, List<String>>emptyMap());
            for (final Map.Entry<String, List<String>> e : got.entrySet()) {
                if (!e.getValue().isEmpty()) {
                    c.setRequestProperty(e.getKey(), String.join("; ", e.getValue()));
                }
            }
        } catch (final IOException | URISyntaxException | IllegalArgumentException ignored) {
            // no cookies, then
        }
    }

    private static void keepCookies(final HttpURLConnection c, final URL u) {
        try {
            final Map<String, List<String>> fields = new HashMap<>();
            for (final Map.Entry<String, List<String>> e : c.getHeaderFields().entrySet()) {
                if (e.getKey() != null) {
                    fields.put(e.getKey(), e.getValue());
                }
            }
            COOKIES.put(u.toURI(), fields);
        } catch (final IOException | URISyntaxException | IllegalArgumentException ignored) {
            // not kept
        }
    }

    private static byte[] read(final InputStream in) throws IOException {
        try (InputStream s = in) {
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            final byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = s.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > MAX_BYTES) {
                    break;
                }
            }
            return out.toByteArray();
        }
    }

    private static byte[] decode(final byte[] raw, final String encoding) {
        final String enc = encoding == null ? "" : encoding.toLowerCase(Locale.ROOT);
        try {
            if ("gzip".equals(enc) || raw.length > 1 && (raw[0] & 0xff) == 0x1f
                    && (raw[1] & 0xff) == 0x8b) {
                return read(new GZIPInputStream(new java.io.ByteArrayInputStream(raw)));
            }
            if ("deflate".equals(enc)) {
                try {
                    return read(new InflaterInputStream(new java.io.ByteArrayInputStream(raw)));
                } catch (final IOException e) {
                    return read(new InflaterInputStream(new java.io.ByteArrayInputStream(raw),
                            new Inflater(true)));
                }
            }
        } catch (final IOException e) {
            return raw;
        }
        return raw;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // .torrent files
    //////////////////////////////////////////////////////////////////////////*/

    static boolean isTorrentData(final byte[] data) {
        if (data == null || data.length == 0 || data[0] != 'd') {
            return false;
        }
        final int end = Math.min(data.length, 65536 * 4);
        final byte[] needle = "4:info".getBytes(StandardCharsets.US_ASCII);
        outer:
        for (int i = 0; i + needle.length <= end; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (data[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    /** What a .torrent file holds: its info hash, name and trackers. */
    public static final class TorrentMeta {
        public String infohash;
        public String name;
        public final List<String> trackers = new ArrayList<>();
    }

    /** Reads a .torrent file's info hash (SHA-1 of its "info"), name and trackers. */
    static TorrentMeta torrentMeta(final byte[] data) {
        final TorrentMeta meta = new TorrentMeta();
        try {
            if (data[0] != 'd') {
                return meta;
            }
            int i = 1;
            while (data[i] != 'e') {
                final int[] key = bString(data, i);
                final String k = new String(data, key[0], key[1] - key[0], StandardCharsets.UTF_8);
                final int vStart = key[2];
                final int vEnd = bSkip(data, vStart);
                if ("info".equals(k)) {
                    final MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
                    sha1.update(data, vStart, vEnd - vStart);
                    meta.infohash = Matching.hex(sha1.digest());
                    meta.name = infoName(data, vStart);
                } else if ("announce".equals(k) && Character.isDigit(data[vStart])) {
                    final int[] s = bString(data, vStart);
                    meta.trackers.add(new String(data, s[0], s[1] - s[0], StandardCharsets.UTF_8));
                } else if ("announce-list".equals(k) && data[vStart] == 'l') {
                    int j = vStart + 1;
                    while (data[j] != 'e') {
                        if (data[j] == 'l') {
                            int t = j + 1;
                            while (data[t] != 'e') {
                                if (Character.isDigit(data[t])) {
                                    final int[] s = bString(data, t);
                                    final String tr = new String(data, s[0], s[1] - s[0],
                                            StandardCharsets.UTF_8);
                                    if (!meta.trackers.contains(tr)) {
                                        meta.trackers.add(tr);
                                    }
                                }
                                t = bSkip(data, t);
                            }
                        }
                        j = bSkip(data, j);
                    }
                }
                i = vEnd;
            }
        } catch (final RuntimeException | NoSuchAlgorithmException e) {
            // not a readable .torrent: keep what was read
        }
        return meta;
    }

    private static String infoName(final byte[] data, final int infoStart) {
        int j = infoStart + 1;
        while (data[j] != 'e') {
            final int[] key = bString(data, j);
            final String k = new String(data, key[0], key[1] - key[0], StandardCharsets.UTF_8);
            final int vStart = key[2];
            if ("name".equals(k) && Character.isDigit(data[vStart])) {
                final int[] s = bString(data, vStart);
                return new String(data, s[0], s[1] - s[0], StandardCharsets.UTF_8);
            }
            j = bSkip(data, vStart);
        }
        return null;
    }

    /** A bencoded string at i: {start of its bytes, end of its bytes, index after it}. */
    private static int[] bString(final byte[] data, final int i) {
        int colon = i;
        while (data[colon] != ':') {
            colon++;
        }
        final int len = Integer.parseInt(new String(data, i, colon - i, StandardCharsets.US_ASCII));
        return new int[]{colon + 1, colon + 1 + len, colon + 1 + len};
    }

    /** The index just past the bencoded value starting at i. */
    private static int bSkip(final byte[] data, final int i) {
        final byte c = data[i];
        if (c == 'i') {
            int j = i;
            while (data[j] != 'e') {
                j++;
            }
            return j + 1;
        }
        if (c == 'l' || c == 'd') {
            int j = i + 1;
            while (data[j] != 'e') {
                j = bSkip(data, j);
            }
            return j + 1;
        }
        return bString(data, i)[2];
    }

    /** A .torrent link's contents: either the file's bytes, or the magnet link it led to. */
    public static final class TorrentLink {
        public final byte[] torrent;
        public final String magnet;

        TorrentLink(final byte[] torrent, final String magnet) {
            this.torrent = torrent;
            this.magnet = magnet;
        }
    }

    /** Downloads a .torrent link: the file, or the magnet link the site sends instead. */
    public static TorrentLink fetchTorrent(final String url, final String referer)
            throws FetchException {
        final Map<String, String> h = new HashMap<>();
        h.put("Accept", "application/x-bittorrent,*/*");
        if (referer != null && !referer.isEmpty()) {
            h.put("Referer", referer);
        }
        final Page page;
        try {
            page = fetch(url, 30_000, h, false);
        } catch (final MagnetRedirect m) {
            return new TorrentLink(null, m.uri);
        }
        if (isTorrentData(page.body)) {
            return new TorrentLink(page.body, null);
        }
        final String text = new String(page.body, 0, Math.min(2000, page.body.length),
                StandardCharsets.UTF_8).trim();
        if (text.toLowerCase(Locale.ROOT).startsWith("magnet:")) {
            return new TorrentLink(null, text.split("\\s+")[0]);
        }
        throw new FetchException("That link returned a web page instead of a .torrent file "
                + "(the site may need you to be logged in).");
    }

    /** A magnet link for a .torrent file's contents: its info hash, name and trackers. */
    static String magnetFor(final TorrentMeta meta, final String fallbackName) {
        final StringBuilder sb = new StringBuilder("magnet:?xt=urn:btih:").append(meta.infohash);
        final String name = meta.name != null && !meta.name.isEmpty() ? meta.name : fallbackName;
        if (name != null && !name.isEmpty()) {
            sb.append("&dn=").append(quotePlus(name));
        }
        for (final String tr : meta.trackers) {
            sb.append("&tr=").append(quotePlus(tr));
        }
        return sb.toString();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Addresses
    //////////////////////////////////////////////////////////////////////////*/

    /** urljoin: a link on a page, made absolute. */
    static String join(final String base, final String href) {
        try {
            return new URL(new URL(base), href.trim()).toString();
        } catch (final MalformedURLException e) {
            return href.trim();
        }
    }

    static String host(final String url) {
        try {
            final String h = new URL(url).getHost();
            final int port = new URL(url).getPort();
            return port < 0 ? h : h + ":" + port;
        } catch (final MalformedURLException e) {
            return "";
        }
    }

    static String scheme(final String url) {
        final int c = url == null ? -1 : url.indexOf(':');
        return c <= 0 ? "" : url.substring(0, c).toLowerCase(Locale.ROOT);
    }

    /** The path part, %-decoded. */
    static String path(final String url) {
        try {
            return unquote(new URL(url).getPath());
        } catch (final MalformedURLException e) {
            try {
                final String p = new URI(url).getPath();
                return p == null ? "" : p;
            } catch (final URISyntaxException e2) {
                return "";
            }
        }
    }

    /** The query part, %-decoded. */
    static String query(final String url) {
        try {
            final String q = new URL(url).getQuery();
            return q == null ? "" : unquote(q);
        } catch (final MalformedURLException e) {
            return "";
        }
    }

    static String unquote(final String s) {
        try {
            // like Python's unquote: "+" stays "+"
            return URLDecoder.decode(s.replace("+", "%2B"), "UTF-8");
        } catch (final UnsupportedEncodingException | IllegalArgumentException e) {
            return s;
        }
    }

    /** Python's quote_plus: spaces become "+". */
    static String quotePlus(final String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (final UnsupportedEncodingException e) {
            return s;
        }
    }

    /** Python's quote(s, safe=""): spaces become "%20", "/" is encoded too. */
    static String quote(final String s) {
        return quotePlus(s).replace("+", "%20");
    }

    /** Python's urlencode of name/value pairs. */
    static String urlencode(final List<String[]> pairs) {
        final StringBuilder sb = new StringBuilder();
        for (final String[] p : pairs) {
            if (sb.length() > 0) {
                sb.append('&');
            }
            sb.append(quotePlus(p[0])).append('=').append(quotePlus(p[1]));
        }
        return sb.toString();
    }
}
