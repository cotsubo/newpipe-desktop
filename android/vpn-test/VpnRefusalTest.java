package org.schabi.newpipe.vpn;

import android.content.Context;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.Network;
import android.net.RouteInfo;
import android.os.Handler;
import android.view.View;
import android.widget.Button;

import androidx.fragment.app.Fragment;

import com.google.android.material.bottomsheet.BottomSheetBehavior;

import org.schabi.newpipe.R;
import org.schabi.newpipe.error.ErrorInfo;
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** When a page that YouTube refused loads again by itself, and when not (run.sh). */
public final class VpnRefusalTest {
    /** NewPipe's own words for a refusal, and for no internet. */
    private static final int NEWPIPES = 50;
    private static final int NETWORK_ERROR = 51;
    private static final long LOAD_MS = 900;

    /** Whom YouTube refuses: whoever comes from a VPN, or everybody. */
    private static final Function<Network, Answer> NO_VPN =
            n -> n.can.vpn ? Answer.REFUSED : Answer.VIDEO;
    private static final Function<Network, Answer> NEVER = n -> Answer.REFUSED;

    private static int checks;
    private static int failed;

    private enum Answer { REFUSED, NOTHING, VIDEO }

    /** A video's page as NewPipe has it: BaseStateFragment, with ErrorPanelHelper's calls. */
    private static final class Page extends Fragment {
        final Button action = new Button();
        final View retry = new View();
        /** What YouTube answers over a connection. */
        Function<Network, Answer> youTube;
        ErrorInfo error;
        boolean playing;
        /** Behind another page's error, as the comments are below a video that was refused. */
        boolean behind;
        long takes = LOAD_MS;
        int loads;
        private int current;

        Page(final Function<Network, Answer> youTube) {
            this.youTube = youTube;
            id = R.id.fragment_player_holder;
            retry.listener = v -> new Handler(null).postDelayed(this::load, 300);
        }

        void load() {
            final int mine = ++current;
            final Network over = ConnectivityManager.active;
            loads++;
            playing = false;
            error = null;
            retry.shown = false;
            VpnRefusal.loading(this);
            new Handler(null).postDelayed(() -> {
                if (mine != current) {
                    return;
                }
                switch (over == null ? Answer.NOTHING : youTube.apply(over)) {
                    case VIDEO -> {
                        playing = true;
                        VpnRefusal.loading(this);
                    }
                    case NOTHING -> show(new ErrorInfo("java.net.SocketException", NETWORK_ERROR));
                    default -> {
                        final int words = VpnRefusal.words();
                        show(new ErrorInfo(SignInConfirmNotBotException.class.getName() + ": …",
                                words == 0 ? NEWPIPES : words));
                    }
                }
            }, takes);
        }

        void show(final ErrorInfo what) {
            error = what;
            retry.shown = !behind;
            VpnRefusal.shown(this, what, action, retry);
        }

        String says() {
            return playing ? "plays" : error == null ? "loading"
                    : error.getMessage(new Context()).toString();
        }

        void away() {
            resumed = false;
        }

        void back() {
            resumed = true;
            if (error != null) {
                show(error);
            }
        }

        BottomSheetBehavior<View> sheet() {
            return BottomSheetBehavior.from(activity.holder);
        }
    }

    private static Network network(final String name, final boolean checked) {
        final Network n = new Network(name);
        n.can.checked = checked;
        n.link.routes.add(new RouteInfo(true));
        n.link.addresses.add(new LinkAddress("192.0.2.7"));
        return n;
    }

    private static Network vpn(final String name, final boolean checked, final String address,
                               final boolean everything) {
        final Network n = new Network(name);
        n.can.vpn = true;
        n.can.checked = checked;
        n.link.routes.add(new RouteInfo(everything));
        n.link.addresses.add(new LinkAddress(address));
        return n;
    }

    /** The phone's connection is this one from now on. */
    private static void connect(final Network to) {
        ConnectivityManager.active = to;
        for (final ConnectivityManager.NetworkCallback by
                : List.copyOf(ConnectivityManager.WATCHING)) {
            if (to != null) {
                by.onAvailable(to);
                by.onCapabilitiesChanged(to, to.can);
            }
        }
    }

    private static void checkedNow(final Network n) {
        n.can.checked = true;
        for (final ConnectivityManager.NetworkCallback by
                : List.copyOf(ConnectivityManager.WATCHING)) {
            by.onCapabilitiesChanged(n, n.can);
        }
    }

    private static void check(final String what, final Object is, final Object should) {
        checks++;
        if (!is.equals(should)) {
            failed++;
            System.out.println("FAILED: " + what + ": " + is + ", not " + should);
        }
    }

