package npd;

import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonWriter;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException;
import org.schabi.newpipe.extractor.stream.Stream;
import org.schabi.newpipe.extractor.stream.StreamInfo;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which way YouTube's requests leave this computer: as everything else does, or beside a VPN.
 *
 * <p>A VPN gives everyone on one of its servers the same address, and YouTube refuses to play
 * videos to many of those ("Sign in to confirm that you're not a bot"), whoever asks and however
 * little they asked for. Measured on 2026-12-24: every video refused through the VPN, the same
 * ones played at the same moment over the same computer's own connection. So waiting doesn't help,
 * and neither does a newer extractor. What helps is not coming from that address: while YouTube
 * refuses the VPN's, its requests (YouTube's only) leave from the computer's own address, on
 * Wi-Fi or cable, which goes past the VPN. The VPN gets its next try when the connection changes,
 * and every few hours.</p>
 *
 * <p>YouTube and the internet provider then see what a VPN hides from them, so this waits for the
 * person's yes (the window asks once; Settings). It doesn't pretend to be anybody else: with no VPN
 * there is nothing to go around, and what YouTube refuses then stays refused.</p>
 */
final class Route {
    /** A way out: from one of this computer's own addresses, or (null) the way the system sends everything. */
    record Way(InetAddress from) {
        boolean own() {
            return from != null;
        }
    }

    static final Way SYSTEM = new Way(null);

    /** What this computer is connected to. */
    interface Network {
        /** Different after any change of the connection. */
        String state();

        /** A VPN carries this computer's traffic, and there is a connection of its own beside it. */
        boolean vpn();

        /** This computer's own addresses (Wi-Fi, cable), without the VPN's. */
        List<InetAddress> own();
    }

    /** The VPN is tried again after this long, though nothing seems to have changed (another server of it looks the same). */
    static final long VPN_AGAIN_MS = 3 * 3600_000L;
    /** Refused on both ways within this time: it is not the VPN. */
    static final long BOTH_MS = 60_000;
    /** How long "nothing gets past this VPN" holds before it is tried again. */
    static final long BLOCKED_MS = 15_000;
    /** After this long without a request, the next one gets a new connection: see {@link #rested}. */
    static final long REST_MS = 60_000;
    private static final int CHECK_SECONDS = 4;
    private static final URI CHECK = URI.create("https://www.youtube.com/generate_204");

    private static final List<String> YOUTUBE = List.of("youtube.com", "youtube-nocookie.com", "youtu.be",
            "googlevideo.com", "ytimg.com", "youtubei.googleapis.com", "youtube.googleapis.com");
    // the address a video's data is for: …&ip=192.0.2.1&…, or …/ip/192.0.2.1/… in live streams
    private static final Pattern MEDIA_FOR = Pattern.compile("[?&/]ip[=/]([^&/?#]+)");
    // what the extractor passes on for the refusals that have no exception of their own
    private static final Pattern REASON = Pattern.compile("Got error ([A-Z_]+): \"(.*)\"", Pattern.DOTALL);
    // sign-ins that are about the video: only for adults, private, for members
    private static final Pattern ABOUT_THE_VIDEO = Pattern.compile("\\b(age|inappropriate|private|members?)\\b",
            Pattern.CASE_INSENSITIVE);
    // "This content isn't available, try again later": too many lookups from this address
    private static final Pattern LATER = Pattern.compile("try again later", Pattern.CASE_INSENSITIVE);
    // "This content isn't available.": of nearly every video, to some of the addresses it refuses
    private static final Pattern NOT_AVAILABLE = Pattern.compile("^This content isn.t available");

    private record At(Way way, String network, long since) {
    }

    private static final At START = new At(SYSTEM, "", 0);

