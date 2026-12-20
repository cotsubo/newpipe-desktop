package org.schabi.newpipe.sync;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;

import org.schabi.newpipe.BuildConfig;
import org.schabi.newpipe.DownloaderImpl;
import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.downloader.Response;

/**
 * Watches the official NewPipe for new releases. NewPipe Sync is NewPipe with sync added, so a new
 * NewPipe has to be merged into it (and its engine into the Mac app): the notice says to ask
 * Claude to do that.
 */
final class Upstream {
    static final String RELEASES =
            "https://api.github.com/repos/TeamNewPipe/NewPipe/releases/latest";
    private static final long DAY_MS = 20 * 3600_000L;
    private static final int NOTIFICATION_ID = 0x4e5053; // "NPS"

    private Upstream() {
    }

    /** The NewPipe release this app is built on, e.g. "0.29.3" for "0.29.3-sync.2". */
    static String base() {
        final String v = BuildConfig.VERSION_NAME;
        final int dash = v.indexOf('-');
        return dash > 0 ? v.substring(0, dash) : v;
    }

    /** The newest NewPipe release, if it is newer than {@link #base()}; else null. */
    static String newer(final SyncState st) {
        return st.upstreamTag != null && compare(st.upstreamTag, base()) > 0
                ? st.upstreamTag.replaceFirst("^v", "") : null;
    }

    /**
     * The daily look, for a paired phone only. A phone that isn't paired with a Mac is someone's
     * NewPipe Sync on its own: it has nobody to ask for a merge, so it doesn't look or notify.
     */
    static void checkIfDue(final Context context) {
        final SyncState st = SyncState.load(context);
        if (st.pairing != null && System.currentTimeMillis() - st.upstreamChecked > DAY_MS) {
            check(context);
        }
    }

    /** Looks now (on a background thread). Returns false if GitHub could not be asked. */
    static boolean check(final Context context) {
        final String tag;
        final String url;
        try {
            final Response r = DownloaderImpl.getInstance().get(RELEASES);
            if (r.responseCode() != 200) {
                Log.w(NpdSync.TAG, "NewPipe release check: HTTP " + r.responseCode());
                return false;
            }
            final JsonObject o = JsonParser.object().from(r.responseBody());
            tag = o.getString("tag_name");
            url = o.getString("html_url", "https://github.com/TeamNewPipe/NewPipe/releases");
        } catch (final Exception e) {
            Log.w(NpdSync.TAG, "NewPipe release check failed", e);
            return false;
        }
        final boolean tell;
        synchronized (NpdSync.LOCK) {
            final SyncState st = SyncState.load(context);
            st.upstreamChecked = System.currentTimeMillis();
            st.upstreamTag = tag;
            st.upstreamUrl = url;
            // not paired (a check asked for in Settings): shown there, no notification; pairing
            // later still notifies, since nothing is marked as told
            tell = st.pairing != null && newer(st) != null && !tag.equals(st.upstreamNotified);
            if (tell) {
                st.upstreamNotified = tag;
            }
            st.save();
        }
        if (tell) {
            notify(context, tag.replaceFirst("^v", ""), url);
        }
        return true;
    }

    @SuppressLint("MissingPermission") // checked just below
    private static void notify(final Context context, final String version, final String url) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            return; // shown in Settings → Sync with your Mac instead
        }
        final PendingIntent open = PendingIntent.getActivity(context, 0,
                new Intent(Intent.ACTION_VIEW, Uri.parse(url)),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        final String text = "NewPipe Sync is built on NewPipe " + base() + ". Ask Claude to merge "
                + "NewPipe " + version + " into NewPipe Sync and the Mac app.";
        final NotificationCompat.Builder n = new NotificationCompat.Builder(context,
                context.getString(R.string.app_update_notification_channel_id))
                .setSmallIcon(R.drawable.ic_newpipe_update)
                .setContentTitle("NewPipe " + version + " is out")
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true);
        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, n.build());
    }

    /** Compares version numbers like "v0.29.3" and "0.30.0". */
    static int compare(final String a, final String b) {
        final String[] x = a.replaceFirst("^v", "").split("[.-]");
        final String[] y = b.replaceFirst("^v", "").split("[.-]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            final int p = i < x.length ? number(x[i]) : 0;
            final int q = i < y.length ? number(y[i]) : 0;
            if (p != q) {
                return Integer.compare(p, q);
            }
        }
        return 0;
    }

    private static int number(final String s) {
        try {
            return Integer.parseInt(s);
        } catch (final NumberFormatException e) {
            return 0;
        }
    }
}
