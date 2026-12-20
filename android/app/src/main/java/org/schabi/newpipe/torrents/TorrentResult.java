package org.schabi.newpipe.torrents;

/**
 * One thing a source found: a magnet link and/or a .torrent link, with what the page said about
 * it. Filled by {@link Sources}, ranked by {@link Matching#rank}.
 */
public final class TorrentResult {
    public String title = "";
    public String magnet = "";
    public String torrentUrl = "";
    public String pageUrl = "";
    /** Bytes, or null when the page didn't say. */
    public Long size;
    public Integer seeders;
    public Integer leechers;
    /** The source's name; several when more than one source found it ("A, B"). */
    public String source = "";
    public String infohash;
    /** Internet Archive items: their servers seed every torrent, so they always download. */
    public boolean webseed;
    public String date = "";

    // set by Matching.rank
    /** How many of the searched words are in the title, 0 to 1. */
    public double match;
    /** How many of the preferred words are in the title. */
    public int prefer;
    /** Good enough to pick: matches well enough and has something to download. */
    public boolean eligible;

    // set by the search and the screen
    /** Saved before (its info hash is in the history). */
    public boolean seen;
    /** Saved now, by hand or as the best match. */
    public boolean picked;

    public TorrentResult() {
    }

    public TorrentResult(final String source) {
        this.source = source == null ? "" : source;
    }

    /** What to hand on: the magnet link if there is one, else the .torrent link. */
    public String link() {
        return magnet != null && !magnet.isEmpty() ? magnet : torrentUrl;
    }

    public boolean hasLink() {
        return magnet != null && !magnet.isEmpty() || torrentUrl != null && !torrentUrl.isEmpty();
    }
}
