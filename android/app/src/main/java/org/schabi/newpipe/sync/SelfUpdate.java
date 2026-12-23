package org.schabi.newpipe.sync;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.app.Application;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.IntentCompat;
import androidx.core.content.pm.PackageInfoCompat;
import androidx.preference.PreferenceManager;

import org.schabi.newpipe.BuildConfig;
import org.schabi.newpipe.NewVersionWorker;
import org.schabi.newpipe.R;
import org.schabi.newpipe.util.ReleaseVersionUtil;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.Set;

/**
 * NewPipe Sync updates itself, without the browser. NewPipe's own update check
 * ({@code NewVersionWorker}, pointed at our android-update/data.json) finds a newer version; this
 * downloads it, checks that it is NewPipe Sync signed with the same key, and hands it to
 * Android's installer: unasked while NewPipe Sync isn't in use (Android 12 and later, once the
 * phone lets NewPipe Sync install apps), otherwise after one tap on a notification. Settings →
 * Updates turns it off.
 */
public final class SelfUpdate {
    static final String TAG = "NpdSelfUpdate";
    static final String ACTION_STATUS = "org.schabi.newpipe.sync.SELF_UPDATE_STATUS";

    /** NewPipe's own update notification's: ours replace it. */
    private static final int NOTIFICATION_ID = 2000;
    /** Unused for this long, NewPipe Sync may restart into the new version. */
    private static final long IDLE_MS = 10 * 60_000L;
    /** An update that waits for a tap is offered again after this long. */
    private static final long ASK_AGAIN_MS = 12 * 3_600_000L;
    private static final String DIR = "npd-update";

    private static final String P_TURNED_ON = "npd_self_update_on";
    private static final String P_CODE = "npd_update_code";
    private static final String P_NAME = "npd_update_name";
    private static final String P_URL = "npd_update_url";
    private static final String P_ASKED_AT = "npd_update_asked_at";
    /** A versionCode Android wouldn't install unasked: offered with a tap only. */
    private static final String P_NEEDS_TAP = "npd_update_needs_tap";

    private static final String X_CODE = "code";
    private static final String X_NAME = "name";
    private static final String X_URL = "url";
    private static final String X_MANUAL = "manual";
    private static final String X_UNASKED = "unasked";

    private static volatile boolean visible;
    /** When the last screen closed (elapsedRealtime); 0: not since this process started. */
    private static volatile long lastLeft;

    private SelfUpdate() {
    }

    /**
     * From {@link NpdSync#init}. NewPipe asks before it checks for updates, and only shows a
     * notification; NewPipe Sync checks and installs them, so this turns NewPipe's check on once
     * (Settings → Updates still turns it off).
     */
    static void init(@NonNull final Application app) {
        final SharedPreferences prefs = prefs(app);
        if (!prefs.getBoolean(P_TURNED_ON, false)) {
            prefs.edit()
                    .putBoolean(app.getString(R.string.update_app_key), true)
                    .putBoolean(app.getString(R.string.update_check_consent_key), true)
                    .putBoolean(P_TURNED_ON, true)
                    .apply();
        }
    }

    /** A screen of NewPipe Sync opened. */
    static void shown() {
        visible = true;
    }

    /** The last screen of NewPipe Sync closed. */
    static void hidden() {
        visible = false;
        lastLeft = SystemClock.elapsedRealtime();
    }

    /**
     * About every hour, from {@link SyncWorker}: installs an update that is downloaded already
     * once NewPipe Sync isn't in use (or offers it again), else runs NewPipe's update check when
     * it is due (NewPipe checks at most every 6 hours).
     */
    static void checkIfDue(@NonNull final Context context) {
        try {
            if (!ReleaseVersionUtil.INSTANCE.isReleaseApk() || !enabled(context)) {
                return;
            }
            final SharedPreferences prefs = prefs(context);
            final int code = prefs.getInt(P_CODE, 0);
            final File apk = apkFile(context, code);
            if (code > BuildConfig.VERSION_CODE && apk.isFile()) {
                final String name = prefs.getString(P_NAME, "");
                final String url = prefs.getString(P_URL, null);
                if (mayInstallUnasked(context, code) && idle()) {
                    install(context, apk, code, name, url, false, false);
                } else if (System.currentTimeMillis() - prefs.getLong(P_ASKED_AT, 0)
                        > ASK_AGAIN_MS) {
                    install(context, apk, code, name, url, true, false);
                }
                return;
            }
            final long expiry = prefs.getLong(context.getString(R.string.update_expiry_key), 0);
            if (ReleaseVersionUtil.INSTANCE.isLastUpdateCheckExpired(expiry)) {
                NewVersionWorker.enqueueNewVersionCheckingWork(context, false);
            }
        } catch (final Exception | LinkageError e) {
            Log.w(TAG, "update check failed", e);
        }
    }

