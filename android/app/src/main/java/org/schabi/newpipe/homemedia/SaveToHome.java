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
 *
 * <p>A whole YouTube playlist ({@link #askPlaylist}): "Save to Home Media" on its page (under
 * Play all), in the long-press menu of a playlist in a list or among the bookmarked ones, or
 * Share. One request for all of it; the laptop downloads every video in order into a folder of
 * its own and makes a Jellyfin playlist of the same name and order (Home Media → Playlists).</p>
 */
public final class SaveToHome {
    private static final Pattern YOUTUBE = Pattern.compile(
            "^https?://((www|m|music)\\.)?(youtube\\.com|youtu\\.be)/\\S+", Pattern.CASE_INSENSITIVE);
    /** A playlist's own page, https://www.youtube.com/playlist?list=… (not a video in one). */
    private static final Pattern YOUTUBE_PLAYLIST = Pattern.compile(
            "^https?://((www|m|music)\\.)?youtube\\.com/playlist\\?(\\S*&)?list=([\\w-]+)\\S*$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ARCHIVE = Pattern.compile(
            "^https?://(www\\.)?archive\\.org/(details|download|embed)/[^@\\s/]\\S*",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern MAGNET = Pattern.compile(
            "^magnet:\\?\\S*xt=urn:bt(ih|mh):\\S+", Pattern.CASE_INSENSITIVE);
    private static final Pattern TORRENT_FILE = Pattern.compile(
            "^https?://\\S+\\.torrent([?#]\\S*)?$", Pattern.CASE_INSENSITIVE);
    private static final String PENDING = "save_pending";
    /** The last requests made on this phone, sent or not, for Saving to Home Media's list. */
    private static final String RECENT = "save_recent";
    private static final int RECENT_KEPT = 40;
    /** One send at a time (it waits on the network: queue() mustn't wait for it). */
    private static final Object SENDING = new Object();
    /** Stops, deletes and moves asked for: all of them (the last 50), and those not sent yet. */
    private static final String COMMANDS = "save_commands";
    private static final String COMMANDS_PENDING = "save_commands_pending";
    private static final int COMMANDS_KEPT = 50;
    /** Rows removed from Saving to Home Media's list (on this phone only). */
    private static final String HIDDEN = "save_hidden";
    private static final int HIDDEN_KEPT = 300;

    /** What a request can be: the laptop's word for it, and how the choice reads on the phone. */
    private static final String[][] KINDS = {
            {"movie", "Movie — Home Media › Movies"},
            {"show", "TV show — Home Media › Shows"},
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

    /**
     * The list id of a link to a YouTube playlist, or null: not a link to one, or a mix (those
     * are made up as you play and never end, so they aren't offered).
     */
    @Nullable
    public static String youtubePlaylistId(@Nullable final String url) {
        if (url == null) {
            return null;
        }
        final java.util.regex.Matcher m = YOUTUBE_PLAYLIST.matcher(url.trim());
        if (!m.matches() || org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
                .isYoutubeMixId(m.group(4))) {
            return null;
        }
        return m.group(4);
    }

    /** Whether a playlist of this service, at this link, gets "Save to Home Media". */
    public static boolean playlistOffered(final int serviceId, @Nullable final String url) {
        return available() && serviceId == ServiceList.YouTube.getServiceId()
                && youtubePlaylistId(url) != null;
    }

    /**
     * Long-press on a playlist: a menu with "Save to Home Media" (and {@code otherLabel}, which
     * runs {@code other}, when given). Returns false, showing nothing, when the playlist can't be
     * saved (not YouTube, or not signed in to Home Media).
     */
    public static boolean playlistMenu(@NonNull final Activity activity, final int serviceId,
                                       @Nullable final String url, @Nullable final String name,
                                       @Nullable final String otherLabel,
                                       @Nullable final Runnable other) {
        if (!playlistOffered(serviceId, url)) {
            return false;
        }
        final String[] items = otherLabel == null || other == null
                ? new String[]{"Save to Home Media"}
                : new String[]{"Save to Home Media", otherLabel};
        new AlertDialog.Builder(activity)
                .setTitle(name == null || name.trim().isEmpty() ? null : name.trim())
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        askPlaylist(activity, url, name, null);
                    } else {
                        other.run();
                    }
                })
                .show();
        return true;
    }

    /**
     * Save a whole YouTube playlist: asks once whether it is songs (Home Media → Music) or videos
     * (Saved videos), then sends one request with the playlist's link and name.
     */
    public static void askPlaylist(@NonNull final Activity activity, @Nullable final String url,
                                   @Nullable final String name, @Nullable final Runnable done) {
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
        final String listId = youtubePlaylistId(url);
        if (listId == null) {
            Toast.makeText(activity, "Only YouTube playlists can be saved whole (not mixes).",
                    Toast.LENGTH_LONG).show();
            finish.run();
            return;
        }
        // the canonical link, whichever way it came (a share adds "&si=…" and the like)
        final String link = "https://www.youtube.com/playlist?list=" + listId;
        final String title = name == null ? "" : name.trim();
        final String[][] choices = {
                {"song", "Songs — Home Media › Music"},
                {"video", "Videos — Home Media › Saved videos"},
        };
        final String[] labels = {choices[0][1], choices[1][1]};
        new AlertDialog.Builder(activity)
                .setTitle("Save the whole playlist to Home Media"
                        + (title.isEmpty() ? "" : ": " + title))
                .setItems(labels, (d, which) ->
                        sendPlaylist(activity, link, choices[which][0], title))
                .setNegativeButton(android.R.string.cancel, null)
                .setOnDismissListener(d -> finish.run())
                .show();
    }

    private static void sendPlaylist(final Context context, final String link, final String kind,
                                     final String knownTitle) {
        final Context app = context.getApplicationContext();
        new Thread(() -> {
            String title = knownTitle;
            if (title.isEmpty()) {           // shared from another app without its name
                try {
                    title = org.schabi.newpipe.extractor.playlist.PlaylistInfo
                            .getInfo(ServiceList.YouTube, link).getName().trim();
                } catch (final Exception e) {
                    title = "";              // the laptop names it from YouTube then
                }
            }
            queue(app, link, kind, title, true);
            HomeMedia.playlistOnItsWay(app);
            final int left = flush(app);
            final String text = left == 0
                    ? "Saving the playlist to Home Media → Playlists."   // a toast shows 2 lines
                    : "Your home media server can't be reached right now. It will be saved as "
                    + "soon as it can (Tailscale on, or on the home Wi-Fi).";
            new Handler(Looper.getMainLooper()).post(() ->
                    Toast.makeText(app, text, Toast.LENGTH_LONG).show());
        }, "save-playlist-to-home").start();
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
        if (url != null && YOUTUBE_PLAYLIST.matcher(url.trim()).matches()) {
            askPlaylist(activity, url, title, done);     // a whole playlist (shared, say)
            return;
        }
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
        final boolean archive = ARCHIVE.matcher(url.trim()).matches();
        final List<String[]> choices = new ArrayList<>();
        for (final String[] kind : KINDS) {
            final boolean torrentOnly = "ebook".equals(kind[0]) || "files".equals(kind[0]);
            // a movie or a show: torrents and archive.org's films (YouTube: Saved videos)
            final boolean film = "movie".equals(kind[0]) || "show".equals(kind[0]);
            final boolean picture = film || "video".equals(kind[0]);
            if (torrentOnly && !torrent || film && !torrent && !archive
                    || soundOnly && picture) {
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
        queueNow(app, url, kind, title);
        return flush(app);
    }

    /**
     * Keeps the request on the phone without sending it yet (quick, no network): {@link #flush}
     * sends it, and so does Saving to Home Media ({@link SavesActivity}) while it is open.
     */
    public static void queueNow(@NonNull final Context context, @NonNull final String url,
                                @NonNull final String kind, @Nullable final String title) {
        queue(context.getApplicationContext(), url.trim(), kind,
                title == null || title.trim().isEmpty() ? "This torrent" : title.trim());
    }

    private static void send(final Context context, final String url, final String kind,
                             final String title) {
        final Context app = context.getApplicationContext();
        final long since = System.currentTimeMillis() / 1000;
        queue(app, url.trim(), kind, title);
        if (isTorrent(url)) {
            // a torrent takes a while: show it on its way (Saving to Home Media), with a bar
            // that fills as the laptop downloads; that screen sends it too
            SavesActivity.open(context, since, context instanceof SaveToHomeActivity);
            new Thread(() -> flush(app), "save-to-home").start();
            return;
        }
        new Thread(() -> {
            final int left = flush(app);
            final String where;
            switch (kind) {
                case "movie":
                    where = "Home Media → Movies";
                    break;
                case "show":
                    where = "Home Media → Shows";
                    break;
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
                    ? "Saving to " + where + ". Settings → Home media → Saving to Home Media "
                    + "shows how it is going."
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
        queue(app, url, kind, title, false);
    }

    /** {@code playlist}: {@code url} is a whole YouTube playlist, {@code title} its name. */
    private static synchronized void queue(final Context app, final String url, final String kind,
                                           final String title, final boolean playlist) {
        final SharedPreferences p = HomeMedia.prefs(app);
        final JSONArray list = pending(p);
        try {
            final JSONObject r = new JSONObject().put("id", UUID.randomUUID().toString())
                    .put("url", url).put("kind", kind).put("title", title)
                    .put("at", System.currentTimeMillis() / 1000);
            if (playlist) {
                r.put("playlist", true);
            }
            list.put(r);
            final JSONArray recent = recent(p);
            recent.put(new JSONObject(r.toString()));
            while (recent.length() > RECENT_KEPT) {
                recent.remove(0);
            }
            p.edit().putString(PENDING, list.toString())
                    .putString(RECENT, recent.toString()).apply();
        } catch (final JSONException ignored) {
            // not kept
        }
    }

    /** Sends what is waiting. Network: not on the UI thread. Returns how many are still waiting. */
    public static int flush(final Context app) {
        final SharedPreferences p = HomeMedia.prefs(app);
        synchronized (SENDING) {
            final JSONArray list;
            synchronized (SaveToHome.class) {
                list = pending(p);
            }
            final java.util.Set<String> sent = new java.util.HashSet<>();
            for (int i = 0; i < list.length(); i++) {
                final JSONObject r = list.optJSONObject(i);
                if (r == null) {
                    continue;
                }
                try {
                    HomeMediaConfig.requestSave(r.getString("id"), r.getString("url"),
                            r.getString("kind"), r.optString("title"), r.optLong("at"),
                            r.optBoolean("playlist"));
                    sent.add(r.optString("id"));
                } catch (final Exception e) {
                    android.util.Log.w("SaveToHome", "not sent yet: " + e);
                }
            }
            sendCommands(p);
            synchronized (SaveToHome.class) {
                // what was asked for while sending stays, as does what didn't go
                final JSONArray now = pending(p);
                final JSONArray left = new JSONArray();
                for (int i = 0; i < now.length(); i++) {
                    final JSONObject r = now.optJSONObject(i);
                    if (r != null && !sent.contains(r.optString("id"))) {
                        left.put(r);
                    }
                }
                p.edit().putString(PENDING, left.toString()).apply();
                return left.length();
            }
        }
    }

    /** Sends the stops and deletes that wait on the phone. Network; holds SENDING. */
    private static void sendCommands(final SharedPreferences p) {
        final JSONArray list;
        synchronized (SaveToHome.class) {
            list = array(p, COMMANDS_PENDING);
        }
        if (list.length() == 0) {
            return;
        }
        final java.util.Set<String> sent = new java.util.HashSet<>();
        for (int i = 0; i < list.length(); i++) {
            final JSONObject c = list.optJSONObject(i);
            if (c == null) {
                continue;
            }
            try {
                if ("move".equals(c.optString("action"))) {
                    HomeMediaConfig.sendMove(c.getString("id"), c.optString("item"),
                            c.optString("target"), c.getString("to"), c.optString("title"),
                            c.optInt("year"), c.optInt("season"), c.optInt("episode"),
                            c.optLong("at"));
                } else {
                    HomeMediaConfig.sendCommand(c.getString("id"), c.getString("action"),
                            c.getString("target"), c.optLong("at"));
                }
                sent.add(c.optString("id"));
            } catch (final Exception e) {
                android.util.Log.w("SaveToHome", "command not sent yet: " + e);
            }
        }
        synchronized (SaveToHome.class) {
            final JSONArray now = array(p, COMMANDS_PENDING);
            final JSONArray left = new JSONArray();
            for (int i = 0; i < now.length(); i++) {
                final JSONObject c = now.optJSONObject(i);
                if (c != null && !sent.contains(c.optString("id"))) {
                    left.put(c);
                }
            }
            p.edit().putString(COMMANDS_PENDING, left.toString()).apply();
        }
    }

    /**
     * Asks the laptop to stop a request ("stop": it stops downloading and deletes what it got)
     * or to delete what one saved ("delete"). Kept on the phone until it is sent: call
     * {@link #flush} next (not on the UI thread).
     */
    public static synchronized void command(final Context context, final String action,
                                            final String target) {
        try {
            keep(HomeMedia.prefs(context), new JSONObject().put("action", action)
                    .put("target", target));
        } catch (final JSONException ignored) {
            // not kept
        }
    }

    /**
     * Asks the laptop to move one video that is already in the library ({@code itemId}, its id
     * on the server) to Movies ("movie"), Shows ("show") or Saved videos ("video").
     * {@code name}: what it is called now, for Saving to Home Media's row. {@code title} and
     * {@code year}: what to file it as ("" and 0: the laptop works it out); for a show the
     * show's name, with {@code season} and {@code episode} (0: not given). Kept on the phone
     * until it is sent: call {@link #flush} next (not on the UI thread).
     */
    public static synchronized void moveItem(final Context context, final String itemId,
                                             final String to, final String name,
                                             final String title, final int year,
                                             final int season, final int episode) {
        try {
            keep(HomeMedia.prefs(context), new JSONObject().put("action", "move")
                    .put("item", itemId).put("to", to).put("name", name).put("title", title)
                    .put("year", year).put("season", season).put("episode", episode));
        } catch (final JSONException ignored) {
            // not kept
        }
    }

    /**
     * Asks the laptop to move everything a save put in the library ({@code requestId}) to
     * Movies, Shows or Saved videos: for a torrent of many films that was saved as Video.
     */
    public static synchronized void moveSave(final Context context, final String requestId,
                                             final String to) {
        try {
            keep(HomeMedia.prefs(context), new JSONObject().put("action", "move")
                    .put("target", requestId).put("to", to));
        } catch (final JSONException ignored) {
            // not kept
        }
    }

    /**
     * Asks again for a move the laptop hasn't answered: the newest move with this command id
     * (one video) or of this save. A one-video move's old row gives way to the new one
     * (SaveProgress shows the newest move of a video). Returns false when there is no such move.
     */
    public static synchronized boolean moveAgain(final Context context, final String idOrSave) {
        final SharedPreferences p = HomeMedia.prefs(context);
        final JSONArray all = array(p, COMMANDS);
        for (int i = all.length() - 1; i >= 0; i--) {
            final JSONObject c = all.optJSONObject(i);
            if (c == null || !"move".equals(c.optString("action"))
                    || !idOrSave.equals(c.optString("id"))
                    && !idOrSave.equals(c.optString("target"))) {
                continue;
            }
            try {
                final JSONObject again = new JSONObject(c.toString());
                again.remove("id");
                again.remove("at");
                keep(p, again);
                return true;
            } catch (final JSONException e) {
                return false;
            }
        }
        return false;
    }

    /**
     * "Don't ask": a move that still waits on the phone is dropped (nothing reaches the laptop).
     * Returns false when it had already gone.
     */
    public static synchronized boolean dontMove(final Context context, final String id) {
        final SharedPreferences p = HomeMedia.prefs(context);
        final JSONArray waiting = array(p, COMMANDS_PENDING);
        final JSONArray left = new JSONArray();
        boolean found = false;
        for (int i = 0; i < waiting.length(); i++) {
            final JSONObject c = waiting.optJSONObject(i);
            if (c != null && id.equals(c.optString("id"))) {
                found = true;
            } else if (c != null) {
                left.put(c);
            }
        }
        if (found) {
            final JSONArray all = array(p, COMMANDS);
            final JSONArray kept = new JSONArray();
            for (int i = 0; i < all.length(); i++) {
                final JSONObject c = all.optJSONObject(i);
                if (c != null && !id.equals(c.optString("id"))) {
                    kept.put(c);
                }
            }
            p.edit().putString(COMMANDS_PENDING, left.toString())
                    .putString(COMMANDS, kept.toString()).apply();
        }
        return found;
    }

    /** Gives a stop, delete or move its id and time and keeps it: to send, and for the list. */
    private static void keep(final SharedPreferences p, final JSONObject c) {
        try {
            c.put("id", UUID.randomUUID().toString())
                    .put("at", System.currentTimeMillis() / 1000);
            final JSONArray waiting = array(p, COMMANDS_PENDING);
            waiting.put(c);
            final JSONArray all = array(p, COMMANDS);
            all.put(new JSONObject(c.toString()));
            while (all.length() > COMMANDS_KEPT) {
                all.remove(0);
            }
            p.edit().putString(COMMANDS_PENDING, waiting.toString())
                    .putString(COMMANDS, all.toString()).apply();
        } catch (final JSONException ignored) {
            // not kept
        }
    }

    /** The stops, deletes and moves asked for on this phone, each marked if it still waits here. */
    public static synchronized List<SaveProgress.Command> commands(final Context context) {
        final SharedPreferences p = HomeMedia.prefs(context);
        final java.util.Set<String> waiting = new java.util.HashSet<>();
        final JSONArray pending = array(p, COMMANDS_PENDING);
        for (int i = 0; i < pending.length(); i++) {
            final JSONObject c = pending.optJSONObject(i);
            if (c != null) {
                waiting.add(c.optString("id"));
            }
        }
        final List<SaveProgress.Command> out = new ArrayList<>();
        final JSONArray all = array(p, COMMANDS);
        for (int i = 0; i < all.length(); i++) {
            final JSONObject c = all.optJSONObject(i);
            if (c != null) {
                out.add(new SaveProgress.Command(c.optString("id"), c.optString("action"),
                        c.optString("target"), c.optLong("at"),
                        waiting.contains(c.optString("id")), c.optString("item"),
                        c.optString("to"), c.optString("name")));
            }
        }
        return out;
    }

    /**
     * "Don't send it": a request still waiting on the phone is dropped (nothing reaches the
     * laptop). Returns false when it had already gone (then stop it instead).
     */
    public static synchronized boolean dontSend(final Context context, final String id) {
        final SharedPreferences p = HomeMedia.prefs(context);
        final JSONArray list = pending(p);
        final JSONArray left = new JSONArray();
        boolean found = false;
        for (int i = 0; i < list.length(); i++) {
            final JSONObject r = list.optJSONObject(i);
            if (r != null && id.equals(r.optString("id"))) {
                found = true;
            } else if (r != null) {
                left.put(r);
            }
        }
        if (found) {
            final JSONArray recent = recent(p);
            final JSONArray kept = new JSONArray();
            for (int i = 0; i < recent.length(); i++) {
                final JSONObject r = recent.optJSONObject(i);
                if (r != null && !id.equals(r.optString("id"))) {
                    kept.put(r);
                }
            }
            p.edit().putString(PENDING, left.toString()).putString(RECENT, kept.toString())
                    .apply();
        }
        return found;
    }

    /** Removes a finished row from Saving to Home Media's list, on this phone only. */
    public static synchronized void hide(final Context context, final String id) {
        final SharedPreferences p = HomeMedia.prefs(context);
        final JSONArray list = array(p, HIDDEN);
        list.put(id);
        while (list.length() > HIDDEN_KEPT) {
            list.remove(0);
        }
        p.edit().putString(HIDDEN, list.toString()).apply();
    }

    /** The rows removed from the list on this phone. */
    public static synchronized java.util.Set<String> hidden(final Context context) {
        final JSONArray list = array(HomeMedia.prefs(context), HIDDEN);
        final java.util.Set<String> out = new java.util.HashSet<>();
        for (int i = 0; i < list.length(); i++) {
            out.add(list.optString(i));
        }
        return out;
    }

    private static synchronized JSONArray array(final SharedPreferences p, final String key) {
        try {
            return new JSONArray(p.getString(key, "[]"));
        } catch (final JSONException e) {
            return new JSONArray();
        }
    }

    private static synchronized JSONArray recent(final SharedPreferences p) {
        try {
            return new JSONArray(p.getString(RECENT, "[]"));
        } catch (final JSONException e) {
            return new JSONArray();
        }
    }

    /** The last requests made on this phone, oldest first, each marked if it still waits here. */
    public static synchronized List<SaveProgress.Sent> recent(final Context app) {
        final SharedPreferences p = HomeMedia.prefs(app);
        final java.util.Set<String> waiting = new java.util.HashSet<>();
        final JSONArray pending = pending(p);
        for (int i = 0; i < pending.length(); i++) {
            final JSONObject r = pending.optJSONObject(i);
            if (r != null) {
                waiting.add(r.optString("id"));
            }
        }
        final List<SaveProgress.Sent> out = new ArrayList<>();
        final JSONArray list = recent(p);
        for (int i = 0; i < list.length(); i++) {
            final JSONObject r = list.optJSONObject(i);
            if (r != null && !r.optString("id").isEmpty()) {
                out.add(new SaveProgress.Sent(r.optString("id"), r.optString("title"),
                        r.optString("kind"), r.optLong("at"), r.optBoolean("playlist"),
                        waiting.contains(r.optString("id"))));
            }
        }
        return out;
    }

    /** Whether what was asked of the laptop has all been sent (call after {@link #flush}). */
    public static synchronized boolean allSent(final Context app) {
        return waiting(app) == 0;
    }

    public static synchronized int waiting(final Context app) {
        return pending(HomeMedia.prefs(app)).length()
                + array(HomeMedia.prefs(app), COMMANDS_PENDING).length();
    }
}
