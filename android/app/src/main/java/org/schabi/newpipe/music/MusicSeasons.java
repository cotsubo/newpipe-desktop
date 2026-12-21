package org.schabi.newpipe.music;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.Month;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Which holidays' songs belong in a mix on a given day, and how much (US dates). Outside its
 * time a holiday's songs stay out of every mix (no Christmas songs in July); they can still be
 * played from their own genre. Plain Java, checked by android/music-test.
 *
 * <ul>
 * <li>Christmas: from the day after Thanksgiving, growing towards Christmas Eve and Day, half on
 * the 26th, a little until New Year's Day.</li>
 * <li>New Year's: December 30 to January 1.</li>
 * <li>Thanksgiving: the four days up to the fourth Thursday of November.</li>
 * <li>Easter: Palm Sunday to Easter Monday, most on Good Friday and Easter Sunday.</li>
 * <li>Halloween: October 24–31.</li>
 * <li>Patriotic: Memorial Day weekend, July 1–4, Veterans Day.</li>
 * </ul>
 */
public final class MusicSeasons {
    private MusicSeasons() {
    }

    /** Each holiday whose time it is, with how much it counts (0–1, 1 on the day itself). */
    public static Map<String, Double> weights(final LocalDate day) {
        final Map<String, Double> out = new LinkedHashMap<>();
        final double christmas = christmas(day);
        if (christmas > 0) {
            out.put(MusicGenres.CHRISTMAS, christmas);
        }
        final double newYear = newYear(day);
        if (newYear > 0) {
            out.put(MusicGenres.NEW_YEAR, newYear);
        }
        final LocalDate thanks = thanksgiving(day.getYear());
        final long toThanks = ChronoUnit.DAYS.between(day, thanks);
        if (toThanks == 0) {
            out.put(MusicGenres.THANKSGIVING, .6);
        } else if (toThanks > 0 && toThanks <= 3) {
            out.put(MusicGenres.THANKSGIVING, .35);
        }
        final LocalDate easter = easter(day.getYear());
        final long toEaster = ChronoUnit.DAYS.between(day, easter);
        if (toEaster == 0) {
            out.put(MusicGenres.EASTER, .8);
        } else if (toEaster == 2) {
            out.put(MusicGenres.EASTER, .5);              // Good Friday
        } else if (toEaster == -1) {
            out.put(MusicGenres.EASTER, .3);              // Easter Monday
        } else if (toEaster > 0 && toEaster <= 7) {
            out.put(MusicGenres.EASTER, .35);             // Holy Week from Palm Sunday
        }
        if (day.getMonth() == Month.OCTOBER && day.getDayOfMonth() >= 24) {
            out.put(MusicGenres.HALLOWEEN, day.getDayOfMonth() == 31 ? .6 : .3);
        }
        final double patriotic = patriotic(day);
        if (patriotic > 0) {
            out.put(MusicGenres.PATRIOTIC, patriotic);
        }
        return out;
    }

    private static double christmas(final LocalDate day) {
        final int y = day.getYear();
        if (day.getMonth() == Month.JANUARY) {
            return day.getDayOfMonth() == 1 ? .1 : 0;
        }
        if (day.getMonth() != Month.NOVEMBER && day.getMonth() != Month.DECEMBER) {
            return 0;
        }
        final LocalDate start = thanksgiving(y).plusDays(1);
        final LocalDate eve = LocalDate.of(y, 12, 24);
        if (day.isBefore(start)) {
            return 0;
        }
        if (day.isBefore(eve)) {
            final double span = Math.max(1, ChronoUnit.DAYS.between(start, eve.minusDays(1)));
            return .35 + .5 * ChronoUnit.DAYS.between(start, day) / span;
        }
        final int d = day.getDayOfMonth();
        if (d == 24 || d == 25) {
            return 1;
        }
        if (d == 26) {
            return .5;
        }
        return .15;                                     // December 27–31
    }

    private static double newYear(final LocalDate day) {
        if (day.getMonth() == Month.DECEMBER && day.getDayOfMonth() == 31) {
            return .6;
        }
        if (day.getMonth() == Month.DECEMBER && day.getDayOfMonth() == 30) {
            return .3;
        }
        if (day.getMonth() == Month.JANUARY && day.getDayOfMonth() == 1) {
            return .5;
        }
        return 0;
    }

    private static double patriotic(final LocalDate day) {
        final LocalDate memorial = LocalDate.of(day.getYear(), 5, 31)
                .with(TemporalAdjusters.lastInMonth(DayOfWeek.MONDAY));
        final long toMemorial = ChronoUnit.DAYS.between(day, memorial);
        if (toMemorial >= 0 && toMemorial <= 2) {
            return toMemorial == 0 ? .4 : .3;
        }
        if (day.getMonth() == Month.JULY && day.getDayOfMonth() <= 4) {
            return day.getDayOfMonth() == 4 ? .6 : .3;
        }
        if (day.getMonth() == Month.NOVEMBER && day.getDayOfMonth() == 11) {
            return .25;
        }
        return 0;
    }

    /** The fourth Thursday of November. */
    public static LocalDate thanksgiving(final int year) {
        return LocalDate.of(year, 11, 1)
                .with(TemporalAdjusters.dayOfWeekInMonth(4, DayOfWeek.THURSDAY));
    }

    /** Easter Sunday (Western), by the anonymous Gregorian algorithm. */
    public static LocalDate easter(final int year) {
        final int a = year % 19;
        final int b = year / 100;
        final int c = year % 100;
        final int d = b / 4;
        final int e = b % 4;
        final int f = (b + 8) / 25;
        final int g = (b - f + 1) / 3;
        final int h = (19 * a + b - d - g + 15) % 30;
        final int i = c / 4;
        final int k = c % 4;
        final int l = (32 + 2 * e + 2 * i - h - k) % 7;
        final int m = (a + 11 * h + 22 * l) / 451;
        final int month = (h + l - 7 * m + 114) / 31;
        final int dayOfMonth = (h + l - 7 * m + 114) % 31 + 1;
        return LocalDate.of(year, month, dayOfMonth);
    }

    /** "morning", "afternoon", "evening" or "night", for a mix's name. */
    public static String partOfDay(final int hour) {
        if (hour >= 5 && hour < 12) {
            return "morning";
        }
        if (hour >= 12 && hour < 17) {
            return "afternoon";
        }
        if (hour >= 17 && hour < 22) {
            return "evening";
        }
        return "night";
    }
}
