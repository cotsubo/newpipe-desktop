package npd;

import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.localization.ContentCountry;
import org.schabi.newpipe.extractor.localization.Localization;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Starts the app's engine: NewPipe's extractor, the library and the local server. The window
 * (GTK on Linux, Cocoa on the Mac) starts this, reads the address it prints, and shows it.
 */
public final class Main {
    private Main() {
    }

    static Path defaultDataDir() {
        final Path home = Path.of(System.getProperty("user.home"));
        if (System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("mac")) {
            return home.resolve("Library/Application Support/NewPipe Desktop");
        }
        final String xdg = System.getenv("XDG_DATA_HOME");
        return (xdg == null || xdg.isEmpty() ? home.resolve(".local/share") : Path.of(xdg))
                .resolve("newpipe-desktop");
    }

    public static void main(final String[] args) throws Exception {
        // a request that hasn't fully arrived after a minute is dropped: a phone that leaves the
        // network halfway through one would otherwise hold its connection open for good (this
        // engine's own requests are small and local; set before any server starts)
        if (System.getProperty("sun.net.httpserver.maxReqTime") == null) {
            System.setProperty("sun.net.httpserver.maxReqTime", "60");
        }
        Path dataDir = defaultDataDir();
        Path devWeb = null;
        int port = 47318;
        boolean watchStdin = true;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--data-dir" -> dataDir = Path.of(args[++i]);
                case "--port" -> port = Integer.parseInt(args[++i]);
                case "--dev-web" -> devWeb = Path.of(args[++i]);
                case "--no-stdin-watch" -> watchStdin = false;
                case "--version" -> {
                    System.out.println(Server.VERSION);
                    return;
                }
                default -> {
                    System.err.println("unknown option " + args[i]);
                    System.exit(2);
                }
            }
        }
        Files.createDirectories(dataDir);
        final Path nativeDir = dataDir.resolve("native");
        Files.createDirectories(nativeDir);
        System.setProperty("org.sqlite.tmpdir", nativeDir.toString());

        final Settings settings = new Settings(dataDir.resolve("settings.json"));
        final HttpDownloader downloader = new HttpDownloader();
        downloader.setRestrictedMode(settings.bool("restricted"));
        NewPipe.init(downloader, new Localization("en", "US"), new ContentCountry("US"));
        Server.applyLocalization(settings);

        final Db db = Db.open(dataDir.resolve("newpipe.db"));
        final Server server = new Server(db, settings, downloader, dataDir, devWeb);
        final String url = server.start(port);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop();
            db.close();
        }));
        System.out.println("NPD_READY " + url);
        System.out.flush();
        server.startBackground();

        if (watchStdin) {
            // The window holds our stdin open; when it closes (window quit or crashed), stop.
            final Thread t = new Thread(() -> {
                try (InputStream in = System.in) {
                    while (in.read() >= 0) {
                        // ignore anything sent
                    }
                } catch (final Exception ignored) {
                    // treat as closed
                }
                System.exit(0);
            }, "stdin-watch");
            t.setDaemon(false);
            t.start();
        } else {
            Thread.currentThread().join();
        }
    }
}
