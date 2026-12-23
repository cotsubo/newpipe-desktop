package org.schabi.newpipe.backup;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * What kind of number each setting is, for "Import database" with settings.
 *
 * <p>NewPipe's export writes its settings as JSON, where a number is just a number: {@code 2.0},
 * {@code 1798012345}. Android keeps each setting as a Float, an Int or a Long, and reading one as
 * another kind fails. NewPipe's import takes the kind from what the JSON reader hands back, and
 * that goes wrong twice (NewPipe 0.29.3, and its dev branch in December 2026):</p>
 * <ul>
 * <li>a decimal comes back as a Double, never a Float, and NewPipe has no case for a Double: every
 * decimal setting was dropped (playback speed, pitch, the speed step, brightness, the popup's
 * width);</li>
 * <li>a whole number that fits comes back as an Int, also where the setting is a Long. The time of
 * the next update check is one (seconds, so it fits until 2038): after an import, checking for
 * updates failed every time until it was done by hand in Settings.</li>
 * </ul>
 * <p>{@link #typed} gives each number its own kind back. NewPipe Sync's export says which settings
 * are Floats and Longs ({@link #record}, kept in its own entry of the export file); for a file
 * without that (official NewPipe's, or an older NewPipe Sync's) a decimal is a Float, and a whole
 * number is a Long where NewPipe is known to keep one ({@link #KNOWN_LONGS}) or this phone
 * already does.</p>
 *
 * <p>Plain Java (no Android): android/backup-test checks it on a computer, with the JSON reader
 * NewPipe itself uses.</p>
 */
public final class PrefTypes {
    public static final String FLOAT = "float";
    public static final String LONG = "long";

    /**
     * Settings that are Longs: NewPipe 0.29.3's three (android/apply.py stops when NewPipe renames
     * one) and NewPipe Sync's own. Only a file that doesn't say its kinds needs this list, and a
     * phone that imported settings before 0.29.3-sync.22 ({@link #misread}).
     */
    static final Set<String> KNOWN_LONGS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "update_expiry_key",                    // when to check for updates next (unix s)
            "kao_last_checked",                     // the "Keep Android Open" notice (unix ms)
            "screen_brightness_timestamp_key",      // when the brightness was set (unix ms)
            "npd_update_asked_at")));               // sync/SelfUpdate: when an update was offered

    private final Map<String, String> recorded;
    private final Map<String, ?> here;

    /**
     * @param recorded what the export file says: setting → {@link #FLOAT} or {@link #LONG} (every
     *                 other number is an Int); null when the file doesn't say
     * @param here     this phone's settings as they are now (their kinds help when the file
     *                 doesn't say)
     */
    public PrefTypes(final Map<String, String> recorded, final Map<String, ?> here) {
        this.recorded = recorded;
        this.here = here == null ? Collections.emptyMap() : here;
    }

    /** For the export file: every setting that is a Float or a Long, by name. */
    public static Map<String, String> record(final Map<String, ?> settings) {
        final Map<String, String> out = new TreeMap<>();
        for (final Map.Entry<String, ?> e : settings.entrySet()) {
            if (e.getValue() instanceof Float) {
                out.put(e.getKey(), FLOAT);
            } else if (e.getValue() instanceof Long) {
                out.put(e.getKey(), LONG);
            }
        }
        return out;
    }

    /**
     * A setting's value as it was read from the export file's JSON, as the kind of value the
     * setting is: a Float, an Integer or a Long for a number, anything else as it came.
     */
    public Object typed(final String key, final Object parsed) {
        if (!(parsed instanceof Number)) {
            return parsed;
        }
        final Number n = (Number) parsed;
        final boolean whole = parsed instanceof Integer || parsed instanceof Long
                || parsed instanceof Short || parsed instanceof Byte
                || parsed instanceof java.math.BigInteger;
        if (!whole) {
            return n.floatValue();              // Android has no setting that is a Double
        }
        final boolean fitsInt = n.longValue() >= Integer.MIN_VALUE
                && n.longValue() <= Integer.MAX_VALUE;
        if (recorded != null) {
            final String said = recorded.get(key);
            if (LONG.equals(said)) {
                return n.longValue();
            } else if (FLOAT.equals(said)) {
                return n.floatValue();
            }
            return fitsInt ? (Object) n.intValue() : (Object) n.longValue();
        }
        final Object now = here.get(key);
        if (KNOWN_LONGS.contains(key) || now instanceof Long) {
            return n.longValue();
        } else if (now instanceof Float) {
            return n.floatValue();
        } else if (now instanceof Integer && fitsInt) {
            return n.intValue();
        }
        return parsed instanceof Integer ? (Object) n.intValue() : (Object) n.longValue();
    }

    /**
     * The Long settings that a settings import before 0.29.3-sync.22 left on this phone as Ints,
     * with the value to keep instead. Reading one as a Long fails, which is how the update check
     * stopped; NewPipe Sync puts them right when it starts.
     */
    public static Map<String, Long> misread(final Map<String, ?> settings) {
        final Map<String, Long> out = new LinkedHashMap<>();
        for (final String key : KNOWN_LONGS) {
            final Object v = settings.get(key);
            if (v instanceof Integer) {
                out.put(key, ((Integer) v).longValue());
            }
        }
        return out;
    }
}
