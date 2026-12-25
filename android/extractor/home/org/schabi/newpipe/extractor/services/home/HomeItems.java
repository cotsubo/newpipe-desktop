package org.schabi.newpipe.extractor.services.home;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;

import org.schabi.newpipe.extractor.Image;
import org.schabi.newpipe.extractor.MultiInfoItemsCollector;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.localization.DateWrapper;
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItemExtractor;
import org.schabi.newpipe.extractor.stream.Description;
import org.schabi.newpipe.extractor.stream.StreamInfoItemExtractor;
import org.schabi.newpipe.extractor.stream.StreamInfoItemsCollector;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.extractor.utils.Utils;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import javax.annotation.Nonnull;

/** Turns the server's item descriptions (JSON) into NewPipe list items. */
final class HomeItems {
    /** Ask the server for these with every list, so the items below have what they need. */
    static final String FIELDS = "Fields=Overview,ParentId,ChildCount,RecursiveItemCount,"
            + "ProductionYear,PremiereDate,OfficialRating,Genres,Studios"
            + "&EnableImageTypes=Primary,Thumb,Backdrop&ImageTypeLimit=1";

    private static final Set<String> STREAMS = Set.of(
            "Movie", "Video", "Episode", "MusicVideo", "Audio", "AudioBook", "Trailer");
    private static final Set<String> AUDIO = Set.of("Audio", "AudioBook");
    private static final Set<String> LISTS = Set.of("Series", "Season", "BoxSet", "MusicAlbum",
            "Playlist", "Folder", "CollectionFolder", "UserView", "PhotoAlbum");

    private HomeItems() {
    }

    static boolean isStream(final JsonObject item) {
        return STREAMS.contains(item.getString("Type", ""));
    }

    static boolean isList(final JsonObject item) {
        final String type = item.getString("Type", "");
        return LISTS.contains(type) && !"PhotoAlbum".equals(type);
    }

    static boolean isAudio(final JsonObject item) {
        return AUDIO.contains(item.getString("Type", ""));
    }

    static long seconds(final JsonObject item) {
        return item.getLong("RunTimeTicks", 0) / 10_000_000L;
    }

    /** Adds every playable item and list in {@code items} to a mixed collector. */
    static void collect(final MultiInfoItemsCollector collector, final JsonArray items,
                        final String courseName) {
        for (final Object o : items) {
            final JsonObject item = (JsonObject) o;
            if (isStream(item)) {
                collector.commit(new StreamItem(item, courseName));
            } else if (isList(item)) {
                collector.commit(new ListItem(item));
            }
        }
    }

