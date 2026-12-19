package org.schabi.newpipe.extractor.services.archive;

import com.grack.nanojson.JsonObject;

import org.schabi.newpipe.extractor.Image;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler;
import org.schabi.newpipe.extractor.playlist.PlaylistExtractor;
import org.schabi.newpipe.extractor.services.home.HomeMediaException;
import org.schabi.newpipe.extractor.stream.Description;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamInfoItemsCollector;

import java.io.IOException;
import java.util.List;

import javax.annotation.Nonnull;

/** All the parts of an Internet Archive item, in order: an audiobook's chapters, a series'
 * episodes, a film's reels. */
public class ArchivePlaylistExtractor extends PlaylistExtractor {
    private static final int PAGE_SIZE = 200;
    private String id = "";
    private JsonObject item;
    private JsonObject meta;
    private List<ArchiveApi.Part> parts;

    public ArchivePlaylistExtractor(final StreamingService service,
                                    final ListLinkHandler linkHandler) {
        super(service, linkHandler);
    }

    @Override
    public void onFetchPage(@Nonnull final Downloader downloader)
            throws IOException, ExtractionException {
        id = getId();
        item = ArchiveApi.item(id);
        meta = ArchiveApi.meta(item);
        parts = ArchiveApi.parts(item);
        if (parts.isEmpty()) {
            throw new HomeMediaException(ArchiveStreamExtractor.nothingToPlay(meta));
        }
    }

    @Nonnull
    @Override
    public String getName() {
        return ArchiveApi.text(meta, "title");
    }

    @Nonnull
    @Override
    public List<Image> getThumbnails() {
        return ArchiveApi.images(id);
    }

    @Override
    public String getUploaderUrl() {
        return null;
    }

    @Override
    public String getUploaderName() {
        return ArchiveApi.text(meta, "creator");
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
        return parts.size();
    }

    @Nonnull
    @Override
    public Description getDescription() {
        return ArchiveStreamExtractor.describe(meta, null, parts.size());
    }

    @Nonnull
    @Override
    public InfoItemsPage<StreamInfoItem> getInitialPage() {
        return page(0);
    }

    @Override
    public InfoItemsPage<StreamInfoItem> getPage(final Page page) {
        if (page == null || page.getId() == null) {
            throw new IllegalArgumentException("Page doesn't say where to go on");
        }
        return page(Integer.parseInt(page.getId()));
    }

    private InfoItemsPage<StreamInfoItem> page(final int from) {
        final StreamInfoItemsCollector collector = new StreamInfoItemsCollector(getServiceId());
        final int to = Math.min(parts.size(), from + PAGE_SIZE);
        ArchiveItems.collectParts(collector, id, parts.subList(from, to),
                ArchiveApi.text(meta, "creator"));
        return new InfoItemsPage<>(collector, to < parts.size()
                ? new Page(ArchiveApi.listUrl(id), String.valueOf(to)) : null);
    }
}
