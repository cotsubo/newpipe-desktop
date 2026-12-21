package org.schabi.newpipe.extractor.services.home;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * How the Movies category is laid out (HomeKioskExtractor): one category at a time (all movies,
 * Kids &amp; family, or one genre), sorted A–Z, by when it was added, by year or by rating. A–Z
 * groups a series: two or more of its movies become one collection (the server's "BoxSet", from
 * TMDB's "belongs to collection"), opening as a playlist in release order; a movie that is the
 * only one of its collection here stays a movie of its own. A movie in two collections shows
 * under one: a series made by hand before one the server made by itself, a bigger one before a
 * smaller one. The other orders list the movies themselves.
 *
 * <p>Plain Java (no server, no JSON), so android/movies-test checks it on a computer.</p>
 */
final class MovieShelf {
    /** The category of all movies. */
    static final String ALL = "";
    /** Family, animation and children's genres, or a G / TV-Y / TV-G rating; never R or TV-MA. */
    static final String KIDS = "Kids & family";

    static final String SORT_AZ = "az";
    static final String SORT_RECENT = "recent";
    static final String SORT_YEAR = "year";
    static final String SORT_RATING = "rating";
    /** The orders, as the phone's Sort menu offers them: {id, label}. */
    static final String[][] SORTS = {
            {SORT_AZ, "A–Z (series together)"},
            {SORT_RECENT, "Recently added"},
            {SORT_YEAR, "Year (newest first)"},
            {SORT_RATING, "Rating (best first)"},
    };

    private static final Set<String> KIDS_GENRES = Set.of("family", "animation", "children",
            "kids", "kids & family", "children's");
    private static final Set<String> KIDS_RATINGS = Set.of("g", "tv-y", "tv-y7", "tv-y7-fv",
            "tv-g", "u", "0", "all");
    private static final Set<String> GROWN_UP_RATINGS = Set.of("r", "nc-17", "tv-ma", "x",
            "18", "18+", "nc17", "unrated-adult");

    private MovieShelf() {
    }

    /** One movie, with what the layout needs. */
    static final class Movie {
        final String id;
        final String name;
        final String sortName;
        final int year;
        /** 0–10, 0 when it has none. */
        final double rating;
        final String officialRating;
        /** When it was added to the server, milliseconds (0 when not known). */
        final long added;
        final List<String> genres;

        Movie(final String id, final String name, final String sortName, final int year,
              final double rating, final String officialRating, final long added,
              final List<String> genres) {
            this.id = id;
            this.name = name == null ? "" : name;
            this.sortName = sortName == null || sortName.isEmpty() ? this.name : sortName;
            this.year = year;
            this.rating = rating;
            this.officialRating = officialRating == null ? "" : officialRating;
            this.added = added;
            this.genres = genres == null ? List.of() : genres;
        }
    }

    /** A collection (series) and which movies are in it. */
    static final class Collection {
        final String id;
        final String name;
        final String sortName;
        final List<String> movieIds;
        /** The server made it by itself (the movie database's own set), not a person. */
        final boolean automatic;

        Collection(final String id, final String name, final String sortName,
                   final List<String> movieIds) {
            this(id, name, sortName, movieIds, false);
        }

        Collection(final String id, final String name, final String sortName,
                   final List<String> movieIds, final boolean automatic) {
            this.id = id;
            this.name = name == null ? "" : name;
            this.sortName = sortName == null || sortName.isEmpty() ? this.name : sortName;
            this.movieIds = movieIds == null ? List.of() : movieIds;
            this.automatic = automatic;
        }
    }

    /** One row: a movie, or a collection with its movies here (in release order). */
    static final class Entry {
        final Movie movie;
        final Collection collection;
        final List<Movie> members;

        private Entry(final Movie movie, final Collection collection, final List<Movie> members) {
            this.movie = movie;
            this.collection = collection;
            this.members = members;
        }

        static Entry of(final Movie m) {
            return new Entry(m, null, List.of(m));
        }

        static Entry of(final Collection c, final List<Movie> members) {
            return new Entry(null, c, members);
        }

        boolean isCollection() {
            return collection != null;
        }

        String sortKey() {
            return key(isCollection() ? collection.sortName : movie.sortName);
        }
    }

    static boolean isKids(final Movie m) {
        final String rating = m.officialRating.trim().toLowerCase(Locale.ROOT);
        if (GROWN_UP_RATINGS.contains(rating)) {
            return false;
        }
        for (final String g : m.genres) {
            if (KIDS_GENRES.contains(g.trim().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return KIDS_RATINGS.contains(rating);
    }

    static boolean inCategory(final Movie m, final String category) {
        if (category == null || category.isEmpty()) {
            return true;
        }
        if (KIDS.equals(category)) {
            return isKids(m);
        }
        for (final String g : m.genres) {
            if (g.equalsIgnoreCase(category)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The categories there are, for the phone's Category menu: {label, count}. All movies first,
     * then Kids &amp; family (when there are any), then each genre, the biggest first.
     */
    static List<String[]> categories(final List<Movie> movies) {
        final Map<String, Integer> counts = new HashMap<>();
        final Map<String, String> spelling = new HashMap<>();
        int kids = 0;
        for (final Movie m : movies) {
            if (isKids(m)) {
                kids++;
            }
            final Set<String> seen = new HashSet<>();
            for (final String g : m.genres) {
                final String k = g.trim().toLowerCase(Locale.ROOT);
                if (k.isEmpty() || !seen.add(k)) {
                    continue;
                }
                spelling.putIfAbsent(k, g.trim());
                counts.merge(k, 1, Integer::sum);
            }
        }
        final List<String> genres = new ArrayList<>(counts.keySet());
        genres.sort(Comparator.<String>comparingInt(k -> -counts.get(k))
                .thenComparing(k -> k));
        final List<String[]> out = new ArrayList<>();
        out.add(new String[]{ALL, String.valueOf(movies.size())});
        if (kids > 0) {
            out.add(new String[]{KIDS, String.valueOf(kids)});
        }
        for (final String k : genres) {
            out.add(new String[]{spelling.get(k), String.valueOf(counts.get(k))});
        }
        return out;
    }

    /** The rows for a category in an order (see the class). */
    static List<Entry> arrange(final List<Movie> movies, final List<Collection> collections,
                               final String category, final String sort) {
        final List<Movie> shown = new ArrayList<>();
        for (final Movie m : movies) {
            if (inCategory(m, category)) {
                shown.add(m);
            }
        }
        final List<Entry> out = new ArrayList<>();
        if (!SORT_AZ.equals(sort) && sort != null && !sort.isEmpty()) {
            shown.sort(order(sort));
            for (final Movie m : shown) {
                out.add(Entry.of(m));
            }
            return out;
        }
        // A–Z: a series of two or more here becomes one row
        final Map<String, Movie> byId = new LinkedHashMap<>();
        for (final Movie m : shown) {
            byId.put(m.id, m);
        }
        // A movie in two series shows under one: a series made by hand (VeggieTales: LarryBoy)
        // before one the server made by itself (the movie database's "LarryBoy: The Cartoon
        // Adventures", three of the same films), a bigger one before a smaller one.
        final Map<Collection, Integer> here = new HashMap<>();
        for (final Collection c : collections) {
            int n = 0;
            for (final String id : new HashSet<>(c.movieIds)) {
                if (byId.containsKey(id)) {
                    n++;
                }
            }
            here.put(c, n);
        }
        final List<Collection> inTurn = new ArrayList<>(collections);
        inTurn.sort(Comparator.<Collection, Boolean>comparing(c -> c.automatic)
                .thenComparing(c -> -here.get(c)));
        final Set<String> grouped = new HashSet<>();
        for (final Collection c : inTurn) {
            final List<Movie> members = new ArrayList<>();
            for (final String id : c.movieIds) {
                final Movie m = byId.get(id);
                if (m != null && !grouped.contains(id) && !members.contains(m)) {
                    members.add(m);
                }
            }
            if (members.size() >= 2) {
                members.sort(Comparator.<Movie>comparingInt(m -> m.year == 0
                        ? Integer.MAX_VALUE : m.year).thenComparing(m -> key(m.sortName)));
                for (final Movie m : members) {
                    grouped.add(m.id);
                }
                out.add(Entry.of(c, members));
            }
        }
        for (final Movie m : shown) {
            if (!grouped.contains(m.id)) {
                out.add(Entry.of(m));
            }
        }
        out.sort(Comparator.comparing(Entry::sortKey));
        return out;
    }

    /** The newest {@code n} movies, newest first. */
    static List<Movie> recent(final List<Movie> movies, final int n) {
        final List<Movie> all = new ArrayList<>(movies);
        all.sort(order(SORT_RECENT));
        return all.subList(0, Math.min(Math.max(n, 0), all.size()));
    }

    static Comparator<Movie> order(final String sort) {
        final Comparator<Movie> az = Comparator.comparing(m -> key(m.sortName));
        switch (sort == null ? "" : sort) {
            case SORT_RECENT:
                return Comparator.<Movie>comparingLong(m -> -m.added).thenComparing(az);
            case SORT_YEAR:
                return Comparator.<Movie>comparingInt(m -> m.year == 0 ? Integer.MAX_VALUE
                        : -m.year).thenComparing(az);
            case SORT_RATING:
                return Comparator.<Movie>comparingDouble(m -> m.rating <= 0 ? Double.MAX_VALUE
                        : -m.rating).thenComparing(az);
            default:
                return az;
        }
    }

    /** "The Empire Strikes Back" sorts as "empire strikes back" (the server's SortName does). */
    static String key(final String name) {
        String k = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        for (final String article : new String[]{"the ", "a ", "an "}) {
            if (k.startsWith(article) && k.length() > article.length()) {
                k = k.substring(article.length());
                break;
            }
        }
        return k;
    }

    /** The label of a sort id, or A–Z's. */
    static String sortLabel(final String sort) {
        for (final String[] s : SORTS) {
            if (s[0].equals(sort)) {
                return s[1];
            }
        }
        return SORTS[0][1];
    }
}
