package org.schabi.newpipe.extractor.services.home;

import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonParserException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * The home network's part of reaching the family's server: which addresses are on it, whether the
 * server answers at one, and finding it there (Jellyfin's discovery, then a look round the
 * network). Nothing here needs the internet or a name server, so it works when those are out.
 */
public final class HomeNetwork {
    /** Jellyfin's usual port. */
    private static final int PORT = 8096;
    private static final int DISCOVERY_PORT = 7359;
    private static final int DISCOVERY_MS = 2000;

    /** How this device gets onto its home network. The phone sets its own (LanRoute). */
    public interface Access {
        /** Whether it is on a network the server could be on (Wi-Fi or a cable). */
        boolean onLocalNetwork();

        /** This device's own IPv4 addresses on it. */
        List<InetAddress> ownAddresses();

        /** Opens a connection to an address on it. */
        HttpURLConnection open(URL url) throws IOException;

        /** Makes this socket send into it. */
        void bind(DatagramSocket socket) throws IOException;

        /** The server was found there: keep the address for next time. */
        void found(String base);

        /** What keeps this device off it, in words for the user; null when nothing does. */
        String obstacle();

        /** Whether it says so when it joins or leaves one (HomeMediaConfig.networkChanged). */
        default boolean noticesChanges() {
            return false;
        }
    }

    /** A computer: the system sends each connection the right way by itself. */
    public static class Computer implements Access {
        @Override
        public boolean onLocalNetwork() {
            return true;
        }

        @Override
        public List<InetAddress> ownAddresses() {
            final List<InetAddress> own = new ArrayList<>();
            try {
                for (final NetworkInterface nif
                        : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                    if (!nif.isUp() || nif.isLoopback() || nif.isPointToPoint()) {
                        continue;
                    }
                    for (final InterfaceAddress ia : nif.getInterfaceAddresses()) {
                        if (ia.getAddress() instanceof Inet4Address
                                && ia.getAddress().isSiteLocalAddress()
                                && ia.getNetworkPrefixLength() <= 30
                                && ia.getNetworkPrefixLength() >= 16) {
                            own.add(ia.getAddress());
                        }
                    }
                }
            } catch (final IOException e) {
                return own;
            }
            return own;
        }

        @Override
        public HttpURLConnection open(final URL url) throws IOException {
            return (HttpURLConnection) url.openConnection();
        }

        @Override
        public void bind(final DatagramSocket socket) throws IOException {
            // the system picks the network
        }

        @Override
        public void found(final String base) {
            // nowhere to keep it
        }

        @Override
        public String obstacle() {
            return null;
        }
    }

    private static volatile Access access = new Computer();

    private HomeNetwork() {
    }

    public static void setAccess(final Access a) {
        access = a;
    }

    static Access access() {
        return access;
    }

    /**
     * Whether an address is on a home network: a private IPv4 address, or a name only a home
     * network knows ("laptop", "laptop.local"). Not Tailscale's (100.64.0.0/10, ts.net).
     */
    public static boolean isLan(final String base) {
        final String host;
        try {
            host = new URL(base).getHost().toLowerCase(Locale.ROOT);
        } catch (final IOException e) {
            return false;
        }
        final String[] p = host.split("\\.");
        if (p.length == 4 && host.matches("[0-9.]+")) {
            final int a;
            final int b;
            try {
                a = Integer.parseInt(p[0]);
                b = Integer.parseInt(p[1]);
            } catch (final NumberFormatException e) {
                return false;
            }
            return a == 10 || a == 127 || a == 192 && b == 168 || a == 172 && b >= 16 && b <= 31
                    || a == 169 && b == 254;
        }
        return !host.isEmpty() && !host.contains(":")
                && (!host.contains(".") || host.endsWith(".local") || host.endsWith(".lan"));
    }

    /**
     * What the server at {@code base} says of itself (/System/Info/Public), or null when no
     * Jellyfin answers there. Network.
     */
    static JsonObject info(final String base, final int connectMs, final int readMs) {
        return info(base, connectMs, readMs, () -> { });
    }

