package org.schabi.newpipe.extractor.services.home;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;

import org.schabi.newpipe.extractor.Image;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Home Media for NewPipe Sync's music player: every song in the server's music libraries with
 * what the player sorts and mixes by (genres from the files' tags, artist, album, year, when it
 * was added, how often and when you last played it), and where a song or an episode belongs (its
 * album, its show), for "Go to album" in a long-press menu.
 */
public final class HomeMusic {
    /** Songs asked for at a time. */
    static final int PAGE = 500;
    /** At most this many songs (a family's library fits). */
    static final int MOST = 20_000;

    private HomeMusic() {
    }

    /** One song on the server. */
    public static final class Track {
        public final String url;
        public final String name;
        public final String artist;
        public final String album;
        public final List<String> genres;
        public final int year;
        /** Epoch ms when the server got it, 0 if unknown. */
        public final long added;
        public final int plays;
        /** Epoch ms, 0 if never. */
        public final long lastPlayed;
        /** Seconds. */
        public final long duration;
        public final String thumbnail;
        /** "Artist · Album", as Home Media's lists show it. */
        public final String byline;

        Track(final JsonObject item) {
            this.url = HomeMediaConfig.itemUrl(item.getString("Id", ""));
            this.name = item.getString("Name", "");
            this.artist = item.getString("AlbumArtist",
                    HomeItems.firstOf(item.getArray("Artists")));
            this.album = item.getString("Album", "");
            final List<String> g = new ArrayList<>();
            final JsonArray genres = item.getArray("Genres");
            if (genres != null) {
                for (final Object o : genres) {
                    if (o instanceof String) {
                        g.add((String) o);
                    }
                }
            }
            this.genres = g;
            this.year = item.getInt("ProductionYear", 0);
            this.added = time(item.getString("DateCreated", ""));
            final JsonObject user = item.getObject("UserData");
            this.plays = user == null ? 0 : user.getInt("PlayCount", 0);
            this.lastPlayed = user == null ? 0 : time(user.getString("LastPlayedDate", ""));
            this.duration = HomeItems.seconds(item);
            final List<Image> images = HomeItems.images(item, false);
            this.thumbnail = images.isEmpty() ? "" : images.get(images.size() > 1 ? 1 : 0)
                    .getUrl();
            this.byline = HomeItems.byline(item, null);
        }
    }

    /** Every song in the server's music libraries, A–Z by artist and album. */
    public static List<Track> songs() throws IOException, ExtractionException {
        final List<Track> out = new ArrayList<>();
        final String uid = HomeMediaConfig.userId();
        for (int start = 0; start < MOST; start += PAGE) {
            final JsonObject page = HomeMediaConfig.getJson("/Items?userId=" + uid
                    + "&Recursive=true&IncludeItemTypes=Audio&EnableUserData=true"
                    + "&Fields=Genres,DateCreated,ProductionYear,ParentId"
                    + "&EnableImageTypes=Primary&ImageTypeLimit=1"
                    + "&SortBy=AlbumArtist,Album,ParentIndexNumber,IndexNumber,SortName"
                    + "&SortOrder=Ascending&Limit=" + PAGE + "&StartIndex=" + start);
            final JsonArray items = HomeMediaConfig.items(page);
            for (final Object o : items) {
                final JsonObject item = (JsonObject) o;
                if ("Audio".equals(item.getString("Type", ""))) {
                    out.add(new Track(item));
                }
            }
            if (items.size() < PAGE || start + PAGE >= page.getLong("TotalRecordCount", 0)) {
                break;
            }
        }
        return out;
    }

    /**
     * Where an item belongs: a song's album, an episode's show (other items: null). Network: not
     * on the main thread.
     *
     * @return {"album" or "show", its name, its address (opens as a playlist)}, or null
     */
    public static String[] parentOf(final String itemUrl) throws IOException, ExtractionException {
        final String id = HomeLibrary.itemId(itemUrl);
        if (id == null || id.isEmpty()) {
            return null;
        }
        final JsonObject item = HomeMediaConfig.getJson("/Items/" + id + "?userId="
                + HomeMediaConfig.userId() + "&Fields=ParentId");
        final String type = item.getString("Type", "");
        if (("Audio".equals(type) || "AudioBook".equals(type))
                && !item.getString("AlbumId", "").isEmpty()) {
            return new String[]{"album", item.getString("Album", ""),
                    HomeMediaConfig.listUrl(item.getString("AlbumId"))};
        }
        if ("Episode".equals(type) && !item.getString("SeriesId", "").isEmpty()) {
            return new String[]{"show", item.getString("SeriesName", ""),
                    HomeMediaConfig.listUrl(item.getString("SeriesId"))};
        }
        return null;
    }

    private static long time(final String iso) {
        if (iso == null || iso.isEmpty()) {
            return 0;
        }
        try {
            return OffsetDateTime.parse(iso).toInstant().toEpochMilli();
        } catch (final RuntimeException e) {
            try {
                // Jellyfin writes seven decimals and no zone at times: "2024-05-01T10:00:00.0000000Z"
                return OffsetDateTime.parse(iso.replaceAll("\\.(\\d{3})\\d+", ".$1")
                        + (iso.endsWith("Z") || iso.contains("+") ? "" : "Z"))
                        .toInstant().toEpochMilli();
            } catch (final RuntimeException e2) {
                return 0;
            }
        }
    }
}
