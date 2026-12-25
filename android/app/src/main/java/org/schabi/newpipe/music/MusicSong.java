package org.schabi.newpipe.music;

import java.util.ArrayList;
import java.util.List;

/**
 * One song in the music player's library: what the phone knows about it (NewPipe's playlists and
 * history, Home Media's music library, what was learned when it played) and what the sorting
 * decided ({@link MusicGenres#classify}). Plain Java, so android/music-test can check the sorting
 * and the mixes on a computer.
 */
public final class MusicSong {
    /** Home Media's service id (ServiceList, android/apply.py). */
    private static final int HOME_MEDIA = 5;

    public final int serviceId;
    public final String url;
    /** As the service gives it ("Coldplay - Yellow (Official Video)"). */
    public final String title;
    /** The channel, or Home Media's "Artist · Album". */
    public final String uploader;

    /** Seconds; -1 when unknown. */
    public long duration = -1;
    public String thumbnail = "";
    /** The service says it is sound only (Home Media songs, SoundCloud). */
    public boolean audioOnly;
    /** Home Media: the album and its artist. */
    public String album = "";
    public String albumArtist = "";
    /** Home Media: the genres in the file's tags. */
    public final List<String> serverGenres = new ArrayList<>();
    /** Learned when it played: the video's tags and its YouTube category ("Music"). */
    public final List<String> tags = new ArrayList<>();
    public String category = "";
    /** The names of your playlists that hold it. */
    public final List<String> playlists = new ArrayList<>();
    public int year;
    /** Grows with when it came into the library (the phone's own row number for it). */
    public long order;
    /** How often it played, and when last (epoch ms, 0 if never). */
    public int plays;
    public long lastPlayed;
    /** How often it was skipped in its first half (the music player's own log). */
    public int skips;
    /** Your own choice of genre: "" none, {@link MusicGenres#NOT_MUSIC}, or a genre's key. */
    public String override = "";
    /** Not one of yours: the radio found it ({@link MusicRadio}). */
    public boolean fresh;

    // what the sorting decided
    public boolean music;
    /** The genre's key ({@link MusicGenres}), "" when it isn't music. */
    public String genre = "";
    /** A holiday song's other genre ("hymns" for O Holy Night): which songs it sits next to. */
    public String base = "";
    /** How sure the sorting is, 0–1. */
    public double confidence;
    /** Who sings it and what it is called, without "(Official Video)" and the like. */
    public String artist = "";
    public String name = "";

    public MusicSong(final int serviceId, final String url, final String title,
                     final String uploader) {
        this.serviceId = serviceId;
        this.url = url == null ? "" : url;
        this.title = title == null ? "" : title;
        this.uploader = uploader == null ? "" : uploader;
    }

    /** The same for the same song: its service and address. */
    public String id() {
        return serviceId + " " + url;
    }

    /** You keep it: it is in a playlist of yours, or on Home Media. */
    public boolean saved() {
        return !playlists.isEmpty() || serviceId == HOME_MEDIA;
    }

    /**
     * You left it early every time it came, and never saved it: a song the radio tried on you
     * ({@link MusicRadio}) that you didn't want. It stays out of what the app picks for you.
     */
    public boolean passedOver() {
        return skips > 0 && skips >= plays && !saved();
    }

    /** The group it flows with in a mix: its genre, or for a holiday song also its kind. */
    public String flowGroup() {
        return MusicGenres.flowGroup(this);
    }

    @Override
    public String toString() {
        return "MusicSong[" + title + " / " + uploader + " → " + genre
                + (base.isEmpty() ? "" : "/" + base) + "]";
    }
}