    /**
     * From NewPipe's update check ({@code NewVersionWorker}, on its own thread) when it found a
     * newer version.
     *
     * @return whether this took care of it; if not, NewPipe shows its own notification, which
     * opens the download in the browser
     */
    public static boolean handle(@NonNull final Context context, @NonNull final String name,
                                 @NonNull final String url, final int code,
                                 final boolean manual) {
        try {
            if (!manual && !enabled(context)) {
                return true;
            }
            if (manual) {
                toast(context, "Downloading NewPipe Sync " + name + "…");
            }
            final File apk = download(context, url, code);
            prefs(context).edit()
                    .putInt(P_CODE, code)
                    .putString(P_NAME, name)
                    .putString(P_URL, url)
                    .apply();
            // asked for in Settings → Updates: Android shows "Update this app?" right away.
            // Otherwise unasked if NewPipe Sync isn't in use, or a notification to tap.
            final boolean unasked = !manual && mayInstallUnasked(context, code) && idle();
            install(context, apk, code, name, url, !unasked, manual);
            return true;
        } catch (final Exception | LinkageError e) {
            Log.w(TAG, "could not update to " + name + " by itself", e);
            return false;
        }
    }

    /** Android's installer reports how it went ({@link SelfUpdateReceiver}). */
    static void status(@NonNull final Context context, @NonNull final Intent intent) {
        final int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS,
                PackageInstaller.STATUS_FAILURE);
        final int code = intent.getIntExtra(X_CODE, 0);
        final String name = intent.getStringExtra(X_NAME);
        final String url = intent.getStringExtra(X_URL);
        switch (status) {
            case PackageInstaller.STATUS_PENDING_USER_ACTION:
                final Intent confirm =
                        IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent.class);
                if (confirm == null) {
                    return;
                }
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                final SharedPreferences.Editor edit = prefs(context).edit()
                        .putLong(P_ASKED_AT, System.currentTimeMillis());
                if (intent.getBooleanExtra(X_UNASKED, false)) {
                    edit.putInt(P_NEEDS_TAP, code); // this phone asks anyway: don't try again
                }
                edit.apply();
                if (intent.getBooleanExtra(X_MANUAL, false) && visible) {
                    try {
                        context.startActivity(confirm);
                        return;
                    } catch (final RuntimeException e) {
                        Log.w(TAG, "could not show Android's update question", e);
                    }
                }
                notifyReady(context, code, name, confirm);
                break;
            case PackageInstaller.STATUS_SUCCESS:
                // rarely seen: Android restarts NewPipe Sync first (then updated() runs)
                Log.i(TAG, "updated to " + name);
                break;
            case PackageInstaller.STATUS_FAILURE_ABORTED:
                Log.i(TAG, "update to " + name + ": not now"); // offered again later
                break;
            default:
                Log.w(TAG, "could not install " + name + ": " + status + " "
                        + intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
                forget(context);
                if (url != null) {
                    final PendingIntent open = PendingIntent.getActivity(context, NOTIFICATION_ID,
                            new Intent(Intent.ACTION_VIEW, Uri.parse(url)),
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                    notify(context, "NewPipe Sync " + name + " didn't install",
                            "Tap to download it in the browser instead.", open, false);
                }
        }
    }

