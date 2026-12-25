package org.schabi.newpipe.homemedia;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import androidx.annotation.NonNull;

import org.schabi.newpipe.extractor.services.home.HomeMediaConfig;
import org.schabi.newpipe.extractor.services.home.HomeStreamExtractor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * NewPipe Sync's side of Home Media: keeps the server addresses and sign-in (in a private
 * preferences file) and hands them to the extractor ({@link HomeMediaConfig}).
 */
public final class HomeMedia {
    private static final String PREFS = "home_media";
    static final String K_SERVER = "server";
    static final String K_LAN = "lan";
    static final String K_TOKEN = "token";
    static final String K_USER_ID = "user_id";
    static final String K_USER = "user_name";
    static final String K_DEVICE = "device_id";
    static final String K_KIOSKS = "kiosks";
    static final String K_SMART = "smart_play";
    static final String K_MOVIES_CATEGORY = "movies_category";
    static final String K_MOVIES_SORT = "movies_sort";
    static final String K_SERVER_ID = "server_id";
    static final String K_FOUND_LAN = "found_lan";   // where it was last found on the Wi-Fi
    /** Who to sign in as again after an import (backup/BackupData.HOME_SIGN_IN_AGAIN). */
    static final String K_AGAIN = "sign_in_again";
    static final String USER_AGENT = "Mozilla/5.0 (Linux; Android) NewPipeSync";

    private static volatile boolean smartPlay = true;

    private HomeMedia() {
    }

