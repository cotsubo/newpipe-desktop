package org.schabi.newpipe.sync;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceScreen;

import org.schabi.newpipe.settings.BasePreferenceFragment;

/** Settings → Sync with your Mac. */
public final class SyncSettingsFragment extends BasePreferenceFragment {
    private Preference status;
    private Preference syncNow;
    private Preference how;
    private Preference unpair;
    private Preference upstream;
    private final Runnable refresher = this::refresh;

    @Override
    public void onCreatePreferences(@Nullable final Bundle savedInstanceState,
                                    @Nullable final String rootKey) {
        final Context c = requireContext();
        final PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(c);
        screen.setTitle("Sync with your Mac");
        setPreferenceScreen(screen);

        status = add(screen, "Not paired", null);
        syncNow = add(screen, "Sync now", "Sync with the Mac right away.");
        syncNow.setOnPreferenceClickListener(p -> {
            SyncWorker.now(c.getApplicationContext(), true, 0);
            Toast.makeText(c, "Syncing…", Toast.LENGTH_SHORT).show();
            return true;
        });
        how = add(screen, "How to pair",
                "On the Mac, open NewPipe → Settings → Sync with your phone → Pair a phone. Scan "
                        + "the code with this phone's camera, open the link, and tap Open in "
                        + "NewPipe Sync. Both need to be on the same Wi-Fi.");
        unpair = add(screen, "Unpair", "Stop syncing with this Mac. Nothing is deleted.");
        unpair.setOnPreferenceClickListener(p -> {
            new AlertDialog.Builder(requireContext())
                    .setTitle("Unpair from the Mac?")
                    .setMessage("Subscriptions and playlists stay as they are on both. To sync "
                            + "again, pair again.")
                    .setPositiveButton("Unpair", (d, w) -> new Thread(
                            () -> NpdSync.unpair(c.getApplicationContext()), "npd-unpair").start())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return true;
        });

        final PreferenceCategory about = new PreferenceCategory(c);
        about.setTitle("NewPipe updates");
        about.setIconSpaceReserved(false);
        screen.addPreference(about);
        upstream = add(about, "NewPipe Sync is built on NewPipe " + Upstream.base(), null);
        upstream.setOnPreferenceClickListener(p -> {
            final SyncState st = SyncState.load(c);
            if (Upstream.newer(st) != null && st.upstreamUrl != null) {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(st.upstreamUrl)));
            } else {
                Toast.makeText(c, "Checking…", Toast.LENGTH_SHORT).show();
                final Context app = c.getApplicationContext();
                new Thread(() -> {
                    final boolean ok = Upstream.check(app);
                    final android.app.Activity a = getActivity();
                    if (a != null) {
                        a.runOnUiThread(() -> {
                            if (!ok) {
                                Toast.makeText(app, "Could not reach GitHub",
                                        Toast.LENGTH_SHORT).show();
                            }
                            refresh();
                        });
                    }
                }, "npd-upstream").start();
            }
            return true;
        });
        refresh();
    }

    private Preference add(final androidx.preference.PreferenceGroup group, final String title,
                           @Nullable final String summary) {
        final Preference p = new Preference(group.getContext());
        p.setTitle(title);
        p.setSummary(summary);
        p.setIconSpaceReserved(false);
        p.setSingleLineTitle(false);
        p.setPersistent(false);
        group.addPreference(p);
        return p;
    }

    @Override
    public void onResume() {
        super.onResume();
        NpdSync.addListener(refresher);
        refresh();
    }

    @Override
    public void onPause() {
        NpdSync.removeListener(refresher);
        super.onPause();
    }

    private void refresh() {
        final Context c = getContext();
        if (c == null || status == null) {
            return;
        }
        final SyncState st = SyncState.load(c);
        final boolean paired = st.pairing != null;
        syncNow.setVisible(paired);
        unpair.setVisible(paired);
        how.setVisible(!paired);
        if (!paired) {
            status.setTitle("Not paired with a Mac");
            status.setSummary("This phone's subscriptions and playlists stay on this phone. "
                    + "Pairing keeps them the same as NewPipe on your Mac.");
        } else {
            status.setTitle("Paired with " + st.pairing.macName);
            final StringBuilder s = new StringBuilder();
            if (NpdSync.isBusy()) {
                s.append("Syncing…");
            } else if (st.lastError != null) {
                s.append(st.lastError);
                if ("NOT_PAIRED".equals(st.lastErrorKind)) {
                    s.append(" (Mac: Settings → Sync with your phone → Pair a phone)");
                }
                if (st.lastSync > 0) {
                    s.append("\nLast synced ").append(ago(st.lastSync)).append('.');
                }
            } else if (st.lastSync > 0) {
                s.append("Last synced ").append(ago(st.lastSync)).append(". ");
                if (st.lastResult != null) {
                    s.append(st.lastResult);
                }
            } else {
                s.append("Not synced yet.");
            }
            status.setSummary(s.toString());
        }
        final String newer = Upstream.newer(st);
        if (newer != null) {
            upstream.setTitle("NewPipe " + newer + " is out");
            upstream.setSummary("NewPipe Sync is built on NewPipe " + Upstream.base() + ". "
                    + (paired
                    ? "Ask Claude to merge NewPipe " + newer + " into NewPipe Sync and the Mac app."
                    : "It comes to this phone in one of NewPipe Sync's own updates.")
                    + " Tap to see what's new.");
        } else {
            upstream.setTitle("NewPipe Sync is built on NewPipe " + Upstream.base());
            upstream.setSummary(st.upstreamChecked > 0
                    ? "That is the newest NewPipe (checked " + ago(st.upstreamChecked)
                    + "). Tap to check again."
                    : "Tap to check for a newer NewPipe.");
        }
    }

    private static String ago(final long ms) {
        final long s = (System.currentTimeMillis() - ms) / 1000;
        if (s < 60) {
            return "just now";
        } else if (s < 3600) {
            return s / 60 == 1 ? "a minute ago" : s / 60 + " minutes ago";
        } else if (s < 86400) {
            return s / 3600 == 1 ? "an hour ago" : s / 3600 + " hours ago";
        }
        return "on " + java.text.DateFormat.getDateInstance().format(new java.util.Date(ms));
    }
}