    private static String text(final int id) {
        return "text " + id;
    }

    /**
     * Two pages with a refusal: the one in front counts, over the connection it was loaded over.
     */
    private static void twoPages() {
        connect(vpn("18", true, "198.18.0.2", true));
        final Page first = new Page(NO_VPN);
        first.id = 1;
        first.load();
        Handler.pass(5000);
        first.away();
        final Page second = new Page(NO_VPN);
        second.id = 2;
        second.load();
        Handler.pass(5000);
        second.away();
        connect(network("19", true));
        first.back();
        Handler.pass(5000);
        check("the first of two pages: it plays", first.says(), "plays");
        second.back();
        Handler.pass(5000);
        check("the second of two pages: it plays", second.says(), "plays");
        check("two pages: each loaded once more", first.loads + second.loads, 4);
    }

    /**
     * Some addresses are refused everything: a video, and a moment later its comments, which load
     * by themselves. They are behind the video's page, and that is the one to load again.
     */
    private static void comments() {
        connect(network("20", true));
        final Page video = new Page(NEVER);
        video.load();
        final Page comments = new Page(NEVER);
        comments.id = 4;
        comments.behind = true;
        comments.takes = 2 * LOAD_MS;
        comments.load();
        Handler.pass(5000);
        connect(vpn("21", true, "198.18.0.2", true));
        Handler.pass(60_000);
        check("refused with its comments, a VPN turned on: its words", video.says(),
                text(R.string.vpn_refused));
        check("refused with its comments: once more", video.loads, 2);
        check("the comments behind it: let be", comments.loads, 1);
        // the video plays elsewhere, and its comments are in view: they are the ones to load again
        video.youTube = n -> Answer.VIDEO;
        connect(network("22", true));
        Handler.pass(5000);
        check("refused with its comments, then not: it plays", video.says(), "plays");
        comments.behind = false;
        comments.show(comments.error);
        Handler.pass(5000);
        check("the comments in view: loaded again", comments.loads, 2);
        check("the comments in view: the video is let be", video.loads, 3);
    }

    /** Another page's own trouble is none of this. */
    private static void anothersTrouble() {
        connect(vpn("23", true, "198.18.0.2", true));
        final Page other = new Page(n -> Answer.NOTHING);
        other.id = 3;
        other.load();
        Handler.pass(5000);
        connect(network("24", true));
        Handler.pass(60_000);
        check("another page's error: let be", other.loads, 1);
    }

