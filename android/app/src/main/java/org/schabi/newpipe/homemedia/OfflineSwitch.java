package org.schabi.newpipe.homemedia;

import android.app.Activity;
import android.app.Application;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.ActivityCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;

import com.google.android.material.snackbar.Snackbar;

import org.schabi.newpipe.MainActivity;
import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.services.home.HomeMediaConfig;
import org.schabi.newpipe.fragments.MainFragment;
import org.schabi.newpipe.fragments.detail.VideoDetailFragment;
import org.schabi.newpipe.player.helper.PlayerHolder;
import org.schabi.newpipe.util.NavigationHelper;
import org.schabi.newpipe.util.ServiceHelper;

/**
 * When the internet goes out at home, NewPipe Sync goes over to Home Media by itself, which only
 * needs the Wi-Fi: the service is Home Media (so the menu and the search are too) and its Movies
 * open. From the main page, or a page that couldn't load, it goes at once; anywhere else (your
 * playlists, a video still playing) it offers to. When the internet is back it offers the
 * service you had, and opens with that one the next time anyway.
 *
 * <p>Everything here runs on the main thread, except {@link #changed} and the look for the
 * server.</p>
 */
public final class OfflineSwitch implements Application.ActivityLifecycleCallbacks {
    private static final String TAG = "OfflineSwitch";
    private static final String K_BEFORE = "service_before_outage";
    /** A Wi-Fi just joined has no internet yet either: wait for Android's check of it. */
    private static final long SETTLE_MS = 2500;
    private static final long AGAIN_MS = 30_000;
    /** Android itself looks less and less often (up to 10 minutes apart) for the internet. */
    private static final long BACK_YET_MS = 60_000;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable LOOK = OfflineSwitch::look;
    private static final Runnable BACK_YET = OfflineSwitch::backYet;

    @Nullable
    private static Application app;
    /** NewPipe's main screen while it is in front. */
    @Nullable
    private static MainActivity front;
    private static boolean done;            // gone over (or offered to) in this outage
    private static boolean looking;
    private static boolean openNext;        // the main screen is being made anew: then open it
    private static boolean offeredBack;
    @Nullable
    private static Fragment failed;         // the page that couldn't load, if it still shows

    private OfflineSwitch() {
    }

    /** At start-up (App.onCreate; not in the crash reporter's process). */
    public static void init(@NonNull final Application application) {
        app = application;
        LanRoute.init(application);
        if (before() >= 0 && !LanRoute.internetOut()) {
            restoreService();                // the outage ended while the app was closed
        }
        application.registerActivityLifecycleCallbacks(new OfflineSwitch());
    }

    /** The networks changed (any thread). */
    static void changed() {
        MAIN.post(() -> {
            if (LanRoute.internetOut()) {
                lookIn(SETTLE_MS);
                MAIN.removeCallbacks(BACK_YET);
                MAIN.postDelayed(BACK_YET, BACK_YET_MS);
            } else {
                MAIN.removeCallbacks(LOOK);
                MAIN.removeCallbacks(BACK_YET);
                done = false;
                offerBack();
            }
        });
    }

    /**
     * A page shows an error (ErrorPanelHelper). {@code network}: NewPipe says "Network error".
     */
    public static void errorShown(@NonNull final Fragment page, @Nullable final Integer serviceId,
                                  final boolean network) {
        if (app == null || !network || serviceId != null && serviceId == homeId()) {
            return;
        }
        failed = page;
        if (LanRoute.internetOut()) {
            if (page.isResumed()) {
                done = false;                // went back to YouTube, and it still doesn't load
                lookIn(300);
            }
        } else {
            LanRoute.suspect();              // changed() follows if it is out
        }
    }

    private static void lookIn(final long ms) {
        MAIN.removeCallbacks(LOOK);
        MAIN.postDelayed(LOOK, ms);
    }

    /** While the app is in front during an outage: have Android check the Wi-Fi every minute. */
    private static void backYet() {
        MAIN.removeCallbacks(BACK_YET);
        if (front != null && LanRoute.internetOut()) {
            LanRoute.suspect();
            MAIN.postDelayed(BACK_YET, BACK_YET_MS);
        }
    }

    private static int homeId() {
        return ServiceList.HomeMedia.getServiceId();
    }

    /** The internet is out: is the server there? Then go over to it. */
    private static void look() {
        if (done || looking || front == null || !LanRoute.internetOut()
                || !HomeMediaConfig.isSignedIn()) {
            return;
        }
        looking = true;
        new Thread(() -> {
            boolean there = false;
            try {
                HomeMediaConfig.address();
                there = true;
            } catch (final ExtractionException | RuntimeException e) {
                Log.i(TAG, "the internet is out, and so is the server: " + e.getMessage());
            }
            final boolean found = there;
            MAIN.post(() -> {
                looking = false;
                if (!found) {
                    lookIn(AGAIN_MS);        // it may still be starting (the power was out too)
                } else if (!done && front != null && LanRoute.internetOut()) {
                    done = true;
                    goOver(front);
                }
            });
        }, "home-media-outage").start();
    }

