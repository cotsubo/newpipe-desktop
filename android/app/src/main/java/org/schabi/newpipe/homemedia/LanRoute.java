package org.schabi.newpipe.homemedia;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.schabi.newpipe.extractor.services.home.HomeMediaConfig;
import org.schabi.newpipe.extractor.services.home.HomeNetwork;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.net.SocketFactory;

/**
 * The phone's way onto the home network ({@link HomeNetwork}). When the internet goes out, the
 * Wi-Fi stays connected but Android moves every app to mobile data, from where the family's
 * server can't be reached. So connections to an address on the Wi-Fi are tied to the Wi-Fi here,
 * whatever Android uses for the rest; YouTube then still works over mobile data.
 *
 * <p>Android refuses that to an app inside a VPN that doesn't allow it (Tailscale is one). Then
 * they go as Android sends them, which is right unless mobile data has taken over; for that case
 * {@link #obstacle} says what to do.</p>
 */
public final class LanRoute implements HomeNetwork.Access {
    private static final String TAG = "LanRoute";
    private static final LanRoute ME = new LanRoute();
    private static final long REPORT_EVERY_MS = 20_000;

    private Context app;
    @Nullable
    private ConnectivityManager cm;
    /** The Wi-Fi (or cable) this phone is on, whether or not it has internet. */
    @Nullable
    private volatile Network wifi;
    private volatile List<LinkAddress> wifiAddresses = List.of();
    /** The networks Android has checked to have internet (not counting VPNs). */
    private final Set<Network> withInternet = ConcurrentHashMap.newKeySet();
    @Nullable
    private volatile Boolean mayBind;
    private volatile boolean watching;
    private volatile long reportedAt;

    private LanRoute() {
    }

    /** Once, before anything asks for the server. */
    static synchronized void init(final Context context) {
        if (ME.app != null) {
            return;
        }
        ME.app = context.getApplicationContext();
        ME.cm = (ConnectivityManager) ME.app.getSystemService(Context.CONNECTIVITY_SERVICE);
        HomeMediaConfig.setFoundLan(HomeMedia.prefs(ME.app).getString(HomeMedia.K_FOUND_LAN, ""));
        HomeNetwork.setAccess(ME);
        try {
            ME.watch();
            ME.watching = ME.cm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N;
        } catch (final RuntimeException e) {
            Log.w(TAG, "can't watch the networks", e);
        }
    }

