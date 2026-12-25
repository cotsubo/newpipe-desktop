package org.schabi.newpipe.extractor.services.home;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonParserException;
import com.grack.nanojson.JsonWriter;

import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.utils.Utils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Putting things where they belong by hand, for when the server didn't do it by itself: what a
 * video is (to offer the right places), the server's playlists and movie series (its
 * "collections") a video can be added to or taken out of, and making a new one. Moving a video
 * into another part of the library is the laptop's work: {@link HomeMediaConfig#requestMove}.
 *
 * <p>Network: nothing here runs on the UI thread.</p>
 */
public final class HomeLibrary {
    /** What the list pages opened lately are: {list id: the server's type}. */
    private static final Map<String, String> LIST_TYPES =
            Collections.synchronizedMap(new HashMap<>());

    private HomeLibrary() {
    }

    /** A video (or song) on the server. */
    public static final class Item {
        public final String id;
        public final String name;
        /** The server's word: Movie, Video, Episode, MusicVideo, Audio… */
        public final String type;
        /** 0 when not known. */
        public final int year;
        /** It is in the Saved videos library (where a plain "Video" save goes). */
        public final boolean saved;

        Item(final String id, final String name, final String type, final int year,
             final boolean saved) {
            this.id = id;
            this.name = name == null ? "" : name;
            this.type = type == null ? "" : type;
            this.year = year;
            this.saved = saved;
        }

        public boolean isMovie() {
            return "Movie".equals(type);
        }

        public boolean isEpisode() {
            return "Episode".equals(type);
        }

        public boolean isSound() {
            return "Audio".equals(type) || "AudioBook".equals(type);
        }
    }

    /** A playlist or a movie series a video can be added to. */
    public static final class Shelf {
        public final String id;
        public final String name;
        /** A movie series (the server's collection); otherwise a playlist. */
        public final boolean series;
        /** How many are in it, -1 when not known. */
        public final long count;

