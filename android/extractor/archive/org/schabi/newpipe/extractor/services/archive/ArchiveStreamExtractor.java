package org.schabi.newpipe.extractor.services.archive;

import com.grack.nanojson.JsonObject;

import org.schabi.newpipe.extractor.Image;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.InfoItemExtractor;
import org.schabi.newpipe.extractor.InfoItemsCollector;
import org.schabi.newpipe.extractor.MultiInfoItemsCollector;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.linkhandler.LinkHandler;
import org.schabi.newpipe.extractor.localization.DateWrapper;
import org.schabi.newpipe.extractor.services.home.HomeMediaException;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.Description;
import org.schabi.newpipe.extractor.stream.StreamExtractor;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.extractor.stream.SubtitlesStream;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.io.IOException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/**
 * One film, episode, chapter or recording on the Internet Archive. A link to an item plays its
 * main part (the film, not its trailer; an audiobook's first chapter), with the other parts next.
 * Qualities are archive.org's own copies (H.264 MP4s), sound is its MP3s, played straight from
 * archive.org.
 */
public class ArchiveStreamExtractor extends StreamExtractor {
    private JsonObject item;
    private JsonObject meta;
    private List<ArchiveApi.Part> parts;
    private ArchiveApi.Part part;

    public ArchiveStreamExtractor(final StreamingService service, final LinkHandler linkHandler) {
        super(service, linkHandler);
    }

    private String itemId = "";
    private String fileName = "";

    private String itemId() {
        return itemId;
    }

    @Override
    public void onFetchPage(@Nonnull final Downloader downloader)
            throws IOException, ExtractionException {
        final String id = getId();
        final int slash = id.indexOf('/');
        itemId = slash < 0 ? id : id.substring(0, slash);
        fileName = slash < 0 ? "" : id.substring(slash + 1);
        item = ArchiveApi.item(itemId);
        meta = ArchiveApi.meta(item);
        parts = ArchiveApi.parts(item);
        if (parts.isEmpty()) {
            throw new HomeMediaException(nothingToPlay(meta));
        }
        final String file = fileName;
        part = null;
        if (!file.isEmpty()) {
            for (final ArchiveApi.Part p : parts) {
                if (p.names.contains(file)) {
                    part = p;
                    break;
                }
            }
        }
        if (part == null) {
            part = ArchiveApi.mainPart(parts);
        }
    }

    /** Why an item has nothing to play, in words. */
    static String nothingToPlay(final JsonObject meta) {
        switch (ArchiveApi.text(meta, "mediatype")) {
            case "texts":
                return "This is a book or document on archive.org. Open it in the browser to read "
                        + "it.";
            case "collection":
                return "This is a collection on archive.org. Search Internet Archive for what's "
                        + "in it.";
            default:
                return "Nothing in this archive.org item can be played here. Open it in the "
                        + "browser to see what it has.";
        }
    }

    @Nonnull
    @Override
    public String getName() {
        final String title = ArchiveApi.text(meta, "title");
        return parts.size() > 1 && !part.title.isEmpty() ? title + " — " + part.title : title;
    }

    @Nonnull
    @Override
    public List<Image> getThumbnails() {
        return ArchiveApi.images(itemId());
    }

    /** The item's description, then which part this is, its licence and where it is from. */
    static Description describe(final JsonObject meta, @Nullable final ArchiveApi.Part part,
                                final int count) {
        final StringBuilder sb = new StringBuilder(String.join("<br>",
                ArchiveApi.texts(meta, "description")));
        final List<String> facts = new ArrayList<>();
        if (count > 1) {
            facts.add(part == null ? count + " parts" : "One of " + count + " parts");
        }
        final String licence = ArchiveApi.licence(meta);
        facts.add(licence.isEmpty() ? "No licence given: check before sharing it" : licence);
        final String date = ArchiveApi.text(meta, "date");
        if (!date.isEmpty()) {
            facts.add(date);
        }
        if (sb.length() > 0) {
            sb.append("<br><br>");
        }
        sb.append(String.join(" · ", facts));
        return Description.of(sb.toString(), Description.Type.HTML);
    }

    @Nonnull
    @Override
    public Description getDescription() {
        return describe(meta, part, parts.size());
    }

    @Override
    public long getLength() {
        return Math.max(part.seconds, 0);
    }

    @Override
    public long getViewCount() {
        return -1;
    }

    @Nonnull
    @Override
    public String getUploaderUrl() {
        return "";
    }

    @Nonnull
    @Override
    public String getUploaderName() {
        return ArchiveApi.text(meta, "creator");
    }

    @Nullable
    @Override
    public String getTextualUploadDate() {
        final String date = ArchiveApi.text(meta, "date");
        return date.isEmpty() ? null : date;
    }

    @Nullable
    @Override
    public DateWrapper getUploadDate() {
        final String date = ArchiveApi.text(meta, "date");
        try {
            if (date.matches("\\d{4}-\\d{2}-\\d{2}.*")) {
                return new DateWrapper(OffsetDateTime.of(LocalDate.parse(date.substring(0, 10))
                        .atStartOfDay(), ZoneOffset.UTC));
            }
            if (date.matches("\\d{4}.*")) {
                return new DateWrapper(OffsetDateTime.of(LocalDate.of(Integer.parseInt(
                        date.substring(0, 4)), 1, 1).atStartOfDay(), ZoneOffset.UTC), true);
            }
        } catch (final RuntimeException ignored) {
            // an odd date: show the text instead
        }
        return null;
    }