    @SuppressWarnings("deprecation") // getAllNetworks: what is there now, before the first callback
    private void watch() {
        if (cm == null) {
            return;
        }
        for (final Network n : cm.getAllNetworks()) {
            final NetworkCapabilities c = cm.getNetworkCapabilities(n);
            if (c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) {
                if (isLocal(c)) {
                    wifi = n;
                    addressesOf(cm.getLinkProperties(n));
                }
                if (hasInternet(c)) {
                    withInternet.add(n);
                }
            }
        }
        // (both ask for NOT_VPN, as every request does by default)
        cm.registerNetworkCallback(new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET).build(),
                new ConnectivityManager.NetworkCallback() {
                    @Override
                    public void onAvailable(@NonNull final Network network) {
                        if (!network.equals(wifi)) {
                            wifi = network;
                            moved();
                        }
                    }

                    @Override
                    public void onLinkPropertiesChanged(@NonNull final Network network,
                                                        @NonNull final LinkProperties link) {
                        if (network.equals(wifi) && addressesOf(link)) {
                            moved();
                        }
                    }

                    @Override
                    public void onLost(@NonNull final Network network) {
                        if (network.equals(wifi)) {
                            wifi = null;
                            wifiAddresses = List.of();
                            moved();
                        }
                    }
                });
        cm.registerNetworkCallback(new NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),
                new ConnectivityManager.NetworkCallback() {
                    @Override
                    public void onAvailable(@NonNull final Network network) {
                        FilmPlay.settles();     // (behind a VPN nothing else tells of mobile data)
                    }

                    @Override
                    public void onCapabilitiesChanged(@NonNull final Network network,
                                                      @NonNull final NetworkCapabilities c) {
                        if (hasInternet(c) ? withInternet.add(network)
                                : withInternet.remove(network)) {
                            OfflineSwitch.changed();
                        }
                    }

                    @Override
                    public void onLost(@NonNull final Network network) {
                        withInternet.remove(network);
                        OfflineSwitch.changed();
                    }
                });
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            // Android went over to another network, or a VPN was turned on or off
            cm.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(@NonNull final Network network) {
                    moved();
                }

                @Override
                public void onLost(@NonNull final Network network) {
                    moved();
                }
            });
        }
    }

    private void moved() {
        mayBind = null;
        HomeMediaConfig.networkChanged();
        FilmPlay.moved();
        OfflineSwitch.changed();
    }

    /** Whether this phone is on a network. (A VPN isn't one: it may have none below it.) */
    @SuppressWarnings("deprecation") // getAllNetworks: what is there at this moment
    static boolean isOnline() {
        if (ME.cm == null) {
            return true;
        }
        try {
            for (final Network n : ME.cm.getAllNetworks()) {
                final NetworkCapabilities c = ME.cm.getNetworkCapabilities(n);
                if (c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                        && (isLocal(c)
                        || c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))) {
                    return true;
                }
            }
            return false;
        } catch (final RuntimeException e) {
            return true;
        }
    }

    private static boolean isLocal(final NetworkCapabilities c) {
        return c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
    }

    private static boolean hasInternet(final NetworkCapabilities c) {
        return c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }

    /** Whether they are different from before. */
    private boolean addressesOf(@Nullable final LinkProperties link) {
        final List<LinkAddress> list = new ArrayList<>();
        if (link != null) {
            for (final LinkAddress a : link.getLinkAddresses()) {
                if (a.getAddress() instanceof Inet4Address) {
                    list.add(a);
                }
            }
        }
        final boolean changed = !list.equals(wifiAddresses);
        wifiAddresses = list;
        return changed;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Is the internet out?
    //////////////////////////////////////////////////////////////////////////*/

    /** On a home network, but nothing this phone is on has internet. */
    public static boolean internetOut() {
        return ME.wifi != null && ME.withInternet.isEmpty();
    }

    /** Whether a network this phone is on has internet (Android has checked). */
    static boolean hasInternetNow() {
        return !ME.withInternet.isEmpty();
    }

    /**
     * Something from the internet couldn't be loaded: have Android check the Wi-Fi again now. By
     * itself it can take minutes to notice that the line behind the router is down.
     */
    static void suspect() {
        final Network n = ME.wifi;
        final long now = System.currentTimeMillis();
        if (n == null || ME.cm == null || now - ME.reportedAt < REPORT_EVERY_MS) {
            return;
        }
        ME.reportedAt = now;
        ME.cm.reportNetworkConnectivity(n, !ME.withInternet.contains(n));
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Connections to the home network
    //////////////////////////////////////////////////////////////////////////*/

    /** The Wi-Fi, when connections to it have to be tied to it (Android uses another), or null. */
    @Nullable
    private Network toBind() {
        final Network n = wifi;
        return n == null || cm == null || n.equals(cm.getActiveNetwork()) || !mayBind(n) ? null : n;
    }

    private boolean mayBind(final Network n) {
        final Boolean known = mayBind;
        if (known != null) {
            return known;
        }
        boolean may;
        try (DatagramSocket trial = new DatagramSocket()) {
            n.bindSocket(trial);
            may = true;
        } catch (final IOException e) {
            Log.i(TAG, "a VPN keeps this app off the Wi-Fi: " + e.getMessage());
            may = false;
        }
        mayBind = may;
        return may;
    }

    /** Whether an address is one of the Wi-Fi's own (the router's, the laptop's). */
    private boolean onWifi(@Nullable final InetAddress address) {
        if (!(address instanceof Inet4Address)) {
            return false;
        }
        final byte[] to = address.getAddress();
        for (final LinkAddress own : wifiAddresses) {
            if (sameNetwork(own.getAddress().getAddress(), to, own.getPrefixLength())) {
                return true;
            }
        }
        return false;
    }

    static boolean sameNetwork(final byte[] a, final byte[] b, final int prefixLength) {
        for (int bit = 0; bit < prefixLength; bit++) {
            final int mask = 0x80 >> (bit % 8);
            if ((a[bit / 8] & mask) != (b[bit / 8] & mask)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean onLocalNetwork() {
        return wifi != null;
    }

    @Override
    public List<InetAddress> ownAddresses() {
        final List<InetAddress> own = new ArrayList<>();
        for (final LinkAddress a : wifiAddresses) {
            if (a.getAddress().isSiteLocalAddress() && a.getPrefixLength() >= 16
                    && a.getPrefixLength() <= 30) {
                own.add(a.getAddress());
            }
        }
        return own;
    }

    @Override
    public HttpURLConnection open(final URL url) throws IOException {
        final Network n = toBind();
        return (HttpURLConnection) (n == null ? url.openConnection() : n.openConnection(url));
    }

    @Override
    public void bind(final DatagramSocket socket) throws IOException {
        final Network n = toBind();
        if (n != null) {
            n.bindSocket(socket);
        }
    }

    @Override
    public void found(final String base) {
        HomeMedia.prefs(app).edit().putString(HomeMedia.K_FOUND_LAN, base).apply();
    }

    @Override
    public boolean noticesChanges() {
        return watching;
    }

    @Nullable
    @Override
    public String obstacle() {
        final Network n = wifi;
        if (n == null || cm == null || withInternet.contains(n) || withInternet.isEmpty()
                || n.equals(cm.getActiveNetwork()) || mayBind(n)) {
            return null;
        }
        return "Your Wi-Fi has no internet, so this phone went over to mobile data, and a VPN "
                + "(such as Tailscale) keeps NewPipe Sync from using the Wi-Fi beside it. Turn off "
                + "mobile data or the VPN, then try again.";
    }

    /*//////////////////////////////////////////////////////////////////////////
    // For NewPipe's HTTP client (lists, pictures) and Smart Play's (video)
    //////////////////////////////////////////////////////////////////////////*/

    /** Sockets that go over the Wi-Fi when they connect to an address on it (DownloaderImpl). */
    public static SocketFactory sockets() {
        return new Sockets();
    }

    private static final class Sockets extends SocketFactory {
        @Override
        public Socket createSocket() {
            return new WifiSocket();
        }

        @Override
        public Socket createSocket(final String host, final int port) throws IOException {
            return connected(new InetSocketAddress(host, port), null);
        }

        @Override
        public Socket createSocket(final String host, final int port, final InetAddress local,
                                   final int localPort) throws IOException {
            return connected(new InetSocketAddress(host, port),
                    new InetSocketAddress(local, localPort));
        }

        @Override
        public Socket createSocket(final InetAddress host, final int port) throws IOException {
            return connected(new InetSocketAddress(host, port), null);
        }

        @Override
        public Socket createSocket(final InetAddress host, final int port,
                                   final InetAddress local, final int localPort)
                throws IOException {
            return connected(new InetSocketAddress(host, port),
                    new InetSocketAddress(local, localPort));
        }

        private static Socket connected(final SocketAddress to, @Nullable final SocketAddress from)
                throws IOException {
            final Socket s = new WifiSocket();
            try {
                if (from != null) {
                    s.bind(from);
                }
                s.connect(to);
                return s;
            } catch (final IOException e) {
                s.close();
                throw e;
            }
        }
    }

    private static final class WifiSocket extends Socket {
        @Override
        public void connect(final SocketAddress to) throws IOException {
            connect(to, 0);
        }

        @Override
        public void connect(final SocketAddress to, final int timeout) throws IOException {
            if (to instanceof InetSocketAddress
                    && ME.onWifi(((InetSocketAddress) to).getAddress())) {
                final Network n = ME.toBind();
                if (n != null) {
                    n.bindSocket(this);
                }
            }
            super.connect(to, timeout);
        }
    }
}