    private final Path file;
    private final Network network;
    private final Function<InetAddress, HttpClient> newClient;
    private final LongSupplier clock;
    private volatile HttpClient system;
    private final Map<InetAddress, HttpClient> ownClients = new ConcurrentHashMap<>();
    private long lastAsked;                                // for anything at all; under the lock of ownClients
    private final AtomicReference<At> at = new AtomicReference<>(START);
    private final ThreadLocal<Way> lookup = new ThreadLocal<>();
    private final Map<String, Way> media = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<String, Way> e) {
            return size() > 200;
        }
    });

    private volatile String choice = "ask";                // ask | on | off: may YouTube go around a VPN
    private volatile boolean told;                         // the window has said once that it does
    private volatile String why = "";                      // why the last refusal stood: ask, off, blocked, java, both, none

    // under the lock of refused()
    private String seen = "";
    private long vpnRefused = Long.MIN_VALUE / 2;
    private long ownRefused = Long.MIN_VALUE / 2;
    private long blocked = Long.MIN_VALUE / 2;

    /** @param file where the choice is kept, null: nowhere (nobody was asked, so never around the VPN) */
    Route(final Path file) {
        this(file, new ThisComputer(), Route::client, System::currentTimeMillis);
    }

    /** @param newClient makes the client that sends from an address (null: as the system does) */
    Route(final Path file, final Network network, final Function<InetAddress, HttpClient> newClient,
          final LongSupplier clock) {
        this.file = file;
        this.network = network;
        this.newClient = newClient;
        this.clock = clock;
        this.system = newClient.apply(null);
        this.lastAsked = clock.getAsLong();
        try {
            if (file != null && Files.exists(file)) {
                final JsonObject o = JsonParser.object().from(Files.readString(file, StandardCharsets.UTF_8));
                choice = known(o.getString("aroundVpn"));
                told = o.getBoolean("told", false);
            }
        } catch (final Exception e) {
            System.err.println(file.getFileName() + " unreadable, asking again: " + e);
        }
    }

    // ------------------------------------------------------------------ the choice

    private static String known(final String s) {
        return "on".equals(s) || "off".equals(s) ? s : "ask";
    }

    String choice() {
        return choice;
    }

    void choose(final String s) {
        choice = known(s);
        told = "on".equals(choice);      // it was just picked: no need to say that it happens
        at.set(START);
        if (!told) {
            // what is on its way past the VPN ends too
            final List<HttpClient> own = List.copyOf(ownClients.values());
            ownClients.clear();
            own.forEach(Route::end);
        }
        synchronized (this) {
            blocked = Long.MIN_VALUE / 2;
            ownRefused = Long.MIN_VALUE / 2;
        }
        keep();
    }

    private synchronized void keep() {
        if (file == null) {
            return;
        }
        final JsonObject o = new JsonObject();
        o.put("aroundVpn", choice);
        o.put("told", told);
        try {
            final Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, JsonWriter.indent("  ").string().value(o).done(), StandardCharsets.UTF_8);
            Os.replace(tmp, file);
        } catch (final IOException e) {
            System.err.println("could not keep " + file.getFileName() + ": " + e);
        }
    }

    // ------------------------------------------------------------------ which way

    static boolean isYouTube(final URI uri) {
        final String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        for (final String s : YOUTUBE) {
            if (host.equals(s) || host.endsWith("." + s)) {
                return true;
            }
        }
        return false;
    }

    /** The way for new requests to YouTube. */
    Way now() {
        final At a = at.get();
        if (!a.way.own()) {
            return SYSTEM;
        }
        if ("on".equals(choice) && clock.getAsLong() - a.since < VPN_AGAIN_MS && a.network.equals(network.state())) {
            return a.way;
        }
        at.compareAndSet(a, START);
        return at.get().way;
    }

    /**
     * The way for this request. YouTube may give a video's data only to the address that looked the
     * video up, so it goes the way the lookup went, whatever has changed since: unless that connection
     * is gone, or YouTube may not go around the VPN any more. (The video is then looked up again.)
     */
    Way way(final URI uri) {
        if (!isYouTube(uri)) {
            return SYSTEM;
        }
        final String ip = mediaFor(uri.toString());
        final Way w = ip == null ? null : media.get(ip);
        if (w != null && open(w)) {
            return w;
        }
        final Way pinned = lookup.get();
        return pinned != null && open(pinned) ? pinned : now();
    }

    private boolean open(final Way w) {
        return !w.own() || "on".equals(choice) && network.own().contains(w.from);
    }

    HttpClient client(final Way way) {
        rested();
        if (!way.own()) {
            return system;
        }
        final HttpClient c = ownClient(way.from);
        return c == null ? system : c;
    }

    private HttpClient ownClient(final InetAddress from) {
        return ownClients.computeIfAbsent(from, newClient);     // null (can't be done) is asked again
    }

    /**
     * A client keeps its connections open for the next request. While the computer sleeps they die, but
     * nobody tells it: what is asked for over them then gets no answer until its time is up. So after a
     * while without requests they are not used any more. (What is still on its way over them goes on.)
     */
    private void rested() {
        final long t = clock.getAsLong();
        synchronized (ownClients) {
            if (t - lastAsked > REST_MS) {
                system = newClient.apply(null);
                ownClients.clear();
            }
            lastAsked = t;
        }
    }

    private static void end(final HttpClient c) {
        try {
            HttpClient.class.getMethod("shutdownNow").invoke(c);
        } catch (final ReflectiveOperationException e) {
            // before Java 21: what is on its way over it comes to its own end
        }
    }

    /** Looking a video up is a few requests that belong together: all of this thread's go one way. */
    <T> T through(final Way way, final Callable<T> work) throws Exception {
        lookup.set(way);
        try {
            return work.call();
        } finally {
            lookup.remove();
        }
    }

    /** This thread is looking a video up: a refusal is for the whole lookup, not for one request of it. */
    boolean inLookup() {
        return lookup.get() != null;
    }

    /** The addresses this lookup got only work the way it went. */
    void remember(final Way way, final StreamInfo i) {
        final List<Stream> all = new ArrayList<>(i.getAudioStreams());
        all.addAll(i.getVideoOnlyStreams());
        all.addAll(i.getVideoStreams());
        for (final Stream s : all) {
            remember(way, s.getContent());
        }
        remember(way, i.getHlsUrl());
        remember(way, i.getDashMpdUrl());
    }

    void remember(final Way way, final String url) {
        final String ip = url == null || !url.contains("googlevideo.com") ? null : mediaFor(url);
        if (ip != null) {
            media.put(ip, way);
        }
    }

    static String mediaFor(final String url) {
        final Matcher m = url.contains("googlevideo.com") ? MEDIA_FOR.matcher(url) : null;
        return m != null && m.find() ? URLDecoder.decode(m.group(1), StandardCharsets.UTF_8) : null;
    }

    // ------------------------------------------------------------------ refused

    /** YouTube refused the connection, not the video: a robot check, or too much from one address. */
    static boolean refusal(final Throwable error) {
        return robotCheck(error) || matches(error, null, LATER);
    }

    /** YouTube asked to sign in, or to solve a puzzle, to prove that this is not a robot. */
    static boolean robotCheck(final Throwable error) {
        Throwable e = error;
        for (int i = 0; e != null && i < 5; i++, e = e.getCause()) {
            // (other sites get too many requests too)
            if (e instanceof SignInConfirmNotBotException
                    || e instanceof ReCaptchaException r && isYouTube(URI.create(r.getUrl()))) {
                return true;
            }
        }
        return matches(error, "LOGIN_REQUIRED", null) && !matches(error, null, ABOUT_THE_VIDEO);
    }

    /**
     * What YouTube said of a video, but it may well mean the connection: then it says no to a video
     * that is there for everybody, too (see Server.askYouTube).
     */
    static boolean unclear(final Throwable error) {
        return matches(error, "UNPLAYABLE", NOT_AVAILABLE) && !refusal(error);
    }

    /**
     * An answer of YouTube's API is Google's page "We're sorry... but your computer or network may be
     * sending automated queries": a refusal of the connection, as 429 is. (Its own errors are JSON.)
     */
    static boolean sorry(final URI asked, final int status, final HttpHeaders headers) {
        return status == 403 && isYouTube(asked) && asked.getPath().startsWith("/youtubei/")
                && headers.firstValue("Content-Type").orElse("").contains("text/html");
    }

    /** The connection is what an error is about, so {@link #words} says it better. */
    boolean toBlame(final Throwable error) {
        return robotCheck(error) || network.vpn() && refusal(error);
    }

    private static boolean matches(final Throwable error, final String status, final Pattern reason) {
        Throwable e = error;
        for (int i = 0; e != null && i < 5; i++, e = e.getCause()) {
            final Matcher m = REASON.matcher(String.valueOf(e.getMessage()));
            if (m.matches()) {
                return (status == null || status.equals(m.group(1)))
                        && (reason == null || reason.matcher(m.group(2)).find());
            }
        }
        return false;
    }

    /**
     * YouTube refused something else than a video that was asked for this way: too many requests. The way
     * to ask for it once more, null: none. (Past the VPN that is about this request only: videos still
     * play there, and the VPN's address was refused.)
     */
    Way other(final Way used) {
        if (used.own()) {
            return SYSTEM;
        }
        return refused(used) ? now() : null;
    }

    /** … and it was refused that way too. */
    void bothRefused() {
        why = "both";
    }

    /**
     * YouTube refused a video that was asked for this way. True: ask again, {@link #now()} is another way
     * by now. May take a few seconds, to see whether anything gets past the VPN.
     */
    synchronized boolean refused(final Way used) {
        if (!used.equals(now())) {
            return true;                                      // changed while that was asked
        }
        final String state = network.state();
        if (!state.equals(seen)) {
            seen = state;                                     // another connection: what was refused before says nothing
            vpnRefused = ownRefused = blocked = Long.MIN_VALUE / 2;
        }
        final long t = clock.getAsLong();
        if (used.own()) {
            ownRefused = t;
            at.set(START);
            if (t - vpnRefused < BOTH_MS) {
                return stands("both");
            }
            return true;                                      // the VPN was refused a while ago: it may do by now
        }
        vpnRefused = t;
        if (!network.vpn()) {
            return stands("none");
        }
        if (!"on".equals(choice)) {
            return stands(choice);
        }
        if (t - ownRefused < BOTH_MS) {
            return stands("both");
        }
        if (t - blocked < BLOCKED_MS) {
            return stands("blocked");
        }
        final List<InetAddress> own = network.own();
        ownClients.keySet().retainAll(own);
        if (!own.isEmpty() && own.stream().allMatch(a -> ownClient(a) == null)) {
            return stands("java");
        }
        final InetAddress from;
        try {
            from = past(own);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;                                     // this request is given up, which says nothing
        }
        if (from == null) {
            blocked = clock.getAsLong();
            return stands("blocked");
        }
        why = "";
        at.set(new At(new Way(from), state, clock.getAsLong()));
        System.err.println("YouTube refuses the VPN's address: its requests go out over this computer's own connection");
        return true;
    }

    private boolean stands(final String because) {
        why = because;
        return false;
    }

    /**
     * A request that went past the VPN got no answer. True: that way is closed (a kill switch was
     * turned on, the Wi-Fi went away, it was taken back), and what comes next goes through the VPN
     * again, the videos that were looked up this way included. That may just as well be a line that is
     * down for a moment, so it doesn't count when the VPN is refused next: then this way gets its try.
     */
    boolean closed(final Way used) {
        if (!used.own() || Thread.currentThread().isInterrupted()) {
            return false;                                     // (a request that was given up says nothing)
        }
        if (!open(used)) {
            return true;
        }
        synchronized (this) {
            final boolean inUse = used.equals(now());
            if (!inUse && !media.containsValue(used)) {
                return true;                                  // another request has found that out
            }
            try {
                if (past(List.of(used.from)) != null) {
                    return false;                             // only a hiccup
                }
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            media.values().removeIf(used::equals);
            if (inUse) {
                at.set(START);
            }
            return true;
        }
    }

    /**
     * YouTube looked a video up but doesn't hand out its data, not even at a fresh address. True:
     * look it up again, there is another way now.
     */
    boolean mediaRefused(final String url) {
        final Way used = way(URI.create(url));
        if (used.own()) {
            at.set(START);                                    // refused past the VPN too, so it is the video
            return false;
        }
        return refused(used);
    }

    /**
     * The first of these addresses from which YouTube answers, null: none. Over new connections, which
     * what is asked for next then uses: that an old one is dead says nothing about the way.
     */
    private InetAddress past(final List<InetAddress> own) throws InterruptedException {
        for (int attempt = 1; ; attempt++) {
            final long started = System.nanoTime();
            final CompletableFuture<InetAddress> first = new CompletableFuture<>();
            final List<CompletableFuture<Void>> asked = new ArrayList<>();
            for (final InetAddress a : own) {
                final HttpClient c = newClient.apply(a);
                if (c != null) {
                    asked.add(c.sendAsync(HttpRequest.newBuilder(CHECK).timeout(Duration.ofSeconds(CHECK_SECONDS))
                                    .header("User-Agent", HttpDownloader.USER_AGENT).build(),
                            HttpResponse.BodyHandlers.discarding()).handle((r, e) -> {
                                if (e == null && r.statusCode() == 204) {
                                    ownClients.put(a, c);
                                    first.complete(a);
                                }
                                return null;
                            }));
                }
            }
            CompletableFuture.allOf(asked.toArray(new CompletableFuture<?>[0])).thenRun(() -> first.complete(null));
            InetAddress found = null;
            try {
                found = first.get(CHECK_SECONDS + 1, TimeUnit.SECONDS);
            } catch (final ExecutionException | TimeoutException e) {
                // nothing got through
            }
            if (found != null || attempt == 2 || System.nanoTime() - started > TimeUnit.SECONDS.toNanos(2)) {
                return found;
            }
            Net.pause(1);                                      // refused at once: maybe a hiccup of the Wi-Fi
        }
    }

    // ------------------------------------------------------------------ saying so

    /** The last refusal, for the person using the app. */
    String words() {
        final String refuses = "YouTube doesn’t play videos to your VPN’s address, which many people share. ";
        return switch (why) {
            case "ask" -> refuses + "NewPipe can use your normal internet connection for YouTube instead.";
            case "off" -> refuses + "Another VPN server may work, or let NewPipe use your normal connection for YouTube.";
            case "blocked" -> refuses + "NewPipe tried your normal connection, but the VPN lets nothing past it (a kill"
                    + " switch does that). Try another VPN server, or leave NewPipe out of the VPN in the VPN app (split"
                    + " tunneling).";
            case "java" -> refuses + "NewPipe can use your normal connection instead, but needs Java 19 or newer for it;"
                    + " this computer runs Java " + Runtime.version().feature() + ". Another VPN server may work too.";
            case "both" -> "YouTube refuses both your VPN’s address and your normal connection right now: it takes them"
                    + " for a robot’s. That usually passes by itself; another network may work sooner.";
            default -> "YouTube refuses the internet connection you’re on: it takes it for a robot’s. That happens on"
                    + " connections many people share (a VPN, a hotel, a phone’s hotspot) and usually passes by itself;"
                    + " another network may work sooner.";
        };
    }

    JsonObject status() {
        final JsonObject o = new JsonObject();
        final At a = at.get();
        final boolean around = now().own();
        o.put("aroundVpn", choice);
        o.put("vpn", network.vpn());
        o.put("around", around);
        o.put("since", around ? a.since : 0);
        o.put("why", why);
        return o;
    }

    /** The one time YouTube first goes around the VPN: what to tell about it; else null. */
    String news() {
        if (told || !now().own()) {
            return null;
        }
        told = true;
        keep();
        return "YouTube refuses your VPN’s address, so NewPipe now uses your normal connection for YouTube.";
    }

    // ------------------------------------------------------------------ this computer

    /** Past a VPN, HttpDownloader looks at where a redirect leads before it is followed. */
    static HttpClient.Redirect redirects(final InetAddress from) {
        return from == null ? HttpClient.Redirect.NORMAL : HttpClient.Redirect.NEVER;
    }

    private static HttpClient client(final InetAddress from) {
        final HttpClient.Builder b = HttpClient.newBuilder()
                .followRedirects(redirects(from))
                .connectTimeout(Duration.ofSeconds(10));
        if (from != null) {
            try {
                // since Java 19; the engine is built for 17 (Debian 12), the Mac and Windows apps bring 21
                HttpClient.Builder.class.getMethod("localAddress", InetAddress.class).invoke(b, from);
            } catch (final ReflectiveOperationException e) {
                return null;
            }
        }
        return b.build();
    }

    /** The network connections as Java sees them. */
    static final class ThisComputer implements Network {
        private static final long FRESH_NS = TimeUnit.SECONDS.toNanos(2);
        // Names of VPN connections: Mac (utun, ipsec, ppp), Linux (tun, wg, proton, nordlynx…), and
        // on Windows, where the name says nothing, the adapter's description
        private static final Pattern TUNNEL = Pattern.compile("^(utun|tun|tap|ppp|ipsec|wg|gpd|cscotun)\\d*$"
                + "|vpn|wireguard|wintun|tap-windows|tunnel|tailscale|proton|nordlynx|mullvad|zerotier|openconnect"
                + "|anyconnect|globalprotect|fortinet|warp", Pattern.CASE_INSENSITIVE);
        // Connections that lead nowhere by themselves: virtual machines, containers, AirDrop. (Others
        // that don't either are found out when nothing answers from there.)
        private static final Pattern INSIDE = Pattern.compile("^(bridge|vmnet|vmenet|vnic|vboxnet|awdl|llw|anpi|ap|feth"
                + "|gif|stf)\\d+$|^(docker|br-|veth|virbr|lxc|lxd|podman|cni)", Pattern.CASE_INSENSITIVE);

        private record Snapshot(String state, boolean vpn, List<InetAddress> own, long at) {
        }

        private volatile Snapshot last;

        @Override
        public String state() {
            return look().state;
        }

        @Override
        public boolean vpn() {
            return look().vpn;
        }

        @Override
        public List<InetAddress> own() {
            return look().own;
        }

        private Snapshot look() {
            final Snapshot s = last;
            if (s != null && System.nanoTime() - s.at < FRESH_NS) {
                return s;
            }
            final Snapshot fresh = read();
            last = fresh;
            return fresh;
        }

        private static Snapshot read() {
            String state = "";
            boolean tunnel = false;
            final List<InetAddress> own = new ArrayList<>();
            try {
                final InetAddress from = usual();
                final NetworkInterface usual = from == null ? null : NetworkInterface.getByInetAddress(from);
                if (usual != null) {
                    tunnel = tunnel(usual);
                    state = usual.getName() + "#" + usual.getIndex() + " " + from.getHostAddress();
                }
                final List<NetworkInterface> all = Collections.list(NetworkInterface.getNetworkInterfaces());
                all.sort(Comparator.comparingInt(NetworkInterface::getIndex));
                for (final NetworkInterface n : all) {
                    if (!n.isUp() || n.isLoopback() || tunnel(n) || named(INSIDE, n)) {
                        continue;
                    }
                    for (final InetAddress a : Collections.list(n.getInetAddresses())) {
                        // IPv4: what the client uses for YouTube, and what every connection has
                        if (a instanceof Inet4Address && !a.isLinkLocalAddress() && !a.isLoopbackAddress()) {
                            own.add(a);
                        }
                    }
                }
            } catch (final SocketException e) {
                state = "?";
            }
            return new Snapshot(state + " " + own, tunnel && !own.isEmpty(), List.copyOf(own), System.nanoTime());
        }

        /** The address this computer sends from when nobody says which (nothing is sent to find out). */
        private static InetAddress usual() {
            try (DatagramSocket s = new DatagramSocket()) {
                s.connect(new InetSocketAddress(InetAddress.getByAddress(new byte[]{(byte) 142, (byte) 250, 0, 1}), 443));
                final InetAddress a = s.getLocalAddress();
                return a == null || a.isAnyLocalAddress() ? null : a;
            } catch (final IOException | java.io.UncheckedIOException e) {
                return null;                                   // no connection at all
            }
        }

        private static boolean tunnel(final NetworkInterface n) throws SocketException {
            return n.isPointToPoint() || named(TUNNEL, n);
        }

        private static boolean named(final Pattern names, final NetworkInterface n) {
            return names.matcher(n.getName()).find()
                    || n.getDisplayName() != null && names.matcher(n.getDisplayName()).find();
        }
    }
}