    /** Also read and written by backup/Backup (Export and Import database). */
    public static SharedPreferences prefs(final Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /**
     * Who was signed in on the phone whose export was imported here, while nobody is signed
     * in on this one yet ("" otherwise). An export never holds the sign-in itself.
     */
    static String signInAgainAs(final Context c) {
        return HomeMediaConfig.isSignedIn() ? "" : prefs(c).getString(K_AGAIN, "");
    }

    /**
     * An export's Home Media settings were brought to this phone (backup/Backup): use them
     * from now on. {@code signedOut}: they name another server, so this phone's sign-in was
     * dropped; what was saved of the old server's video goes too, as when signing out.
     */
    public static void backupBrought(@NonNull final Context context, final boolean signedOut) {
        final Context app = context.getApplicationContext();
        apply(app);
        if (signedOut) {
            HomeMediaConfig.setKiosks(HomeMediaConfig.ALL_KIOSKS);
            new Thread(SmartPlay::clearCache, "home-media-clear").start();
        }
    }

    /** At start-up (from ServiceHelper.initService): give the extractor the saved sign-in. */
    public static void init(@NonNull final Context context) {
        final Context app = context.getApplicationContext();
        SmartPlay.init(app, USER_AGENT);
        FilmPlay.init(app);
        HomeStreamExtractor.songsAlone(SongPlay::found);
        LanRoute.init(app);
        apply(app);
        if (HomeMediaConfig.isSignedIn()) {
            refreshInBackground(app);
            if (SaveToHome.waiting(app) > 0) {          // saves asked for while out of reach
                new Thread(() -> SaveToHome.flush(app), "save-to-home-flush").start();
            }
        }
    }

    static void apply(final Context app) {
        final SharedPreferences p = prefs(app);
        final List<String> addresses = new ArrayList<>();
        for (final String a : new String[]{lan(app), server(app)}) {     // home first
            if (!a.trim().isEmpty()) {
                addresses.add(a.trim());
            }
        }
        // links in history and playlists keep the built-in address even if you change yours
        final String canonical = app.getString(
                org.schabi.newpipe.R.string.home_media_default_server);
        HomeMediaConfig.configure(canonical.isEmpty() ? server(app) : canonical, addresses,
                p.getString(K_TOKEN, ""), p.getString(K_USER_ID, ""), deviceId(p), Build.MODEL,
                "sync");
        HomeMediaConfig.setServerId(p.getString(K_SERVER_ID,
                app.getString(org.schabi.newpipe.R.string.home_media_default_server_id)));
        final String kiosks = p.getString(K_KIOSKS, "");
        if (!kiosks.isEmpty()) {
            HomeMediaConfig.setKiosks(Arrays.asList(kiosks.split("\n")));
        }
        smartPlay = p.getBoolean(K_SMART, true);
        HomeMediaConfig.setMoviesView(p.getString(K_MOVIES_CATEGORY, ""),
                p.getString(K_MOVIES_SORT, ""));
    }

    /** Movies' category and order (MoviesMenu): kept on the phone, and given to Movies. */
    static void setMoviesView(final Context app, final String category, final String sort) {
        prefs(app).edit().putString(K_MOVIES_CATEGORY, category == null ? "" : category)
                .putString(K_MOVIES_SORT, sort == null ? "" : sort).apply();
        HomeMediaConfig.setMoviesView(category, sort);
    }

    static String server(final Context app) {
        // defaults written into the app by android/apply.py (from upstream.properties)
        return prefs(app).getString(K_SERVER,
                app.getString(org.schabi.newpipe.R.string.home_media_default_server));
    }

    static String lan(final Context app) {
        return prefs(app).getString(K_LAN,
                app.getString(org.schabi.newpipe.R.string.home_media_default_lan));
    }

    static String userName(final Context app) {
        return prefs(app).getString(K_USER, "");
    }

    private static String deviceId(final SharedPreferences p) {
        String id = p.getString(K_DEVICE, "");
        if (id.isEmpty()) {
            id = "newpipe-sync-" + UUID.randomUUID().toString().substring(0, 13);
            p.edit().putString(K_DEVICE, id).apply();
        }
        return id;
    }

    public static boolean smartPlayOn(final Context c) {
        return smartPlay;
    }

    static void setSmartPlay(final Context app, final boolean on) {
        prefs(app).edit().putBoolean(K_SMART, on).apply();
        smartPlay = on;
        if (!on) {
            SmartPlay.stop();
        }
    }

    static void setAddresses(final Context app, final String server, final String lan) {
        prefs(app).edit().putString(K_SERVER, server.trim()).putString(K_LAN, lan.trim()).apply();
        apply(app);
    }

    static void signedIn(final Context app, final String address,
                         final HomeMediaConfig.Account account) {
        final String id = HomeMediaConfig.serverIdOf(address);   // network: not on the UI thread
        final SharedPreferences.Editor e = prefs(app).edit().putString(K_TOKEN, account.token)
                .putString(K_USER_ID, account.userId).putString(K_USER, account.userName)
                .remove(K_AGAIN);
        if (!id.isEmpty()) {
            e.putString(K_SERVER_ID, id);
        }
        e.apply();
        apply(app);
        refreshInBackground(app);
    }

    static void signOut(final Context app) {
        prefs(app).edit().remove(K_TOKEN).remove(K_USER_ID).remove(K_USER).remove(K_KIOSKS)
                .apply();
        apply(app);
        HomeMediaConfig.setKiosks(HomeMediaConfig.ALL_KIOSKS);
        SmartPlay.clearCache();
    }

    /**
     * A whole playlist was just sent to be saved: show the Playlists category from now on, so it
     * is there when you next switch to Home Media (it fills in as the laptop makes the playlist).
     * The next refresh takes it away again if the server ends up with no playlist at all.
     */
    static void playlistOnItsWay(final Context app) {
        final List<String> list = new ArrayList<>(HomeMediaConfig.getKiosks());
        if (list.contains(HomeMediaConfig.KIOSK_PLAYLISTS)) {
            return;
        }
        list.add(HomeMediaConfig.KIOSK_PLAYLISTS);
        HomeMediaConfig.setKiosks(list);
        prefs(app).edit().putString(K_KIOSKS, String.join("\n", HomeMediaConfig.getKiosks()))
                .apply();
    }

    /** Which categories have something in them (shown in the drawer). */
    static void refreshInBackground(final Context app) {
        new Thread(() -> {
            try {
                final List<String> found = HomeMediaConfig.fetchAvailableKiosks();
                if (!found.isEmpty()) {
                    prefs(app).edit().putString(K_KIOSKS, String.join("\n", found)).apply();
                    HomeMediaConfig.setKiosks(found);
                }
            } catch (final Exception ignored) {
                // offline or not reachable now: keep the last list
            }
        }, "home-media-refresh").start();
    }

    /** Where to sign in, or null when the server isn't in reach. Not on the UI thread. */
    static String reachableAddress() {
        return HomeMediaConfig.signInAddress();
    }
}
