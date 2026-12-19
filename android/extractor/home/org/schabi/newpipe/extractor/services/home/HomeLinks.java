package org.schabi.newpipe.extractor.services.home;

import org.schabi.newpipe.extractor.exceptions.ParsingException;
import org.schabi.newpipe.extractor.linkhandler.LinkHandlerFactory;
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandlerFactory;
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandlerFactory;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Home Media links are the server's own web-app links, so "Open in browser" and sharing open
 * the same thing in Jellyfin's web page:
 * <ul>
 *     <li>a movie, episode, lesson or song: {@code <server>/web/#/details?id=<item id>}</li>
 *     <li>a course, show, collection or album (a playlist): {@code <server>/web/#/list?parentId=<id>}</li>
 *     <li>a category (kiosk): {@code <server>/web/#/home?category=<name>}</li>
 *     <li>a search: {@code <server>/web/#/search?query=<words>}</li>
 * </ul>
 */
final class HomeLinks {
    private static final Pattern ID = Pattern.compile("[0-9a-fA-F]{32}");

    private HomeLinks() {
    }

    static boolean isId(final String id) {
        return id != null && ID.matcher(id).matches();
    }

    static final class Stream extends LinkHandlerFactory {
        static final Stream INSTANCE = new Stream();

        @Override
        public String getId(final String url) throws ParsingException {
            final String id = HomeMediaConfig.fragmentParam(url, "id");
            if (!isId(id)) {
                throw new ParsingException("Not a home media link: " + url);
            }
            return id.toLowerCase();
        }

        @Override
        public String getUrl(final String id) {
            return HomeMediaConfig.itemUrl(id);
        }

        @Override
        public boolean onAcceptUrl(final String url) {
            return url.contains("/web/#/details?") && HomeMediaConfig.isOurs(url)
                    && isId(HomeMediaConfig.fragmentParam(url, "id"));
        }
    }

    static final class Playlist extends ListLinkHandlerFactory {
        static final Playlist INSTANCE = new Playlist();

        @Override
        public String getId(final String url) throws ParsingException {
            final String id = HomeMediaConfig.fragmentParam(url, "parentId");
            if (!isId(id)) {
                throw new ParsingException("Not a home media list link: " + url);
            }
            return id.toLowerCase();
        }

        @Override
        public String getUrl(final String id, final List<String> contentFilter,
                             final String sortFilter) {
            return HomeMediaConfig.listUrl(id);
        }

        @Override
        public boolean onAcceptUrl(final String url) {
            return url.contains("/web/#/list?") && HomeMediaConfig.isOurs(url)
                    && isId(HomeMediaConfig.fragmentParam(url, "parentId"));
        }
    }

    static final class Kiosk extends ListLinkHandlerFactory {
        static final Kiosk INSTANCE = new Kiosk();

        @Override
        public String getId(final String url) throws ParsingException {
            final String name = HomeMediaConfig.fragmentParam(url, "category");
            if (name == null || !HomeMediaConfig.ALL_KIOSKS.contains(name)) {
                throw new ParsingException("Not a home media category link: " + url);
            }
            return name;
        }

        @Override
        public String getUrl(final String id, final List<String> contentFilter,
                             final String sortFilter) {
            return HomeMediaConfig.kioskUrl(id);
        }

        @Override
        public boolean onAcceptUrl(final String url) {
            try {
                getId(url);
                return url.contains("/web/#/home?") && HomeMediaConfig.isOurs(url);
            } catch (final ParsingException e) {
                return false;
            }
        }
    }

    static final class Search extends SearchQueryHandlerFactory {
        static final Search INSTANCE = new Search();
        static final String ALL = "all";
        static final String VIDEOS = "videos";
        static final String PLAYLISTS = "playlists";
        static final String TRACKS = "tracks";

        @Override
        public String getUrl(final String query, final List<String> contentFilter,
                             final String sortFilter) {
            final String filter = contentFilter == null || contentFilter.isEmpty()
                    ? ALL : contentFilter.get(0);
            return HomeMediaConfig.searchUrl(query) + (ALL.equals(filter) ? "" : "&type=" + filter);
        }

        @Override
        public String getSearchString(final String url) {
            final String q = HomeMediaConfig.fragmentParam(url, "query");
            return q == null ? "" : q;
        }

        @Override
        public String[] getAvailableContentFilter() {
            return new String[]{ALL, VIDEOS, PLAYLISTS, TRACKS};
        }

        @Override
        public String[] getAvailableSortFilter() {
            return new String[0];
        }
    }
}
