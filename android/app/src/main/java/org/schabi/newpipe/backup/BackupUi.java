package org.schabi.newpipe.backup;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.AppCompatCheckBox;
import androidx.fragment.app.Fragment;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceManager;
import androidx.preference.PreferenceScreen;

import org.schabi.newpipe.MainActivity;
import org.schabi.newpipe.R;
import org.schabi.newpipe.homemedia.HomeMediaSettingsFragment;
import org.schabi.newpipe.settings.SettingsActivity;
import org.schabi.newpipe.streams.io.NoFileManagerSafeGuard;
import org.schabi.newpipe.streams.io.StoredFileHelper;
import org.schabi.newpipe.util.NavigationHelper;
import org.schabi.newpipe.util.ZipHelper;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The questions of {@link Backup}, on Settings → Backup and restore:
 * <ul>
 * <li><b>Export database</b> first asks which of NewPipe Sync's own data goes into the file
 * too. Nothing of it goes in unseen.</li>
 * <li><b>Import database</b>, when the file holds some, asks which of it to bring to this
 * phone, before anything is replaced: a file may come from someone else's phone.</li>
 * <li><b>Import NewPipe Sync's data only</b> (a row of its own) brings it without touching the
 * library or NewPipe's settings: for a phone that has been used since its library came
 * over.</li>
 * <li>Once NewPipe Sync has started again after an import, it says what is left to do on this
 * phone, which no file can carry: sign in to Home Media again, pair with the Mac, choose the
 * download folders.</li>
 * </ul>
 * All on the main thread.
 */
public final class BackupUi {
    private static final String ZIP = "application/zip";

    /** What Import database was told to bring, until it is done (finishImport). */
    @Nullable
    private static BackupData.Doc chosenFrom;
    @Nullable
    private static Set<String> chosen;
    /** Import database is under way and hasn't been finished here yet. */
    private static boolean importing;
    /** Settings is being opened to show Home media. */
    private static boolean showHomeMediaNext;