    @Override
    public StreamType getStreamType() {
        return part.isVideo() ? StreamType.VIDEO_STREAM : StreamType.AUDIO_STREAM;
    }

    @Override
    public List<VideoStream> getVideoStreams() {
        return ArchiveApi.videoStreams(itemId(), part);
    }

    @Override
    public List<VideoStream> getVideoOnlyStreams() {
        return List.of();
    }

    @Override
    public List<AudioStream> getAudioStreams() {
        return ArchiveApi.audioStreams(itemId(), part);
    }

    @Nonnull
    @Override
    public List<SubtitlesStream> getSubtitlesDefault() throws ExtractionException {
        final String language = ArchiveApi.text(meta, "language").toLowerCase(Locale.ROOT);
        final String code = language.isEmpty() || language.startsWith("en") ? "en"
                : language.length() >= 2 ? language.substring(0, 2) : "en";
        return ArchiveApi.subtitles(itemId(), part, code);
    }

    /**
     * What comes next: the item's other parts (the next chapter or episode first), with a
     * playlist of all of them at the top; for a single film, the most watched by the same
     * maker, else from the same collection.
     */
    @Nullable
    @Override
    public InfoItemsCollector<? extends InfoItem, ? extends InfoItemExtractor> getRelatedItems()
            throws IOException, ExtractionException {
        final MultiInfoItemsCollector collector = new MultiInfoItemsCollector(getServiceId());
        final String creator = ArchiveApi.text(meta, "creator");
        if (parts.size() > 1) {
            collector.commit(new ArchiveItems.ListItem(itemId(), "All " + parts.size() + " parts: "
                    + ArchiveApi.text(meta, "title"), creator, parts.size()));
            final int at = parts.indexOf(part);
            for (int i = 1; i < parts.size(); i++) {
                collector.commit(new ArchiveItems.PartItem(itemId(),
                        parts.get((at + i) % parts.size()), creator));
            }
            return collector;
        }
        final String type = ArchiveApi.text(meta, "mediatype");
        if (type.isEmpty()) {
            return collector;
        }
        final String rest = " AND mediatype:" + type + " AND NOT identifier:\"" + itemId()
                + "\" AND " + ArchiveApi.CLEAN
                + ("movies".equals(type) ? " AND " + ArchiveApi.OLD_FILMS : "");
        final java.util.Set<String> listed = new java.util.HashSet<>();
        listed.add(itemId());
        // the first of several makers ("Buster Keaton, Joseph M. Schenck" → Buster Keaton)
        final String maker = creator.split("[,;]| and ")[0].replaceAll("[\"\\\\]", " ").trim();
        if (!maker.isEmpty()) {
            more(collector, listed, "creator:(\"" + maker + "\")" + rest);
        }
        if (listed.size() < 6) {
            // its own collection (the first listed is the closest, e.g. Comedy_Films), not a
            // catch-all of anyone's uploads nor someone's favourites
            for (final String c : ArchiveApi.texts(meta, "collection")) {
                if (!c.startsWith("fav-") && !c.endsWith("_unsorted") && !c.isEmpty()) {
                    more(collector, listed, "collection:\"" + c + "\"" + rest);
                    break;
                }
            }
        }
        return collector;
    }

    /** Adds the most watched matches of {@code query} that are not listed yet (30 at most). */
    private static void more(final MultiInfoItemsCollector collector,
                             final java.util.Set<String> listed, final String query)
            throws IOException, ExtractionException {
        final com.grack.nanojson.JsonArray fresh = new com.grack.nanojson.JsonArray();
        for (final Object o : ArchiveApi.docs(ArchiveApi.getJson(
                ArchiveApi.searchUrl(query, "downloads desc", 1)))) {
            if (o instanceof JsonObject && listed.size() <= 30
                    && listed.add(ArchiveApi.text((JsonObject) o, "identifier"))) {
                fresh.add(o);
            }
        }
        ArchiveItems.collect(collector, fresh, false);
    }

    @Nonnull
    @Override
    public String getLicence() {
        return ArchiveApi.licence(meta);
    }

    @Nonnull
    @Override
    public String getCategory() {
        final List<String> subjects = getTags();
        return subjects.isEmpty() ? "" : subjects.get(0);
    }

    @Nonnull
    @Override
    public List<String> getTags() {
        final List<String> tags = new ArrayList<>();
        for (final String s : ArchiveApi.texts(meta, "subject")) {
            for (final String t : s.split(";")) {
                if (!t.trim().isEmpty() && tags.size() < 12) {
                    tags.add(t.trim());
                }
            }
        }
        return tags;
    }

    @Nonnull
    @Override
    public String getHost() {
        return "archive.org";
    }

    @Nonnull
    @Override
    public Privacy getPrivacy() {
        return Privacy.PUBLIC;
    }
}
