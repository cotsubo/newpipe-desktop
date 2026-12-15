package org.schabi.newpipe.sync;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import org.schabi.newpipe.R;
import org.schabi.newpipe.util.ThemeHelper;

import npd.sync.PhoneClient;

/**
 * Opened by the pairing code on the Mac (NewPipe → Settings → Sync with your phone → Pair a
 * phone): its page hands over {@code newpipesync://pair?…}. Asks, pairs, and runs the first sync.
 */
public final class PairActivity extends AppCompatActivity {
    private AlertDialog dialog;

    @Override
    protected void onCreate(final Bundle savedInstanceState) {
        ThemeHelper.setDayNightMode(this);
        setTheme(ThemeHelper.isLightThemeSelected(this)
                ? R.style.RouterActivityThemeLight : R.style.RouterActivityThemeDark);
        super.onCreate(savedInstanceState);

        final Intent intent = getIntent();
        final Uri data = intent == null ? null : intent.getData();
        final PhoneClient.Pairing pairing;
        try {
            pairing = PhoneClient.parseLink(data == null ? null : data.toString());
        } catch (final RuntimeException e) {
            show("This pairing code doesn't work",
                    e.getMessage() + "\n\nOn the Mac, click Pair a phone again and scan the new code.");
            return;
        }

        final SyncState st = SyncState.load(this);
        final String other = st.pairing != null && !pairing.macId.equals(st.pairing.macId)
                ? "\n\nThis phone stops syncing with " + st.pairing.macName + "." : "";
        dialog = new AlertDialog.Builder(this)
                .setTitle("Sync with " + pairing.macName + "?")
                .setMessage("NewPipe Sync and NewPipe on " + pairing.macName + " will keep the same "
                        + "subscriptions, playlists and saved playlists. Change them on either and "
                        + "the other follows.\n\nThe first sync removes nothing: what is only on "
                        + "one side is added to the other." + other)
                .setPositiveButton("Pair", (d, w) -> pair(pairing))
                .setNegativeButton(android.R.string.cancel, (d, w) -> finish())
                .setOnCancelListener(d -> finish())
                .show();
    }

    private void pair(final PhoneClient.Pairing pairing) {
        dialog = new AlertDialog.Builder(this)
                .setTitle("Pairing with " + pairing.macName)
                .setMessage("Connecting and syncing for the first time. With a big library this "
                        + "takes a little while…")
                .setCancelable(false)
                .show();
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            String title;
            String text;
            try {
                text = NpdSync.pair(app, pairing);
                title = "Paired with " + pairing.macName;
                text = text + "\n\nFrom now on NewPipe Sync syncs by itself: when it opens, when "
                        + "you leave it, and every hour, while this phone is on the same Wi-Fi as "
                        + "the Mac and NewPipe is open there. See Settings → Sync with your Mac.";
            } catch (final PhoneClient.SyncException e) {
                title = "Pairing didn't work";
                text = NpdSync.message(this, e);
            }
            final String t = title;
            final String m = text;
            runOnUiThread(() -> show(t, m));
        }, "npd-pair").start();
    }

    private void show(final String title, final String text) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        if (dialog != null) {
            dialog.dismiss();
        }
        dialog = new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(text)
                .setPositiveButton(android.R.string.ok, (d, w) -> finish())
                .setOnCancelListener(d -> finish())
                .show();
    }

    @Override
    protected void onDestroy() {
        if (dialog != null) {
            dialog.dismiss();
        }
        super.onDestroy();
    }
}
