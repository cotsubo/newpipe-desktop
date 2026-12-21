package org.schabi.newpipe.extractor.services.home;

import java.util.ArrayList;
import java.util.List;

/** Checks MovieShelf (the Movies category's layout) without a server: movies-test/run.sh. */
public final class MovieShelfTest {
    private static int failures;
    private static int checks;

    private MovieShelfTest() {
    }

    public static void main(final String[] args) {
        final List<MovieShelf.Movie> movies = library();
        final List<MovieShelf.Collection> collections = collections();
        grouped(movies, collections);
        categories(movies, collections);
        orders(movies, collections);
        kids();
        oneFilmOneSeries();
        names();
        System.out.println(checks + " checks, " + failures + " failed");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static List<MovieShelf.Movie> library() {
        final List<MovieShelf.Movie> m = new ArrayList<>();
        m.add(movie("sw4", "Star Wars: Episode IV - A New Hope", 1977, 8.2, "PG", 400,
                "Adventure", "Action", "Science Fiction"));
        m.add(movie("sw5", "The Empire Strikes Back", 1980, 8.4, "PG", 500,
                "Adventure", "Action", "Science Fiction"));
        m.add(movie("sw6", "Return of the Jedi", 1983, 7.9, "PG", 600,
                "Adventure", "Action", "Science Fiction"));
        m.add(movie("bb", "Batman Begins", 2005, 7.7, "PG-13", 300, "Action", "Crime", "Drama"));
        m.add(movie("ts1", "Toy Story", 1995, 8.0, "G", 700, "Animation", "Family", "Comedy"));
        m.add(movie("ts2", "Toy Story 2", 1999, 7.6, "G", 800, "Animation", "Family", "Comedy"));
        m.add(movie("hgf", "His Girl Friday", 1940, 7.8, "Not Rated", 100, "Comedy", "Romance"));
        m.add(movie("up", "Up", 2009, 7.9, "PG", 900, "Animation", "Family", "Adventure"));
        m.add(movie("adult", "Adult Animation", 2020, 6.0, "R", 950, "Animation", "Comedy"));
        m.add(movie("nodata", "A Home Movie", 0, 0, "", 50));
        return m;
    }

    private static List<MovieShelf.Collection> collections() {
        final List<MovieShelf.Collection> c = new ArrayList<>();
        c.add(new MovieShelf.Collection("cSW", "Star Wars Collection", "Star Wars Collection",
                List.of("sw5", "sw4", "sw6")));
        c.add(new MovieShelf.Collection("cTS", "Toy Story Collection", "Toy Story Collection",
                List.of("ts1", "ts2")));
        // only one of its movies is here: Batman Begins stays a movie of its own
        c.add(new MovieShelf.Collection("cDK", "The Dark Knight Collection",
                "Dark Knight Collection", List.of("bb")));
        return c;
    }

    private static void grouped(final List<MovieShelf.Movie> movies,
                                final List<MovieShelf.Collection> collections) {
        final List<MovieShelf.Entry> rows = MovieShelf.arrange(movies, collections,
                MovieShelf.ALL, MovieShelf.SORT_AZ);
        same("A–Z rows", "Adult Animation | Batman Begins | His Girl Friday | A Home Movie | "
                + "Star Wars Collection(3) | Toy Story Collection(2) | Up", names(rows));
        final MovieShelf.Entry sw = find(rows, "Star Wars Collection");
        same("a series in release order", "sw4 sw5 sw6", ids(sw.members));
        same("a lone movie of a collection stays itself", false,
                find(rows, "Batman Begins").isCollection());
    }

    private static void categories(final List<MovieShelf.Movie> movies,
                                   final List<MovieShelf.Collection> collections) {
        final List<String[]> cats = MovieShelf.categories(movies);
        final StringBuilder sb = new StringBuilder();
        for (final String[] c : cats) {
            sb.append(c[0].isEmpty() ? "All" : c[0]).append('(').append(c[1]).append(") ");
        }
        same("categories, biggest first", "All(10) Kids & family(3) Action(4) Adventure(4) "
                + "Animation(4) Comedy(4) Family(3) Science Fiction(3) Crime(1) Drama(1) "
                + "Romance(1)", sb.toString().trim());
        same("Action, series grouped", "Batman Begins | Star Wars Collection(3)",
                names(MovieShelf.arrange(movies, collections, "Action", MovieShelf.SORT_AZ)));
        same("genre names ignore case", "Batman Begins | Star Wars Collection(3)",
                names(MovieShelf.arrange(movies, collections, "action", MovieShelf.SORT_AZ)));
        same("Kids & family", "Toy Story Collection(2) | Up",
                names(MovieShelf.arrange(movies, collections, MovieShelf.KIDS,
                        MovieShelf.SORT_AZ)));
        same("a category nothing is in", "", names(MovieShelf.arrange(movies, collections,
                "Western", MovieShelf.SORT_AZ)));
    }

    private static void orders(final List<MovieShelf.Movie> movies,
                               final List<MovieShelf.Collection> collections) {
        same("recently added: the movies, newest first", "Adult Animation | Up | Toy Story 2 | "
                + "Toy Story | Return of the Jedi | The Empire Strikes Back | Star Wars: Episode "
                + "IV - A New Hope | Batman Begins | His Girl Friday | A Home Movie",
                names(MovieShelf.arrange(movies, collections, MovieShelf.ALL,
                        MovieShelf.SORT_RECENT)));
        same("year, newest first, no year last", "Adult Animation | Up | Batman Begins | "
                + "Toy Story 2 | Toy Story | Return of the Jedi | The Empire Strikes Back | "
                + "Star Wars: Episode IV - A New Hope | His Girl Friday | A Home Movie",
                names(MovieShelf.arrange(movies, collections, MovieShelf.ALL,
                        MovieShelf.SORT_YEAR)));
        same("rating, best first, unrated last", "The Empire Strikes Back | Star Wars: "
                + "Episode IV - A New Hope | Toy Story | Return of the Jedi | Up | His Girl "
                + "Friday | Batman Begins | Toy Story 2 | Adult Animation | A Home Movie",
                names(MovieShelf.arrange(movies, collections, MovieShelf.ALL,
                        MovieShelf.SORT_RATING)));
        same("Kids by year", "Up | Toy Story 2 | Toy Story",
                names(MovieShelf.arrange(movies, collections, MovieShelf.KIDS,
                        MovieShelf.SORT_YEAR)));
        same("the newest three", "adult up ts2", ids(MovieShelf.recent(movies, 3)));
        same("sort label", "Rating (best first)", MovieShelf.sortLabel(MovieShelf.SORT_RATING));
        same("unknown sort: A–Z", "A–Z (series together)", MovieShelf.sortLabel("?"));
        same("articles don't count", "empire strikes back", MovieShelf.key("The Empire Strikes "
                + "Back"));
    }

    private static void kids() {
        same("G is for kids", true, MovieShelf.isKids(movie("g", "G", 2000, 0, "G", 0)));
        same("Family genre is for kids", true, MovieShelf.isKids(movie("f", "F", 2000, 0,
                "PG", 0, "Family")));
        same("R animation isn't", false, MovieShelf.isKids(movie("r", "R", 2000, 0, "R", 0,
                "Animation")));
        same("TV-MA isn't", false, MovieShelf.isKids(movie("m", "M", 2000, 0, "TV-MA", 0,
                "Family")));
        same("PG action isn't", false, MovieShelf.isKids(movie("a", "A", 2000, 0, "PG", 0,
                "Action")));
    }

    private static MovieShelf.Movie movie(final String id, final String name, final int year,
                                          final double rating, final String officialRating,
                                          final long added, final String... genres) {
        return new MovieShelf.Movie(id, name, null, year, rating, officialRating, added,
                List.of(genres));
    }

    private static String names(final List<MovieShelf.Entry> rows) {
        final List<String> out = new ArrayList<>();
        for (final MovieShelf.Entry e : rows) {
            out.add(e.isCollection() ? e.collection.name + "(" + e.members.size() + ")"
                    : e.movie.name);
        }
        return String.join(" | ", out);
    }

    private static String ids(final List<MovieShelf.Movie> movies) {
        final List<String> out = new ArrayList<>();
        for (final MovieShelf.Movie m : movies) {
            out.add(m.id);
        }
        return String.join(" ", out);
    }

    private static MovieShelf.Entry find(final List<MovieShelf.Entry> rows, final String name) {
        for (final MovieShelf.Entry e : rows) {
            if ((e.isCollection() ? e.collection.name : e.movie.name).equals(name)) {
                return e;
            }
        }
        throw new AssertionError("no row " + name);
    }

    /**
     * A big family of films split by kind (VeggieTales on 2026-12-20: the episodes, LarryBoy,
     * the two cinema films): each kind is one row, in release order, and the rows sit together.
     */
    private static void oneFilmOneSeries() {
        final List<MovieShelf.Movie> m = new ArrayList<>();
        m.add(movie("v96", "VeggieTales: Dave and the Giant Pickle", 1996, 0, "", 10,
                "Animation", "Family"));
        m.add(movie("v93", "VeggieTales: Where's God When I'm S-Scared?", 1993, 0, "", 11,
                "Animation", "Family"));
        m.add(movie("l99", "VeggieTales: Larry-Boy and the Rumor Weed", 1999, 0, "", 12,
                "Animation", "Family"));
        m.add(movie("l97", "VeggieTales: Larry-Boy! and the Fib from Outer Space!", 1997, 0,
                "", 13, "Animation", "Family"));
        m.add(movie("j02", "Jonah: A VeggieTales Movie", 2002, 6.6, "G", 14, "Animation",
                "Family"));
        m.add(movie("p08", "The Pirates Who Don't Do Anything: A VeggieTales Movie", 2008, 5.9,
                "G", 15, "Animation", "Family"));
        m.add(movie("up", "Up", 2009, 7.9, "PG", 16, "Animation", "Family", "Adventure"));
        final List<MovieShelf.Collection> c = new ArrayList<>();
        c.add(new MovieShelf.Collection("cV", "VeggieTales", "VeggieTales",
                List.of("v96", "v93")));
        c.add(new MovieShelf.Collection("cL", "VeggieTales: LarryBoy", "VeggieTales: LarryBoy",
                List.of("l99", "l97")));
        c.add(new MovieShelf.Collection("cM", "VeggieTales: The Movies",
                "VeggieTales: The Movies", List.of("p08", "j02")));
        final List<MovieShelf.Entry> rows = MovieShelf.arrange(m, c, MovieShelf.ALL,
                MovieShelf.SORT_AZ);
        same("each kind is one row, together under V",
                "Up | VeggieTales(2) | VeggieTales: LarryBoy(2) | VeggieTales: The Movies(2)",
                names(rows));
        same("a kind's films in release order", "v93 v96",
                ids(find(rows, "VeggieTales").members));
        same("LarryBoy in release order", "l97 l99",
                ids(find(rows, "VeggieTales: LarryBoy").members));
        same("the cinema films in release order", "j02 p08",
                ids(find(rows, "VeggieTales: The Movies").members));
        same("they are all Kids & family", 7,
                MovieShelf.arrange(m, c, MovieShelf.KIDS, MovieShelf.SORT_YEAR).size());
        // The server made a set of its own out of two LarryBoy films (2026-12-20: the movie
        // database's "LarryBoy: The Cartoon Adventures"), and it sorts first: the series made by
        // hand keeps its films all the same.
        final List<MovieShelf.Collection> withAuto = new ArrayList<>();
        withAuto.add(new MovieShelf.Collection("cA", "LarryBoy: The Cartoon Adventures",
                "LarryBoy: The Cartoon Adventures", List.of("l97", "l99"), true));
        withAuto.addAll(c);
        final List<MovieShelf.Entry> kept = MovieShelf.arrange(m, withAuto, MovieShelf.ALL,
                MovieShelf.SORT_AZ);
        same("a hand-made series wins over the server's own set",
                "Up | VeggieTales(2) | VeggieTales: LarryBoy(2) | VeggieTales: The Movies(2)",
                names(kept));
        // …and without knowing who made them, the bigger series keeps the films
        final List<MovieShelf.Collection> sized = new ArrayList<>();
        sized.add(new MovieShelf.Collection("cA", "A Small Set", "A Small Set",
                List.of("l97", "l99")));
        sized.add(new MovieShelf.Collection("cB", "Everything Veggie", "Everything Veggie",
                List.of("v96", "v93", "l99", "l97", "gone")));
        same("the bigger series wins", "Everything Veggie(4) | Jonah: A VeggieTales Movie | "
                + "The Pirates Who Don't Do Anything: A VeggieTales Movie | Up",
                names(MovieShelf.arrange(m, sized, MovieShelf.ALL, MovieShelf.SORT_AZ)));
        // …but an automatic set still shows the films no hand-made series has
        final List<MovieShelf.Collection> mixed = new ArrayList<>();
        mixed.add(new MovieShelf.Collection("cA", "Auto Veggie", "Auto Veggie",
                List.of("v96", "v93", "l99", "l97"), true));
        mixed.add(new MovieShelf.Collection("cL", "VeggieTales: LarryBoy",
                "VeggieTales: LarryBoy", List.of("l99", "l97")));
        same("an automatic set keeps what is left", "Auto Veggie(2) | Jonah: A VeggieTales Movie"
                + " | The Pirates Who Don't Do Anything: A VeggieTales Movie | Up | "
                + "VeggieTales: LarryBoy(2)",
                names(MovieShelf.arrange(m, mixed, MovieShelf.ALL, MovieShelf.SORT_AZ)));
        final List<MovieShelf.Entry> byYear = MovieShelf.arrange(m, c, MovieShelf.ALL,
                MovieShelf.SORT_YEAR);
        same("by year lists the films themselves, newest first", "up", byYear.get(0).movie.id);
        same("…down to the oldest", "v93", byYear.get(byYear.size() - 1).movie.id);
    }

    /** "Move to Movies": the name a film is filed under (MovieNames). */
    private static void names() {
        same("the year is added", "Jonah: A VeggieTales Movie (2002)",
                MovieNames.withYear("Jonah: A VeggieTales Movie", 2002));
        same("not twice", "Jonah (2002)", MovieNames.withYear("Jonah (2002)", 2002));
        same("the name's own year wins", "Jonah (2002)", MovieNames.withYear("Jonah (2002)", 1999));
        same("no year known", "Jonah", MovieNames.withYear("  Jonah ", 0));
        same("spaces tidied", "Rack, Shack & Benny (1995)",
                MovieNames.withYear("Rack,  Shack &  Benny", 1995));
        same("nothing stays nothing", "", MovieNames.withYear(null, 1995));
        same("year read", 2002, MovieNames.year("Jonah: A VeggieTales Movie (2002)"));
        same("year read with spaces", 1993, MovieNames.year("Where's God ( 1993 ) "));
        same("no year", 0, MovieNames.year("1993 - Wheres God When I'm Scared"));
        same("a year in the middle isn't the film's", 0, MovieNames.year("2001 (1968) A Space"));
        same("not a year", 0, MovieNames.year("Apollo (13)"));
        same("title without its year", "Jonah: A VeggieTales Movie",
                MovieNames.title("Jonah: A VeggieTales Movie (2002)"));
        same("a title with brackets keeps them", "Esther (The Girl Who Became Queen)",
                MovieNames.title("Esther (The Girl Who Became Queen) (2000)"));
        same("no year: the whole name", "Madame Blueberry", MovieNames.title(" Madame Blueberry "));
    }

    private static void same(final String what, final Object want, final Object got) {
        checks++;
        if (want == null ? got != null : !want.equals(got)) {
            failures++;
            System.out.println("FAIL " + what + "\n  want: " + want + "\n  got:  " + got);
        }
    }
}
