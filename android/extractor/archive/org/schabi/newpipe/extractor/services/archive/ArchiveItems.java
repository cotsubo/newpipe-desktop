package org.schabi.newpipe.extractor.services.archive;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;

import org.schabi.newpipe.extractor.Image;
import org.schabi.newpipe.extractor.MultiInfoItemsCollector;
import org.schabi.newpipe.extractor.localization.DateWrapper;
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItemExtractor;
import org.schabi.newpipe.extractor.stream.StreamInfoItemExtractor;
import org.schabi.newpipe.extractor.stream.StreamInfoItemsCollector;
import org.schabi.newpipe.extractor.stream.StreamType;

import java.util.List;

import javax.annotation.Nonnull;

/** archive.org search results and an item's parts, as NewPipe list items. */
final class ArchiveItems {
    private ArchiveItems() {
    }

    /**
     * Adds search results: films and single recordings as videos or sounds, audiobooks and radio
     * series as playlists ({@code asLists} makes every result a playlist).
     */
    static void collect(final MultiInfoItemsCollector collector, final JsonArray docs,
                        final boolean asLists) {
        for (final Object o : docs) {
            if (!(o instanceof JsonObject)) {
                continue;
            }
            final JsonObject doc = (JsonObject) o;
            final String type = ArchiveApi.text(doc, "mediatype");
            if (!"movies".equals(type) && !"audio".equals(type)
                    || ArchiveApi.text(doc, "identifier").isEmpty()) {
                continue;
            }
            if (asLists || isSeries(doc)) {
                collector.commit(new ListItem(doc));
            } else {
                collector.commit(new DocItem(doc));
            }
        }
    }

    static boolean isSeries(final JsonObject doc) {
        for (final String c : ArchiveApi.texts(doc, "collection")) {
            if (ArchiveApi.SERIES.contains(c)) {
                return true;
            }
        }
        return false;
    }

    /** A film or recording found by a search: opening it plays its main part. */
    static final class DocItem implements StreamInfoItemExtractor {
        private final JsonObject doc;

        DocItem(final JsonObject doc) {
            this.doc = doc;
        }

        @Override
        public String getName() {
            return ArchiveApi.text(doc, "title");
        }

        @Override
        public String getUrl() {
            return ArchiveApi.detailsUrl(ArchiveApi.text(doc, "identifier"));
        }

        @Nonnull
        @Override
        public List<Image> getThumbnails() {
            return ArchiveApi.images(ArchiveApi.text(doc, "identifier"));
        }

        @Override
        public StreamType getStreamType() {
            return "audio".equals(ArchiveApi.text(doc, "mediatype"))
                    ? StreamType.AUDIO_STREAM : StreamType.VIDEO_STREAM;
        }

        @Override
        public boolean isAd() {
            return false;
        }

        @Override
        public long getDuration() {
            return ArchiveApi.seconds(ArchiveApi.text(doc, "runtime"));
        }

        @Override
        public long getViewCount() {
            return doc.getLong("downloads", -1);
        }

        @Override
        public String getUploaderName() {
            return ArchiveApi.text(doc, "creator");
        }

        @Override
        public String getUploaderUrl() {
            return null;
        }

        @Override
        public boolean isUploaderVerified() {
            return false;
        }

        @Override
        public String getTextualUploadDate() {
            final String year = ArchiveApi.text(doc, "year");
            if (!year.isEmpty()) {
                return year;
            }
            final String date = ArchiveApi.text(doc, "date");
            return date.length() >= 4 ? date.substring(0, 4) : null;
        }

        @Override
        public DateWrapper getUploadDate() {
            return null;
        }

        @Override
        public String getShortDescription() {
            return null;
        }
    }

    /** An audiobook or a radio series: a playlist of its chapters or episodes. */
    static final class ListItem implements PlaylistInfoItemExtractor {
        private final String id;
        private final String name;
        private final String creator;
        private final long count;

        ListItem(final JsonObject doc) {
            this(ArchiveApi.text(doc, "identifier"), ArchiveApi.text(doc, "title"),
                    ArchiveApi.text(doc, "creator"), -1);
        }

        ListItem(final String id, final String name, final String creator, final long count) {
            this.id = id;
            this.name = name;
            this.creator = creator;
            this.count = count;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public String getUrl() {
            return ArchiveApi.listUrl(id);
        }

        @Nonnull
        @Override
        public List<Image> getThumbnails() {
            return ArchiveApi.images(id);
        }

        @Override
        public String getUploaderName() {
            return creator;
        }

        @Override
        public String getUploaderUrl() {
            return null;
        }

        @Override
        public boolean isUploaderVerified() {
            return false;
        }

        @Override
        public long getStreamCount() {
            return count;
        }
    }

    /** One part of an item: a chapter, an episode, a reel. */
    static final class PartItem implements StreamInfoItemExtractor {
        private final String id;
        private final ArchiveApi.Part part;
        private final String uploader;

        PartItem(final String id, final ArchiveApi.Part part, final String uploader) {
            this.id = id;
            this.part = part;
            this.uploader = uploader;
        }

        @Override
        public String getName() {
            return part.title;
        }

        @Override
        public String getUrl() {
            return ArchiveApi.partUrl(id, part.file);
        }

        @Nonnull
        @Override
        public List<Image> getThumbnails() {
            return ArchiveApi.images(id);
        }

        @Override
        public StreamType getStreamType() {
            return part.isVideo() ? StreamType.VIDEO_STREAM : StreamType.AUDIO_STREAM;
        }

        @Override
        public boolean isAd() {
            return false;
        }

        @Override
        public long getDuration() {
            return part.seconds;
        }

        @Override
        public long getViewCount() {
            return -1;
        }

        @Override
        public String getUploaderName() {
            return uploader;
        }

        @Override
        public String getUploaderUrl() {
            return null;
        }

        @Override
        public boolean isUploaderVerified() {
            return false;
        }

        @Override
        public String getTextualUploadDate() {
            return null;
        }

        @Override
        public DateWrapper getUploadDate() {
            return null;
        }

        @Override
        public String getShortDescription() {
            return null;
        }
    }

    static void collectParts(final StreamInfoItemsCollector collector, final String id,
                             final List<ArchiveApi.Part> parts, final String uploader) {
        for (final ArchiveApi.Part p : parts) {
            collector.commit(new PartItem(id, p, uploader));
        }
    }
}
