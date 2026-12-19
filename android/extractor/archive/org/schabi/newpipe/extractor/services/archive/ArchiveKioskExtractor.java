package org.schabi.newpipe.extractor.services.archive;

import com.grack.nanojson.JsonObject;

import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.MultiInfoItemsCollector;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.kiosk.KioskExtractor;
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler;
import org.schabi.newpipe.extractor.utils.Utils;

import java.io.IOException;
import java.util.List;

import javax.annotation.Nonnull;

/**
 * One Internet Archive category, most watched (or listened to) first: archive.org's own
 * public-domain collections of films, LibriVox audiobooks, old-time radio, TV and cartoons.
 */
public class ArchiveKioskExtractor extends KioskExtractor<InfoItem> {

    /** A category: its name, what it searches for, its order, and whether items are playlists. */
    static final class Category {
        final String name;
        final String query;
        final String sort;
        final boolean lists;

        Category(final String name, final String query, final String sort, final boolean lists) {
            this.name = name;
            this.query = query;
            this.sort = sort;
            this.lists = lists;
        }

        String url() {
            return ArchiveApi.SITE + "/search?query=" + Utils.encodeUrlUtf8(query) + "&sort=-"
                    + sort.split(" ")[0];
        }
    }

    private static final String FILMS = " AND mediatype:movies AND " + ArchiveApi.OLD_FILMS
            + " AND " + ArchiveApi.CLEAN;
    static final List<Category> CATEGORIES = List.of(
            // the best-liked classics (ten or more reviews), not the most downloaded: that list
            // is led by 1930s-60s exploitation films
            new Category("Feature films", "collection:feature_films AND num_reviews:[10 TO 10000000]"
                    + FILMS, "avg_rating desc", false),
            new Category("Audiobooks", "collection:librivoxaudio AND mediatype:audio AND "
                    + ArchiveApi.HAS_FILES, "downloads desc", true),
            new Category("Old-time radio", "collection:oldtimeradio AND mediatype:audio AND "
                    + ArchiveApi.HAS_FILES, "downloads desc", true),
            new Category("Classic TV", "collection:classic_tv" + FILMS, "downloads desc", false),
            new Category("Cartoons", "collection:animationandcartoons" + FILMS, "downloads desc",
                    false),
            new Category("Silent films", "collection:silent_films" + FILMS, "downloads desc",
                    false),
            new Category("Educational films", "collection:prelinger" + FILMS, "downloads desc",
                    false),
            new Category("Recently added", ArchiveApi.PUBLIC_DOMAIN, "publicdate desc", false));

    static Category category(final String name) {
        for (final Category c : CATEGORIES) {
            if (c.name.equals(name)) {
                return c;
            }
        }
        return null;
    }

    public ArchiveKioskExtractor(final StreamingService service, final ListLinkHandler linkHandler,
                                 final String kioskId) {
        super(service, linkHandler, kioskId);
    }

    @Override
    public void onFetchPage(@Nonnull final Downloader downloader) {
        // fetched page by page below
    }

    @Nonnull
    @Override
    public String getName() {
        return getId();
    }

    @Nonnull
    @Override
    public InfoItemsPage<InfoItem> getInitialPage() throws IOException, ExtractionException {
        final Category c = category(getId());
        if (c == null) {
            throw new ExtractionException("No Internet Archive category " + getId());
        }
        return getPage(new Page(ArchiveApi.searchUrl(c.query, c.sort, 1)));
    }

    @Override
    public InfoItemsPage<InfoItem> getPage(final Page page) throws IOException, ExtractionException {
        if (page == null || Utils.isNullOrEmpty(page.getUrl())) {
            throw new IllegalArgumentException("Page doesn't contain an URL");
        }
        final Category c = category(getId());
        final JsonObject json = ArchiveApi.getJson(page.getUrl());
        final MultiInfoItemsCollector collector = new MultiInfoItemsCollector(getServiceId());
        ArchiveItems.collect(collector, ArchiveApi.docs(json), c != null && c.lists);
        final Page next = ArchiveApi.hasMore(page.getUrl(), json) ? new Page(ArchiveApi.withPage(
                page.getUrl(), ArchiveApi.pageOf(page.getUrl()) + 1)) : null;
        return new InfoItemsPage<>(collector, next);
    }
}
