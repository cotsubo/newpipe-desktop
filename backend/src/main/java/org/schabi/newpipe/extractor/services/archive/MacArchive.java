package org.schabi.newpipe.extractor.services.archive;

import java.util.ArrayList;
import java.util.List;

/**
 * NewPipe Desktop's door into the Internet Archive service (NewPipe Sync's code, shared as it
 * is). Only in the Mac engine (backend/), in the service's package for its package-private list.
 */
public final class MacArchive {
    private MacArchive() {
    }

    /** The categories in NewPipe Sync's order (Feature films first). */
    public static List<String> categories() {
        final List<String> names = new ArrayList<>();
        for (final ArchiveKioskExtractor.Category c : ArchiveKioskExtractor.CATEGORIES) {
            names.add(c.name);
        }
        return names;
    }
}
