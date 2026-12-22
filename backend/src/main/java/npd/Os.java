package npd;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;

/** What differs between the Mac, Windows and Linux: opening things, folders, names, file swaps. */
final class Os {
    private static final String NAME = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    static final boolean MAC = NAME.contains("mac");
    static final boolean WINDOWS = NAME.startsWith("windows");

    private Os() {
    }

    /** As the window's pages know it (Settings hides what a system doesn't have). */
    static String platform() {
        return MAC ? "mac" : WINDOWS ? "windows" : "linux";
    }

    /** How the home media server's list of devices names this one. */
    static String deviceName() {
        return MAC ? "Mac" : WINDOWS ? "Windows PC" : "Linux computer";
    }

    /** This computer in a sentence: "this Mac", "this PC". */
    static String here() {
        return MAC ? "this Mac" : WINDOWS ? "this PC" : "this computer";
    }

    static String hereCapital() {
        return "T" + here().substring(1);
    }

    /** Where the library is kept when the window doesn't say. */
    static Path dataDir() {
        final Path home = Path.of(System.getProperty("user.home"));
        if (MAC) {
            return home.resolve("Library/Application Support/NewPipe Desktop");
        }
        if (WINDOWS) {
            // The window names the folder this way and not on the command line, which Java reads
            // in the system's old code page: a user name outside it would arrive garbled.
            final String chosen = System.getenv("NPD_DATA_DIR");
            if (chosen != null && !chosen.isBlank()) {
                return Path.of(chosen);
            }
            final String local = System.getenv("LOCALAPPDATA");
            return (local == null || local.isBlank() ? home.resolve("AppData\\Local") : Path.of(local))
                    .resolve("NewPipe Desktop");
        }
        final String xdg = System.getenv("XDG_DATA_HOME");
        return (xdg == null || xdg.isEmpty() ? home.resolve(".local/share") : Path.of(xdg)).resolve("newpipe-desktop");
    }

    /** Windows: the Downloads folder the window looked up (people move it to another drive). */
    static Path windowsDownloads() {
        final String d = System.getenv("NPD_DOWNLOADS");
        return d == null || d.isBlank() ? null : Path.of(d);
    }

    /** Open a file or folder with the app the system uses for it. */
    static void open(final Path p) throws IOException {
        start(openCommand(p.toString()));
    }

    /** Open a web or mail address in the browser or mail app. */
    static void openUrl(final String url) throws IOException {
        start(openCommand(url));
    }

    /** Show a file in Finder or File Explorer; on Linux, open its folder. */
    static void reveal(final Path file) throws IOException {
        start(revealCommand(file));
    }

    // (not "cmd /c start": cmd would act on the & and % that web addresses are full of)
    static List<String> openCommand(final String what) {
        return MAC ? List.of("open", what)
                : WINDOWS ? List.of("rundll32", "url.dll,FileProtocolHandler", what)
                : List.of("xdg-open", what);
    }

    static List<String> revealCommand(final Path file) {
        return MAC ? List.of("open", "-R", file.toString())
                : WINDOWS ? List.of("explorer.exe", "/select,", file.toString())
                : List.of("xdg-open", file.getParent().toString());
    }

    private static void start(final List<String> cmd) throws IOException {
        new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
    }

    /**
     * Put a freshly written file in another's place in one step. On Windows that is refused while
     * a virus scanner or the search indexer has either open, which lasts a moment: try again.
     */
    static void replace(final Path from, final Path to) throws IOException {
        for (int i = 0; ; i++) {
            try {
                Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                return;
            } catch (final AccessDeniedException e) {
                if (!WINDOWS || i >= 20) {
                    throw e;
                }
                try {
                    Thread.sleep(50);
                } catch (final InterruptedException stop) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    /** Names Windows keeps for devices ("con", "com1"), with any extension: no file can have them. */
    static boolean reservedName(final String name) {
        final int dot = name.indexOf('.');
        final String s = (dot < 0 ? name : name.substring(0, dot)).strip().toUpperCase(Locale.ROOT);
        return s.matches("CON|PRN|AUX|NUL|(COM|LPT)[1-9¹²³]");
    }
}
