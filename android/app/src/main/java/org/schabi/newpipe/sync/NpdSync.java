package org.schabi.newpipe.sync;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.schabi.newpipe.BuildConfig;
import org.schabi.newpipe.music.MusicLibrary;
import org.schabi.newpipe.music.PlayLog;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import npd.sync.MusicLog;
import npd.sync.PhoneClient;

/**
 * NewPipe Sync: keeps this phone's subscriptions and playlists the same as NewPipe's on a paired
 * Mac, over the home network, and shares the music player's log with it (what played, your genre
 * choices: music/PlayLog), so the mixes follow your listening on every device. The phone starts
 * every sync: when NewPipe opens, when it goes to the background, about every hour, and from
 * Settings → Sync with your Mac. A phone that isn't paired sends nothing.
 */
public final class NpdSync {
    static final String TAG = "NpdSync";
    /** One sync (or pairing) at a time; also guards {@link SyncState} changes. */
    static final Object LOCK = new Object();

    private static final long FOREGROUND_GAP_MS = 60_000;
    private static final long DISCOVERY_MS = 5_000;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final List<Runnable> LISTENERS = new CopyOnWriteArrayList<>();
    private static volatile boolean busy;

    private NpdSync() {
    }

    /** From {@code App.onCreate}. */
    public static void init(@NonNull final Application app) {
        // first: it puts settings right that the update check below reads
        org.schabi.newpipe.backup.Backup.init(app);
        app.registerActivityLifecycleCallbacks(new Foreground(app));
        SelfUpdate.init(app);
        SyncWorker.schedulePeriodic(app);
    }

    /**
     * NewPipe's "Import database" replaced the library: playlist numbers mean other playlists
     * now. Leaves a mark the next sync acts on (NewPipe restarts right after an import).
     */
    public static void databaseReplaced(@NonNull final Context context) {
        SyncState.markReplaced(context);
    }

    static boolean isBusy() {
        return busy;
    }

    static void addListener(final Runnable r) {
        LISTENERS.add(r);
    }

    static void removeListener(final Runnable r) {
        LISTENERS.remove(r);
    }

    private static void setBusy(final boolean b) {
        busy = b;
        for (final Runnable r : LISTENERS) {
            MAIN.post(r);
        }
    }

    /** Safe on the main thread: reading never waits for a sync (saves replace the file whole). */
    public static boolean isPaired(final Context context) {
        return SyncState.load(context).pairing != null;
    }

    // ------------------------------------------------------------------ syncing

    /**
     * One sync, on a background thread. Automatic syncs are skipped quietly when the phone is
     * not on Wi-Fi (or Ethernet). Returns a line for the user, or null if nothing was tried.
     */
    @Nullable
    static String syncBlocking(@NonNull final Context context, final boolean manual) {
        synchronized (LOCK) {
            final SyncState st = SyncState.load(context);
            st.takeReplacedMark(context);
            if (st.pairing == null) {
                return null;
            }
            if (!manual && !onLocalNetwork(context)) {
                return null;
            }
            setBusy(true);
            try {
                final PhoneClient.Result r = syncWith(context, st);
                st.lastSync = System.currentTimeMillis();
                st.lastResult = describe(r);
                st.lastError = null;
                st.lastErrorKind = null;
                if (r.macName != null && st.pairing != null) {
                    st.pairing.macName = r.macName;
                }
                return st.lastResult;
            } catch (final PhoneClient.SyncException e) {
                Log.w(TAG, "sync: " + e.getMessage(), e.getCause());
                st.lastError = message(context, e);
                st.lastErrorKind = e.kind.name();
                return e.getMessage();
            } finally {
                st.lastAttempt = System.currentTimeMillis();
                st.save();
                setBusy(false);
            }
        }
    }

