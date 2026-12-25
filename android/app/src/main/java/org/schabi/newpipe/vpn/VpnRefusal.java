package org.schabi.newpipe.vpn;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.widget.Button;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.fragment.app.Fragment;

import com.google.android.material.bottomsheet.BottomSheetBehavior;

import org.schabi.newpipe.App;
import org.schabi.newpipe.R;
import org.schabi.newpipe.error.ErrorInfo;
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException;

import java.lang.ref.WeakReference;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * YouTube turns away the addresses that many people share, as a VPN's are: "Sign in to confirm
 * you're not a bot". On a computer NewPipe Desktop then goes around the VPN, but Android keeps an
 * app in a VPN unless the VPN's own app lets it out, and Proton VPN lets out only the apps you
 * exclude there yourself. So the page that YouTube refused says that it is the VPN's address and
 * how to leave NewPipe Sync out of the VPN, once and for good; it has a button to the VPN's app;
 * and it loads again by itself when the phone's connection has changed. (Not while it is folded
 * away at the bottom, or closed: what was put away mustn't start to play by itself.)
 *
 * <p>Everything but {@link #words} runs on the main thread.</p>
 */
public final class VpnRefusal {
    private static final String TAG = "VpnRefusal";
    private static final String PROTON = "ch.protonvpn.android";
    private static final String UNCHECKED = "?";
    /** An address of YouTube's: a VPN that carries this one carries the others. */
    private static final byte[] YOUTUBE = {(byte) 142, (byte) 250, 64, 78};
    /** A VPN that is turned off or on goes through a few states: let them pass. */
    private static final long SETTLE_MS = 1500;
    /** So long after a refusal a "Network error" on that page is still about the VPN. */
    private static final long FOLLOW_MS = 10 * 60_000;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable LOOK = VpnRefusal::look;
    private static final BottomSheetBehavior.BottomSheetCallback UNFOLDED =
            new BottomSheetBehavior.BottomSheetCallback() {
                @Override
                public void onStateChanged(@NonNull final View sheet, final int state) {
                    if (state == BottomSheetBehavior.STATE_EXPANDED) {
                        lookSoon(true);
                    }
                }

                @Override
                public void onSlide(@NonNull final View sheet, final float offset) {
                }
            };

    /** The connection that each page's last load began over. */
    private static final Map<Fragment, String> BEGAN = new WeakHashMap<>();
    /**
     * The pages that YouTube refused, each by itself: some addresses are refused everything, and a
     * video's comments, which load by themselves behind its page, a moment after the video.
     */
    private static final Map<Fragment, Refused> REFUSED = new WeakHashMap<>();
    private static boolean soon;            // a look is on its way
    @Nullable
    private static ConnectivityManager.NetworkCallback watch;

    private VpnRefusal() {
    }

    /** What is known of a refused page. (Not the page itself: it would never be forgotten.) */
    private static final class Refused {
        private WeakReference<View> retry = new WeakReference<>(null);
        private ErrorInfo error;            // its last refusal
        private long at;
        @Nullable
        private String triedOn;             // the connection that it was last loaded over
    }

    /** What to say of a refusal now (ErrorInfo), or 0: it isn't a VPN's address. */
    @StringRes
    public static int words() {
        final LinkProperties vpn = vpn();
        return vpn == null ? 0 : isProton(vpn) ? R.string.vpn_refused_proton
                : R.string.vpn_refused;
    }

    /** A page takes its error away (ErrorPanelHelper): it begins to load, or it has loaded. */
    public static void loading(@NonNull final Fragment by) {
        BEGAN.put(by, connection(true));
    }

    /**
     * A page shows an error (ErrorPanelHelper), also again each time it comes to the front.
     *
     * @param action the panel's button for what can be done about it
     * @param again  its Retry button
     */
    public static void shown(@NonNull final Fragment on, @NonNull final ErrorInfo error,
                             @NonNull final Button action, @NonNull final View again) {
        final Context context = action.getContext();
        final String said = error.getMessage(context).toString();
        final boolean proton = said.equals(context.getString(R.string.vpn_refused_proton));
        final boolean vpn = proton || said.equals(context.getString(R.string.vpn_refused));
        if (vpn) {
            action.setVisibility(View.VISIBLE);
            action.setText(proton ? R.string.vpn_open_proton : R.string.vpn_open_settings);
            action.setOnClickListener(v -> openVpn(context, proton));
        }
        Refused page = REFUSED.get(on);
        if (vpn || isRefusal(error)) {
            if (page == null) {
                page = new Refused();
                REFUSED.put(on, page);
            }
            if (error != page.error) {      // (not the same one, on coming back to the page)
                page.error = error;
                page.at = SystemClock.elapsedRealtime();
                // (the VPN may have gone on or off while it was loading)
                page.triedOn = BEGAN.containsKey(on) ? BEGAN.get(on) : connection(true);
            }
        } else if (page == null || SystemClock.elapsedRealtime() - page.at > FOLLOW_MS) {
            return;
        }
        page.retry = new WeakReference<>(again);
        final BottomSheetBehavior<View> sheet = sheet(on);
        if (sheet != null) {
            sheet.addBottomSheetCallback(UNFOLDED);         // (it takes the same one only once)
        }
        watch();
        lookSoon(true);
    }

    private static boolean isRefusal(final ErrorInfo error) {
        for (final String trace : error.getStackTraces()) {
            if (trace.contains(SignInConfirmNotBotException.class.getName())) {
                return true;
            }
        }
        return false;
    }

    /** From any thread. {@code anew}: something changed just now, so wait again. */
    private static void lookSoon(final boolean anew) {
        MAIN.post(() -> {
            if (anew || !soon) {
                soon = true;
                MAIN.removeCallbacks(LOOK);
                MAIN.postDelayed(LOOK, SETTLE_MS);
            }
        });
    }

    /** Another connection than a page that is open was last loaded over: load it again. */
    private static void look() {
        soon = false;
        final String now = connection(false);
        boolean any = false;
        for (final Fragment on : new ArrayList<>(REFUSED.keySet())) {
            final Refused page = REFUSED.get(on);
            final View again = page == null ? null : page.retry.get();
            if (again == null) {
                continue;
            }
            any = true;
            final BottomSheetBehavior<View> sheet = sheet(on);
            final boolean open = on.isResumed() && again.isShown()
                    && (sheet == null || sheet.getState() == BottomSheetBehavior.STATE_EXPANDED);
            // (refused over a connection that Android calls unchecked: it is the same one, and
            // some never get checked, so trying it again would go on for ever)
            if (open && now != null && !now.equals(page.triedOn)
                    && !now.equals(page.triedOn + UNCHECKED)) {
                Log.i(TAG, "loading again: " + now + ", not " + page.triedOn);
                page.triedOn = now;
                again.performClick();
            }
        }
        if (!any) {
            stopWatching();
        }
    }

    /** A video's page can be folded away at the bottom, and closed there; null: another page. */
    @Nullable
    private static BottomSheetBehavior<View> sheet(final Fragment on) {
        final Activity activity = on.getActivity();
        return activity == null || on.getId() != R.id.fragment_player_holder ? null
                : BottomSheetBehavior.from(activity.findViewById(R.id.fragment_player_holder));
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The phone's connection
    //////////////////////////////////////////////////////////////////////////*/

    @Nullable
    private static ConnectivityManager connectivity() {
        return (ConnectivityManager) App.getInstance()
                .getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    /**
     * What this app's connections go over now, or null: nothing. One that Android hasn't found the
     * internet on is marked as unchecked, unless it {@code works} for sure.
     */
    @Nullable
    private static String connection(final boolean works) {
        final ConnectivityManager cm = connectivity();
        final Network now = cm == null ? null : cm.getActiveNetwork();
        final NetworkCapabilities can = now == null ? null : cm.getNetworkCapabilities(now);
        return can == null ? null : now + (vpn() == null ? "" : " (a VPN)") + (works
                || can.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                ? "" : UNCHECKED);
    }

    /**
     * The VPN that this app's connections to YouTube go through, or null. One that only carries
     * some addresses of its own, as Tailscale does without an exit node, isn't in the way.
     */
    @Nullable
    private static LinkProperties vpn() {
        final ConnectivityManager cm = connectivity();
        final Network now = cm == null ? null : cm.getActiveNetwork();
        final NetworkCapabilities can = now == null ? null : cm.getNetworkCapabilities(now);
        final LinkProperties link = can == null
                || !can.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ? null
                : cm.getLinkProperties(now);
        if (link != null) {
            try {
                final InetAddress youTube = InetAddress.getByAddress(YOUTUBE);
                for (final RouteInfo route : link.getRoutes()) {
                    if (route.matches(youTube)) {
                        return link;
                    }
                }
            } catch (final UnknownHostException e) {
                throw new IllegalStateException(e);      // (it has four bytes)
            }
        }
        return null;
    }

    /** Whether the VPN is Proton's: its app is here, and the address isn't Tailscale's. */
    private static boolean isProton(final LinkProperties vpn) {
        for (final LinkAddress own : vpn.getLinkAddresses()) {
            final byte[] a = own.getAddress().getAddress();
            if (a.length == 4 && a[0] == 100 && (a[1] & 0xc0) == 64) {
                return false;
            }
        }
        return protonApp() != null;
    }

    @Nullable
    private static Intent protonApp() {
        return App.getInstance().getPackageManager().getLaunchIntentForPackage(PROTON);
    }

    private static void openVpn(final Context context, final boolean proton) {
        final Intent app = proton ? protonApp() : null;
        try {
            context.startActivity(app != null ? app : new Intent(Settings.ACTION_VPN_SETTINGS));
        } catch (final ActivityNotFoundException e) {
            context.startActivity(new Intent(Settings.ACTION_WIRELESS_SETTINGS));
        }
    }

    private static void watch() {
        final ConnectivityManager cm = connectivity();
        if (watch != null || cm == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return;
        }
        watch = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(@NonNull final Network network) {
                lookSoon(true);
            }

            @Override
            public void onCapabilitiesChanged(@NonNull final Network network,
                                              @NonNull final NetworkCapabilities can) {
                lookSoon(false);            // (these come often: the signal's strength is one)
            }
        };
        cm.registerDefaultNetworkCallback(watch);
    }

    private static void stopWatching() {
        final ConnectivityManager cm = connectivity();
        if (watch != null && cm != null) {
            cm.unregisterNetworkCallback(watch);
        }
        watch = null;
        REFUSED.clear();
    }
}
