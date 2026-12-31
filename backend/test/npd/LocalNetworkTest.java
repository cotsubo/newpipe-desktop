package npd;

import org.schabi.newpipe.extractor.exceptions.ExtractionException;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * What Home Media says when its server can't be reached: join your home Wi-Fi, or, when macOS
 * refuses NewPipe the home network (the window tells the engine), where to allow it.
 * No server: the only address is one where nothing answers.
 * Run: bash backend/test/run.sh
 */
public final class LocalNetworkTest {
    private static int failed;
    private static int passed;

    private LocalNetworkTest() {
    }

    public static void main(final String[] args) throws Exception {
        final Path dir = Files.createTempDirectory("npd-lan");
        Files.writeString(dir.resolve("home-media.json"),
                "{\"token\":\"t\",\"userId\":\"u\",\"serverId\":\"nobody\",\"lan\":\"http://127.0.0.1:9\"}");
        final HomeMedia home = new HomeMedia(dir, null);
        try {
            check("nothing known: the home Wi-Fi", said(home).contains("Join your home Wi-Fi"), true);
            home.refused(true);
            final String refused = said(home);
            check("refused: macOS, not the Wi-Fi", refused.contains("macOS is keeping NewPipe off")
                    && !refused.contains("Join your home Wi-Fi"), true);
            check("refused: where to allow it", refused.contains("Privacy & Security > Local Network"), true);
            check("refused: still says what it is about", refused.startsWith("Can't reach your home media server. "), true);
            home.refused(false);
            check("allowed again: the home Wi-Fi", said(home).contains("Join your home Wi-Fi"), true);
        } finally {
            Files.deleteIfExists(dir.resolve("home-media.json"));
            Files.deleteIfExists(dir);
        }
        System.out.println("local network: " + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static String said(final HomeMedia home) {
        try {
            return "it answered at " + home.address();
        } catch (final ExtractionException e) {
            return e.getMessage();
        }
    }

    private static void check(final String what, final Object got, final Object wanted) {
        if (wanted.equals(got)) {
            passed++;
        } else {
            failed++;
            System.out.println("FAILED " + what + ": " + got + ", not " + wanted);
        }
    }
}