    /**
     * Pairs with the Mac in this pairing code (replacing any earlier pairing once the Mac
     * answers), then syncs. Returns a line for the user; throws if pairing failed.
     */
    static String pair(@NonNull final Context context, @NonNull final PhoneClient.Pairing p)
            throws PhoneClient.SyncException {
        synchronized (LOCK) {
            final SyncState st = SyncState.load(context);
            st.takeReplacedMark(context);
            setBusy(true);
            try {
                final PhoneClient.Device dev = device(context, st);
                try {
                    PhoneClient.call(p, dev, st, null, "hello", null);
                } catch (final PhoneClient.SyncException e) {
                    if (e.kind != PhoneClient.SyncException.Kind.UNREACHABLE) {
                        throw e;
                    }
                    final List<String[]> found = Discovery.find(context, p.macId, DISCOVERY_MS);
                    if (found.isEmpty()) {
                        throw e;
                    }
                    PhoneClient.call(p, dev, st, found, "hello", null);
                }
                // the Mac knows this phone now
                if (st.pairing == null || !p.macId.equals(st.pairing.macId)) {
                    st.ids.clear(); // playlist ids are another Mac's
                }
                st.pairing = p;
                st.applied = null; // the Mac has nothing to merge against for this pairing yet
                st.lastError = null;
                st.lastErrorKind = null;
                st.lastResult = null;
                st.lastSync = 0;
                st.save();
                try {
                    final PhoneClient.Result r = syncWith(context, st);
                    st.lastSync = System.currentTimeMillis();
                    st.lastResult = describe(r);
                    return st.lastResult;
                } catch (final PhoneClient.SyncException e) {
                    st.lastError = message(context, e);
                    st.lastErrorKind = e.kind.name();
                    return "Paired with " + p.macName + ", but the first sync failed: "
                            + st.lastError;
                }
            } finally {
                st.lastAttempt = System.currentTimeMillis();
                st.save();
                setBusy(false);
            }
        }
    }

    /** Forgets the Mac (and tells it, if it can be reached). Nothing is deleted on either side. */
    static void unpair(@NonNull final Context context) {
        synchronized (LOCK) {
            final SyncState st = SyncState.load(context);
            if (st.pairing == null) {
                return;
            }
            try {
                PhoneClient.call(st.pairing, device(context, st), st, null, "bye", null);
            } catch (final PhoneClient.SyncException e) {
                // the Mac can unpair it itself
            }
            st.pairing = null;
            st.applied = null;
            st.lastError = null;
            st.lastErrorKind = null;
            st.lastResult = null;
            st.lastSync = 0;
            st.save();
        }
        setBusy(false);
    }

    private static PhoneClient.Result syncWith(final Context context, final SyncState st)
            throws PhoneClient.SyncException {
        final PhoneClient.Device dev = device(context, st);
        final PhoneClient.Db db = database(context);
        // the music player's log goes along, if the Mac's NewPipe shares it (1.6.0 on)
        final MusicLog music = PlayLog.log(context);
        PhoneClient.Result r;
        try {
            r = PhoneClient.sync(st.pairing, dev, st, db, null, music);
        } catch (final PhoneClient.SyncException e) {
            if (e.kind != PhoneClient.SyncException.Kind.UNREACHABLE) {
                throw e;
            }
            // the Mac's address may have changed: look for it on the network
            final List<String[]> found = Discovery.find(context, st.pairing.macId, DISCOVERY_MS);
            if (found.isEmpty()) {
                throw e;
            }
            r = PhoneClient.sync(st.pairing, dev, st, db, found, music);
        }
        if (r.music != null && r.music.any()) {
            MusicLibrary.stale();               // plays or genre choices came from the Mac
        }
        return r;
    }

    static String describe(final PhoneClient.Result r) {
        final String here = r.phone == null || !r.phone.any() ? "" : "On this phone: " + r.phone;
        final String mac = r.mac == null || r.mac.isEmpty() || "no changes".equals(r.mac)
                ? "" : (here.isEmpty() ? "On the Mac: " : "on the Mac: ") + r.mac;
        final String music = music(r.music, here.isEmpty() && mac.isEmpty());
        if (here.isEmpty() && mac.isEmpty() && music.isEmpty()) {
            return "Everything was already the same.";
        }
        final StringBuilder all = new StringBuilder(here);
        for (final String more : new String[]{mac, music}) {
            if (!more.isEmpty()) {
                all.append(all.length() == 0 ? "" : "; ").append(more);
            }
        }
        return all.toString();
    }

    /** "Music player: 14 plays and 1 genre choice from the Mac, 3 plays to the Mac", or "". */
    private static String music(@Nullable final MusicLog.Took took, final boolean first) {
        if (took == null) {
            return "";
        }
        final String in = MusicLog.Took.words(took.plays, took.choices);
        final String out = MusicLog.Took.words(took.sentPlays, took.sentChoices);
        if (in.isEmpty() && out.isEmpty()) {
            return "";
        }
        return (first ? "Music player: " : "music player: ")
                + (in.isEmpty() ? "" : in + " from the Mac")
                + (in.isEmpty() || out.isEmpty() ? "" : ", ")
                + (out.isEmpty() ? "" : out + " to the Mac");
    }

