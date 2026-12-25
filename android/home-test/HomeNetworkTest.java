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
import java.util.LinkedHashSet;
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
        volatile boolean notices;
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

        @Override
        public boolean noticesChanges() {
            return notices;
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

        // you press play just before the phone joins your Wi-Fi, while Tailscale hangs: whoever is
        // waiting is told as soon as you are home, after one look there
        fresh(away, home);
        away.slowMs = 60_000;
        me.wifi = false;
        Waiting all = new Waiting(20);
        Thread.sleep(300);
        final int homeLooks = home.asked.get();
        me.wifi = true;
        t = System.currentTimeMillis();
        HomeMediaConfig.networkChanged();
        check("home while it is looked for: all reach it", all.told(), List.of("reached " + home.base));
        check("home while it is looked for: at once", System.currentTimeMillis() - t < 1000, true);
        check("home while it is looked for: one look", home.asked.get() - homeLooks, 1);
        // … and when you leave while it is looked for at home
        away.stop();
        away.slowMs = 0;
        home.slowMs = 60_000;
        fresh(away, home);
        all = new Waiting(1);
        Thread.sleep(300);
        me.wifi = false;
        away.start();
        t = System.currentTimeMillis();
        HomeMediaConfig.networkChanged();
        check("away while it is looked for: reached", all.told(), List.of("reached " + away.base));
        check("away while it is looked for: at once", System.currentTimeMillis() - t < 1000, true);
        // … on a Wi-Fi without it, that is said, and not looked for on and on
        away.stop();
        home.slowMs = 0;
        home.stop();
        fresh(away, home);
        all = new Waiting(3);
        for (int i = 0; i < 5; i++) {
            Thread.sleep(20);
            me.wifi = !me.wifi;
            HomeMediaConfig.networkChanged();
        }
        t = System.currentTimeMillis();
        final List<String> told = all.told();
        check("on a Wi-Fi without it: said so", told.size() + " " + told.get(0).startsWith("Can't reach"), "1 true");
        check("on a Wi-Fi without it: soon", System.currentTimeMillis() - t < 4500, true);
        me.wifi = true;
        away.start();
        home.start();

        // you skip a song while it is looked up: the server isn't lost by that
        fresh(away, home);
        HomeMediaConfig.address();
        home.slowMs = 400;
        final int looks = home.asked.get();
        final Thread skipped = new Thread(() -> {
            try {
                HomeMediaConfig.getJson("/Items/1");
                failed++;
                System.out.println("FAIL a skipped song was looked up to the end");
            } catch (final Exception e) {
                // that's it
            }
        });
        skipped.start();
        Thread.sleep(100);
        skipped.interrupt();
        skipped.join();
        home.slowMs = 0;
        check("a skipped song: asked for once", home.asked.get() - looks, 1);
        HomeMediaConfig.getJson("/Items/2");
        check("… and nobody looks for the server again", home.asked.get() - looks, 2);
        // … nor is it gone for the others when the one who looks for it is skipped
        fresh(away, home);
        home.slowMs = 400;
        away.slowMs = 400;
        final Thread looking = new Thread(HomeNetworkTest::why);
        looking.start();
        Thread.sleep(100);
        final Thread waits = new Thread(looking::interrupt);
        waits.start();
        check("… also while it is looked for", why(), "reached " + home.base);
        looking.join();
        home.slowMs = 0;
        away.slowMs = 0;

        // it was found a while ago: a phone, which notices when its network changes, goes there at
        // once, and looks on the side whether there is a better way now
        me.notices = true;
        home.stop();
        fresh(away, home);
        check("home isn't up yet: Tailscale", HomeMediaConfig.address(), away.base);
        home.start();
        HomeMediaConfig.chosenAt -= 150_000;
        away.slowMs = 300;
        t = System.currentTimeMillis();
        check("after a while: where it was", HomeMediaConfig.address(), away.base);
        check("after a while: at once", System.currentTimeMillis() - t < 100, true);
        for (int i = 0; i < 40 && !HomeMediaConfig.overLan(); i++) {
            Thread.sleep(50);
        }
        check("… and home from then on", HomeMediaConfig.address(), home.base);
        final int found = home.asked.get();
        HomeMediaConfig.address();
        check("… which holds for two minutes", home.asked.get(), found);
        HomeMediaConfig.chosenAt -= 150_000;
        home.slowMs = 300;
        t = System.currentTimeMillis();
        check("who needs to know that it is there", HomeMediaConfig.reach(), home.base);
        check("… waits for the answer", System.currentTimeMillis() - t >= 290, true);
        me.notices = false;
        HomeMediaConfig.chosenAt -= 150_000;
        t = System.currentTimeMillis();
        HomeMediaConfig.address();
        check("a computer looks first", System.currentTimeMillis() - t >= 290, true);
        home.slowMs = 0;
        away.slowMs = 0;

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

    /** So many that ask at once, and what they are told (each answer once). */
    private static final class Waiting {
        private final List<String> answers = Collections.synchronizedList(new ArrayList<>());
        private final List<Thread> all = new ArrayList<>();

        Waiting(final int many) {
            for (int i = 0; i < many; i++) {
                final Thread th = new Thread(() -> answers.add(why()));
                all.add(th);
                th.start();
            }
        }

        List<String> told() throws InterruptedException {
            for (final Thread th : all) {
                th.join(20_000);
            }
            return answers.size() < all.size() ? List.of("still waiting")
                    : new ArrayList<>(new LinkedHashSet<>(answers));
        }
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
