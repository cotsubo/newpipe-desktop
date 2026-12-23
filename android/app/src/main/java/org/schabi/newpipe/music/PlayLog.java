package org.schabi.newpipe.music;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamType;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The music player's own memory, on the phone only:
 * <ul>
 * <li>what played and when (every stream that starts in the player, up to 20 minutes long), and
 * which were skipped (left before half of it, within its first two minutes): the listening
 * patterns the mixes follow ({@link MusicPatterns});</li>
 * <li>what was learned when a song played: YouTube's tags and category, which say a song's genre
 * and whether it is music at all;</li>
 * <li>your own choices of genre (long-press a song → Change genre).</li>
 * </ul>
 * Files in the app's own storage (music/plays.jsonl, music/learned.json); nothing is sent
 * anywhere.
 */
public final class PlayLog {
    private static final String TAG = "MusicPlayLog";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        final Thread t = new Thread(r, "music-log");
        t.setDaemon(true);
        return t;
    });
    /** Plays kept; the file is cut back to this when it holds twice as many lines. */
    static final int KEEP_PLAYS = 4000;
    static final int KEEP_LEARNED = 4000;
    /** Longer streams are not songs: not logged. */
    static final long LONGEST_SECONDS = 20 * 60;
    private static final String PREFS = "npsync_music";
    private static final String K_CHOICES = "choices";

    /** One stream that started playing. */
    static final class Entry {
        final long at;
        final int service;
        final String url;
        final String title;
        final String uploader;
        final long duration;
        boolean skipped;

        Entry(final long at, final int service, final String url, final String title,
              final String uploader, final long duration) {
            this.at = at;
            this.service = service;
            this.url = url;
            this.title = title;
            this.uploader = uploader;
            this.duration = duration;
        }

        String id() {
            return service + " " + url;
        }
    }

    /** What was learned about a song when it played. */
    static final class Learned {
        final List<String> tags;
        final String category;

        Learned(final List<String> tags, final String category) {
            this.tags = tags;
            this.category = category;
        }
    }

    private static final Object LOCK = new Object();
    @Nullable
    private static List<Entry> plays;
    @Nullable
    private static Map<String, Learned> learned;
    private static int lines;

    private PlayLog() {
    }

    /**
     * The player's hook (Player.updateMetadataWith, android/apply.py): a stream started. On the
     * main thread; the writing is done on a thread of its own.
     */
    public static void started(@NonNull final Context context, @Nullable final StreamInfo info) {
        if (info == null) {
            return;
        }
        final StreamType type = info.getStreamType();
        if (type == StreamType.LIVE_STREAM || type == StreamType.AUDIO_LIVE_STREAM
                || type == StreamType.POST_LIVE_STREAM
                || type == StreamType.POST_LIVE_AUDIO_STREAM
                || info.getDuration() > LONGEST_SECONDS) {
            return;
        }
        final Context app = context.getApplicationContext();
        final Entry entry = new Entry(System.currentTimeMillis(), info.getServiceId(),
                info.getUrl(), info.getName(), info.getUploaderName(), info.getDuration());
        final List<String> tags = new ArrayList<>();
        for (final String tag : info.getTags()) {
            if (tag != null && !tag.trim().isEmpty() && tags.size() < 15) {
                tags.add(tag.trim());
            }
        }
        final String category = info.getCategory() == null ? "" : info.getCategory();
        IO.execute(() -> {
            try {
                record(app, entry, tags, category);
            } catch (final Exception e) {
                Log.w(TAG, "Couldn't log a play", e);
            }
        });
    }

    private static void record(final Context app, final Entry entry, final List<String> tags,
                               final String category) throws Exception {
        synchronized (LOCK) {
            load(app);
            final Entry last = plays.isEmpty() ? null : plays.get(plays.size() - 1);
            if (last != null && last.id().equals(entry.id()) && entry.at - last.at < 15_000) {
                return;                           // the same song again at once (a reload)
            }
            final StringBuilder out = new StringBuilder();
            if (last != null && !last.id().equals(entry.id()) && last.duration >= 60) {
                final long played = entry.at - last.at;
                if (played >= 0 && played < Math.min(last.duration * 500L, 120_000L)) {
                    last.skipped = true;
                    out.append(new JSONObject().put("k", 1).put("at", entry.at)
                            .put("s", last.service).put("u", last.url)).append('\n');
                }
            }
            plays.add(entry);
            out.append(new JSONObject().put("p", 1).put("at", entry.at).put("s", entry.service)
                    .put("u", entry.url).put("t", entry.title).put("a", entry.uploader)
                    .put("d", entry.duration)).append('\n');
            append(app, out.toString());
            lines += out.toString().split("\n").length;
            if (lines > 2 * KEEP_PLAYS) {
                rewrite(app);
            }
            if (!tags.isEmpty() || !category.isEmpty()) {
                final Learned before = learned.get(entry.id());
                if (before == null || !before.tags.equals(tags)
                        || !before.category.equals(category)) {
                    learned.remove(entry.id());
                    learned.put(entry.id(), new Learned(tags, category));
                    while (learned.size() > KEEP_LEARNED) {
                        learned.remove(learned.keySet().iterator().next());
                    }
                    saveLearned(app);
                }
            }
        }
    }

    /** Every play in the log, oldest first (a copy). */
    static List<Entry> plays(@NonNull final Context context) {
        synchronized (LOCK) {
            load(context.getApplicationContext());
            return new ArrayList<>(plays);
        }
    }

    /** What was learned, by "serviceId url" (a copy). */
    static Map<String, Learned> learned(@NonNull final Context context) {
        synchronized (LOCK) {
            load(context.getApplicationContext());
            return new HashMap<>(learned);
        }
    }

    /** Your choices of genre, by "serviceId url": a genre's key or {@link MusicGenres#NOT_MUSIC}. */
    static Map<String, String> choices(@NonNull final Context context) {
        final Map<String, String> out = new HashMap<>();
        try {
            final JSONObject o = new JSONObject(prefs(context).getString(K_CHOICES, "{}"));
            final JSONArray names = o.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    out.put(names.getString(i), o.getString(names.getString(i)));
                }
            }
        } catch (final Exception e) {
            Log.w(TAG, "Couldn't read the genre choices", e);
        }
        return out;
    }

    /** Keeps your choice for a song ("" forgets it and lets the sorting decide again). */
    static void choose(@NonNull final Context context, @NonNull final String songId,
                       @NonNull final String genre) {
        try {
            final SharedPreferences p = prefs(context);
            final JSONObject o = new JSONObject(p.getString(K_CHOICES, "{}"));
            if (genre.isEmpty()) {
                o.remove(songId);
            } else {
                o.put(songId, genre);
            }
            p.edit().putString(K_CHOICES, o.toString()).apply();
        } catch (final Exception e) {
            Log.w(TAG, "Couldn't keep a genre choice", e);
        }
    }

    /** Also read and written by backup/Backup (Export and Import database). */
    public static SharedPreferences prefs(final Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Export and Import database (backup/Backup; backup/BackupData reads and writes the same
    // lines as load() and rewrite() here: change them together)
    //////////////////////////////////////////////////////////////////////////*/

    /** The two files as they are: {the play log, what was learned}, "" where there is none. */
    @NonNull
    public static String[] texts(@NonNull final Context context) {
        final Context app = context.getApplicationContext();
        synchronized (LOCK) {
            final String[] out = {"", ""};
            final String[] names = {"plays.jsonl", "learned.json"};
            for (int i = 0; i < names.length; i++) {
                final File f = new File(dir(app), names[i]);
                if (f.exists()) {
                    try {
                        out[i] = read(f);
                    } catch (final Exception e) {
                        Log.w(TAG, "Couldn't read " + f, e);
                    }
                }
            }
            return out;
        }
    }

    /**
     * Puts these in the files' place (null: that file stays as it is), and reads them anew
     * the next time they are needed.
     */
    public static void replace(@NonNull final Context context, @Nullable final String playLog,
                               @Nullable final String whatWasLearned) throws Exception {
        final Context app = context.getApplicationContext();
        synchronized (LOCK) {
            final String[] texts = {playLog, whatWasLearned};
            final String[] names = {"plays.jsonl", "learned.json"};
            for (int i = 0; i < names.length; i++) {
                if (texts[i] != null) {
                    final File tmp = new File(dir(app), names[i] + ".tmp");
                    write(tmp, texts[i]);
                    if (!tmp.renameTo(new File(dir(app), names[i]))) {
                        throw new Exception("Couldn't replace " + names[i]);
                    }
                }
            }
            plays = null;
            learned = null;
            lines = 0;
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Files
    //////////////////////////////////////////////////////////////////////////*/

    private static File dir(final Context app) {
        final File d = new File(app.getFilesDir(), "music");
        if (!d.isDirectory() && !d.mkdirs()) {
            Log.w(TAG, "Couldn't make " + d);
        }
        return d;
    }

    private static void load(final Context app) {
        if (plays != null) {
            return;
        }
        plays = new ArrayList<>();
        learned = new LinkedHashMap<>();
        lines = 0;
        final File log = new File(dir(app), "plays.jsonl");
        if (log.exists()) {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(
                    new FileInputStream(log), StandardCharsets.UTF_8))) {
                final Map<String, Entry> lastOf = new HashMap<>();
                String line;
                while ((line = r.readLine()) != null) {
                    lines++;
                    if (line.trim().isEmpty()) {
                        continue;
                    }
                    try {
                        final JSONObject o = new JSONObject(line);
                        if (o.has("p")) {
                            final Entry e = new Entry(o.getLong("at"), o.getInt("s"),
                                    o.getString("u"), o.optString("t", ""),
                                    o.optString("a", ""), o.optLong("d", -1));
                            plays.add(e);
                            lastOf.put(e.id(), e);
                        } else if (o.has("k")) {
                            final Entry e = lastOf.get(o.getInt("s") + " " + o.getString("u"));
                            if (e != null) {
                                e.skipped = true;
                            }
                        }
                    } catch (final Exception e) {
                        // a line cut short when the phone stopped: skip it
                    }
                }
            } catch (final Exception e) {
                Log.w(TAG, "Couldn't read the play log", e);
            }
        }
        final File known = new File(dir(app), "learned.json");
        if (known.exists()) {
            try {
                final JSONObject o = new JSONObject(read(known));
                final JSONArray names = o.names();
                if (names != null) {
                    for (int i = 0; i < names.length(); i++) {
                        final JSONObject v = o.getJSONObject(names.getString(i));
                        final List<String> tags = new ArrayList<>();
                        final JSONArray t = v.optJSONArray("t");
                        if (t != null) {
                            for (int k = 0; k < t.length(); k++) {
                                tags.add(t.getString(k));
                            }
                        }
                        learned.put(names.getString(i), new Learned(tags, v.optString("c", "")));
                    }
                }
            } catch (final Exception e) {
                Log.w(TAG, "Couldn't read what was learned", e);
            }
        }
    }

    private static void append(final Context app, final String text) throws Exception {
        try (Writer w = new OutputStreamWriter(new FileOutputStream(
                new File(dir(app), "plays.jsonl"), true), StandardCharsets.UTF_8)) {
            w.write(text);
        }
    }

    /** Cuts the log back to its newest {@link #KEEP_PLAYS} plays. */
    private static void rewrite(final Context app) throws Exception {
        final List<Entry> keep = plays.subList(Math.max(0, plays.size() - KEEP_PLAYS),
                plays.size());
        final StringBuilder sb = new StringBuilder();
        for (final Entry e : keep) {
            sb.append(new JSONObject().put("p", 1).put("at", e.at).put("s", e.service)
                    .put("u", e.url).put("t", e.title).put("a", e.uploader).put("d", e.duration))
                    .append('\n');
            if (e.skipped) {
                sb.append(new JSONObject().put("k", 1).put("at", e.at).put("s", e.service)
                        .put("u", e.url)).append('\n');
            }
        }
        final File tmp = new File(dir(app), "plays.jsonl.tmp");
        write(tmp, sb.toString());
        if (!tmp.renameTo(new File(dir(app), "plays.jsonl"))) {
            throw new Exception("Couldn't replace the play log");
        }
        plays = new ArrayList<>(keep);
        lines = sb.toString().split("\n").length;
    }

    private static void saveLearned(final Context app) throws Exception {
        final JSONObject o = new JSONObject();
        for (final Map.Entry<String, Learned> e : learned.entrySet()) {
            o.put(e.getKey(), new JSONObject().put("t", new JSONArray(e.getValue().tags))
                    .put("c", e.getValue().category));
        }
        final File tmp = new File(dir(app), "learned.json.tmp");
        write(tmp, o.toString());
        if (!tmp.renameTo(new File(dir(app), "learned.json"))) {
            throw new Exception("Couldn't save what was learned");
        }
    }

    private static void write(final File f, final String text) throws Exception {
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f, false),
                StandardCharsets.UTF_8)) {
            w.write(text);
        }
    }

    private static String read(final File f) throws Exception {
        final StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f),
                StandardCharsets.UTF_8))) {
            final char[] buf = new char[8192];
            int n;
            while ((n = r.read(buf)) > 0) {
                sb.append(buf, 0, n);
            }
        }
        return sb.toString();
    }
}
