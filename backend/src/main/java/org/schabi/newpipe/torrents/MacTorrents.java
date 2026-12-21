package org.schabi.newpipe.torrents;

/**
 * NewPipe Desktop's door into Find torrents' engine (NewPipe Sync's code, shared as it is). Only
 * in the Mac engine (backend/), in the engine's package for its package-private helpers.
 */
public final class MacTorrents {
    private MacTorrents() {
    }

    /** Seconds between two requests to one site (the "picking" setting). */
    public static void setDelay(final double seconds) {
        Web.setDelay(seconds);
    }

    /** Words as Find torrents compares them (case, accents and punctuation set aside). */
    public static String norm(final String s) {
        return Matching.norm(s);
    }

    /** "1.4 GB". */
    public static String humanSize(final long bytes) {
        return Matching.humanSize(bytes);
    }

    /** A site's host name ("example.org"), for a source without a name. */
    public static String host(final String url) {
        return Web.host(url);
    }

    /**
     * What Home Media takes for a result, as on the phone (TorrentUi.linkFor): its magnet link,
     * its .torrent link, or, for other download links (a site's /download/123, which the laptop
     * might not be let in to), a magnet link made here from what that link gives. Network.
     */
    public static String linkFor(final TorrentResult r, final boolean plainTorrentLink) throws Exception {
        if (r.magnet != null && !r.magnet.isEmpty()) {
            return r.magnet;
        }
        if (r.torrentUrl == null || r.torrentUrl.isEmpty()) {
            throw new Exception("This result has no magnet or .torrent link.");
        }
        if (plainTorrentLink) {
            return r.torrentUrl;
        }
        final Web.TorrentLink t = Web.fetchTorrent(r.torrentUrl, r.pageUrl);
        if (t.magnet != null) {
            return t.magnet;
        }
        final Web.TorrentMeta meta = Web.torrentMeta(t.torrent);
        if (meta.infohash == null) {
            throw new Exception("That .torrent file couldn't be read.");
        }
        if (r.infohash == null) {
            r.infohash = meta.infohash;
        }
        return Web.magnetFor(meta, r.title);
    }
}
