package org.schabi.newpipe.extractor.services.home;

import com.grack.nanojson.JsonArray;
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
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.annotation.Nonnull;

/**
 * One Home Media category: Movies (laid out by {@link HomeMovies}), Continue watching (where you stopped, on any device), Courses
 * (each course a playlist, lessons in order), Shows, Music (albums), Playlists (the server's
 * playlists, such as YouTube playlists saved whole) or Recently added.
 */
public class HomeKioskExtractor extends KioskExtractor<InfoItem> {
    static final int PAGE_SIZE = 60;
    static final String PLAYABLE = "Movie,Episode,Video,MusicVideo,Audio,AudioBook";
    private static final Pattern START = Pattern.compile("StartIndex=(\\d+)");

    public HomeKioskExtractor(final StreamingService service, final ListLinkHandler linkHandler,
                              final String kioskId) {
        super(service, linkHandler, kioskId);
    }

    @Override
    public void onFetchPage(@Nonnull final Downloader downloader) {
        // everything is fetched page by page below
    }

    @Nonnull
    @Override
    public String getName() {
        return getId();
    }

    @Nonnull
    @Override
    public InfoItemsPage<InfoItem> getInitialPage() throws IOException, ExtractionException {
        if (HomeMediaConfig.KIOSK_MOVIES.equals(getId())) {
            // Recently added, then each series as one row and the one-off movies, in the
            // category and order chosen on the phone (HomeMovies, MovieShelf)
            return HomeMovies.page(getServiceId());
        }
        if (HomeMediaConfig.KIOSK_COURSES.equals(getId())) {
            final MultiInfoItemsCollector collector = new MultiInfoItemsCollector(getServiceId());
            for (final JsonObject course : courseFolders()) {
                collector.commit(new HomeItems.ListItem(course));
            }
            return new InfoItemsPage<>(collector, null);
        }
        return getPage(new Page(query(getId(), 0)));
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
        return new InfoItemsPage<>(collector, nextPage(page.getUrl(), json, PAGE_SIZE));
    }

    /** The page after {@code url}, or null when {@code json} was the last one. */
    static Page nextPage(final String url, final JsonObject json, final int pageSize) {
        final Matcher m = START.matcher(url);
        if (!m.find()) {
            return null;
        }
        final int next = Integer.parseInt(m.group(1)) + pageSize;
        if (next >= json.getLong("TotalRecordCount", 0)) {
            return null;
        }
        return new Page(url.substring(0, m.start()) + "StartIndex=" + next
                + url.substring(m.end()));
    }

    static String query(final String kioskId, final int start)
            throws IOException, ExtractionException {
        final String common = "/Items?userId=" + HomeMediaConfig.userId() + "&Recursive=true&"
                + HomeItems.FIELDS + "&Limit=" + PAGE_SIZE + "&StartIndex=" + start;
        switch (kioskId) {
            case HomeMediaConfig.KIOSK_MOVIES:
                return common + "&IncludeItemTypes=Movie&SortBy=SortName&SortOrder=Ascending";
            case HomeMediaConfig.KIOSK_SHOWS:
                return common + "&IncludeItemTypes=Series&SortBy=SortName&SortOrder=Ascending";
            case HomeMediaConfig.KIOSK_MUSIC:
                return common + "&IncludeItemTypes=MusicAlbum"
                        + "&SortBy=AlbumArtist,ProductionYear,SortName&SortOrder=Ascending";
            case HomeMediaConfig.KIOSK_PLAYLISTS:
                // the server's own playlists (a YouTube playlist saved whole becomes one), each
                // opening as a NewPipe playlist in its own order (HomePlaylistExtractor)
                return common + "&IncludeItemTypes=Playlist&SortBy=SortName&SortOrder=Ascending";
            case HomeMediaConfig.KIOSK_SAVED: {
                final String lib = savedLibraryId();
                if (lib == null) {
                    throw new ExtractionException("Nothing has been saved from YouTube yet");
                }
                return "/Items?userId=" + HomeMediaConfig.userId() + "&ParentId=" + lib
                        + "&Recursive=true&IncludeItemTypes=Video,Movie&" + HomeItems.FIELDS
                        + "&SortBy=DateCreated,SortName&SortOrder=Descending&Limit=" + PAGE_SIZE
                        + "&StartIndex=" + start;
            }
            case HomeMediaConfig.KIOSK_CONTINUE:
                return "/UserItems/Resume?userId=" + HomeMediaConfig.userId() + "&"
                        + HomeItems.FIELDS + "&Limit=" + PAGE_SIZE + "&StartIndex=" + start
                        + "&MediaTypes=Video";
            case HomeMediaConfig.KIOSK_RECENT:
                return common + "&IncludeItemTypes=Movie,Episode,Video,MusicVideo,Audio"
                        + "&IsFolder=false&SortBy=DateCreated,SortName&SortOrder=Descending";
            default:
                throw new ExtractionException("Unknown home media category: " + kioskId);
        }
    }

