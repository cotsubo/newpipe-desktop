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
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.services.home.HomeMediaConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Save to Home Media: a YouTube or Internet Archive video you are watching, or a torrent, goes
 * into the family's library: as a video (Home Media → Saved videos), a song (Music), an audiobook
 * (Audiobookshelf), and for a torrent also an ebook or just its files. The laptop downloads it
 * (~/HomeMedia/youtube_inbox.py); the request travels in your Jellyfin preferences, so it works
 * wherever the phone reaches the server. A request the server can't take yet is kept on the phone
 * and sent later ({@link #flush}).
 *
 * <p>Ways in: the "Save to Home" button on a video's page (beside Share, shown when you tap the
 * title), Share → "Save to Home Media" and tapping a magnet link ({@link SaveToHomeActivity}), and
 * the long-press menu of a video (StreamDialogDefaultEntry). The button and the long-press entry
 * are android/apply.py's edits.</p>
 */
public final class SaveToHome {
    private static final Pattern YOUTUBE = Pattern.compile(
            "^https?://((www|m|music)\\.)?(youtube\\.com|youtu\\.be)/\\S+", Pattern.CASE_INSENSITIVE);
    private static final Pattern ARCHIVE = Pattern.compile(
            "^https?://(www\\.)?archive\\.org/(details|download|embed)/[^@\\s/]\\S*",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern MAGNET = Pattern.compile(
            "^magnet:\\?\\S*xt=urn:bt(ih|mh):\\S+", Pattern.CASE_INSENSITIVE);
    private static final Pattern TORRENT_FILE = Pattern.compile(
            "^https?://\\S+\\.torrent([?#]\\S*)?$", Pattern.CASE_INSENSITIVE);
    private static final String PENDING = "save_pending";

    /** What a request can be: the laptop's word for it, and how the choice reads on the phone. */
    private static final String[][] KINDS = {
            {"video", "Video — Home Media › Saved videos"},
            {"song", "Song or music — Home Media › Music"},
            {"audiobook", "Audiobook — Audiobookshelf"},
            {"ebook", "Ebook — Audiobookshelf › Ebooks"},
            {"files", "Just the files — the laptop's Downloads"},
    };

    private SaveToHome() {
    }

    public static boolean available() {
        return HomeMediaConfig.isSignedIn();
    }

    /** Whether a video of this service gets "Save to Home Media" (YouTube, Internet Archive). */
    public static boolean offered(final int serviceId) {
        return available() && (serviceId == ServiceList.YouTube.getServiceId()
                || serviceId == ServiceList.InternetArchive.getServiceId());
    }

    public static boolean isYouTube(@Nullable final String url) {
        return url != null && YOUTUBE.matcher(url.trim()).matches();
    }

    public static boolean isTorrent(@Nullable final String url) {
        return url != null && (MAGNET.matcher(url.trim()).matches()
                || TORRENT_FILE.matcher(url.trim()).matches());
    }

    public static boolean isSavable(@Nullable final String url) {
        return url != null && (isYouTube(url) || ARCHIVE.matcher(url.trim()).matches()
                || isTorrent(url));
    }

    /** A magnet link's own name for what it fetches ("dn="), or null. */
    @Nullable
    public static String magnetName(@Nullable final String url) {
        if (url == null || !MAGNET.matcher(url.trim()).matches()) {
            return null;
        }
        // Uri can't read a magnet link's parameters (it has no "//"): look for "dn=" here
        final String link = url.trim();
        for (final String pair : link.substring(link.indexOf('?') + 1).split("&")) {
            if (pair.startsWith("dn=")) {
                try {
                    final String name = java.net.URLDecoder.decode(pair.substring(3), "UTF-8");
                    return name.trim().isEmpty() ? null : name.trim();
                } catch (final java.io.UnsupportedEncodingException | IllegalArgumentException e) {
                    return null;
                }
            }
        }
        return null;
    }

    /**
     * Ask what to save it as, then send the request. {@code soundOnly}: it has no picture (a
     * song, a chapter), so "Video" is not offered.
     */
    public static void ask(@NonNull final Activity activity, @Nullable final String url,
                           @Nullable final String title, final boolean soundOnly,
                           @Nullable final Runnable done) {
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
        if (!isSavable(url)) {
            Toast.makeText(activity, "Only YouTube and Internet Archive videos, and torrents, can "
                    + "be saved to Home Media.", Toast.LENGTH_LONG).show();
            finish.run();
            return;
        }
        final boolean torrent = isTorrent(url);
        final List<String[]> choices = new ArrayList<>();
        for (final String[] kind : KINDS) {
            final boolean torrentOnly = "ebook".equals(kind[0]) || "files".equals(kind[0]);
            if (torrentOnly && !torrent || soundOnly && "video".equals(kind[0])) {
                continue;
            }
            choices.add(kind);
        }
        final String[] labels = new String[choices.size()];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = choices.get(i)[1];
        }
        final String name = title == null || title.trim().isEmpty()
                ? (torrent ? "This torrent" : url) : title.trim();
        new AlertDialog.Builder(activity)
                .setTitle("Save to Home Media: " + name)
                .setItems(labels, (d, which) -> send(activity, url, choices.get(which)[0], name))
                .setNegativeButton(android.R.string.cancel, null)
                .setOnDismissListener(d -> finish.run())
                .show();
    }

    /** What a torrent can be saved as: {the laptop's word, how the choice reads}. */
    public static String[][] torrentKinds() {
        final String[][] out = new String[KINDS.length][];
        for (int i = 0; i < KINDS.length; i++) {
            out[i] = KINDS[i].clone();
        }
        return out;
    }

    /**
     * Saves without asking, as {@code kind} (one of {@link #torrentKinds}): Find torrents' best
     * matches and ticked results. Network: not on the UI thread. Returns how many requests are
     * still waiting on the phone (0: the server has them all).
     */
    public static int saveNow(@NonNull final Context context, @NonNull final String url,
                              @NonNull final String kind, @Nullable final String title) {
        final Context app = context.getApplicationContext();
        queue(app, url.trim(), kind, title == null || title.trim().isEmpty()
                ? "This torrent" : title.trim());
        return flush(app);
    }

    private static void send(final Context context, final String url, final String kind,
                             final String title) {
        final Context app = context.getApplicationContext();
        queue(app, url.trim(), kind, title);
        new Thread(() -> {
            final int left = flush(app);
            final String where;
            switch (kind) {
                case "song":
                    where = "Home Media → Music";
                    break;
                case "audiobook":
                    where = "Audiobookshelf";
                    break;
                case "ebook":
                    where = "Audiobookshelf → Ebooks";
                    break;
                case "files":
                    where = "the laptop's Downloads folder";
                    break;
                default:
                    where = "Home Media → Saved videos";
            }
            final String text = left == 0
                    ? "Saving to " + where + ". Settings → Home media → Recently saved shows how "
                    + "it is going."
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
                android.util.Log.w("SaveToHome", "not sent yet: " + e);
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