    private static PhoneClient.Db database(final Context context) {
        final Context app = context.getApplicationContext();
        return new PhoneClient.Db() {
            @Override
            public <T> T read(final PhoneClient.Work<T> work) throws Exception {
                return NpdDb.perform(app, false, work);
            }

            @Override
            public <T> T write(final PhoneClient.Work<T> work) throws Exception {
                return NpdDb.perform(app, true, work);
            }
        };
    }

    static PhoneClient.Device device(final Context context, final SyncState st) {
        final PhoneClient.Device d = new PhoneClient.Device();
        d.id = st.deviceId;
        String name = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
            name = Settings.Global.getString(context.getContentResolver(), Settings.Global.DEVICE_NAME);
        }
        if (name == null || name.trim().isEmpty()) {
            name = Build.MODEL.startsWith(Build.MANUFACTURER) ? Build.MODEL
                    : Build.MANUFACTURER + " " + Build.MODEL;
        }
        d.name = name;
        d.app = BuildConfig.VERSION_NAME;
        return d;
    }

    /**
     * What went wrong, for the user. A VPN that sends home-network traffic away too is the
     * likeliest reason the Mac can't be reached, so that case says how to let it through.
     */
    static String message(final Context context, final PhoneClient.SyncException e) {
        if (e.kind != PhoneClient.SyncException.Kind.UNREACHABLE || !onVpn(context)) {
            return e.getMessage();
        }
        return e.getMessage() + " This phone is using a VPN, which can keep it from reaching the"
                + " Mac: in the VPN app, allow LAN connections, or leave NewPipe Sync out of the"
                + " VPN (split tunneling).";
    }

    private static boolean onVpn(final Context context) {
        final ConnectivityManager cm = (ConnectivityManager) context.getApplicationContext()
                .getSystemService(Context.CONNECTIVITY_SERVICE);
        final Network n = cm == null ? null : cm.getActiveNetwork();
        final NetworkCapabilities c = n == null ? null : cm.getNetworkCapabilities(n);
        return c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
    }

    /** On Wi-Fi or Ethernet, where the Mac can be. */
    static boolean onLocalNetwork(final Context context) {
        final ConnectivityManager cm = (ConnectivityManager) context.getApplicationContext()
                .getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            return true;
        }
        final Network n = cm.getActiveNetwork();
        final NetworkCapabilities c = n == null ? null : cm.getNetworkCapabilities(n);
        return c != null && (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET));
    }

    // ------------------------------------------------------------------ when to sync

    /** Syncs when NewPipe comes to the screen and when it leaves it. */
    private static final class Foreground implements Application.ActivityLifecycleCallbacks {
        private final Application app;
        private int started;
        private boolean rotating;

        Foreground(final Application app) {
            this.app = app;
        }

        @Override
        public void onActivityStarted(@NonNull final Activity activity) {
            if (started++ == 0) {
                SelfUpdate.shown();
                if (rotating) {
                    rotating = false;
                    return;
                }
                final SyncState st = SyncState.load(app); // no lock: this is the main thread
                if (st.pairing != null
                        && System.currentTimeMillis() - st.lastAttempt > FOREGROUND_GAP_MS) {
                    SyncWorker.now(app, false, 0);
                }
            }
        }

        @Override
        public void onActivityStopped(@NonNull final Activity activity) {
            if (--started == 0) {
                SelfUpdate.hidden();
                if (activity.isChangingConfigurations()) {
                    rotating = true;
                    return;
                }
                if (isPaired(app)) {
                    // a moment later, so a quick switch back doesn't sync twice
                    SyncWorker.now(app, false, 3);
                }
            }
        }

        @Override
        public void onActivityCreated(@NonNull final Activity a, @Nullable final Bundle b) {
        }

        @Override
        public void onActivityResumed(@NonNull final Activity a) {
        }

        @Override
        public void onActivityPaused(@NonNull final Activity a) {
        }

        @Override
        public void onActivitySaveInstanceState(@NonNull final Activity a, @NonNull final Bundle b) {
        }

        @Override
        public void onActivityDestroyed(@NonNull final Activity a) {
        }
    }
}
