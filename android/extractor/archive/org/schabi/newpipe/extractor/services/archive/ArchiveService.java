package org.schabi.newpipe.extractor.services.archive;

import static org.schabi.newpipe.extractor.StreamingService.ServiceInfo.MediaCapability.AUDIO;
import static org.schabi.newpipe.extractor.StreamingService.ServiceInfo.MediaCapability.VIDEO;

import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.channel.ChannelExtractor;
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabExtractor;
import org.schabi.newpipe.extractor.comments.CommentsExtractor;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.kiosk.KioskList;
import org.schabi.newpipe.extractor.linkhandler.LinkHandler;
import org.schabi.newpipe.extractor.linkhandler.LinkHandlerFactory;
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler;
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandlerFactory;
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler;
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandlerFactory;
import org.schabi.newpipe.extractor.playlist.PlaylistExtractor;
import org.schabi.newpipe.extractor.search.SearchExtractor;
import org.schabi.newpipe.extractor.stream.StreamExtractor;
import org.schabi.newpipe.extractor.subscription.SubscriptionExtractor;
import org.schabi.newpipe.extractor.suggestion.SuggestionExtractor;

import java.util.EnumSet;

/**
 * The Internet Archive (archive.org): public-domain films, TV, cartoons, LibriVox audiobooks and
 * old-time radio, browsed, searched and played like any other NewPipe service. Nothing to sign
 * in to; everything is played straight from archive.org.
 */
public class ArchiveService extends StreamingService {
    public static final String NAME = "Internet Archive";

    public ArchiveService(final int id) {
        super(id, NAME, EnumSet.of(AUDIO, VIDEO));
    }

    @Override
    public String getBaseUrl() {
        return ArchiveApi.SITE;
    }

    @Override
    public LinkHandlerFactory getStreamLHFactory() {
        return ArchiveLinks.Stream.INSTANCE;
    }

    @Override
    public ListLinkHandlerFactory getChannelLHFactory() {
        return null;
    }

    @Override
    public ListLinkHandlerFactory getChannelTabLHFactory() {
        return null;
    }

    @Override
    public ListLinkHandlerFactory getPlaylistLHFactory() {
        return ArchiveLinks.Playlist.INSTANCE;
    }

    @Override
    public SearchQueryHandlerFactory getSearchQHFactory() {
        return ArchiveLinks.Search.INSTANCE;
    }

    @Override
    public ListLinkHandlerFactory getCommentsLHFactory() {
        return null;
    }

    @Override
    public SearchExtractor getSearchExtractor(final SearchQueryHandler queryHandler) {
        return new ArchiveSearchExtractor(this, queryHandler);
    }

    @Override
    public SuggestionExtractor getSuggestionExtractor() {
        return null;
    }

    @Override
    public SubscriptionExtractor getSubscriptionExtractor() {
        return null;
    }

    @Override
    public KioskList getKioskList() throws ExtractionException {
        final KioskList list = new KioskList(this);
        try {
            for (final ArchiveKioskExtractor.Category c : ArchiveKioskExtractor.CATEGORIES) {
                list.addKioskEntry((service, url, kioskId) -> new ArchiveKioskExtractor(
                                ArchiveService.this, ArchiveLinks.Kiosk.INSTANCE.fromUrl(url),
                                kioskId),
                        ArchiveLinks.Kiosk.INSTANCE, c.name);
            }
            list.setDefaultKiosk(ArchiveKioskExtractor.CATEGORIES.get(0).name);
        } catch (final Exception e) {
            throw new ExtractionException(e);
        }
        return list;
    }

    @Override
    public ChannelExtractor getChannelExtractor(final ListLinkHandler linkHandler)
            throws ExtractionException {
        throw new ExtractionException("Internet Archive has no channels here");
    }

    @Override
    public ChannelTabExtractor getChannelTabExtractor(final ListLinkHandler linkHandler)
            throws ExtractionException {
        throw new ExtractionException("Internet Archive has no channels here");
    }

    @Override
    public PlaylistExtractor getPlaylistExtractor(final ListLinkHandler linkHandler) {
        return new ArchivePlaylistExtractor(this, linkHandler);
    }

    @Override
    public StreamExtractor getStreamExtractor(final LinkHandler linkHandler) {
        return new ArchiveStreamExtractor(this, linkHandler);
    }

    @Override
    public CommentsExtractor getCommentsExtractor(final ListLinkHandler linkHandler) {
        return null;
    }
}