    /** Android installed a new version of NewPipe Sync (any way: by itself, browser, USB). */
    static void updated(@NonNull final Context context) {
        forget(context);
        final Intent launch = context.getPackageManager()
                .getLaunchIntentForPackage(context.getPackageName());
        final PendingIntent open = launch == null ? null : PendingIntent.getActivity(context,
                NOTIFICATION_ID, launch,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        notify(context, "NewPipe Sync updated",
                "Now version " + BuildConfig.VERSION_NAME + ".", open, true);
    }

    /**
     * NewPipe's "Import database" replaced the settings with another phone's
     * (backup/Backup): an update that phone had downloaded or offered isn't this phone's.
     * Written at once: NewPipe restarts right after an import.
     */
    public static void settingsReplaced(@NonNull final Context context) {
        deleteDir(new File(context.getCacheDir(), DIR));
        if (!prefs(context).edit()
                .remove(P_CODE)
                .remove(P_NAME)
                .remove(P_URL)
                .remove(P_ASKED_AT)
                .remove(P_NEEDS_TAP)
                .commit()) {
            Log.w(TAG, "could not forget the other phone's update");
        }
    }

    private static boolean enabled(final Context context) {
        return prefs(context).getBoolean(context.getString(R.string.update_app_key), false);
    }

    /**
     * Android 12 and later install an app's own update without asking, if the phone lets the app
     * install apps ("Install unknown apps") and it hasn't refused this version before.
     */
    private static boolean mayInstallUnasked(final Context context, final int code) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && context.getPackageManager().canRequestPackageInstalls()
                && prefs(context).getInt(P_NEEDS_TAP, 0) != code;
    }

    /** Not on screen, not playing or downloading, not syncing, and left a while ago. */
    private static boolean idle() {
        if (visible || NpdSync.isBusy()) {
            return false;
        }
        final ActivityManager.RunningAppProcessInfo me = new ActivityManager.RunningAppProcessInfo();
        ActivityManager.getMyMemoryState(me);
        if (me.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE) {
            return false; // the player or a download keeps a foreground service
        }
        final long left = lastLeft;
        return left == 0 || SystemClock.elapsedRealtime() - left > IDLE_MS;
    }

