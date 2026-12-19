package org.schabi.newpipe.homemedia;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.schabi.newpipe.extractor.services.home.HomeMediaConfig;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Save to Home Media: a YouTube video you are watching goes into the family's library, as a video
 * (Home Media → Saved videos) or a song (Music). The laptop downloads it
 * (~/HomeMedia/youtube_inbox.py); the request travels in your Jellyfin preferences, so it works
 * wherever the phone reaches the server. A request the server can't take yet is kept on the phone
 * and sent later ({@link #flush}).
 *
 * <p>Three ways in: the "Save to Home" button on a YouTube video's page (beside Share, shown
 * when you tap the title), Share → "Save to Home Media" ({@link SaveToHomeActivity}), and the
 * long-press menu of a YouTube video (StreamDialogDefaultEntry). The first and last are
 * android/apply.py's edits.</p>
 */
public final class SaveToHome {
    private static final Pattern YOUTUBE = Pattern.compile(
            "^https?://((www|m|music)\\.)?(youtube\\.com|youtu\\.be)/\\S+", Pattern.CASE_INSENSITIVE);
    private static final String PENDING = "save_pending";

    private SaveToHome() {
    }

    public static boolean available() {
        return HomeMediaConfig.isSignedIn();
    }

    public static boolean isYouTube(@Nullable final String url) {
        return url != null && YOUTUBE.matcher(url.trim()).matches();
    }

    /** Ask "Video or song?", then send the request. */
    public static void ask(@NonNull final Activity activity, @Nullable final String url,
                           @Nullable final String title, @Nullable final Runnable done) {
        final Runnable finish = done == null ? () -> { } : done;
        if (!HomeMediaConfig.isSignedIn()) {
            new AlertDialog.Builder(activity)
                    .setTitle("Save to Home Media")
                    .setMessage("Sign in to your home media server first: Settings → Home media.")
                    .setPositiveButton(android.R.string.ok, null)
                    .setOnDismissListener(d -> finish.run())
                    .show();
            return;
        }
        if (!isYouTube(url)) {
            Toast.makeText(activity, "Only YouTube videos can be saved to Home Media.",
                    Toast.LENGTH_LONG).show();
            finish.run();
            return;
        }
        final String name = title == null || title.isBlank() ? url : title;
        new AlertDialog.Builder(activity)
                .setTitle("Save to Home Media")
                .setMessage(name + "\n\nSave it as a video (Home Media → Saved videos) or as a song "
                        + "(Home Media → Music)? Your laptop downloads it; it shows up in a few "
                        + "minutes.")
                .setPositiveButton("Video", (d, w) -> send(activity, url, "video", name))
                .setNeutralButton("Song", (d, w) -> send(activity, url, "song", name))
                .setNegativeButton(android.R.string.cancel, null)
                .setOnDismissListener(d -> finish.run())
                .show();
    }

    private static void send(final Context context, final String url, final String kind,
                             final String title) {
        final Context app = context.getApplicationContext();
        queue(app, url.trim(), kind, title);
        new Thread(() -> {
            final int left = flush(app);
            final String where = "song".equals(kind) ? "Music" : "Saved videos";
            final String text = left == 0
                    ? "Saving to Home Media → " + where + ". It shows up in a few minutes."
                    : "Your home media server can't be reached right now. It will be saved as "
                    + "soon as it can (Tailscale on, or on the home Wi-Fi).";
            new Handler(Looper.getMainLooper()).post(() ->
                    Toast.makeText(app, text, Toast.LENGTH_LONG).show());
        }, "save-to-home").start();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Requests waiting on the phone
    //////////////////////////////////////////////////////////////////////////*/

    private static synchronized JSONArray pending(final SharedPreferences p) {
        try {
            return new JSONArray(p.getString(PENDING, "[]"));
        } catch (final JSONException e) {
            return new JSONArray();
        }
    }

    private static synchronized void queue(final Context app, final String url, final String kind,
                                           final String title) {
        final SharedPreferences p = HomeMedia.prefs(app);
        final JSONArray list = pending(p);
        try {
            list.put(new JSONObject().put("id", UUID.randomUUID().toString()).put("url", url)
                    .put("kind", kind).put("title", title)
                    .put("at", System.currentTimeMillis() / 1000));
        } catch (final JSONException ignored) {
            return;
        }
        p.edit().putString(PENDING, list.toString()).apply();
    }

    /** Sends what is waiting. Network: not on the UI thread. Returns how many are still waiting. */
    public static synchronized int flush(final Context app) {
        final SharedPreferences p = HomeMedia.prefs(app);
        final JSONArray list = pending(p);
        final JSONArray left = new JSONArray();
        for (int i = 0; i < list.length(); i++) {
            final JSONObject r = list.optJSONObject(i);
            if (r == null) {
                continue;
            }
            try {
                HomeMediaConfig.requestSave(r.getString("id"), r.getString("url"),
                        r.getString("kind"), r.optString("title"), r.optLong("at"));
            } catch (final Exception e) {
                left.put(r);
            }
        }
        p.edit().putString(PENDING, left.toString()).apply();
        return left.length();
    }

    public static synchronized int waiting(final Context app) {
        return pending(HomeMedia.prefs(app)).length();
    }
}
