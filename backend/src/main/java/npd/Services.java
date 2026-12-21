package npd;

import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.services.archive.ArchiveService;
import org.schabi.newpipe.extractor.services.home.HomeMediaService;

import java.net.URI;
import java.util.Locale;

/**
 * The services this app shows: YouTube, and from NewPipe Sync on the phone, Home Media (the
 * family's Jellyfin server) and the Internet Archive. The ids are the phone's, so a Home Media
 * or Internet Archive video in a synced playlist is the same row on both.
 */
final class Services {
    static final int YOUTUBE = 0;
    static final int HOME = 5;
    static final int ARCHIVE = 6;

    static final StreamingService YT = ServiceList.YouTube;
    static final HomeMediaService HOME_MEDIA = new HomeMediaService(HOME);
    static final ArchiveService IA = new ArchiveService(ARCHIVE);

    private Services() {
    }

    static StreamingService byId(final int id) {
        return switch (id) {
            case HOME -> HOME_MEDIA;
            case ARCHIVE -> IA;
            default -> YT;
        };
    }

    /** "youtube", "home" or "archive" (the window's names), YouTube for anything else. */
    static StreamingService byName(final String name) {
        if ("home".equals(name)) {
            return HOME_MEDIA;
        }
        if ("archive".equals(name)) {
            return IA;
        }
        return YT;
    }

    static String name(final StreamingService s) {
        return s.getServiceId() == HOME ? "home" : s.getServiceId() == ARCHIVE ? "archive" : "youtube";
    }

    /** Which service a link belongs to: YouTube unless it is Home Media's or archive.org's. */
    static StreamingService forUrl(final String url) {
        return byId(idOf(url));
    }

    static int idOf(final String url) {
        if (url == null) {
            return YOUTUBE;
        }
        if (isArchive(url)) {
            return ARCHIVE;
        }
        if (isHome(url)) {
            return HOME;
        }
        return YOUTUBE;
    }

    static boolean isYouTube(final String url) {
        return idOf(url) == YOUTUBE;
    }

    /**
     * Home Media's links are the Jellyfin web app's own (…/web/#/details?id=…, …/web/#/list?
     * parentId=…), stored with the server's built-in address whichever way it was reached.
     */
    static boolean isHome(final String url) {
        return url.contains("/web/#/details?") || url.contains("/web/#/list?")
                || url.contains("/web/#/home?") || url.contains("/web/#/search?");
    }

    static boolean isArchive(final String url) {
        try {
            final String host = URI.create(url.trim()).getHost();
            if (host == null) {
                return false;
            }
            final String h = host.toLowerCase(Locale.ROOT);
            return h.equals("archive.org") || h.equals("www.archive.org");
        } catch (final IllegalArgumentException e) {
            return false;
        }
    }
}