    private BackupUi() {
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Settings → Backup and restore (from BackupRestoreSettingsFragment, android/apply.py)
    //////////////////////////////////////////////////////////////////////////*/

    /** At the end of the screen's onCreatePreferences. */
    public static void addTo(@NonNull final PreferenceFragmentCompat fragment) {
        final Context c = fragment.requireContext();
        final PreferenceScreen screen = fragment.getPreferenceScreen();
        final Preference export = fragment.findPreference(c.getString(R.string.export_data));
        if (screen == null || export == null) {
            return;
        }
        // Export database: first what goes into the file, then NewPipe's own "where to save"
        final Preference.OnPreferenceClickListener whereToSave =
                export.getOnPreferenceClickListener();
        export.setOnPreferenceClickListener(p -> {
            askExport(fragment, () -> {
                if (whereToSave != null) {
                    whereToSave.onPreferenceClick(p);
                }
            });
            return true;
        });

        // Import NewPipe Sync's data only: a row of its own, under Export database
        final ActivityResultLauncher<Intent> picker = fragment.registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> importOwn(fragment, result));
        final Preference own = new Preference(c);
        own.setKey("npsync_import_own_data");
        own.setPersistent(false);
        own.setTitle("Import NewPipe Sync's data only");
        own.setSummary("Home Media's settings, Find torrents and the music player from an "
                + "export file. Your history, subscriptions, playlists and settings on this "
                + "phone stay as they are.");
        own.setSingleLineTitle(false);
        own.setIconSpaceReserved(false);
        own.setOnPreferenceClickListener(p -> {
            final Context now = fragment.requireContext();
            final String last = PreferenceManager.getDefaultSharedPreferences(now)
                    .getString(now.getString(R.string.import_export_data_path), null);
            NoFileManagerSafeGuard.launchSafe(picker, StoredFileHelper.getPicker(now, ZIP,
                    last == null || last.trim().isEmpty() ? null : Uri.parse(last)),
                    Backup.TAG, now);
            return true;
        });
        for (int i = 0; i < screen.getPreferenceCount(); i++) {
            screen.getPreference(i).setOrder(i * 10);
        }
        own.setOrder(export.getOrder() + 5);
        screen.addPreference(own);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Export database
    //////////////////////////////////////////////////////////////////////////*/

    private static void askExport(final Fragment fragment, final Runnable whereToSave) {
        final Activity activity = fragment.getActivity();
        if (activity == null) {
            return;
        }
        final Context app = activity.getApplicationContext();
        final List<String> groups = new ArrayList<>();
        try {
            final BackupData.Phone phone = Backup.phone(app);
            for (final String group : BackupData.GROUPS) {
                if (BackupData.has(phone, group)) {
                    groups.add(group);
                }
            }
        } catch (final RuntimeException e) {
            Log.w(Backup.TAG, "couldn't see what there is to export", e);
        }
        if (groups.isEmpty()) {         // nothing of NewPipe Sync's own on this phone yet
            Backup.exportHolds(app, BackupData.GROUPS);
            whereToSave.run();
            return;
        }
        final Set<String> before = Backup.exportHeld(app);
        final AlertDialog.Builder dialog = new AlertDialog.Builder(activity);
        final Context themed = dialog.getContext();
        final LinearLayout column = column(themed);
        column.addView(text(themed, "NewPipe's database and settings go into the file as "
                + "always. NewPipe Sync's own data can go in too, so that one file moves your "
                + "whole phone:"));
        final List<CheckBox> ticks = new ArrayList<>();
        for (final String group : groups) {
            final String line;
            if (BackupData.HOME.equals(group)) {
                line = "Home Media: your server and settings. Not your sign-in.";
            } else if (BackupData.TORRENTS.equals(group)) {
                line = "Find torrents: your sources (with the addresses, and any keys in "
                        + "them), rules and saved list";
            } else {
                line = "Music player: what you played and your genre choices";
            }
            final CheckBox tick = tick(themed, line, before == null || before.contains(group));
            tick.setTag(group);
            ticks.add(tick);
            column.addView(tick);
        }
        column.addView(text(themed, "Never in the file: your Home Media sign-in, and the "
                + "pairing with your Mac. Keep the file to yourself: it holds your history "
                + "too."));
        dialog.setTitle("Export")
                .setView(scrolling(themed, column))
                .setPositiveButton("Choose where to save", (d, w) -> {
                    Backup.exportHolds(app, ticked(ticks));
                    whereToSave.run();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Import database
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * After "This will override your current setup", before anything is replaced: if the file
     * holds NewPipe Sync's own data, ask which of it to bring, then go on with the import
     * ({@code then}). Back leaves the whole import undone.
     */
    public static void beforeImport(@NonNull final Fragment fragment,
                                    @NonNull final StoredFileHelper file,
                                    @NonNull final Runnable then) {
        chosenFrom = null;
        chosen = null;
        importing = true;
        final Activity activity = fragment.getActivity();
        final BackupData.Doc doc = activity == null ? null : Backup.read(file);
        if (doc == null || (!doc.tooNew() && doc.groups().isEmpty())) {
            chosenFrom = doc;                   // it may still say that the phone was paired
            then.run();
            return;
        }
        askImport(activity, doc, false, groups -> {
            chosenFrom = doc;
            chosen = groups;
            if (fragment.isAdded()) {
                then.run();
            }
        });
    }

    /**
     * From finishImport, which NewPipe gets to on every way out of an import (and more than
     * once): bring what was chosen, and note what is left to do on this phone. NewPipe restarts
     * right after.
     */
    public static void atFinish(@NonNull final Context context) {
        if (!importing) {
            return;
        }
        importing = false;
        final Context app = context.getApplicationContext();
        BackupData.Changes changes = null;
        if (chosenFrom != null && chosen != null && !chosen.isEmpty()) {
            try {
                changes = Backup.bring(app, chosenFrom, chosen);
            } catch (final Exception e) {
                Log.e(Backup.TAG, "couldn't bring NewPipe Sync's own data", e);
                Toast.makeText(app, "NewPipe Sync's own data couldn't be brought: "
                        + e.getMessage() + ". Try again with Settings → Backup and restore → "
                        + "Import NewPipe Sync's data only.", Toast.LENGTH_LONG).show();
            }
        }
        Backup.noteWhatIsLeft(app, chosenFrom, changes);
        chosenFrom = null;
        chosen = null;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Import NewPipe Sync's data only
    //////////////////////////////////////////////////////////////////////////*/

    private static void importOwn(final Fragment fragment, final ActivityResult result) {
        final Activity activity = fragment.getActivity();
        if (activity == null || result.getResultCode() != Activity.RESULT_OK
                || result.getData() == null || result.getData().getData() == null) {
            return;
        }
        final StoredFileHelper file =
                new StoredFileHelper(activity, result.getData().getData(), ZIP);
        if (!ZipHelper.isValidZipFile(file)) {
            Toast.makeText(activity, R.string.no_valid_zip_file, Toast.LENGTH_SHORT).show();
            return;
        }
        final BackupData.Doc doc = Backup.read(file);
        if (doc == null || (!doc.tooNew() && doc.groups().isEmpty())) {
            new AlertDialog.Builder(activity)
                    .setTitle("Nothing of NewPipe Sync's in this file")
                    .setMessage("Export database puts NewPipe Sync's own data into the file "
                            + "from version 0.29.3-sync.22 on, when it is asked to. This file "
                            + "is from an older NewPipe Sync or from NewPipe itself, or it was "
                            + "exported without.")
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
            return;
        }
        final Context app = activity.getApplicationContext();
        askImport(activity, doc, true, groups -> {
            if (groups.isEmpty()) {
                return;
            }
            try {
                final BackupData.Changes changes = Backup.bring(app, doc, groups);
                Toast.makeText(app, changes.isEmpty() ? "This phone had all of it already"
                        : "Brought to this phone", Toast.LENGTH_LONG).show();
                Backup.noteWhatIsLeft(app, doc, changes);
                if (!activity.isFinishing() && !activity.isDestroyed()) {
                    sayWhatIsLeft(activity);
                }
            } catch (final Exception e) {
                Log.e(Backup.TAG, "couldn't bring NewPipe Sync's own data", e);
                Toast.makeText(app, "That didn't work: " + e.getMessage(), Toast.LENGTH_LONG)
                        .show();
            }
        });
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Which of the file's groups to bring
    //////////////////////////////////////////////////////////////////////////*/

    private interface Chosen {
        void groups(@NonNull Set<String> groups);
    }

    /**
     * {@code alone}: nothing else is imported (Import NewPipe Sync's data only), so leaving
     * everything out is the end of it. Otherwise it is one step of Import database, which goes
     * on either way; only Back stops it.
     */
    private static void askImport(final Activity activity, final BackupData.Doc doc,
                                  final boolean alone, final Chosen then) {
        final AlertDialog.Builder dialog = new AlertDialog.Builder(activity);
        final Context themed = dialog.getContext();
        final LinearLayout column = column(themed);
        final String from = (doc.phone().isEmpty() ? "another phone" : "a " + doc.phone())
                + (doc.made() <= 0 ? "" : ", exported on " + DateFormat.getDateInstance(
                DateFormat.MEDIUM).format(new Date(doc.made() * 1000)));
        if (doc.tooNew()) {
            column.addView(text(themed, "This file holds NewPipe Sync's own data from " + from
                    + ", written by a newer NewPipe Sync than this one. Update NewPipe Sync on "
                    + "this phone first (Settings → Updates), then bring it with Settings → "
                    + "Backup and restore → Import NewPipe Sync's data only."
                    + (alone ? "" : "\n\nThe rest of the file is imported now.")));
            dialog.setTitle("NewPipe Sync's own data")
                    .setView(scrolling(themed, column))
                    .setPositiveButton(android.R.string.ok,
                            (d, w) -> then.groups(Collections.<String>emptySet()))
                    .show();
            return;
        }
        column.addView(text(themed, (alone ? "This file holds" : "This file also holds")
                + " NewPipe Sync's own data from " + from + ". Bring it to this phone"
                + (alone ? "?" : " too?") + " Only from a phone of your own."));
        // said as it will be for this phone: signed in already, or to another server
        final BackupData.Changes would = BackupData.changes(doc,
                Collections.singletonList(BackupData.HOME), Backup.phone(activity));
        final List<CheckBox> ticks = new ArrayList<>();
        for (final String group : doc.groups()) {
            final String line;
            if (BackupData.HOME.equals(group)) {
                line = "Home Media: server and settings." + (would.signedOut
                        ? " It is another server than this phone's: this phone is signed out, "
                        + "and you sign in to that one."
                        : would.signInAgainAs.isEmpty() ? ""
                        : " The sign-in never travels: you sign in again here, as "
                        + would.signInAgainAs + ".");
            } else if (BackupData.TORRENTS.equals(group)) {
                line = "Find torrents: " + counted(doc.count("sources"), "source", "sources")
                        + ", rules, " + doc.count("saved") + " saved";
            } else {
                line = "Music player: " + counted(doc.count("plays"), "play", "plays") + ", "
                        + counted(doc.count("choices"), "genre choice", "genre choices");
            }
            final CheckBox tick = tick(themed, line, true);
            tick.setTag(group);
            ticks.add(tick);
            column.addView(tick);
        }
        column.addView(text(themed, "What this phone has stays: lists are added to, and "
                + "settings take the file's values. The pairing with a Mac is never in a "
                + "file."));
        dialog.setTitle("NewPipe Sync's own data")
                .setView(scrolling(themed, column))
                .setPositiveButton("Bring what is ticked", (d, w) -> then.groups(ticked(ticks)))
                .setNegativeButton(alone ? "Cancel" : "Leave it out",
                        (d, w) -> then.groups(Collections.<String>emptySet()))
                .show();
    }

    private static String counted(final int n, final String one, final String many) {
        return n + " " + (n == 1 ? one : many);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // After an import: what is left to do on this phone
    //////////////////////////////////////////////////////////////////////////*/

    private static void sayWhatIsLeft(final Activity activity) {
        final Backup.Left left = Backup.takeWhatIsLeft(activity);
        if (left.nothing()) {
            return;
        }
        final StringBuilder text = new StringBuilder("A file can't carry these:");
        if (!left.signInAs.isEmpty()) {
            text.append("\n\n• Home Media: sign in again, as ").append(left.signInAs)
                    .append(". Your server and settings are here; a sign-in is never put "
                            + "into a file.");
        }
        if (left.pair) {
            text.append("\n\n• Sync with your Mac: pair this phone. On the Mac: NewPipe → "
                    + "Settings → Sync with your phone → Pair a phone. Each phone has a key "
                    + "of its own.");
        }
        if (left.folders) {
            text.append("\n\n• Downloads: choose your download folders again (Settings → "
                    + "Download). Android gives that permission on each phone anew.");
        }
        final AlertDialog.Builder dialog = new AlertDialog.Builder(activity)
                .setTitle("Left to do on this phone")
                .setMessage(text);
        if (left.signInAs.isEmpty()) {
            dialog.setPositiveButton(android.R.string.ok, null);
        } else {
            dialog.setPositiveButton("Sign in", (d, w) -> openHomeMedia(activity))
                    .setNegativeButton("Later", null);
        }
        dialog.show();
    }

    /** Settings → Home media, where the two ways to sign in are. */
    private static void openHomeMedia(final Activity activity) {
        if (activity instanceof SettingsActivity) {
            showHomeMedia((SettingsActivity) activity);
        } else {
            showHomeMediaNext = true;
            NavigationHelper.openSettings(activity);
        }
    }

    private static void showHomeMedia(final SettingsActivity settings) {
        try {
            settings.getSupportFragmentManager().beginTransaction()
                    .replace(R.id.settings_fragment_holder, new HomeMediaSettingsFragment())
                    .addToBackStack(null)
                    .commit();
        } catch (final IllegalStateException e) {
            Log.w(Backup.TAG, "couldn't open Home media's settings", e);
        }
    }

    /** Which screen of NewPipe Sync is in front ({@link Backup#init}). */
    static final class Screens implements Application.ActivityLifecycleCallbacks {
        @Override
        public void onActivityResumed(@NonNull final Activity activity) {
            try {
                if (activity instanceof MainActivity) {
                    sayWhatIsLeft(activity);
                } else if (activity instanceof SettingsActivity && showHomeMediaNext) {
                    showHomeMediaNext = false;
                    showHomeMedia((SettingsActivity) activity);
                }
            } catch (final RuntimeException e) {
                Log.w(Backup.TAG, "couldn't say what is left to do", e);
            }
        }

        @Override
        public void onActivityCreated(@NonNull final Activity activity,
                                      @Nullable final Bundle state) {
        }

        @Override
        public void onActivityStarted(@NonNull final Activity activity) {
        }

        @Override
        public void onActivityPaused(@NonNull final Activity activity) {
        }

        @Override
        public void onActivityStopped(@NonNull final Activity activity) {
        }

        @Override
        public void onActivitySaveInstanceState(@NonNull final Activity activity,
                                                @NonNull final Bundle state) {
        }

        @Override
        public void onActivityDestroyed(@NonNull final Activity activity) {
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Pieces of a question
    //////////////////////////////////////////////////////////////////////////*/

    private static LinearLayout column(final Context themed) {
        final LinearLayout column = new LinearLayout(themed);
        column.setOrientation(LinearLayout.VERTICAL);
        final int pad = (int) (20 * themed.getResources().getDisplayMetrics().density);
        column.setPadding(pad, pad / 2, pad, 0);
        return column;
    }

    private static ScrollView scrolling(final Context themed, final LinearLayout column) {
        final ScrollView scroll = new ScrollView(themed);
        scroll.addView(column, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private static TextView text(final Context themed, final String text) {
        final TextView view = new TextView(themed);
        view.setText(text);
        view.setTextSize(15);
        final int gap = (int) (8 * themed.getResources().getDisplayMetrics().density);
        view.setPadding(0, gap, 0, gap);
        return view;
    }

    private static CheckBox tick(final Context themed, final String text, final boolean on) {
        final CheckBox box = new AppCompatCheckBox(themed);
        box.setText(text);
        box.setTextSize(15);
        box.setChecked(on);
        final int gap = (int) (6 * themed.getResources().getDisplayMetrics().density);
        box.setPadding(box.getPaddingLeft(), gap, box.getPaddingRight(), gap);
        return box;
    }

    private static Set<String> ticked(final List<CheckBox> ticks) {
        final Set<String> out = new LinkedHashSet<>();
        for (final CheckBox tick : ticks) {
            if (tick.isChecked()) {
                out.add((String) tick.getTag());
            }
        }
        return out;
    }
}