        Shelf(final String id, final String name, final boolean series, final long count) {
            this.id = id;
            this.name = name == null ? "" : name;
            this.series = series;
            this.count = count;
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Plain helpers (no network)
    //////////////////////////////////////////////////////////////////////////*/

    /** The item id in a Home Media video's link, or null when it isn't one. */
    public static String itemId(final String url) {
        if (url == null || !url.contains("/web/#/details?")) {
            return null;
        }
        final String id = HomeMediaConfig.fragmentParam(url, "id");
        return HomeLinks.isId(id) ? id.toLowerCase() : null;
    }

    /** The list id in the link of a Home Media playlist, series, course…, or null. */
    public static String listId(final String url) {
        if (url == null || !url.contains("/web/#/list?")) {
            return null;
        }
        final String id = HomeMediaConfig.fragmentParam(url, "parentId");
        return HomeLinks.isId(id) ? id.toLowerCase() : null;
    }

    /**
     * The name to file a movie under, as the server looks movies up: "Jonah (2002)". The year is
     * added when it is known and the name doesn't end with one.
     */
    public static String movieName(final String name, final int year) {
        return MovieNames.withYear(name, year);
    }

    /** The year at the end of "Jonah (2002)", or 0. */
    public static int yearIn(final String name) {
        return MovieNames.year(name);
    }

    /** "Jonah (2002)" without its year: "Jonah". */
    public static String titleIn(final String name) {
        return MovieNames.title(name);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // What is there
    //////////////////////////////////////////////////////////////////////////*/

    public static Item item(final String itemId) throws IOException, ExtractionException {
        final JsonObject o = HomeMediaConfig.getJson("/Items/" + itemId + "?userId="
                + HomeMediaConfig.userId());
        return new Item(o.getString("Id", itemId), o.getString("Name", ""),
                o.getString("Type", ""), o.getInt("ProductionYear", 0), inSavedVideos(itemId));
    }

    /** Whether the Saved videos library is among the folders this item sits in. */
    private static boolean inSavedVideos(final String itemId) {
        try {
            for (final Object o : JsonParser.array().from(HomeMediaConfig.get("/Items/" + itemId
                    + "/Ancestors?userId=" + HomeMediaConfig.userId()))) {
                if (o instanceof JsonObject && HomeMediaConfig.SAVED_LIBRARY.equals(
                        ((JsonObject) o).getString("Name", ""))) {
                    return true;
                }
            }
        } catch (final IOException | ExtractionException | JsonParserException
                       | RuntimeException e) {
            return false;                    // not known: every place is offered
        }
        return false;
    }

    /**
     * The playlists (A–Z), then, with {@code withSeries}, the movie series (A–Z): what a video
     * can be added to.
     */
    public static List<Shelf> shelves(final boolean withSeries)
            throws IOException, ExtractionException {
        final List<Shelf> out = new ArrayList<>(list("Playlist", false));
        if (withSeries) {
            out.addAll(list("BoxSet", true));
        }
        return out;
    }

    private static List<Shelf> list(final String type, final boolean series)
            throws IOException, ExtractionException {
        final List<Shelf> out = new ArrayList<>();
        for (final Object o : HomeMediaConfig.items(HomeMediaConfig.getJson("/Items?userId="
                + HomeMediaConfig.userId() + "&Recursive=true&IncludeItemTypes=" + type
                + "&SortBy=SortName&SortOrder=Ascending&Fields=ChildCount,RecursiveItemCount"
                + "&EnableImages=false&EnableUserData=false"))) {
            final JsonObject item = (JsonObject) o;
            final String id = item.getString("Id", "");
            if (id.isEmpty()) {
                continue;
            }
            LIST_TYPES.put(id.toLowerCase(), type);
            out.add(new Shelf(id, item.getString("Name", ""), series,
                    item.getLong("ChildCount", item.getLong("RecursiveItemCount", -1))));
        }
        return out;
    }

    /** A list page was opened: remember what it is (HomePlaylistExtractor). */
    static void rememberListType(final String listId, final String type) {
        if (!Utils.isNullOrEmpty(listId) && type != null) {
            LIST_TYPES.put(listId.toLowerCase(), type);
        }
    }

    /** What the server calls this list ("Playlist", "Folder"), once its page was opened, or null. */
    static String listType(final String listId) {
        return Utils.isNullOrEmpty(listId) ? null : LIST_TYPES.get(listId.toLowerCase());
    }

    /**
     * Whether the list at this link is one a video can be taken out of: a playlist or a movie
     * series (not a course, show or album: those are folders on the laptop). Known once its page
     * was opened; no network.
     */
    public static boolean canTakeOutOf(final String listUrl) {
        final String id = listId(listUrl);
        final String type = id == null ? null : LIST_TYPES.get(id);
        return "Playlist".equals(type) || "BoxSet".equals(type);
    }

    /** "playlist" or "movie series", for a list {@link #canTakeOutOf} says yes to. */
    public static String kindOf(final String listUrl) {
        final String id = listId(listUrl);
        return id != null && "BoxSet".equals(LIST_TYPES.get(id)) ? "movie series" : "playlist";
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Changing it
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * Adds a video to a playlist (at its end) or a movie series. Returns false, changing
     * nothing, when it is in there already.
     */
    public static boolean add(final Shelf shelf, final String itemId)
            throws IOException, ExtractionException {
        if (shelf.series) {
            for (final Object o : seriesMovies(shelf.id)) {
                if (itemId.equalsIgnoreCase(((JsonObject) o).getString("Id", ""))) {
                    return false;
                }
            }
            HomeMediaConfig.post("/Collections/" + shelf.id + "/Items?ids=" + itemId, "");
            HomeMovies.forgetCollections();
            return true;
        }
        for (final Object o : playlistEntries(shelf.id)) {
            if (itemId.equalsIgnoreCase(((JsonObject) o).getString("Id", ""))) {
                return false;
            }
        }
        HomeMediaConfig.post("/Playlists/" + shelf.id + "/Items?ids=" + itemId + "&userId="
                + HomeMediaConfig.userId(), "");
        return true;
    }

    /** Makes a playlist, or a movie series, with this video as its first. */
    public static Shelf create(final boolean series, final String name, final Item first)
            throws IOException, ExtractionException {
        final String id;
        if (series) {
            id = HomeMediaConfig.parse(HomeMediaConfig.post("/Collections?name="
                    + Utils.encodeUrlUtf8(name) + "&ids=" + first.id, "")).getString("Id", "");
            HomeMovies.forgetCollections();
        } else {
            final String body = JsonWriter.string().object()
                    .value("Name", name)
                    .array("Ids").value(first.id).end()
                    .value("UserId", HomeMediaConfig.userId())
                    .value("MediaType", first.isSound() ? "Audio" : "Video")
                    .end().done();
            id = HomeMediaConfig.parse(HomeMediaConfig.post("/Playlists", body))
                    .getString("Id", "");
        }
        if (id.isEmpty()) {
            throw new ExtractionException("The server didn't make it");
        }
        LIST_TYPES.put(id.toLowerCase(), series ? "BoxSet" : "Playlist");
        return new Shelf(id, name, series, 1);
    }

    /**
     * Takes a video out of the playlist or movie series at {@code listUrl} (the video itself
     * stays in the library). Returns false when it wasn't in it.
     */
    public static boolean takeOut(final String listUrl, final String itemId)
            throws IOException, ExtractionException {
        final String id = listId(listUrl);
        if (id == null || !canTakeOutOf(listUrl)) {
            throw new ExtractionException("Only playlists and movie series can be changed here");
        }
        if ("BoxSet".equals(LIST_TYPES.get(id))) {
            HomeMediaConfig.delete("/Collections/" + id + "/Items?ids=" + itemId);
            HomeMovies.forgetCollections();
            return true;
        }
        final List<String> entries = new ArrayList<>();
        for (final Object o : playlistEntries(id)) {
            final JsonObject entry = (JsonObject) o;
            if (itemId.equalsIgnoreCase(entry.getString("Id", ""))
                    && !entry.getString("PlaylistItemId", "").isEmpty()) {
                entries.add(entry.getString("PlaylistItemId"));
            }
        }
        if (entries.isEmpty()) {
            return false;
        }
        HomeMediaConfig.delete("/Playlists/" + id + "/Items?entryIds="
                + String.join(",", entries));
        return true;
    }

    private static JsonArray playlistEntries(final String playlistId)
            throws IOException, ExtractionException {
        return HomeMediaConfig.items(HomeMediaConfig.getJson("/Playlists/" + playlistId
                + "/Items?userId=" + HomeMediaConfig.userId()
                + "&EnableImages=false&EnableUserData=false"));
    }

    private static JsonArray seriesMovies(final String seriesId)
            throws IOException, ExtractionException {
        return HomeMediaConfig.items(HomeMediaConfig.getJson("/Items?userId="
                + HomeMediaConfig.userId() + "&ParentId=" + seriesId
                + "&Recursive=true&EnableImages=false&EnableUserData=false"));
    }
}
