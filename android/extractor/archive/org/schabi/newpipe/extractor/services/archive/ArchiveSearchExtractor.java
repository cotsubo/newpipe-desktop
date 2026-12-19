package org.schabi.newpipe.extractor.services.archive;

import com.grack.nanojson.JsonObject;

import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.MetaInfo;
import org.schabi.newpipe.extractor.MultiInfoItemsCollector;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler;
import org.schabi.newpipe.extractor.search.SearchExtractor;
import org.schabi.newpipe.extractor.utils.Utils;

import java.io.IOException;
import java.util.List;

import javax.annotation.Nonnull;

/**
 * Searches the Internet Archive, by default only its own public-domain collections. archive.org
 * ranks plain searches poorly (any word anywhere in a description counts), so this looks in two
 * steps, each most popular first: titles and creators that have every word, then everything
 * else that matches.
 */
public class ArchiveSearchExtractor extends SearchExtractor {
    private static final String TITLES = "titles";
    private static final String OTHERS = "others";
    private static final String SORT = "downloads desc";

    public ArchiveSearchExtractor(final StreamingService service,
                                  final SearchQueryHandler linkHandler) {
        super(service, linkHandler);
    }

    @Override
    public void onFetchPage(@Nonnull final Downloader downloader) {
        // fetched page by page below
    }

    @Nonnull
    @Override
    public String getSearchSuggestion() {
        return "";
    }

    @Override
    public boolean isCorrectedSearch() {
        return false;
    }

    @Nonnull
    @Override
    public List<MetaInfo> getMetaInfo() {
        return List.of();
    }

    private String scope() {
        final List<String> filters = getLinkHandler().getContentFilters();
        return ArchiveLinks.Search.scope(filters == null || filters.isEmpty() ? null
                : filters.get(0));
    }

    private boolean audiobooksOnly() {
        final List<String> filters = getLinkHandler().getContentFilters();
        return filters != null && !filters.isEmpty()
                && (ArchiveLinks.Search.AUDIOBOOKS.equals(filters.get(0))
                || ArchiveLinks.Search.RADIO.equals(filters.get(0)));
    }

    /** The search URL of one step, page 1. */
    private String stepUrl(final String step) {
        final List<String> words = ArchiveApi.words(getSearchString());
        final String titles = ArchiveApi.titleOrCreator(words);
        final String query = TITLES.equals(step)
                ? "(" + titles + ") AND " + scope()
                : "(" + String.join(" ", words) + ") AND NOT (" + titles + ") AND " + scope();
        return ArchiveApi.searchUrl(query, SORT, 1);
    }

    @Nonnull
    @Override
    public InfoItemsPage<InfoItem> getInitialPage() throws IOException, ExtractionException {
        if (ArchiveApi.words(getSearchString()).isEmpty()) {
            return InfoItemsPage.emptyPage();
        }
        return getPage(new Page(stepUrl(TITLES), TITLES));
    }

    @Override
    public InfoItemsPage<InfoItem> getPage(final Page page) throws IOException, ExtractionException {
        if (page == null || Utils.isNullOrEmpty(page.getUrl())) {
            throw new IllegalArgumentException("Page doesn't contain an URL");
        }
        final MultiInfoItemsCollector collector = new MultiInfoItemsCollector(getServiceId());
        final JsonObject json = ArchiveApi.getJson(page.getUrl());
        ArchiveItems.collect(collector, ArchiveApi.docs(json), audiobooksOnly());
        if (ArchiveApi.hasMore(page.getUrl(), json)) {
            return new InfoItemsPage<>(collector, new Page(ArchiveApi.withPage(page.getUrl(),
                    ArchiveApi.pageOf(page.getUrl()) + 1), page.getId()));
        }
        if (TITLES.equals(page.getId())) {   // titles done: carry on with everything else
            final String others = stepUrl(OTHERS);
            final JsonObject more = ArchiveApi.getJson(others);
            ArchiveItems.collect(collector, ArchiveApi.docs(more), audiobooksOnly());
            return new InfoItemsPage<>(collector, ArchiveApi.hasMore(others, more)
                    ? new Page(ArchiveApi.withPage(others, 2), OTHERS) : null);
        }
        return new InfoItemsPage<>(collector, null);
    }
}