    public static void main(final String[] args) {
        // the way it mostly goes: refused over a VPN, which is then turned off
        connect(vpn("1", true, "198.18.0.2", true));
        Page p = new Page(NO_VPN);
        p.load();
        Handler.pass(5000);
        check("a VPN: its words", p.says(), text(R.string.vpn_refused));
        check("a VPN: the button", p.action.text, R.string.vpn_open_settings);
        p.action.performClick();
        check("a VPN: what the button opens", Context.opened.what, "vpn settings");
        Handler.pass(600_000);
        check("nothing changes: loaded once", p.loads, 1);
        connect(network("2", true));
        Handler.pass(5000);
        check("the VPN is off: it plays", p.says(), "plays");
        check("the VPN is off: loaded once more", p.loads, 2);
        Handler.pass(600_000);
        connect(vpn("3", true, "198.18.0.2", true));
        Handler.pass(60_000);
        check("a page that plays is let be", p.loads, 2);

        // left out in the VPN's app, in front of which it was meanwhile
        connect(vpn("4", true, "198.18.0.2", true));
        p = new Page(NO_VPN);
        p.load();
        Handler.pass(5000);
        p.away();
        connect(network("5", true));
        Handler.pass(60_000);
        check("not in front: nothing is loaded", p.loads, 1);
        p.back();
        Handler.pass(5000);
        check("back in front: it plays", p.says(), "plays");
        check("back in front: loaded once more", p.loads, 2);
        // …and back with nothing changed
        connect(vpn("6", true, "198.18.0.2", true));
        p = new Page(NO_VPN);
        p.load();
        Handler.pass(5000);
        for (int i = 0; i < 5; i++) {
            p.away();
            Handler.pass(3000);
            p.back();
            Handler.pass(3000);
        }
        check("back without a change: loaded once", p.loads, 1);

        // refused without a VPN too: once for each connection, and never on and on
        connect(network("7", true));
        p = new Page(NEVER);
        p.load();
        Handler.pass(5000);
        check("no VPN: NewPipe's words", p.says(), text(NEWPIPES));
        connect(vpn("8", true, "198.18.0.2", true));
        Handler.pass(600_000);
        check("a VPN turned on: its words", p.says(), text(R.string.vpn_refused));
        check("a VPN turned on: once more", p.loads, 2);
        connect(network("9", true));
        Handler.pass(600_000);
        check("turned off: once more", p.loads, 3);

        // Android never finds the internet on some connections (their checks are blocked)
        connect(vpn("10", false, "198.18.0.2", true));
        p = new Page(NEVER);
        p.load();
        for (int i = 0; i < 100; i++) {
            Handler.pass(6000);
            connect(ConnectivityManager.active);
        }
        check("never checked: loaded once", p.loads, 1);
        connect(network("11", false));
        for (int i = 0; i < 100; i++) {
            Handler.pass(6000);
            connect(ConnectivityManager.active);
        }
        check("another one, never checked: once more", p.loads, 2);

        // a VPN that isn't through yet: no answer over it, until Android has checked it
        connect(network("12", true));
        p = new Page(n -> n.can.checked ? Answer.REFUSED : Answer.NOTHING);
        p.load();
        Handler.pass(5000);
        final Network slow = vpn("13", false, "198.18.0.2", true);
        connect(slow);
        Handler.pass(20_000);
        check("not through yet: no internet", p.says(), text(NETWORK_ERROR));
        check("not through yet: tried once", p.loads, 2);
        checkedNow(slow);
        Handler.pass(20_000);
        check("through: its words", p.says(), text(R.string.vpn_refused));
        check("through: tried again", p.loads, 3);

        // the VPN goes off while the page loads: the refusal was the VPN's
        connect(vpn("14", true, "198.18.0.2", true));
        p = new Page(NO_VPN);
        p.load();
        Handler.pass(LOAD_MS / 2);
        connect(network("15", true));
        Handler.pass(10_000);
        check("off while it loads: it plays", p.says(), "plays");
        check("off while it loads: loaded once more", p.loads, 2);

        // folded away at the bottom, closed, and opened again
        for (final int put : new int[] {BottomSheetBehavior.STATE_COLLAPSED,
                BottomSheetBehavior.STATE_HIDDEN}) {
            connect(vpn("16", true, "198.18.0.2", true));
            p = new Page(NO_VPN);
            p.load();
            Handler.pass(5000);
            p.sheet().setState(put);
            connect(network("17", true));
            Handler.pass(600_000);
            check("put away (" + put + "): nothing is loaded", p.loads, 1);
            p.sheet().setState(BottomSheetBehavior.STATE_EXPANDED);
            Handler.pass(5000);
            check("opened again (" + put + "): it plays", p.says(), "plays");
            check("opened again (" + put + "): loaded once more", p.loads, 2);
        }

        twoPages();
        comments();
        anothersTrouble();

        // whose address it is
        PackageManager.proton = true;
        connect(vpn("25", true, "10.0.0.2", true));
        check("Proton VPN", VpnRefusal.words(), R.string.vpn_refused_proton);
        p = new Page(NO_VPN);
        p.load();
        Handler.pass(5000);
        check("Proton VPN: the button", p.action.text, R.string.vpn_open_proton);
        p.action.performClick();
        check("Proton VPN: what the button opens", Context.opened.what, "ch.protonvpn.android");
        connect(vpn("26", true, "100.101.102.103", true));
        check("Tailscale's exit node, with Proton VPN on the phone", VpnRefusal.words(),
                R.string.vpn_refused);
        connect(vpn("27", true, "100.101.102.103", false));
        check("Tailscale without an exit node: no VPN in the way", VpnRefusal.words(), 0);
        connect(network("28", true));
        check("no VPN", VpnRefusal.words(), 0);
        ConnectivityManager.active = null;
        check("no connection", VpnRefusal.words(), 0);

        // a page that is gone is forgotten, and nothing listens any longer
        connect(vpn("29", true, "198.18.0.2", true));
        final List<Page> gone = new ArrayList<>(List.of(new Page(NEVER)));
        gone.get(0).load();
        Handler.pass(5000);
        gone.clear();
        p = null;
        for (int i = 0; i < 50 && !ConnectivityManager.WATCHING.isEmpty(); i++) {
            System.gc();
            connect(network("30", true));
            Handler.pass(5000);
        }
        check("a page that is gone: nothing listens", ConnectivityManager.WATCHING.size(), 0);

        System.out.println("A refused page: " + (checks - failed) + " of " + checks
                + " checks passed");
        System.exit(failed == 0 ? 0 : 1);
    }
}
