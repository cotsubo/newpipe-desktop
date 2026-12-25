package org.schabi.newpipe.extractor.services.home;

import com.sun.net.httpserver.HttpServer;

import org.schabi.newpipe.extractor.NewPipe;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Which way Home Media reaches the family's server: over the home network whenever it answers
 * there, so an internet outage changes nothing; from outside when away. Made-up servers on this
 * computer: 127.0.0.1 is "home" (a private address), [::1] is "away" (Tailscale's part).
 * Run: bash android/home-test/run.sh
 */
public final class HomeNetworkTest {
    private static final String ID = "f1";
    private static int failed;
    private static int passed;

    private HomeNetworkTest() {
    }

    /** A Jellyfin as far as these checks go. */
    private static final class Box {
        final String base;
        final String id;
        final List<String> tokens = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger asked = new AtomicInteger();
        volatile String localAddress = "";
        volatile long slowMs;
        private final int port;
        private final String host;
        private HttpServer http;

        Box(final String host, final String id) throws IOException {
            this.host = host;
            this.id = id;
            up(0);
            port = http.getAddress().getPort();
            base = "http://" + (host.contains(":") ? "[" + host + "]" : host) + ":" + port;
        }

        private void up(final int onPort) throws IOException {
            http = HttpServer.create(new InetSocketAddress(InetAddress.getByName(host), onPort), 50);
            http.setExecutor(Executors.newCachedThreadPool(r -> HomeNetwork.daemon(r, "box")));
            http.createContext("/", ex -> {
                asked.incrementAndGet();
                final String auth = ex.getRequestHeaders().getFirst("Authorization");
                if (auth != null && auth.contains("Token=")) {
                    tokens.add(auth);
                }
                try {
                    Thread.sleep(slowMs);
                } catch (final InterruptedException e) {
                    return;
                }
                final byte[] b = ("{\"Id\":\"" + id + "\",\"LocalAddress\":\"" + localAddress
                        + "\",\"At\":\"" + host + "\"}").getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, b.length);
                ex.getResponseBody().write(b);
                ex.close();
            });
            http.start();
        }

        void start() throws IOException {
            up(port);
        }

        void stop() {
            http.stop(0);
        }
    }

    /** This device: on Wi-Fi or not. It has no addresses to look round, and discovery is shut. */
    private static final class Device extends HomeNetwork.Computer {
        volatile boolean wifi = true;
        volatile String obstacle;
        final List<String> kept = Collections.synchronizedList(new ArrayList<>());

        @Override
        public boolean onLocalNetwork() {
            return wifi;
        }

        @Override
        public List<InetAddress> ownAddresses() {
            return List.of();
        }

        @Override
        public HttpURLConnection open(final URL url) throws IOException {
            if (!wifi) {
                throw new IOException("asked for a home address without Wi-Fi: " + url);
            }
            return super.open(url);
        }

        @Override
        public void bind(final DatagramSocket socket) throws IOException {
            throw new IOException("no discovery in this test");
        }

        @Override
        public void found(final String base) {
            kept.add(base);
        }

        @Override
        public String obstacle() {
            return obstacle;
        }
    }

    public static void main(final String[] args) throws Exception {
        NewPipe.init(new npd.HttpDownloader());
        final Device me = new Device();
        HomeNetwork.setAccess(me);
        names();

        final Box home = new Box("127.0.0.1", ID);
        final Box away = new Box("::1", ID);

        // both answer: the home network, though Tailscale is listed first
        fresh(away, home);
        check("both up: home network", HomeMediaConfig.address(), home.base);
        check("both up: Tailscale not even asked", away.asked.get(), 0);
        check("both up: over the home network", HomeMediaConfig.overLan(), true);

        // the internet goes out: nothing changes
        away.stop();
        HomeMediaConfig.networkChanged();
        long t = System.currentTimeMillis();
        check("internet out: home network", HomeMediaConfig.getJson("/Items/1").getString("At"), "127.0.0.1");
        check("internet out: at once", System.currentTimeMillis() - t < 1000, true);
        away.start();

        // the home address stops answering in the middle: the next request goes the other way
        fresh(away, home);
        HomeMediaConfig.address();
        home.stop();
        check("left home: Tailscale", HomeMediaConfig.getJson("/Items/1").getString("At"), "::1");
        t = System.currentTimeMillis();
        HomeMediaConfig.lost();
        check("still away", HomeMediaConfig.address(), away.base);
        check("still away: no waiting for home again", System.currentTimeMillis() - t < 1500, true);
        home.start();
        HomeMediaConfig.networkChanged();
        check("back home: home network", HomeMediaConfig.address(), home.base);

        // a stream opened one way carries on the other
        fresh(away, home);
        final String film = away.base + "/Videos/1/stream?static=true&ApiKey=k";
        check("a film's address follows the server", HomeMediaConfig.current(film),
                home.base + "/Videos/1/stream?static=true&ApiKey=k");
        check("other addresses are left alone", HomeMediaConfig.current("https://a.example/x"),
                "https://a.example/x");

        // on mobile data the home address isn't tried
        fresh(away, home);
        me.wifi = false;
        final int before = home.asked.get();
        check("no Wi-Fi: Tailscale", HomeMediaConfig.address(), away.base);
        check("no Wi-Fi: home address not asked", home.asked.get(), before);
        me.wifi = true;

        // reached by Tailscale at home, home address unknown: learned on the side, then used
        fresh(away);
        away.localAddress = home.base;
        me.kept.clear();
        HomeMediaConfig.address();
        for (int i = 0; i < 50 && !HomeMediaConfig.overLan(); i++) {
            Thread.sleep(100);
        }
        check("learned the home address", HomeMediaConfig.address(), home.base);
        check("kept it for next time", me.kept, List.of(home.base));
        away.stop();
        HomeMediaConfig.networkChanged();
        check("internet out: the learned address works", HomeMediaConfig.address(), home.base);
        away.start();
        away.localAddress = "";

        // someone else's Jellyfin at the home address: not used, and never sent the sign-in
        final Box stranger = new Box("127.0.0.1", "someone-else");
        fresh(away, stranger);
        check("another server at the home address: Tailscale", HomeMediaConfig.address(), away.base);
        HomeMediaConfig.getJson("/Items/1");
        check("another server never got the sign-in", stranger.tokens.size(), 0);

        // a password goes to the encrypted address when there is one
        fresh(away, home);
        check("signing in: Tailscale first", HomeMediaConfig.signInAddress(), away.base);
        away.stop();
        check("signing in without internet: home network", HomeMediaConfig.signInAddress(), home.base);
        away.start();

        // an address that hangs (names can't be looked up when the line is down)
        fresh(away, home);
        away.slowMs = 60_000;
        t = System.currentTimeMillis();
        check("Tailscale hangs: home network", HomeMediaConfig.address(), home.base);
        check("Tailscale hangs: not waited for", System.currentTimeMillis() - t < 1000, true);
        away.slowMs = 0;

        // away, over a line so slow that the answer takes seconds
        me.wifi = false;
        fresh(away, home);
        away.slowMs = 5000;
        t = System.currentTimeMillis();
        check("a slow line: Tailscale after all", why(), "reached " + away.base);
        final long slow = System.currentTimeMillis() - t;
        check("a slow line: as soon as it answers", slow >= 5000 && slow < 7000, true);
        away.slowMs = 0;
        // nothing takes the connection (Tailscale is off): said soon
        final Box off = new Box("::1", ID);
        off.stop();
        fresh(off, home);
        t = System.currentTimeMillis();
        check("nobody there: said so", why().startsWith("Can't reach"), true);
        check("nobody there: soon", System.currentTimeMillis() - t < 4500, true);
        me.wifi = true;

        // many ask at once (a page of pictures): one looks
        fresh(away, home);
        final int asked = home.asked.get();
        final List<Thread> many = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            final Thread th = new Thread(() -> {
                try {
                    HomeMediaConfig.address();
                } catch (final Exception e) {
                    failed++;
                }
            });
            many.add(th);
            th.start();
        }
        for (final Thread th : many) {
            th.join();
        }
        check("20 at once: one look", home.asked.get() - asked, 1);

        // nothing answers: says why
        home.stop();
        away.stop();
        fresh(away, home);
        check("nothing: what to do", why().contains("it works without internet"), true);
        me.obstacle = "Turn off mobile data.";
        HomeMediaConfig.networkChanged();
        check("nothing: what is in the way", why(), "Can't reach your home media server. Turn off mobile data.");

        System.out.println("home network: " + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void names() {
        for (final String a : new String[]{"http://192.168.1.50:8096", "http://10.1.2.3",
                "http://172.16.0.1", "http://172.31.9.9", "http://laptop:8096", "http://laptop.local"}) {
            check(a + " is at home", HomeNetwork.isLan(a), true);
        }
        for (final String a : new String[]{"https://media.example.ts.net", "http://100.101.102.103",
                "http://172.32.0.1", "http://8.8.8.8", "http://192.169.0.1", "", "nonsense",
                "http://10.example.com"}) {
            check("\"" + a + "\" is not", HomeNetwork.isLan(a), false);
        }
        check("discovery names Tailscale: the sender first",
                HomeNetwork.places("https://media.example.ts.net", "192.168.0.7"),
                List.of("http://192.168.0.7:8096", "https://media.example.ts.net"));
        check("discovery names a home address", HomeNetwork.places("http://192.168.0.7:9000/",
                "192.168.0.7"), List.of("http://192.168.0.7:9000"));
        check("discovery names nothing", HomeNetwork.places("", "192.168.0.7"),
                List.of("http://192.168.0.7:8096"));
    }

    private static String why() {
        try {
            return "reached " + HomeMediaConfig.address();
        } catch (final Exception e) {
            return e.getMessage();
        }
    }

    private static void fresh(final Box... boxes) {
        final List<String> addresses = new ArrayList<>();
        for (final Box b : boxes) {
            addresses.add(b.base);
            b.asked.set(0);
            b.tokens.clear();
        }
        HomeMediaConfig.setFoundLan("");
        HomeMediaConfig.configure(boxes[0].base, addresses, "token", "user", "device", "Test", "1");
        HomeMediaConfig.setServerId(ID);
    }

    private static void check(final String what, final Object got, final Object wanted) {
        if (wanted.equals(got)) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL " + what + ": got " + got + ", wanted " + wanted);
        }
    }
}