    private static File download(final Context context, final String url, final int code)
            throws IOException {
        if (!url.startsWith("https://")) {
            throw new IOException("not https: " + url);
        }
        final File apk = apkFile(context, code);
        if (apk.isFile() && verify(context, apk, code)) {
            return apk; // downloaded before
        }
        final File dir = apk.getParentFile();
        deleteDir(dir);
        if (!dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("could not make " + dir);
        }
        final File part = new File(dir, apk.getName() + ".part");
        final HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(30_000);
        c.setReadTimeout(60_000);
        try {
            if (c.getResponseCode() != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + c.getResponseCode() + " for " + url);
            }
            try (InputStream in = c.getInputStream();
                 OutputStream out = new FileOutputStream(part)) {
                copy(in, out);
            }
        } finally {
            c.disconnect();
        }
        if (!part.renameTo(apk)) {
            throw new IOException("could not keep " + apk);
        }
        if (!verify(context, apk, code)) {
            deleteDir(dir);
            throw new IOException(url + " is not NewPipe Sync " + code + " with our key");
        }
        return apk;
    }

    /** NewPipe Sync, the expected newer version, signed with the same key as this one. */
    private static boolean verify(final Context context, final File apk, final int code) {
        final PackageManager pm = context.getPackageManager();
        final int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? PackageManager.GET_SIGNING_CERTIFICATES : signaturesFlag();
        final PackageInfo info = pm.getPackageArchiveInfo(apk.getPath(), flags);
        if (info == null || !context.getPackageName().equals(info.packageName)
                || PackageInfoCompat.getLongVersionCode(info) != code
                || code <= BuildConfig.VERSION_CODE) {
            return false;
        }
        final Set<String> theirs = certificates(info);
        if (theirs.isEmpty()) {
            return true; // not readable from a file here; Android checks them when installing
        }
        try {
            return theirs.equals(certificates(pm.getPackageInfo(context.getPackageName(), flags)));
        } catch (final PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private static int signaturesFlag() {
        return PackageManager.GET_SIGNATURES;
    }

    @SuppressWarnings("deprecation")
    private static Set<String> certificates(final PackageInfo info) {
        Signature[] signatures = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            final SigningInfo s = info.signingInfo;
            if (s != null) {
                signatures = s.hasMultipleSigners()
                        ? s.getApkContentsSigners() : s.getSigningCertificateHistory();
            }
        } else {
            signatures = info.signatures;
        }
        final Set<String> out = new HashSet<>();
        if (signatures != null) {
            for (final Signature signature : signatures) {
                out.add(sha256(signature.toByteArray()));
            }
        }
        return out;
    }

    /**
     * Hands the download to Android's installer. {@code ask}: Android asks first ("Update this
     * app?"); otherwise it installs right away where it allows that, and NewPipe Sync restarts.
     */
    private static void install(final Context context, final File apk, final int code,
                                final String name, @Nullable final String url,
                                final boolean ask, final boolean manual) throws IOException {
        final PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        for (final PackageInstaller.SessionInfo s : installer.getMySessions()) {
            try {
                installer.abandonSession(s.getSessionId()); // an earlier offer
            } catch (final SecurityException e) {
                Log.w(TAG, "could not drop an earlier offer", e);
            }
        }
        final PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(context.getPackageName());
        params.setSize(apk.length());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            params.setRequireUserAction(ask
                    ? PackageInstaller.SessionParams.USER_ACTION_REQUIRED
                    : PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        }
        final int id = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (InputStream in = new FileInputStream(apk);
                 OutputStream out = session.openWrite("base.apk", 0, apk.length())) {
                copy(in, out);
                session.fsync(out);
            }
            final Intent result = new Intent(context, SelfUpdateReceiver.class)
                    .setAction(ACTION_STATUS)
                    .putExtra(X_CODE, code)
                    .putExtra(X_NAME, name)
                    .putExtra(X_URL, url)
                    .putExtra(X_MANUAL, manual)
                    .putExtra(X_UNASKED, !ask);
            // mutable: the installer adds how it went
            final PendingIntent pending = PendingIntent.getBroadcast(context, id, result,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                            ? PendingIntent.FLAG_MUTABLE : 0));
            Log.i(TAG, (ask ? "offering " : "installing ") + name);
            session.commit(pending.getIntentSender());
        } catch (final IOException | RuntimeException e) {
            installer.abandonSession(id);
            throw e;
        }
    }

    private static void notifyReady(final Context context, final int code, final String name,
                                    final Intent confirm) {
        final PendingIntent open = PendingIntent.getActivity(context, NOTIFICATION_ID, confirm,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        final String text;
        if (mayInstallUnasked(context, code)) {
            text = "Tap to update now, or it updates by itself when you aren't using it.";
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && !context.getPackageManager().canRequestPackageInstalls()) {
            text = "Tap to update. When Android asks, allow NewPipe Sync to install apps: "
                    + "later updates then install by themselves.";
        } else {
            text = "Tap to update.";
        }
        notify(context, "NewPipe Sync " + name + " is ready", text, open, false);
    }

    @SuppressLint("MissingPermission") // checked just below
    private static void notify(final Context context, final String title, final String text,
                               @Nullable final PendingIntent open, final boolean quiet) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        final NotificationCompat.Builder n = new NotificationCompat.Builder(context,
                context.getString(R.string.app_update_notification_channel_id))
                .setSmallIcon(R.drawable.ic_newpipe_update)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setOnlyAlertOnce(true)
                .setSilent(quiet)
                .setAutoCancel(true);
        if (open != null) {
            n.setContentIntent(open);
        }
        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, n.build());
    }

    /** Drops the download and what is known about it. */
    private static void forget(final Context context) {
        deleteDir(new File(context.getCacheDir(), DIR));
        prefs(context).edit()
                .remove(P_CODE)
                .remove(P_NAME)
                .remove(P_URL)
                .remove(P_ASKED_AT)
                .remove(P_NEEDS_TAP)
                .apply();
    }

    private static File apkFile(final Context context, final int code) {
        return new File(new File(context.getCacheDir(), DIR), "NewPipeSync-" + code + ".apk");
    }

    private static SharedPreferences prefs(final Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context);
    }

    private static void toast(final Context context, final String text) {
        ContextCompat.getMainExecutor(context).execute(() ->
                Toast.makeText(context, text, Toast.LENGTH_SHORT).show());
    }

    private static void copy(final InputStream in, final OutputStream out) throws IOException {
        final byte[] buffer = new byte[64 * 1024];
        int n;
        while ((n = in.read(buffer)) > 0) {
            out.write(buffer, 0, n);
        }
    }

    private static void deleteDir(@Nullable final File dir) {
        final File[] files = dir == null ? null : dir.listFiles();
        if (files != null) {
            for (final File f : files) {
                if (!f.delete()) {
                    Log.w(TAG, "could not delete " + f);
                }
            }
        }
        if (dir != null && dir.exists() && !dir.delete()) {
            Log.w(TAG, "could not delete " + dir);
        }
    }

    private static String sha256(final byte[] bytes) {
        try {
            final StringBuilder hex = new StringBuilder();
            for (final byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
