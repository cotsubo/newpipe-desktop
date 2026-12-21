package org.schabi.newpipe.extractor.services.home;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;

import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.ListExtractor;
import org.schabi.newpipe.extractor.MultiInfoItemsCollector;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The Movies category, laid out by {@link MovieShelf}: in the category and order chosen on the
 * phone ({@link HomeMediaConfig#setMoviesView}), A–Z by default with each series (two or more
 * movies of one of the server's collections) as one row, and "Recently added" first (a list of
 * the newest movies). Fetched whole: a family's movies fit on one page.
 */
final class HomeMovies {
    /** How many movies "Recently added" holds. */
    static final int RECENT_SHOWN = 50;
    /** The fields a movie row needs, and what the layout sorts and filters on. */
    static final String MOVIE_FIELDS = HomeItems.FIELDS.replace("Fields=",
            "Fields=SortName,DateCreated,CommunityRating,");
    private static final long COLLECTIONS_KEPT_MS = 3 * 60_000L;

    private static volatile List<String[]> lastCategories = List.of();
    private static volatile List<MovieShelf.Collection> collections;
    private static volatile Map<String, JsonObject> collectionItems = Map.of();
    private static volatile long collectionsAt;
    private static volatile String collectionsUser = "";

    private HomeMovies() {
    }

    static List<String[]> categories() {
        return lastCategories;
    }

    /** A series changed (HomeLibrary): read the server's collections again next time. */
    static void forgetCollections() {
        collectionsAt = 0;
    }

    static ListExtractor.InfoItemsPage<InfoItem> page(final int serviceId)
            throws IOException, ExtractionException {
        final String uid = HomeMediaConfig.userId();
        final JsonArray items = HomeMediaConfig.items(HomeMediaConfig.getJson("/Items?userId="
                + uid + "&Recursive=true&IncludeItemTypes=Movie&SortBy=SortName"
                + "&SortOrder=Ascending&" + MOVIE_FIELDS));
        final List<MovieShelf.Movie> movies = new ArrayList<>();
        final Map<String, JsonObject> byId = new HashMap<>();
        for (final Object o : items) {
            final JsonObject item = (JsonObject) o;
            if (!"Movie".equals(item.getString("Type", "Movie"))) {
                continue;                 // a collection in a movie's place: grouped below
            }
            final MovieShelf.Movie m = movie(item);
            if (!m.id.isEmpty()) {
                movies.add(m);
                byId.put(m.id, item);
            }
        }
        lastCategories = MovieShelf.categories(movies);

        String category = HomeMediaConfig.moviesCategory();
        if (!category.isEmpty() && !known(category)) {
            category = MovieShelf.ALL;            // none of that kind any more: all of them
        }
        final String sort = HomeMediaConfig.moviesSort();
        final List<MovieShelf.Entry> rows = MovieShelf.arrange(movies, collections(uid),
                category, sort);

        final MultiInfoItemsCollector collector = new MultiInfoItemsCollector(serviceId);
        if (category.isEmpty() && MovieShelf.SORT_AZ.equals(sort) && !movies.isEmpty()) {
            collector.commit(new HomeItems.ListItem(recentItem(movies, byId)));
        }
        for (final MovieShelf.Entry row : rows) {
            if (row.isCollection()) {
                collector.commit(new HomeItems.ListItem(collectionItem(row, byId)));
            } else {
                collector.commit(new HomeItems.StreamItem(byId.get(row.movie.id), null));
            }
        }
        return new ListExtractor.InfoItemsPage<>(collector, null);
    }

    private static boolean known(final String category) {
        for (final String[] c : lastCategories) {
            if (c[0].equalsIgnoreCase(category)) {
                return true;
            }
        }
        return false;
    }

    static MovieShelf.Movie movie(final JsonObject item) {
        final List<String> genres = new ArrayList<>();
        final JsonArray g = item.getArray("Genres");
        if (g != null) {
            for (final Object o : g) {
                if (o != null) {
                    genres.add(o.toString());
                }
            }
        }
        double rating = 0;
        final Object r = item.get("CommunityRating");
        if (r instanceof Number) {
            rating = ((Number) r).doubleValue();
        }
        return new MovieShelf.Movie(item.getString("Id", ""), item.getString("Name", ""),
                item.getString("SortName", ""), item.getInt("ProductionYear", 0), rating,
                item.getString("OfficialRating", ""), millis(item.getString("DateCreated", "")),
                genres);
    }

    /** "2026-12-20T23:41:05.1234567Z" in milliseconds, or 0. */
    static long millis(final String date) {
        if (date == null || date.isEmpty()) {
            return 0;
        }
        try {
            // the server gives up to 7 decimals; Java takes up to 9
            return OffsetDateTime.parse(date).toInstant().toEpochMilli();
        } catch (final DateTimeParseException e) {
            return 0;
        }
    }

    /**
     * The server's collections and the movies in each (kept 3 minutes: one request each).
     * Network.
     */
    private static List<MovieShelf.Collection> collections(final String uid)
            throws IOException, ExtractionException {
        final long now = System.currentTimeMillis();
        final List<MovieShelf.Collection> kept = collections;
        if (kept != null && uid.equals(collectionsUser) && now - collectionsAt < COLLECTIONS_KEPT_MS) {
            return kept;
        }
        final List<MovieShelf.Collection> found = new ArrayList<>();
        final Map<String, JsonObject> items = new HashMap<>();
        for (final Object o : HomeMediaConfig.items(HomeMediaConfig.getJson("/Items?userId="
                + uid + "&Recursive=true&IncludeItemTypes=BoxSet&SortBy=SortName&"
                + HomeItems.FIELDS.replace("Fields=", "Fields=SortName,ProviderIds,")))) {
            final JsonObject box = (JsonObject) o;
            final String id = box.getString("Id", "");
            if (id.isEmpty()) {
                continue;
            }
            final List<String> members = new ArrayList<>();
            for (final Object k : HomeMediaConfig.items(HomeMediaConfig.getJson("/Items?userId="
                    + uid + "&ParentId=" + id + "&Recursive=true&IncludeItemTypes=Movie"
                    + "&EnableImages=false&EnableUserData=false"))) {
                final String movieId = ((JsonObject) k).getString("Id", "");
                if (!movieId.isEmpty()) {
                    members.add(movieId);
                }
            }
            found.add(new MovieShelf.Collection(id, box.getString("Name", ""),
                    box.getString("SortName", ""), members, automatic(box)));
            items.put(id, box);
        }
        collections = found;
        collectionItems = items;
        collectionsAt = now;
        collectionsUser = uid;
        return found;
    }

    /**
     * Whether the server made this collection by itself: it then carries the movie database's
     * id for the set (collections made by hand, on the phone or the laptop, carry none).
     */
    static boolean automatic(final JsonObject box) {
        final JsonObject ids = box.getObject("ProviderIds");
        if (ids == null) {
            return false;
        }
        for (final Map.Entry<String, Object> e : ids.entrySet()) {
            final String key = e.getKey().toLowerCase(java.util.Locale.ROOT);
            if ((key.equals("tmdb") || key.equals("tmdbcollection"))
                    && e.getValue() != null && !e.getValue().toString().trim().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /** A series' row: the server's collection, counting the movies of it shown. */
    private static JsonObject collectionItem(final MovieShelf.Entry row,
                                             final Map<String, JsonObject> movies) {
        final JsonObject own = collectionItems.get(row.collection.id);
        final JsonObject item = own == null ? new JsonObject() : new JsonObject(own);
        item.put("Id", row.collection.id);
        item.put("Name", row.collection.name);
        item.put("Type", "BoxSet");
        item.put("RecursiveItemCount", row.members.size());
        final JsonObject tags = item.getObject("ImageTags");
        if (!tags.has("Primary") && !tags.has("Thumb")) {
            borrow(item, movies.get(row.members.get(0).id));   // its first movie's picture
        }
        return item;
    }

    /** "Recently added": its own list (HomePlaylistExtractor), the newest movie's picture. */
    private static JsonObject recentItem(final List<MovieShelf.Movie> movies,
                                         final Map<String, JsonObject> byId) {
        final JsonObject item = new JsonObject();
        item.put("Id", HomeMediaConfig.RECENT_MOVIES_ID);
        item.put("Name", "Recently added");
        item.put("Type", "RecentMovies");
        item.put("Overview", "The newest movies first.");
        item.put("RecursiveItemCount", Math.min(movies.size(), RECENT_SHOWN));
        item.put("ImageTags", new JsonObject());
        final List<MovieShelf.Movie> newest = MovieShelf.recent(movies, 1);
        if (!newest.isEmpty()) {
            borrow(item, byId.get(newest.get(0).id));
        }
        return item;
    }

    /** Shows {@code from}'s picture for {@code item} (which has none of its own). */
    private static void borrow(final JsonObject item, final JsonObject from) {
        if (from == null) {
            return;
        }
        final JsonObject tags = from.getObject("ImageTags");
        if (tags.has("Thumb")) {
            item.put("_PictureItemId", from.getString("Id", ""));
            item.put("_PictureType", "Thumb");
            item.put("_PictureTag", tags.getString("Thumb"));
        } else if (tags.has("Primary")) {
            item.put("_PictureItemId", from.getString("Id", ""));
            item.put("_PictureTag", tags.getString("Primary"));
        }
    }
}
