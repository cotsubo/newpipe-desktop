package org.schabi.newpipe.extractor.services.home;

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
import java.util.Locale;

import javax.annotation.Nonnull;

/** Searches movies, shows, lessons, albums, playlists and songs on the home media server. */
public class HomeSearchExtractor extends SearchExtractor {

    public HomeSearchExtractor(final StreamingService service,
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

    private String filter() {
        final List<String> filters = getLinkHandler().getContentFilters();
        return filters == null || filters.isEmpty() ? HomeLinks.Search.ALL : filters.get(0);
    }

    @Nonnull
    @Override
    public InfoItemsPage<InfoItem> getInitialPage() throws IOException, ExtractionException {
        final String types;
        switch (filter()) {
            case HomeLinks.Search.VIDEOS:
                types = "Movie,Episode,Video,MusicVideo";
                break;
            case HomeLinks.Search.PLAYLISTS:
                types = "Series,BoxSet,MusicAlbum,Playlist";
                break;
            case HomeLinks.Search.TRACKS:
                types = "Audio,AudioBook";
                break;
            default:
                types = "Movie,Series,BoxSet,Episode,Video,MusicVideo,MusicAlbum,Playlist,Audio,"
                        + "AudioBook";
        }
        final String url = "/Items?userId=" + HomeMediaConfig.userId() + "&Recursive=true"
                + "&SearchTerm=" + Utils.encodeUrlUtf8(getSearchString())
                + "&IncludeItemTypes=" + types + "&" + HomeItems.FIELDS
                + "&Limit=" + HomeKioskExtractor.PAGE_SIZE + "&StartIndex=0";
        final InfoItemsPage<InfoItem> page = getPage(new Page(url));
        final String f = filter();
        if (!HomeLinks.Search.ALL.equals(f) && !HomeLinks.Search.PLAYLISTS.equals(f)) {
            return page;
        }
        // Courses (libraries) are not found by the server's search: match their names here.
        final MultiInfoItemsCollector courses = new MultiInfoItemsCollector(getServiceId());
        final String q = getSearchString().toLowerCase(Locale.ROOT).trim();
        for (final JsonObject course : HomeKioskExtractor.courseFolders()) {
            if (!q.isEmpty() && course.getString("Name", "").toLowerCase(Locale.ROOT)
                    .contains(q)) {
                courses.commit(new HomeItems.ListItem(course));
            }
        }
        if (courses.getItems().isEmpty()) {
            return page;
        }
        final List<InfoItem> all = new java.util.ArrayList<>(courses.getItems());
        all.addAll(page.getItems());
        return new InfoItemsPage<>(all, page.getNextPage(), page.getErrors());
    }

    @Override
    public InfoItemsPage<InfoItem> getPage(final Page page)
            throws IOException, ExtractionException {
        if (page == null || Utils.isNullOrEmpty(page.getUrl())) {
            throw new IllegalArgumentException("Page doesn't contain an URL");
        }
        final JsonObject json = HomeMediaConfig.getJson(page.getUrl());
        final MultiInfoItemsCollector collector = new MultiInfoItemsCollector(getServiceId());
        HomeItems.collect(collector, HomeMediaConfig.items(json), null);
        return new InfoItemsPage<>(collector, HomeKioskExtractor.nextPage(page.getUrl(), json,
                HomeKioskExtractor.PAGE_SIZE));
    }
}
