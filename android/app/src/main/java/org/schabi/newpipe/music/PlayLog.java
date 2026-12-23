package org.schabi.newpipe.music;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamType;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import npd.sync.MusicLog;

/**
 * The music player's own memory on this phone:
 * <ul>
 * <li>what played and when (every stream that starts in the player, up to 20 minutes long), and
 * which were skipped (left before half of it, within its first two minutes): the listening
 * patterns the mixes follow ({@link MusicPatterns});</li>
 * <li>what was learned when a song played: YouTube's tags and category, which say a song's genre
 * and whether it is music at all;</li>
 * <li>your own choices of genre (long-press a song → Change genre).</li>
 * </ul>
 * Files in the app's own storage (music/plays.jsonl, music/learned.json) and the preferences
 * "npsync_music". How they are kept, and how they are shared with the computer this phone is
 * paired with (plays and choices made on either count on both), is {@link MusicLog}, the same
 * code the computer runs. A phone that isn't paired sends nothing anywhere.
 */
public final class PlayLog {
    private static final String TAG = "MusicPlayLog";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        final Thread t = new Thread(r, "music-log");
        t.setDaemon(true);
        return t;
    });
    private static final String PREFS = "npsync_music";
    private static final String K_CHOICES = "choices";
    /** When each choice was made, and what sync has to remember ({@link MusicLog#NOTES}). */
    private static final String K_SYNC = "sync";

    /** One stream that started playing. */
    static final class Entry {
        final long at;
        final int service;
        final String url;
        final String title;
        final String uploader;
        final long duration;
        final boolean skipped;
        /** It played on another device (the computer, another phone) and came here by sync. */
        final boolean foreign;

        Entry(final MusicLog.Play p) {
            this.at = p.at;
            this.service = p.service;
            this.url = p.url;
            this.title = p.title;
            this.uploader = p.uploader;
            this.duration = p.duration;
            this.skipped = p.skipped;
            this.foreign = p.foreign;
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

    @Nullable
    private static MusicLog log;

    private PlayLog() {
    }

    /**
     * The log itself: for sync (sync/NpdSync), which sends what is new here to the paired
     * computer and takes what is new there.
     */
    @NonNull
    public static synchronized MusicLog log(@NonNull final Context context) {
        if (log == null) {
            log = new MusicLog(new Kept(context.getApplicationContext()), false);
        }
        return log;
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
                || info.getDuration() > MusicLog.LONGEST_SECONDS) {
            return;
        }
        final Context app = context.getApplicationContext();
        final MusicLog.Play play = new MusicLog.Play(System.currentTimeMillis(),
                info.getServiceId(), info.getUrl(), info.getName(), info.getUploaderName(),
                info.getDuration());
        final List<String> tags = new ArrayList<>();
        for (final String tag : info.getTags()) {
            if (tag != null && !tag.trim().isEmpty() && tags.size() < 15) {
                tags.add(tag.trim());
            }
        }
        final String category = info.getCategory() == null ? "" : info.getCategory();
        IO.execute(() -> {
            try {
                log(app).record(play, tags, category);
            } catch (final Exception e) {
                Log.w(TAG, "Couldn't log a play", e);
            }
        });
    }

    /** Every play in the log, oldest first (a copy). */
    static List<Entry> plays(@NonNull final Context context) {
        final List<Entry> out = new ArrayList<>();
        try {
            for (final MusicLog.Play p : log(context).plays()) {
                out.add(new Entry(p));
            }
        } catch (final IOException e) {
            Log.w(TAG, "Couldn't read the play log", e);
        }
        return out;
    }

    /** What was learned, by "serviceId url" (a copy). */
    static Map<String, Learned> learned(@NonNull final Context context) {
        final Map<String, Learned> out = new HashMap<>();
        try {
            for (final Map.Entry<String, MusicLog.Learned> e
                    : log(context).learned().entrySet()) {
                out.put(e.getKey(), new Learned(e.getValue().tags, e.getValue().category));
            }
        } catch (final IOException e) {
            Log.w(TAG, "Couldn't read what was learned", e);
        }
        return out;
    }

    /** Your choices of genre, by "serviceId url": a genre's key or {@link MusicGenres#NOT_MUSIC}. */
    static Map<String, String> choices(@NonNull final Context context) {
        try {
            return new HashMap<>(log(context).choices());
        } catch (final IOException e) {
            Log.w(TAG, "Couldn't read the genre choices", e);
            return new HashMap<>();
        }
    }

    /** Keeps your choice for a song ("" forgets it and lets the sorting decide again). */
    static void choose(@NonNull final Context context, @NonNull final String songId,
                       @NonNull final String genre) {
        try {
            log(context).choose(songId, genre, System.currentTimeMillis());
        } catch (final Exception e) {
            Log.w(TAG, "Couldn't keep a genre choice", e);
        }
    }

    /** Also read and written by backup/Backup (Export and Import database). */
    public static SharedPreferences prefs(final Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Export and Import database (backup/Backup; backup/BackupData reads and writes the texts
    // with MusicLog's own readers and writers)
    //////////////////////////////////////////////////////////////////////////*/

    /** The two files as they are: {the play log, what was learned}, "" where there is none. */
    @NonNull
    public static String[] texts(@NonNull final Context context) {
        final Kept kept = new Kept(context.getApplicationContext());
        final MusicLog it = log(context);
        synchronized (it) {
            final String[] out = {"", ""};
            final String[] names = {MusicLog.PLAYS, MusicLog.LEARNED};
            for (int i = 0; i < names.length; i++) {
                try {
                    out[i] = kept.read(names[i]);
                } catch (final Exception e) {
                    Log.w(TAG, "Couldn't read " + names[i], e);
                }
            }
            return out;
        }
    }

    /**
     * Puts these in the files' place (null: that file stays as it is), and reads everything
     * anew the next time it is needed: the files, and the preferences an import has just
     * written.
     */
    public static void replace(@NonNull final Context context, @Nullable final String playLog,
                               @Nullable final String whatWasLearned) throws Exception {
        final Kept kept = new Kept(context.getApplicationContext());
        final MusicLog it = log(context);
        synchronized (it) {
            if (playLog != null) {
                kept.write(MusicLog.PLAYS, playLog);
            }
            if (whatWasLearned != null) {
                kept.write(MusicLog.LEARNED, whatWasLearned);
            }
            it.changedOutside();
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Where it is kept
    //////////////////////////////////////////////////////////////////////////*/

    /** The two files in music/, and the two preferences. */
    private static final class Kept implements MusicLog.Files {
        private final Context app;

        Kept(final Context app) {
            this.app = app;
        }

        private File dir() {
            final File d = new File(app.getFilesDir(), "music");
            if (!d.isDirectory() && !d.mkdirs()) {
                Log.w(TAG, "Couldn't make " + d);
            }
            return d;
        }

        @Nullable
        private static String pref(final String name) {
            return MusicLog.CHOICES.equals(name) ? K_CHOICES
                    : MusicLog.NOTES.equals(name) ? K_SYNC : null;
        }

        @Override
        public String read(final String name) throws IOException {
            final String pref = pref(name);
            if (pref != null) {
                return prefs(app).getString(pref, "");
            }
            final File f = new File(dir(), name);
            if (!f.exists()) {
                return "";
            }
            final StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), StandardCharsets.UTF_8))) {
                final char[] buf = new char[8192];
                int n;
                while ((n = r.read(buf)) > 0) {
                    sb.append(buf, 0, n);
                }
            }
            return sb.toString();
        }

        @Override
        public void write(final String name, final String text) throws IOException {
            final String pref = pref(name);
            if (pref != null) {
                prefs(app).edit().putString(pref, text).apply();
                return;
            }
            final File f = new File(dir(), name);
            if (text.isEmpty()) {
                if (f.exists() && !f.delete()) {
                    throw new IOException("Couldn't remove " + name);
                }
                return;
            }
            final File tmp = new File(dir(), name + ".tmp");
            try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp, false),
                    StandardCharsets.UTF_8)) {
                w.write(text);
            }
            if (!tmp.renameTo(f)) {
                throw new IOException("Couldn't replace " + name);
            }
        }

        @Override
        public void append(final String name, final String text) throws IOException {
            try (Writer w = new OutputStreamWriter(new FileOutputStream(
                    new File(dir(), name), true), StandardCharsets.UTF_8)) {
                w.write(text);
            }
        }
    }
}