    /**
     * The courses: each home-video library is one course (its videos in name order), and a
     * folder inside such a library is a course of its own.
     */
    static List<JsonObject> courseFolders() throws IOException, ExtractionException {
        final String uid = HomeMediaConfig.userId();
        final List<JsonObject> courses = new ArrayList<>();
        final JsonArray views = HomeMediaConfig.items(
                HomeMediaConfig.getJson("/UserViews?userId=" + uid));
        for (final Object o : views) {
            final JsonObject view = (JsonObject) o;
            if (!"homevideos".equals(view.getString("CollectionType", ""))
                    || HomeMediaConfig.SAVED_LIBRARY.equals(view.getString("Name"))) {
                continue;                // saved YouTube videos have a category of their own
            }
            final String id = view.getString("Id", "");
            HomeMediaConfig.rememberParentName(id, view.getString("Name", ""));
            final JsonObject loose = HomeMediaConfig.getJson("/Items?userId=" + uid
                    + "&ParentId=" + id + "&IncludeItemTypes=" + PLAYABLE
                    + "&SortBy=SortName&Limit=1&" + HomeItems.FIELDS.replace("Fields=", "Fields=Path,"));
            final long looseCount = loose.getLong("TotalRecordCount", 0);
            // The library's own folder on disk shows up as a folder too: it is not a course.
            String libraryDir = null;
            if (!HomeMediaConfig.items(loose).isEmpty()) {
                final String path = HomeMediaConfig.items(loose).getObject(0).getString("Path", "");
                final int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
                libraryDir = slash > 0 ? path.substring(0, slash) : null;
            }
            final JsonArray folders = new JsonArray();
            for (final Object k : HomeMediaConfig.items(HomeMediaConfig.getJson("/Items?userId="
                    + uid + "&ParentId=" + id + "&IncludeItemTypes=Folder&SortBy=SortName&"
                    + HomeItems.FIELDS.replace("Fields=", "Fields=Path,")))) {
                final JsonObject folder = (JsonObject) k;
                if (folder.getBoolean("IsFolder") && "Folder".equals(folder.getString("Type"))
                        && !folder.getString("Path", "").equals(libraryDir)) {
                    folders.add(folder);
                }
            }
            if (looseCount > 0) {
                view.put("RecursiveItemCount", looseCount);
                borrowPicture(view, HomeMediaConfig.items(loose));
                courses.add(view);
            }
            for (final Object f : folders) {
                final JsonObject folder = (JsonObject) f;
                HomeMediaConfig.rememberParentName(folder.getString("Id", ""),
                        folder.getString("Name", ""));
                if (!folder.getObject("ImageTags").has("Primary")) {
                    borrowPicture(folder, HomeMediaConfig.items(HomeMediaConfig.getJson(
                            "/Items?userId=" + uid + "&ParentId=" + folder.getString("Id")
                                    + "&Recursive=true&IncludeItemTypes=" + PLAYABLE
                                    + "&SortBy=SortName&Limit=1&" + HomeItems.FIELDS)));
                }
                courses.add(folder);
            }
        }
        return courses;
    }

    /** The "Saved Videos" library's id, or null when there is none. */
    static String savedLibraryId() throws IOException, ExtractionException {
        for (final Object o : HomeMediaConfig.items(HomeMediaConfig.getJson("/UserViews?userId="
                + HomeMediaConfig.userId()))) {
            final JsonObject v = (JsonObject) o;
            if (HomeMediaConfig.SAVED_LIBRARY.equals(v.getString("Name"))) {
                return v.getString("Id");
            }
        }
        return null;
    }

    /** A library has no picture of its own: show its first lesson's. */
    private static void borrowPicture(final JsonObject course, final JsonArray firstLesson) {
        if (course.getObject("ImageTags").has("Primary") || firstLesson.isEmpty()) {
            return;
        }
        final JsonObject lesson = firstLesson.getObject(0);
        final JsonObject tags = lesson.getObject("ImageTags");
        if (tags.has("Primary")) {
            course.put("_PictureItemId", lesson.getString("Id"));
            course.put("_PictureTag", tags.getString("Primary"));
        }
    }
}