    private static void goOver(final MainActivity activity) {
        final Fragment page = activity.getSupportFragmentManager()
                .findFragmentById(R.id.fragment_holder);
        final boolean stuck = failed != null && failed.isResumed();
        final boolean videoStuck = stuck && failed instanceof VideoDetailFragment;
        failed = null;
        if (!stuck && before() < 0 && ServiceHelper.getSelectedServiceId(activity) == homeId()) {
            return;                          // you were in Home Media already
        }
        final boolean watching = PlayerHolder.getInstance().isPlayerOpen() && !videoStuck;
        if ((page instanceof MainFragment || stuck) && !watching) {
            Log.i(TAG, "the internet is out: going over to Home Media");
            switchTo(activity);
        } else {
            say(activity, "The internet is out. Home Media still plays, over your Wi-Fi.",
                    "Open", () -> switchTo(activity));
        }
    }

    private static void switchTo(final MainActivity activity) {
        final int now = ServiceHelper.getSelectedServiceId(activity);
        if (now == homeId()) {
            openHomeMedia(activity);
            return;
        }
        HomeMedia.prefs(activity).edit().putInt(K_BEFORE, now).apply();
        offeredBack = false;
        ServiceHelper.setSelectedServiceId(activity, homeId());
        openNext = true;                     // as NewPipe does when you pick another service
        ActivityCompat.recreate(activity);
    }

    private static void openHomeMedia(final MainActivity activity) {
        final FragmentManager fm = activity.getSupportFragmentManager();
        if (fm.isStateSaved()) {
            return;
        }
        try {
            if (!PlayerHolder.getInstance().isPlaying()) {     // a video page that didn't load
                activity.sendBroadcast(new Intent(VideoDetailFragment.ACTION_HIDE_MAIN_PLAYER)
                        .setPackage(activity.getPackageName()));
            }
            NavigationHelper.openKioskFragment(fm, homeId(),
                    ServiceList.HomeMedia.getKioskList().getDefaultKioskId());
            say(activity, "The internet is out. This is Home Media, over your Wi-Fi.", null, null);
        } catch (final ExtractionException | RuntimeException e) {
            Log.w(TAG, "couldn't open Home Media", e);
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The internet is back
    //////////////////////////////////////////////////////////////////////////*/

    /** The service chosen before this went over to Home Media, or -1. */
    private static int before() {
        return app == null ? -1 : HomeMedia.prefs(app).getInt(K_BEFORE, -1);
    }

    /** Whether it was changed: not when you picked another service yourself meanwhile. */
    private static boolean restoreService() {
        final int was = before();
        HomeMedia.prefs(app).edit().remove(K_BEFORE).apply();
        if (was < 0 || ServiceHelper.getSelectedServiceId(app) != homeId()) {
            return false;
        }
        ServiceHelper.setSelectedServiceId(app, was);
        return true;
    }

    private static void offerBack() {
        final MainActivity activity = front;
        final int was = before();
        if (activity == null || was < 0 || offeredBack || !LanRoute.hasInternetNow()) {
            return;
        }
        if (ServiceHelper.getSelectedServiceId(activity) != homeId()) {
            restoreService();                // you picked another service yourself: forget it
            return;
        }
        offeredBack = true;
        say(activity, "The internet is back.", ServiceHelper.getNameOfServiceById(was), () -> {
            if (restoreService()) {
                NavigationHelper.gotoMainFragment(activity.getSupportFragmentManager());
                ActivityCompat.recreate(activity);
            }
        });
    }

    private static void say(final MainActivity activity, final String text,
                            @Nullable final String button, @Nullable final Runnable action) {
        final View root = activity.findViewById(R.id.fragment_holder);
        if (root == null) {
            return;
        }
        final Snackbar bar = Snackbar.make(root, text, button == null ? 8000 : 12_000);
        if (button != null) {
            bar.setAction(button, v -> action.run());
            bar.setActionTextColor(Color.YELLOW);    // as NewPipe's own; the theme's is dark on dark
        }
        bar.show();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // NewPipe's main screen coming and going
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public void onActivityResumed(@NonNull final Activity activity) {
        if (!(activity instanceof MainActivity)) {
            return;
        }
        front = (MainActivity) activity;
        MAIN.post(BACK_YET);
        if (openNext) {
            openNext = false;
            MAIN.post(() -> {
                if (front != null) {
                    openHomeMedia(front);
                }
            });
        } else if (LanRoute.internetOut()) {
            lookIn(SETTLE_MS);
        } else {
            MAIN.post(OfflineSwitch::offerBack);
        }
    }

    @Override
    public void onActivityPaused(@NonNull final Activity activity) {
        if (activity == front) {
            front = null;
        }
    }

    @Override
    public void onActivityCreated(@NonNull final Activity activity, @Nullable final Bundle b) {
    }

    @Override
    public void onActivityStarted(@NonNull final Activity activity) {
    }

    @Override
    public void onActivityStopped(@NonNull final Activity activity) {
    }

    @Override
    public void onActivitySaveInstanceState(@NonNull final Activity activity,
                                            @NonNull final Bundle b) {
    }

    @Override
    public void onActivityDestroyed(@NonNull final Activity activity) {
    }
}