    private static JsonObject info(final String base, final int connectMs, final int readMs,
                                   final Runnable connected) {
        HttpURLConnection c = null;
        try {
            final URL url = new URL(base + "/System/Info/Public");
            c = isLan(base) ? access.open(url) : (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(connectMs);
            c.setReadTimeout(readMs);
            c.connect();
            connected.run();
            if (c.getResponseCode() != 200) {
                return null;
            }
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                final byte[] buf = new byte[4096];
                for (int n; out.size() < 64 * 1024 && (n = in.read(buf)) > 0;) {
                    out.write(buf, 0, n);
                }
            }
            return JsonParser.object().from(new String(out.toByteArray(),
                    StandardCharsets.UTF_8));
        } catch (final IOException | JsonParserException | RuntimeException e) {
            return null;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    /** Whether the server with this id (any Jellyfin, when empty) answers at {@code base}. */
    public static boolean answers(final String base, final String wantedId, final int connectMs,
                                  final int readMs) {
        return answers(base, wantedId, connectMs, readMs, () -> { });
    }

    /** {@code connected} runs when something takes the connection there, before it has answered. */
    static boolean answers(final String base, final String wantedId, final int connectMs,
                           final int readMs, final Runnable connected) {
        final JsonObject o = info(base, connectMs, readMs, connected);
        return o != null && (wantedId.isEmpty()
                || wantedId.equalsIgnoreCase(o.getString("Id", "")));
    }

    /**
     * Jellyfin's own discovery (UDP 7359, the TV uses it too): the address of the server with id
     * {@code wantedId} (any, when empty) that answers now, or null. Neighbours on a shared Wi-Fi
     * may run a Jellyfin too, hence the id. The server may name an address that needs the
     * internet (its Tailscale name), so where the answer came from is tried first.
     */
    static String discover(final String wantedId) {
        try (DatagramSocket socket = new DatagramSocket()) {
            access.bind(socket);
            socket.setBroadcast(true);
            socket.setSoTimeout(300);
            final byte[] ask = "Who is JellyfinServer?".getBytes(StandardCharsets.UTF_8);
            final Set<String> to = new LinkedHashSet<>();
            for (final InetAddress own : access.ownAddresses()) {
                to.add(prefix(own) + "255");
            }
            to.add("255.255.255.255");
            for (final String t : to) {
                try {
                    socket.send(new DatagramPacket(ask, ask.length, InetAddress.getByName(t),
                            DISCOVERY_PORT));
                } catch (final IOException ignored) {
                    // that way is closed (a VPN): the others may do
                }
            }
            final Set<String> tried = new LinkedHashSet<>();
            final long until = System.currentTimeMillis() + DISCOVERY_MS;
            final byte[] buf = new byte[4096];
            while (System.currentTimeMillis() < until) {
                final DatagramPacket reply = new DatagramPacket(buf, buf.length);
                try {
                    socket.receive(reply);
                } catch (final SocketTimeoutException e) {
                    continue;
                }
                final JsonObject o;
                try {
                    o = JsonParser.object().from(new String(reply.getData(), 0,
                            reply.getLength(), StandardCharsets.UTF_8));
                } catch (final JsonParserException e) {
                    continue;                // not a Jellyfin answer
                }
                if (!wantedId.isEmpty() && !wantedId.equalsIgnoreCase(o.getString("Id", ""))) {
                    continue;
                }
                for (final String a : places(o.getString("Address", ""),
                        reply.getAddress().getHostAddress())) {
                    if (tried.add(a) && answers(a, wantedId, 1500, 2000)) {
                        return a;
                    }
                }
            }
        } catch (final IOException | RuntimeException e) {
            return null;
        }
        return null;
    }

    /** Where a server that answered discovery may be: the sender itself, then what it says. */
    static List<String> places(final String said, final String sender) {
        final String named = strip(said);
        int port = PORT;
        try {
            final URL u = new URL(named);
            if ("http".equals(u.getProtocol()) && u.getPort() > 0) {
                port = u.getPort();
            }
        } catch (final IOException ignored) {
            // no address in the answer: the usual port
        }
        final Set<String> list = new LinkedHashSet<>();
        if (isLan(named)) {
            list.add(named);
        }
        list.add("http://" + sender + ":" + port);
        if (!named.isEmpty()) {
            list.add(named);
        }
        return new ArrayList<>(list);
    }

    /**
     * Asks every address on the home network (the /24 around each of this device's own) whether
     * it is the family's Jellyfin, on its usual port. Jellyfin's discovery often doesn't get
     * through (a VPN on this device, the laptop's firewall).
     */
    static String scan(final String wantedId) {
        final Set<String> hosts = new LinkedHashSet<>();
        final List<InetAddress> own = access.ownAddresses();
        for (final InetAddress a : own) {
            for (int i = 1; i < 255; i++) {
                hosts.add(prefix(a) + i);
            }
        }
        for (final InetAddress a : own) {
            hosts.remove(a.getHostAddress());
        }
        if (hosts.isEmpty()) {
            return null;
        }
        final ExecutorService pool = Executors.newFixedThreadPool(64, r -> daemon(r, "home-scan"));
        try {
            final List<Future<String>> answers = new ArrayList<>();
            for (final String h : hosts) {
                final String base = "http://" + h + ":" + PORT;
                answers.add(pool.submit(() -> answers(base, wantedId, 700, 2000) ? base : null));
            }
            for (final Future<String> f : answers) {
                try {
                    final String a = f.get(6, TimeUnit.SECONDS);
                    if (a != null) {
                        return a;
                    }
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                } catch (final Exception ignored) {
                    // no answer from that one
                }
            }
            return null;
        } finally {
            pool.shutdownNow();
        }
    }

    /** "192.168.0." of 192.168.0.23. */
    private static String prefix(final InetAddress a) {
        final String s = a.getHostAddress();
        return s.substring(0, s.lastIndexOf('.') + 1);
    }

    static String strip(final String s) {
        String r = s == null ? "" : s.trim();
        while (r.endsWith("/")) {
            r = r.substring(0, r.length() - 1);
        }
        return r;
    }

    static Thread daemon(final Runnable r, final String name) {
        final Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }
}