    static void collectStreams(final StreamInfoItemsCollector collector, final JsonArray items,
                               final String courseName) {
        for (final Object o : items) {
            final JsonObject item = (JsonObject) o;
            if (isStream(item)) {
                collector.commit(new StreamItem(item, courseName));
            }
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Pictures
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * Pictures for an item, wide ones first when {@code wide} (list rows and the player are
     * 16:9): a movie's landscape "Thumb" or backdrop rather than its poster.
     */
    @Nonnull
    static List<Image> images(final JsonObject item, final boolean wide) {
        final String id = item.getString("Id", "");
        final JsonObject tags = item.getObject("ImageTags");
        final JsonArray backdrops = item.getArray("BackdropImageTags");
        final List<String[]> choices = new ArrayList<>();   // {item id, type, tag}
        final String[] primary = tags.has("Primary")
                ? new String[]{id, "Primary", tags.getString("Primary")} : null;
        final String[] thumb = tags.has("Thumb")
                ? new String[]{id, "Thumb", tags.getString("Thumb")} : null;
        final String[] backdrop = backdrops != null && !backdrops.isEmpty()
                ? new String[]{id, "Backdrop", backdrops.getString(0)} : null;
        if (wide && "Movie".equals(item.getString("Type")) || wide && isList(item)) {
            addIf(choices, thumb);
            addIf(choices, backdrop);
            addIf(choices, primary);
        } else {
            addIf(choices, primary);
            addIf(choices, thumb);
            addIf(choices, backdrop);
        }
        // An episode or song without its own picture uses its show's or album's.
        if (choices.isEmpty() && item.has("SeriesPrimaryImageTag")) {
            choices.add(new String[]{item.getString("SeriesId", ""), "Primary",
                    item.getString("SeriesPrimaryImageTag")});
        }
        if (choices.isEmpty() && item.has("AlbumPrimaryImageTag")) {
            choices.add(new String[]{item.getString("AlbumId", ""), "Primary",
                    item.getString("AlbumPrimaryImageTag")});
        }
        if (choices.isEmpty() && item.has("_PictureItemId")) {     // a course: its first lesson's
            choices.add(new String[]{item.getString("_PictureItemId"),
                    item.getString("_PictureType", "Primary"), item.getString("_PictureTag", "")});
        }
        if (choices.isEmpty()) {
            return List.of();
        }
        final String[] c = choices.get(0);
        return sizes(c[0], c[1], c[2]);
    }

    private static void addIf(final List<String[]> list, final String[] choice) {
        if (choice != null && !Utils.isNullOrEmpty(choice[0])) {
            list.add(choice);
        }
    }

    static List<Image> sizes(final String itemId, final String type, final String tag) {
        final String base;
        try {
            base = HomeMediaConfig.address();
        } catch (final ExtractionException e) {
            return List.of();
        }
        final boolean small = HomePictures.small();
        final String url = base + "/Items/" + itemId + "/Images/" + type + "?quality="
                + (small ? "75&format=Webp" : "85") + "&tag=" + Utils.encodeUrlUtf8(tag)
                + "&fillWidth=";
        return List.of(
                new Image(url + 320, Image.HEIGHT_UNKNOWN, 320, Image.ResolutionLevel.LOW),
                new Image(url + (small ? 480 : 720), Image.HEIGHT_UNKNOWN, 720,
                        Image.ResolutionLevel.MEDIUM),
                new Image(url + (small ? 720 : 1280), Image.HEIGHT_UNKNOWN, 1280,
                        Image.ResolutionLevel.HIGH));
    }

    /**
     * "2001 · PG-13" for a movie, the show for an episode, the artist for a song, the channel
     * for a video saved from YouTube, the course for a lesson.
     */
    static String byline(final JsonObject item, final String courseName) {
        final String type = item.getString("Type", "");
        switch (type) {
            case "Episode": {
                final String show = item.getString("SeriesName", "");
                final int s = item.getInt("ParentIndexNumber", -1);
                final int e = item.getInt("IndexNumber", -1);
                return show + (s >= 0 && e >= 0 ? " · S" + s + " E" + e : "");
            }
            case "Audio":
            case "AudioBook": {
                final String artist = item.getString("AlbumArtist",
                        firstOf(item.getArray("Artists")));
                final String album = item.getString("Album", "");
                return Utils.nonEmptyAndNullJoin(" · ", artist, album);
            }
            case "Movie":
            case "Trailer": {
                final int year = item.getInt("ProductionYear", 0);
                return Utils.nonEmptyAndNullJoin(" · ", year > 0 ? String.valueOf(year) : null,
                        item.getString("OfficialRating", null));
            }
            default: {
                // Saved from YouTube: the laptop records the channel as the video's studio.
                final String channel = firstName(item.getArray("Studios"));
                if (!channel.isEmpty()) {
                    final int year = item.getInt("ProductionYear", 0);
                    return Utils.nonEmptyAndNullJoin(" · ", channel,
                            year > 0 ? String.valueOf(year) : null);
                }
                if (!Utils.isNullOrEmpty(courseName)) {
                    return courseName;
                }
                return HomeMediaConfig.parentName(item.getString("ParentId", ""));
            }
        }
    }

    static String firstOf(final JsonArray array) {
        return array == null || array.isEmpty() ? "" : String.valueOf(array.get(0));
    }

    /** The first name in a list of {"Name": …} objects (studios, people), or "". */
    static String firstName(final JsonArray array) {
        if (array == null || array.isEmpty() || !(array.get(0) instanceof JsonObject)) {
            return "";
        }
        return ((JsonObject) array.get(0)).getString("Name", "");
    }

    /*//////////////////////////////////////////////////////////////////////////
    // List items
    //////////////////////////////////////////////////////////////////////////*/

    /** A movie, episode, lesson or song in a list. */
    static final class StreamItem implements StreamInfoItemExtractor {
        private final JsonObject item;
        private final String courseName;

        StreamItem(final JsonObject item, final String courseName) {
            this.item = item;
            this.courseName = courseName;
        }

        @Override
        public String getName() {
            return item.getString("Name", "");
        }

        @Override
        public String getUrl() {
            return HomeMediaConfig.itemUrl(item.getString("Id"));
        }

        @Nonnull
        @Override
        public List<Image> getThumbnails() {
            return images(item, true);
        }

        @Override
        public StreamType getStreamType() {
            return isAudio(item) ? StreamType.AUDIO_STREAM : StreamType.VIDEO_STREAM;
        }

        @Override
        public boolean isAd() {
            return false;
        }

        @Override
        public long getDuration() {
            return seconds(item);
        }

        @Override
        public long getViewCount() {
            return -1;
        }

        @Override
        public String getUploaderName() {
            return byline(item, courseName);
        }

        @Override
        public String getUploaderUrl() {
            return null;
        }

        @Override
        public boolean isUploaderVerified() {
            return false;
        }

        @Override
        public String getTextualUploadDate() {
            return null;
        }

        @Override
        public DateWrapper getUploadDate() {
            return null;
        }

        @Override
        public String getShortDescription() {
            return item.getString("Overview", null);
        }
    }

    /** A course, show, collection or album in a list (opens as a playlist). */
    static final class ListItem implements PlaylistInfoItemExtractor {
        private final JsonObject item;

        ListItem(final JsonObject item) {
            this.item = item;
        }

        @Override
        public String getName() {
            return item.getString("Name", "");
        }

        @Override
        public String getUrl() {
            return HomeMediaConfig.listUrl(item.getString("Id"));
        }

        @Nonnull
        @Override
        public List<Image> getThumbnails() {
            return images(item, true);
        }

        @Override
        public String getUploaderName() {
            switch (item.getString("Type", "")) {
                case "MusicAlbum":
                    return item.getString("AlbumArtist", firstOf(item.getArray("Artists")));
                case "Series":
                    final int year = item.getInt("ProductionYear", 0);
                    return year > 0 ? "Show · " + year : "Show";
                case "BoxSet":
                    return "Movie series";
                case "RecentMovies":
                    return "Newest first";
                case "Playlist":
                    return "Playlist";
                case "CollectionFolder":
                case "Folder":
                case "UserView":
                    return "Course";
                default:
                    return "";
            }
        }

        @Override
        public String getUploaderUrl() {
            return null;
        }

        @Override
        public boolean isUploaderVerified() {
            return false;
        }

        @Override
        public long getStreamCount() {
            final long recursive = item.getLong("RecursiveItemCount", -1);
            if (recursive >= 0 && !"MusicAlbum".equals(item.getString("Type"))) {
                return recursive;
            }
            return item.getLong("ChildCount", -1);
        }

        @Nonnull
        @Override
        public Description getDescription() {
            return Description.of(item.getString("Overview", ""), Description.Type.PLAIN_TEXT);
        }
    }
}
