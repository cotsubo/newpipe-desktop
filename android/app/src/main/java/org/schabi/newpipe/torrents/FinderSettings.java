package org.schabi.newpipe.torrents;

/** Picking the best match, and how politely to read sites: Torrent Finder's settings. */
public final class FinderSettings {
    /** How many of your words must be in a name: 1 all, 0.75 most, 0.5 half. */
    public double minMatch = 1.0;
    public int minSeeders = 1;
    /** Largest size in GB; 0 means any size. */
    public double maxSizeGb = 0;
    /** Names with these words come first (comma, semicolon or one per line). */
    public String preferWords = "";
    /** Names with these words are left out. */
    public String excludeWords = "";
    /** Lists: don't search an item, or pick a torrent, that was saved before. */
    public boolean skipDownloaded = true;
    /** Seconds between two requests to the same site. */
    public double requestDelay = 1.0;
    /** Most result pages to open on sites that only show the magnet on each result's page. */
    public int maxFollow = 8;
}
