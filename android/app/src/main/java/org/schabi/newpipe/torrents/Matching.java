package org.schabi.newpipe.torrents;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Matching results to what you asked for, filtering and ranking: Torrent Finder's matching.py.
 */
public final class Matching {
    static final Set<String> STOPWORDS = new HashSet<>(Arrays.asList(
            "the", "a", "an", "and", "of", "in", "on", "to", "for", "by", "with"));
    static final Pattern SIZE = Pattern.compile(
            "(\\d[\\d,]*(?:\\.\\d+)?)\\s*(TiB|TB|GiB|GB|MiB|MB|KiB|KB|kB|B|bytes)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern HEX40 =
            Pattern.compile("(?<![0-9a-fA-F])([0-9a-fA-F]{40})(?![0-9a-fA-F])");
    private static final Pattern WORD = Pattern.compile("[a-z0-9]+");
    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern INT = Pattern.compile("\\d[\\d,]*");
    private static final Pattern THOUSANDS = Pattern.compile("\\d{1,3}(,\\d{3})+");
    private static final Pattern SPACES = Pattern.compile("\\s+");
    private static final Pattern WORD_LIST_SPLIT = Pattern.compile("[,\\n;]");

    private Matching() {
    }

    static List<String> tokens(final String s) {
        String n = Normalizer.normalize(s == null ? "" : s, Normalizer.Form.NFKD);
        n = MARKS.matcher(n).replaceAll("").toLowerCase(Locale.ROOT);
        final List<String> out = new ArrayList<>();
        final Matcher m = WORD.matcher(n);
        while (m.find()) {
            out.add(m.group());
        }
        return out;
    }

    /** The words, lower case, with a space on each side: " the big film " (for word search). */
    static String norm(final String s) {
        return " " + String.join(" ", tokens(s)) + " ";
    }

    /** How many of the query's words (not counting "the", "of"…) are in the title, 0 to 1. */
    public static double matchScore(final String query, final String title) {
        final List<String> q = tokens(query);
        final List<String> core = new ArrayList<>();
        for (final String t : q) {
            if (!STOPWORDS.contains(t)) {
                core.add(t);
            }
        }
        final List<String> words = core.isEmpty() ? q : core;
        if (words.isEmpty()) {
            return 1.0;
        }
        final Set<String> have = new HashSet<>(tokens(title));
        int n = 0;
        for (final String t : words) {
            if (have.contains(t)) {
                n++;
            }
        }
        return (double) n / words.size();
    }

    /** "1.4 GB", "700 MiB", "1,234 KB" or plain bytes; null when there's no size in it. */
    public static Long parseSize(final String value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        final String s = value.trim();
        boolean digits = !s.isEmpty();
        for (int i = 0; i < s.length() && digits; i++) {
            digits = Character.isDigit(s.charAt(i));
        }
        if (digits) {
            try {
                return Long.parseLong(s);
            } catch (final NumberFormatException e) {
                return null;
            }
        }
        final Matcher m = SIZE.matcher(s);
        if (!m.find()) {
            return null;
        }
        String num = m.group(1);
        final char unit = Character.toLowerCase(m.group(2).charAt(0));
        if (num.contains(",") && num.contains(".")) {
            num = num.replace(",", "");
        } else if (num.contains(",")) {
            num = THOUSANDS.matcher(num).matches() ? num.replace(",", "") : num.replace(',', '.');
        }
        final double n;
        try {
            n = Double.parseDouble(num);
        } catch (final NumberFormatException e) {
            return null;
        }
        final long mult;
        switch (unit) {
            case 'k':
                mult = 1024L;
                break;
            case 'm':
                mult = 1024L * 1024;
                break;
            case 'g':
                mult = 1024L * 1024 * 1024;
                break;
            case 't':
                mult = 1024L * 1024 * 1024 * 1024;
                break;
            default:
                mult = 1;
        }
        return (long) (n * mult);
    }

    public static Long parseSize(final long value) {
        return value >= 0 ? value : null;
    }

    public static String humanSize(final Long bytes) {
        if (bytes == null) {
            return "";
        }
        double n = bytes;
        final String[] units = {"B", "KB", "MB", "GB", "TB"};
        for (final String unit : units) {
            if (n < 1024 || "TB".equals(unit)) {
                return "B".equals(unit) ? String.format(Locale.ROOT, "%.0f B", n)
                        : String.format(Locale.ROOT, "%.1f %s", n, unit);
            }
            n /= 1024;
        }
        return "";
    }

    /** The first whole number in it ("1,204 seeders" → 1204), or null. */
    public static Integer toInt(final String value) {
        if (value == null) {
            return null;
        }
        final Matcher m = INT.matcher(value);
        if (!m.find()) {
            return null;
        }
        try {
            return Integer.parseInt(m.group().replace(",", ""));
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    /** A magnet link's parameters, decoded (several "tr", for example, in order). */
    static Map<String, List<String>> magnetParams(final String magnet) {
        final Map<String, List<String>> out = new HashMap<>();
        if (magnet == null) {
            return out;
        }
        final int q = magnet.indexOf('?');
        if (q < 0) {
            return out;
        }
        String query = magnet.substring(q + 1);
        final int hash = query.indexOf('#');
        if (hash >= 0) {
            query = query.substring(0, hash);
        }
        for (final String pair : query.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            final int eq = pair.indexOf('=');
            final String k = eq < 0 ? pair : pair.substring(0, eq);
            final String v = eq < 0 ? "" : pair.substring(eq + 1);
            try {
                out.computeIfAbsent(URLDecoder.decode(k, "UTF-8"), x -> new ArrayList<>())
                        .add(URLDecoder.decode(v, "UTF-8"));
            } catch (final UnsupportedEncodingException | IllegalArgumentException e) {
                // a broken %-escape: skip this parameter, as Python's parse_qs would
            }
        }
        return out;
    }

    /** The info hash in a magnet link, 40 lower-case hex digits (base32 ones converted). */
    public static String infohashFromMagnet(final String magnet) {
        for (final String xt : magnetParams(magnet).getOrDefault("xt",
                Collections.emptyList())) {
            if (xt.toLowerCase(Locale.ROOT).startsWith("urn:btih:")) {
                final String h = xt.substring(9);
                if (h.length() == 40) {
                    return h.toLowerCase(Locale.ROOT);
                }
                if (h.length() == 32) {
                    final byte[] raw = base32(h.toUpperCase(Locale.ROOT));
                    return raw == null ? null : hex(raw);
                }
            }
        }
        return null;
    }

    /** A magnet link's own name for what it fetches ("dn="), or "". */
    public static String magnetName(final String magnet) {
        final List<String> dn = magnetParams(magnet).get("dn");
        return dn == null || dn.isEmpty() ? "" : dn.get(0).trim();
    }

    static String infohashFromText(final String s) {
        final Matcher m = HEX40.matcher(s == null ? "" : s);
        return m.find() ? m.group(1).toLowerCase(Locale.ROOT) : null;
    }

    /** Fills what can be worked out: the info hash, and a title when the page gave none. */
    static TorrentResult finish(final TorrentResult r) {
        if (!r.magnet.isEmpty() && r.infohash == null) {
            r.infohash = infohashFromMagnet(r.magnet);
        }
        if (r.infohash == null && !r.torrentUrl.isEmpty()) {
            r.infohash = infohashFromText(r.torrentUrl);
        }
        if (r.title.isEmpty() && !r.magnet.isEmpty()) {
            r.title = magnetName(r.magnet);
        }
        if (r.title.isEmpty() && !r.torrentUrl.isEmpty()) {
            String path = Web.path(r.torrentUrl);
            path = path.substring(path.lastIndexOf('/') + 1);
            r.title = path.replace(".torrent", "");
        }
        r.title = SPACES.matcher(r.title == null ? "" : r.title).replaceAll(" ").trim();
        return r;
    }

    /** "a, b; c" or one per line → [a, b, c]. */
    static List<String> splitWords(final String s) {
        final List<String> out = new ArrayList<>();
        for (final String w : WORD_LIST_SPLIT.split(s == null ? "" : s)) {
            if (!w.trim().isEmpty()) {
                out.add(w.trim());
            }
        }
        return out;
    }

    private static String key(final TorrentResult r) {
        if (r.infohash != null && !r.infohash.isEmpty()) {
            return r.infohash;
        }
        for (final String k : new String[]{r.magnet, r.torrentUrl, r.pageUrl, r.title}) {
            if (k != null && !k.isEmpty()) {
                return k;
            }
        }
        return null;
    }

    /** One result per torrent: what several sources found is merged into one. */
    static List<TorrentResult> dedupe(final List<TorrentResult> results) {
        final Map<String, TorrentResult> seen = new HashMap<>();
        final List<TorrentResult> out = new ArrayList<>();
        for (final TorrentResult r : results) {
            final String k = key(r);
            if (k == null) {
                continue;
            }
            final TorrentResult a = seen.get(k);
            if (a == null) {
                seen.put(k, r);
                out.add(r);
                continue;
            }
            if (a.magnet.isEmpty() && !r.magnet.isEmpty()) {
                a.magnet = r.magnet;
            }
            if (a.torrentUrl.isEmpty() && !r.torrentUrl.isEmpty()) {
                a.torrentUrl = r.torrentUrl;
            }
            if (a.pageUrl.isEmpty() && !r.pageUrl.isEmpty()) {
                a.pageUrl = r.pageUrl;
            }
            if (a.size == null && r.size != null) {
                a.size = r.size;
            }
            if (a.date.isEmpty() && !r.date.isEmpty()) {
                a.date = r.date;
            }
            if (r.seeders != null && (a.seeders == null || r.seeders > a.seeders)) {
                a.seeders = r.seeders;
            }
            if (r.leechers != null && (a.leechers == null || r.leechers > a.leechers)) {
                a.leechers = r.leechers;
            }
            if (!r.source.isEmpty()
                    && !Arrays.asList(a.source.split(", ")).contains(r.source)) {
                a.source = a.source + ", " + r.source;
            }
        }
        return out;
    }

    /** Seeders, counting an Internet Archive item (always seeded by its servers) as 25 more. */
    static int effectiveSeeders(final TorrentResult r) {
        if (r.seeders != null) {
            return r.seeders + (r.webseed ? 25 : 0);
        }
        return r.webseed ? 25 : 0;
    }

    /** Ranked results, and how many the filters hid. */
    public static final class Ranked {
        public final List<TorrentResult> results;
        public final int hidden;

        Ranked(final List<TorrentResult> results, final int hidden) {
            this.results = results;
            this.hidden = hidden;
        }
    }

    /**
     * Filters (left-out words, largest size, fewest seeders), then sorts: good enough to pick
     * first, then most preferred words, then every word there, then seeders, then match.
     */
    public static Ranked rank(final List<TorrentResult> results, final String query,
                              final FinderSettings s) {
        final List<String> prefer = new ArrayList<>();
        for (final String w : splitWords(s.preferWords)) {
            prefer.add(norm(w));
        }
        final List<String> exclude = new ArrayList<>();
        for (final String w : splitWords(s.excludeWords)) {
            exclude.add(norm(w));
        }
        final double maxBytes = s.maxSizeGb * 1024 * 1024 * 1024;
        final int minSeeds = Math.max(0, s.minSeeders);
        final List<TorrentResult> out = new ArrayList<>();
        int hidden = 0;
        for (final TorrentResult r : dedupe(results)) {
            final String t = norm(r.title);
            boolean excluded = false;
            for (final String w : exclude) {
                if (!w.trim().isEmpty() && t.contains(w)) {
                    excluded = true;
                    break;
                }
            }
            if (excluded) {
                hidden++;
                continue;
            }
            if (maxBytes > 0 && r.size != null && r.size > maxBytes) {
                hidden++;
                continue;
            }
            if (minSeeds > 0 && r.seeders != null && r.seeders < minSeeds && !r.webseed) {
                hidden++;
                continue;
            }
            r.match = Math.round(matchScore(query, r.title) * 1000) / 1000.0;
            int p = 0;
            for (final String w : prefer) {
                if (!w.trim().isEmpty() && t.contains(w)) {
                    p++;
                }
            }
            r.prefer = p;
            r.eligible = r.match >= s.minMatch - 1e-9 && r.hasLink();
            out.add(r);
        }
        out.sort((a, b) -> {
            int c = Boolean.compare(b.eligible, a.eligible);
            if (c == 0) {
                c = Integer.compare(b.prefer, a.prefer);
            }
            if (c == 0) {
                c = Boolean.compare(b.match >= 0.999, a.match >= 0.999);
            }
            if (c == 0) {
                c = Integer.compare(effectiveSeeders(b), effectiveSeeders(a));
            }
            if (c == 0) {
                c = Double.compare(b.match, a.match);
            }
            return c;
        });
        return new Ranked(out, hidden);
    }

    private static final String B32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    private static byte[] base32(final String s) {
        if (s.length() % 8 != 0) {
            return null;
        }
        final byte[] out = new byte[s.length() * 5 / 8];
        int buffer = 0;
        int bits = 0;
        int i = 0;
        for (final char c : s.toCharArray()) {
            final int v = B32.indexOf(c);
            if (v < 0) {
                return null;
            }
            buffer = buffer << 5 | v;
            bits += 5;
            if (bits >= 8) {
                out[i++] = (byte) (buffer >> bits - 8 & 0xff);
                bits -= 8;
            }
        }
        return out;
    }

    static String hex(final byte[] raw) {
        final StringBuilder sb = new StringBuilder(raw.length * 2);
        for (final byte b : raw) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }
}
