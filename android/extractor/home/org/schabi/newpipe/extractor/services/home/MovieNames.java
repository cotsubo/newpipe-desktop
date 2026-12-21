package org.schabi.newpipe.extractor.services.home;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The name a movie is filed under, as the server looks movies up: "Jonah (2002)". For "Move to
 * Movies" ({@link HomeLibrary}), where the name can be put right before the laptop files it.
 *
 * <p>Plain Java (no server, no JSON), so android/movies-test checks it on a computer.</p>
 */
final class MovieNames {
    private static final Pattern YEAR_AT_END =
            Pattern.compile("\\(\\s*((?:19|20)\\d{2})\\s*\\)\\s*$");

    private MovieNames() {
    }

    /** "Name (Year)": the year is added when it is known and the name doesn't end with one. */
    static String withYear(final String name, final int year) {
        final String n = name == null ? "" : name.trim().replaceAll("\\s+", " ");
        if (n.isEmpty() || year <= 0 || YEAR_AT_END.matcher(n).find()) {
            return n;
        }
        return n + " (" + year + ")";
    }

    /** The year at the end of "Jonah (2002)", or 0. */
    static int year(final String name) {
        final Matcher m = YEAR_AT_END.matcher(name == null ? "" : name);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    /** "Jonah (2002)" without its year: "Jonah". A name with no year at its end stays whole. */
    static String title(final String name) {
        final String n = name == null ? "" : name.trim();
        final Matcher m = YEAR_AT_END.matcher(n);
        return m.find() ? n.substring(0, m.start()).trim() : n;
    }
}
