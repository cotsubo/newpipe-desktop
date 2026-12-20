package npd;

import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonWriter;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Set;

/** The app's own preferences (settings.json in the data folder). */
final class Settings {
    private static final JsonObject DEFAULTS = new JsonObject();

    static {
        DEFAULTS.put("theme", "black");          // black | dark | light
        DEFAULTS.put("quality", "1080");         // highest picture height to pick by default
        DEFAULTS.put("codec", "auto");           // auto | avc1 | vp9
        DEFAULTS.put("autoplay", true);          // play the next related video when one ends
        DEFAULTS.put("smartShuffle", true);      // a playlist's Shuffle is Smart shuffle (off: random)
        DEFAULTS.put("audioOnly", false);        // start videos without the picture
        DEFAULTS.put("volume", 1.0);
        DEFAULTS.put("speed", 1.0);
        DEFAULTS.put("captions", "");            // language to show captions in, "" = off
        DEFAULTS.put("country", "US");
        DEFAULTS.put("language", "en");
        DEFAULTS.put("restricted", false);       // YouTube restricted mode
        DEFAULTS.put("watchHistory", true);
        DEFAULTS.put("resumePlayback", true);
        DEFAULTS.put("searchHistory", true);
        DEFAULTS.put("remoteSuggestions", true);
        DEFAULTS.put("feedHideWatched", false);
        DEFAULTS.put("feedHideShorts", false);   // leave YouTube Shorts out of What's New
        DEFAULTS.put("audioLanguage", "en");     // audio track to play first ("original" = as uploaded)
        DEFAULTS.put("downloadFolder", "");      // "" = the Downloads folder
        DEFAULTS.put("phoneSync", false);        // let a paired phone sync over the home network
        DEFAULTS.put("feedAutoRefresh", true);
        DEFAULTS.put("feedAutoRefreshMinutes", 60);
        DEFAULTS.put("showComments", true);
        DEFAULTS.put("hardwareDecoding", true);  // Linux: let GStreamer use the graphics chip
    }

    private static final Set<String> NEEDS_RESTART = Set.of("country", "language");

    private final Path file;
    private final JsonObject values = new JsonObject();

    Settings(final Path file) {
        this.file = file;
        values.putAll(DEFAULTS);
        try {
            if (Files.exists(file)) {
                values.putAll(JsonParser.object().from(Files.readString(file, StandardCharsets.UTF_8)));
            }
        } catch (final Exception e) {
            System.err.println("settings.json unreadable, using defaults: " + e);
        }
    }

    synchronized JsonObject all() {
        final JsonObject copy = new JsonObject();
        copy.putAll(values);
        return copy;
    }

    synchronized Object get(final String key) {
        return values.get(key);
    }

    synchronized boolean bool(final String key) {
        return Boolean.TRUE.equals(values.get(key));
    }

    synchronized String str(final String key) {
        final Object v = values.get(key);
        return v == null ? "" : v.toString();
    }

    synchronized long num(final String key) {
        final Object v = values.get(key);
        if (v instanceof Number n) {
            return n.longValue();
        }
        try {
            // version 1.0.0 saved choices from drop-down lists as text ("15")
            return v == null ? 0 : (long) Double.parseDouble(v.toString());
        } catch (final NumberFormatException e) {
            return DEFAULTS.get(key) instanceof Number d ? d.longValue() : 0;
        }
    }

    /** Keep each setting the type its default has (a list in the window sends numbers as text). */
    private static Object coerce(final String key, final Object v) {
        final Object d = DEFAULTS.get(key);
        if (d instanceof Number && v instanceof String s) {
            try {
                final double x = Double.parseDouble(s.trim());
                return x == Math.rint(x) && !(d instanceof Double) ? (Object) (long) x : (Object) x;
            } catch (final NumberFormatException e) {
                return d;
            }
        }
        if (d instanceof Boolean && v instanceof String s) {
            return Boolean.parseBoolean(s.trim());
        }
        if (d instanceof String && v != null && !(v instanceof String)) {
            return String.valueOf(v);
        }
        return v;
    }

    /** Apply known keys only; returns true if something changed that needs a restart. */
    synchronized boolean update(final Map<String, Object> changes) throws Exception {
        boolean restart = false;
        for (final Map.Entry<String, Object> e : changes.entrySet()) {
            if (!DEFAULTS.containsKey(e.getKey())) {
                continue;
            }
            if ("speed".equals(e.getKey()) && !(e.getValue() instanceof Number n && n.doubleValue() > 0)) {
                continue; // the player reports speed 0 while it waits for data
            }
            if (NEEDS_RESTART.contains(e.getKey()) && !String.valueOf(e.getValue())
                    .equals(String.valueOf(values.get(e.getKey())))) {
                restart = true;
            }
            values.put(e.getKey(), coerce(e.getKey(), e.getValue()));
        }
        final Path tmp = file.resolveSibling("settings.json.tmp");
        Files.writeString(tmp, JsonWriter.indent("  ").string().value(values).done(), StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        return restart;
    }
}
