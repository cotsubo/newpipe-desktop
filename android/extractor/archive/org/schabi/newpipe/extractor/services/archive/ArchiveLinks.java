package org.schabi.newpipe.extractor.services.archive;

import org.schabi.newpipe.extractor.exceptions.ParsingException;
import org.schabi.newpipe.extractor.linkhandler.LinkHandlerFactory;
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandlerFactory;
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandlerFactory;
import org.schabi.newpipe.extractor.utils.Utils;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Internet Archive links are archive.org's own, so "Open in browser" and sharing work anywhere:
 * <ul>
 *     <li>an item (a film, a chapter played first): {@code https://archive.org/details/<item>}</li>
 *     <li>one part of it: {@code https://archive.org/details/<item>/<file>} (or {@code /download/…})</li>
 *     <li>all its parts, as a playlist: {@code https://archive.org/download/<item>}</li>
 *     <li>a category (kiosk) and a search: archive.org search pages</li>
 * </ul>
 */
final class ArchiveLinks {
    /** details/embed/download, the item, and maybe a file inside it. */
    private static final Pattern LINK = Pattern.compile(
            "^https?://(?:www\\.)?archive\\.org/(details|embed|download)/([^/?#@][^/?#]*)"
                    + "(?:/([^?#]*))?(?:[?#].*)?$", Pattern.CASE_INSENSITIVE);

    private ArchiveLinks() {
    }

    /** {kind, item, file (or "")}, or null when it is not an archive.org item link. */
    static String[] parse(final String url) {
        if (url == null) {
            return null;
        }
        final Matcher m = LINK.matcher(url.trim());
        if (!m.matches()) {
            return null;
        }
        String file = m.group(3) == null ? "" : decode(m.group(3));
        while (file.endsWith("/")) {
            file = file.substring(0, file.length() - 1);
        }
        return new String[]{m.group(1).toLowerCase(java.util.Locale.ROOT), decode(m.group(2)), file};
    }

    static String decode(final String text) {
        try {
            return URLDecoder.decode(text.replace("+", "%2B"), "UTF-8");
        } catch (final UnsupportedEncodingException | IllegalArgumentException e) {
            return text;
        }
    }

    /** A film or a part: {@code item} or {@code item/file} is its id. */
    static final class Stream extends LinkHandlerFactory {
        static final Stream INSTANCE = new Stream();

        @Override
        public String getId(final String url) throws ParsingException {
            final String[] p = parse(url);
            if (p == null || "download".equals(p[0]) && p[2].isEmpty()) {
                throw new ParsingException("Not an Internet Archive item link: " + url);
            }
            return p[2].isEmpty() ? p[1] : p[1] + "/" + p[2];
        }

        @Override
        public String getUrl(final String id) {
            final int slash = id.indexOf('/');
            return slash < 0 ? ArchiveApi.detailsUrl(id)
                    : ArchiveApi.partUrl(id.substring(0, slash), id.substring(slash + 1));
        }

        @Override
        public boolean onAcceptUrl(final String url) {
            final String[] p = parse(url);
            return p != null && !("download".equals(p[0]) && p[2].isEmpty());
        }
    }

    /** All the parts of an item: {@code https://archive.org/download/<item>}. */
    static final class Playlist extends ListLinkHandlerFactory {
        static final Playlist INSTANCE = new Playlist();

        @Override
        public String getId(final String url) throws ParsingException {
            final String[] p = parse(url);
            if (p == null || !"download".equals(p[0]) || !p[2].isEmpty()) {
                throw new ParsingException("Not an Internet Archive list link: " + url);
            }
            return p[1];
        }

        @Override
        public String getUrl(final String id, final List<String> contentFilter,
                             final String sortFilter) {
            return ArchiveApi.listUrl(id);
        }

        @Override
        public boolean onAcceptUrl(final String url) {
            final String[] p = parse(url);
            return p != null && "download".equals(p[0]) && p[2].isEmpty();
        }
    }

    /** A category: archive.org's search page for it. */
    static final class Kiosk extends ListLinkHandlerFactory {
        static final Kiosk INSTANCE = new Kiosk();

        @Override
        public String getId(final String url) throws ParsingException {
            for (final ArchiveKioskExtractor.Category c : ArchiveKioskExtractor.CATEGORIES) {
                if (c.url().equals(url)) {
                    return c.name;
                }
            }
            throw new ParsingException("Not an Internet Archive category: " + url);
        }

        @Override
        public String getUrl(final String id, final List<String> contentFilter,
                             final String sortFilter) throws ParsingException {
            final ArchiveKioskExtractor.Category c = ArchiveKioskExtractor.category(id);
            if (c == null) {
                throw new ParsingException("No Internet Archive category " + id);
            }
            return c.url();
        }

        @Override
        public boolean onAcceptUrl(final String url) {
            try {
                getId(url);
                return true;
            } catch (final ParsingException e) {
                return false;
            }
        }
    }

    /** A search; the filters choose where to look (public domain first). */
    static final class Search extends SearchQueryHandlerFactory {
        static final Search INSTANCE = new Search();
        static final String PUBLIC_DOMAIN = "Public domain";
        static final String FILMS = "Films";
        static final String AUDIOBOOKS = "Audiobooks";
        static final String RADIO = "Old-time radio";
        static final String EVERYTHING = "All of archive.org";

        @Override
        public String getUrl(final String query, final List<String> contentFilter,
                             final String sortFilter) {
            return ArchiveApi.SITE + "/search?query=" + Utils.encodeUrlUtf8(query);
        }

        @Override
        public String getSearchString(final String url) {
            final int at = url.indexOf("query=");
            if (at < 0) {
                return "";
            }
            final int end = url.indexOf('&', at);
            return decode(url.substring(at + 6, end < 0 ? url.length() : end).replace('+', ' '));
        }

        @Override
        public String[] getAvailableContentFilter() {
            return new String[]{PUBLIC_DOMAIN, FILMS, AUDIOBOOKS, RADIO, EVERYTHING};
        }

        @Override
        public String[] getAvailableSortFilter() {
            return new String[0];
        }

        /** Where a filter looks: archive.org's own public-domain collections, or everything. */
        static String scope(final String filter) {
            switch (filter == null ? PUBLIC_DOMAIN : filter) {
                case FILMS:
                    return "mediatype:movies AND collection:(" + ArchiveApi.PD_FILMS + ") AND "
                            + ArchiveApi.OLD_FILMS + " AND " + ArchiveApi.CLEAN;
                case AUDIOBOOKS:
                    return "mediatype:audio AND collection:librivoxaudio AND " + ArchiveApi.HAS_FILES;
                case RADIO:
                    return "mediatype:audio AND collection:oldtimeradio AND " + ArchiveApi.HAS_FILES;
                case EVERYTHING:
                    return "mediatype:(movies OR audio) AND " + ArchiveApi.HAS_FILES;
                default:
                    return ArchiveApi.PUBLIC_DOMAIN;
            }
        }
    }
}
