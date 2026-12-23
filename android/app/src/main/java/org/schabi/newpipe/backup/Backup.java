package org.schabi.newpipe.backup;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.os.Build;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceManager;

import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonWriter;

import org.schabi.newpipe.BuildConfig;
import org.schabi.newpipe.R;
import org.schabi.newpipe.homemedia.HomeMedia;
import org.schabi.newpipe.music.MusicLibrary;
import org.schabi.newpipe.music.PlayLog;
import org.schabi.newpipe.streams.io.StoredFileHelper;
import org.schabi.newpipe.sync.NpdSync;
import org.schabi.newpipe.sync.SelfUpdate;
import org.schabi.newpipe.torrents.TorrentStore;
import org.schabi.newpipe.util.ZipHelper;

import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipOutputStream;

/**
 * One file moves a whole phone: NewPipe's "Export database" also takes NewPipe Sync's own data
 * (Home Media's settings, Find torrents, the music player), and "Import database" brings it
 * back, if you say so. What travels and what never does is decided in {@link BackupData}; the
 * questions are asked in {@link BackupUi}; this reads and writes the phone.
 *
 * <p>It also mends NewPipe's settings import, which loses every decimal setting and keeps some
 * whole numbers as the wrong kind ({@link PrefTypes}).</p>
 *
 * <p>NewPipe's own code calls in here at four places (android/apply.py): the export
 * ({@link #addTo}), the settings import ({@link #settingKinds}, {@link #settingsImported}), and
 * the Backup and restore screen ({@link BackupUi}).</p>
 */
public final class Backup {
    static final String TAG = "NpsBackup";
    /** Notes of this code's own: what the export was asked to hold, what an import left to do. */
    private static final String NOTES = "npsync_backup";
    private static final String N_EXPORT = "export";
    private static final String N_SETTINGS = "settings_imported";
    private static final String N_LEFT = "left_to_do";

    @Nullable
    private static volatile Application app;

    private Backup() {
    }

    /** At start-up (sync/NpdSync.init, from App.onCreate). */
    public static void init(@NonNull final Application application) {
        app = application;
        try {
            putRight(PreferenceManager.getDefaultSharedPreferences(application));
        } catch (final RuntimeException e) {
            Log.w(TAG, "couldn't look the settings over", e);
        }
        application.registerActivityLifecycleCallbacks(new BackupUi.Screens());
    }

    /**
     * A phone whose settings were imported before 0.29.3-sync.22 has Longs kept as Ints
     * ({@link PrefTypes#misread}): reading one fails, which stopped the update check (and with
     * it NewPipe Sync's own updates). Put right once; nothing to do on any other phone.
     */
    private static void putRight(final SharedPreferences settings) {
        final Map<String, Long> wrong = PrefTypes.misread(settings.getAll());
        if (wrong.isEmpty()) {
            return;
        }
        final SharedPreferences.Editor edit = settings.edit();
        for (final Map.Entry<String, Long> e : wrong.entrySet()) {
            edit.putLong(e.getKey(), e.getValue());
        }
        edit.apply();
        Log.i(TAG, "settings an older import kept as the wrong kind of number, put right: "
                + wrong.keySet());
    }

    private static SharedPreferences notes(final Context context) {
        return context.getApplicationContext().getSharedPreferences(NOTES, Context.MODE_PRIVATE);
    }

