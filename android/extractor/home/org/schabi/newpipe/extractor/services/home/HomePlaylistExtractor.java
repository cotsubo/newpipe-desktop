package org.schabi.newpipe.extractor.services.home;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;

import org.schabi.newpipe.extractor.Image;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler;
import org.schabi.newpipe.extractor.playlist.PlaylistExtractor;
import org.schabi.newpipe.extractor.stream.Description;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamInfoItemsCollector;
import org.schabi.newpipe.extractor.utils.Utils;

import java.io.IOException;
import java.util.List;

import javax.annotation.Nonnull;

/**
 * A course, show, season, collection, album or playlist, played as a NewPipe playlist in its
 * natural order: lessons by name (chapter number), episodes by season and number, a collection's
 * movies by release date, an album's songs by disc and track, a playlist's items as it has them
 * (a YouTube playlist saved whole keeps YouTube's order).
 */
public class HomePlaylistExtractor extends PlaylistExtractor {
    private static final int PAGE_SIZE = 100;
    private JsonObject parent;
    private long count = -1;
    private List<Image> firstPicture = List.of();

    public HomePlaylistExtractor(final StreamingService service,
                                 final ListLinkHandler linkHandler) {
        super(service, linkHandler);
    }

    @Override
    public void onFetchPage(@Nonnull final Downloader downloader)
            throws IOException, ExtractionException {
        if (isRecentMovies()) {
            parent = new JsonObject();
            parent.put("Id", HomeMediaConfig.RECENT_MOVIES_ID);
            parent.put("Name", "Recently added movies");
            parent.put("Type", "RecentMovies");
            parent.put("Overview", "The newest movies first.");
            count = Math.min(HomeMovies.RECENT_SHOWN, HomeMediaConfig.getJson("/Items?userId="
                    + HomeMediaConfig.userId() + "&Recursive=true&IncludeItemTypes=Movie&Limit=0")
                    .getLong("TotalRecordCount", 0));
            return;
        }
        parent = HomeMediaConfig.getJson("/Items/" + getId() + "?userId="
                + HomeMediaConfig.userId() + "&" + HomeItems.FIELDS);
        HomeMediaConfig.rememberParentName(getId(), parent.getString("Name", ""));
        // a playlist or a movie series: a video can be taken out of it (HomeLibrary)
        HomeLibrary.rememberListType(getId(), parent.getString("Type", ""));
        count = HomeMediaConfig.getJson(childrenQuery(0).replace("&Limit=" + PAGE_SIZE,
                "&Limit=0")).getLong("TotalRecordCount", -1);
    }

    @Nonnull
    @Override
    public String getName() {
        return parent.getString("Name", "");
    }

    @Nonnull
    @Override
    public List<Image> getThumbnails() {
        final List<Image> own = HomeItems.images(parent, true);
        return own.isEmpty() ? firstPicture : own;
    }

    @Override
    public String getUploaderUrl() {
        return null;
    }

    @Override
    public String getUploaderName() {
        return new HomeItems.ListItem(parent).getUploaderName();
    }

    @Nonnull
    @Override
    public List<Image> getUploaderAvatars() {
        return List.of();
    }

    @Override
    public boolean isUploaderVerified() {
        return false;
    }

    @Override
    public long getStreamCount() {
        return count;
    }

    @Nonnull
    @Override
    public Description getDescription() {
        return Description.of(parent.getString("Overview", ""), Description.Type.PLAIN_TEXT);
    }

    @Nonnull
    @Override
    public InfoItemsPage<StreamInfoItem> getInitialPage() throws IOException, ExtractionException {
        if (isRecentMovies()) {
            // Movies' "Recently added": the newest movies, one page of them
            final JsonArray items = HomeMediaConfig.items(HomeMediaConfig.getJson("/Items?userId="
                    + HomeMediaConfig.userId() + "&Recursive=true&IncludeItemTypes=Movie"
                    + "&SortBy=DateCreated,SortName&SortOrder=Descending&" + HomeItems.FIELDS
                    + "&Limit=" + HomeMovies.RECENT_SHOWN));
            if (!items.isEmpty()) {
                firstPicture = HomeItems.images(items.getObject(0), true);
            }
            final StreamInfoItemsCollector collector =
                    new StreamInfoItemsCollector(getServiceId());
            HomeItems.collectStreams(collector, items, null);
            return new InfoItemsPage<>(collector, null);
        }
        return getPage(new Page(childrenQuery(0)));
    }

    private boolean isRecentMovies() {
        return HomeMediaConfig.RECENT_MOVIES_ID.equals(getLinkHandler().getId());
    }

    @Override
    public InfoItemsPage<StreamInfoItem> getPage(final Page page)
            throws IOException, ExtractionException {
        if (page == null || Utils.isNullOrEmpty(page.getUrl())) {
            throw new IllegalArgumentException("Page doesn't contain an URL");
        }
        final JsonObject json = HomeMediaConfig.getJson(page.getUrl());
        count = json.getLong("TotalRecordCount", count);
        final JsonArray items = HomeMediaConfig.items(json);
        if (firstPicture.isEmpty() && !items.isEmpty()) {
            firstPicture = HomeItems.images(items.getObject(0), true);
        }
        final StreamInfoItemsCollector collector = new StreamInfoItemsCollector(getServiceId());
        HomeItems.collectStreams(collector, items, courseName());
        final Page next = HomeKioskExtractor.nextPage(page.getUrl(), json, PAGE_SIZE);
        return new InfoItemsPage<>(collector, next);
    }

    /**
     * Lessons show the course's name under their title; songs and episodes show their own.
     * NewPipe asks a new extractor, which has read nothing yet, for every page after the first:
     * that one goes by what was remembered when the list was opened, and reads the list itself
     * only when nothing was (the app was restarted in between).
     */
    private String courseName() throws IOException, ExtractionException {
        if (parent == null && HomeLibrary.listType(getId()) == null) {
            fetchPage();
        }
        final String type = parent == null ? HomeLibrary.listType(getId())
                : parent.getString("Type", "");
        if (!"CollectionFolder".equals(type) && !"Folder".equals(type)
                && !"UserView".equals(type)) {
            return null;
        }
        return parent == null ? HomeMediaConfig.parentName(getId()) : parent.getString("Name", "");
    }

    private String childrenQuery(final int start) {
        final String type = parent.getString("Type", "");
        final String sort;
        switch (type) {
            case "Series":
            case "Season":
                sort = "ParentIndexNumber,IndexNumber,SortName";
                break;
            case "MusicAlbum":
                sort = "ParentIndexNumber,IndexNumber,SortName";
                break;
            case "BoxSet":
                sort = "PremiereDate,ProductionYear,SortName";
                break;
            default:
                sort = "SortName";
        }
        if ("Playlist".equals(type)) {
            return "/Playlists/" + getIdSafe() + "/Items?userId=" + HomeMediaConfig.userId()
                    + "&" + HomeItems.FIELDS + "&Limit=" + PAGE_SIZE + "&StartIndex=" + start;
        }
        return "/Items?userId=" + HomeMediaConfig.userId() + "&ParentId=" + getIdSafe()
                + "&Recursive=true&IsFolder=false"
                + "&IncludeItemTypes=Movie,Episode,Video,MusicVideo,Audio,AudioBook"
                + "&SortBy=" + sort + "&SortOrder=Ascending&" + HomeItems.FIELDS
                + "&Limit=" + PAGE_SIZE + "&StartIndex=" + start;
    }

    private String getIdSafe() {
        return parent.getString("Id", "");
    }
}