    /** What this phone holds ({@link BackupData.Phone}). */
    @NonNull
    static BackupData.Phone phone(@NonNull final Context context) {
        final Context c = context.getApplicationContext();
        final BackupData.Phone p = new BackupData.Phone();
        p.settings = PreferenceManager.getDefaultSharedPreferences(c).getAll();
        p.home = HomeMedia.prefs(c).getAll();
        p.torrents = TorrentStore.prefs(c).getAll();
        p.music = PlayLog.prefs(c).getAll();
        final String[] files = PlayLog.texts(c);
        p.plays = files[0];
        p.learned = files[1];
        p.model = Build.MODEL == null ? "" : Build.MODEL;
        p.app = BuildConfig.VERSION_NAME;
        p.paired = NpdSync.isPaired(c);
        p.defaultServer = c.getString(R.string.home_media_default_server);
        p.defaultLan = c.getString(R.string.home_media_default_lan);
        p.defaultServerId = c.getString(R.string.home_media_default_server_id);
        return p;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Export database
    //////////////////////////////////////////////////////////////////////////*/

    /** The groups the next export puts in ({@link BackupUi} asks just before it). */
    static void exportHolds(@NonNull final Context context,
                            @NonNull final Collection<String> groups) {
        notes(context).edit().putStringSet(N_EXPORT, new HashSet<>(groups)).apply();
    }

    /** What was chosen the last time (ticked again the next time); null: never asked. */
    @Nullable
    static Set<String> exportHeld(@NonNull final Context context) {
        final Set<String> groups = notes(context).getStringSet(N_EXPORT, null);
        return groups == null ? null : new HashSet<>(groups);
    }

    /**
     * From NewPipe's ImportExportManager.exportDatabase, after its own three entries: NewPipe
     * Sync's entry, with the groups chosen in {@link BackupUi}'s question (none, if it was never
     * asked) and what kind of number each of NewPipe's settings is. A failure here fails the
     * export, as one in NewPipe's own entries does: better than a file that looks whole.
     */
    public static void addTo(@NonNull final ZipOutputStream zip,
                             @NonNull final SharedPreferences settings) throws IOException {
        final Application a = app;
        if (a == null) {
            return;                         // not started as an app (one of NewPipe's own tests)
        }
        final BackupData.Phone phone = phone(a);
        phone.settings = settings.getAll();
        final Set<String> groups = exportHeld(a);
        BackupData.write(zip, BackupData.export(phone,
                groups == null ? Collections.<String>emptySet() : groups,
                System.currentTimeMillis() / 1000));
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Import database
    //////////////////////////////////////////////////////////////////////////*/

    /** NewPipe Sync's entry of an export file. Null: it has none, or one that can't be read. */
    @Nullable
    static BackupData.Doc read(@NonNull final StoredFileHelper file) {
        final String[] text = {null};
        try {
            ZipHelper.extractFileFromZip(file, BackupData.ENTRY,
                    in -> text[0] = BackupData.text(in));
        } catch (final IOException | RuntimeException e) {
            Log.w(TAG, "couldn't read NewPipe Sync's own data in the file", e);
            return null;
        }
        return text[0] == null ? null : BackupData.read(text[0]);
    }

    /**
     * From NewPipe's ImportExportManager.loadJsonPrefs: the kinds of number the settings in
     * this file are, so that each is kept as its own kind ({@link PrefTypes#typed}).
     */
    @NonNull
    public static PrefTypes settingKinds(@NonNull final StoredFileHelper file,
                                         @NonNull final SharedPreferences settings) {
        final BackupData.Doc doc = read(file);
        return new PrefTypes(doc == null ? null : doc.kinds(), settings.getAll());
    }

    /**
     * From BackupRestoreSettingsFragment, once NewPipe's settings were replaced with the
     * file's: what belongs to the phone the file came from goes (an update it had waiting).
     */
    public static void settingsImported(@NonNull final Context context) {
        SelfUpdate.settingsReplaced(context);
        notes(context).edit().putBoolean(N_SETTINGS, true).commit();
    }

    /**
     * Brings the chosen groups of a file to this phone, and has NewPipe Sync use them. Written
     * at once (NewPipe restarts right after an import).
     */
    @NonNull
    static BackupData.Changes bring(@NonNull final Context context,
                                    @NonNull final BackupData.Doc doc,
                                    @NonNull final Collection<String> groups) throws Exception {
        final Context c = context.getApplicationContext();
        final BackupData.Changes changes;
        // (nothing else writes the music player's log meanwhile: a play that starts, a sync)
        synchronized (PlayLog.log(c)) {
            changes = BackupData.changes(doc, groups, phone(c));
            write(HomeMedia.prefs(c), changes.home, changes.homeRemoved);
            write(TorrentStore.prefs(c), changes.torrents, Collections.<String>emptySet());
            write(PlayLog.prefs(c), changes.music, Collections.<String>emptySet());
            if (changes.plays != null || changes.learned != null || !changes.music.isEmpty()) {
                // (the music player reads its files and preferences anew)
                PlayLog.replace(c, changes.plays, changes.learned);
            }
        }
        if (!changes.home.isEmpty() || !changes.homeRemoved.isEmpty()) {
            HomeMedia.backupBrought(c, changes.signedOut);
        }
        MusicLibrary.stale();
        Log.i(TAG, "brought from a file: " + changes.brought);
        return changes;
    }

    private static void write(final SharedPreferences prefs, final Map<String, Object> put,
                              final Set<String> removed) throws IOException {
        if (put.isEmpty() && removed.isEmpty()) {
            return;
        }
        final SharedPreferences.Editor edit = prefs.edit();
        for (final String key : removed) {
            edit.remove(key);
        }
        for (final Map.Entry<String, Object> e : put.entrySet()) {
            if (e.getValue() instanceof Boolean) {
                edit.putBoolean(e.getKey(), (Boolean) e.getValue());
            } else {
                edit.putString(e.getKey(), String.valueOf(e.getValue()));
            }
        }
        if (!edit.commit()) {
            throw new IOException("Couldn't save what the file holds");
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // What an import leaves to do on the phone (a file can't carry it)
    //////////////////////////////////////////////////////////////////////////*/

    /** What is left to do here after an import. */
    static final class Left {
        /** Sign in to Home Media again, as this person ("" when there is no need). */
        String signInAs = "";
        /** The other phone was paired with a Mac, its data was brought, and this one isn't. */
        boolean pair;
        /** The download folders in the imported settings aren't this phone's to write to yet. */
        boolean folders;

        boolean nothing() {
            return signInAs.isEmpty() && !pair && !folders;
        }
    }

    /**
     * Notes, after an import, what is left to do on this phone; {@link BackupUi} says it when
     * NewPipe Sync has started again. {@code doc}, {@code changes}: null when the file held
     * nothing of NewPipe Sync's, or nothing was brought.
     */
    static void noteWhatIsLeft(@NonNull final Context context, @Nullable final BackupData.Doc doc,
                               @Nullable final BackupData.Changes changes) {
        final Context c = context.getApplicationContext();
        final SharedPreferences notes = notes(c);
        final JsonObject left = new JsonObject();
        if (changes != null && !changes.signInAgainAs.isEmpty()) {
            left.put("sign_in", changes.signInAgainAs);
        }
        // only where the file's own data was brought: that is a phone of the same person's. A
        // phone given someone's library, and kept apart, isn't told to pair.
        if (doc != null && doc.paired() && changes != null && !changes.brought.isEmpty()
                && !NpdSync.isPaired(c)) {
            left.put("pair", true);
        }
        if (notes.getBoolean(N_SETTINGS, false) && foldersToChoose(c)) {
            left.put("folders", true);
        }
        final SharedPreferences.Editor edit = notes.edit().remove(N_SETTINGS);
        if (left.isEmpty()) {
            edit.remove(N_LEFT);
        } else {
            edit.putString(N_LEFT, JsonWriter.string(left));
        }
        edit.commit();
    }

    /** What an import left to do, once: after this it is forgotten. */
    @NonNull
    static Left takeWhatIsLeft(@NonNull final Context context) {
        final Left left = new Left();
        final SharedPreferences notes = notes(context);
        final String text = notes.getString(N_LEFT, null);
        if (text == null) {
            return left;
        }
        notes.edit().remove(N_LEFT).apply();
        try {
            final JsonObject o = JsonParser.object().from(text);
            left.signInAs = o.getString("sign_in", "");
            left.pair = o.getBoolean("pair", false);
            left.folders = o.getBoolean("folders", false);
        } catch (final Exception e) {
            Log.w(TAG, "couldn't read what is left to do", e);
        }
        return left;
    }

    /**
     * Whether a download folder in NewPipe's settings is one this phone may not write to: after
     * an import it is the other phone's folder, and Android gives that permission per phone.
     */
    private static boolean foldersToChoose(final Context c) {
        try {
            final Set<String> granted = new HashSet<>();
            for (final UriPermission p : c.getContentResolver().getPersistedUriPermissions()) {
                if (p.isWritePermission()) {
                    granted.add(p.getUri().toString());
                }
            }
            final SharedPreferences settings = PreferenceManager.getDefaultSharedPreferences(c);
            for (final int key : new int[]{R.string.download_path_video_key,
                    R.string.download_path_audio_key}) {
                final String folder = settings.getString(c.getString(key), "");
                if (folder != null && folder.startsWith("content://")
                        && !granted.contains(folder)) {
                    return true;
                }
            }
        } catch (final RuntimeException e) {
            Log.w(TAG, "couldn't look at the download folders", e);
        }
        return false;
    }
}
