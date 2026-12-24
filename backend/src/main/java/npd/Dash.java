package npd;

import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.services.youtube.ItagItem;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.AudioTrackType;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.Stream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Builds one DASH manifest from the separate video and audio streams the engine finds, the
 * same streams NewPipe's own player uses. Every address points at the local proxy, because
 * YouTube's video servers do not allow pages from other sites to read them.
 */
final class Dash {
    private Dash() {
    }

    static boolean usable(final Stream s) {
        final ItagItem i = s.getItagItem();
        return s.getDeliveryMethod() == DeliveryMethod.PROGRESSIVE_HTTP && i != null
                && i.getInitEnd() > 0 && i.getIndexEnd() > i.getIndexStart()
                && s.getFormat() != null && s.getContent() != null;
    }

    static boolean available(final StreamInfo info) {
        return info.getAudioStreams().stream().anyMatch(Dash::usable);
    }

    /**
     * A name for a stream that stays the same when the video is looked up again: its format
     * (itag) plus YouTube's extra tags, which tell audio languages and versions apart. The local
     * server turns it back into a current address, so expired or refused addresses can be
     * replaced in the middle of playback without the player noticing.
     */
    static String key(final Stream s) {
        final ItagItem i = s.getItagItem();
        final int itag = i != null ? i.id : s.getFormatId();
        final String xtags = i == null ? null : i.getXtags();
        return xtags == null || xtags.isEmpty() ? String.valueOf(itag) : itag + ":" + xtags;
    }

    static String mediaUrl(final String mediaPrefix, final Stream s) {
        return mediaPrefix + URLEncoder.encode(key(s), StandardCharsets.UTF_8);
    }

    private static String xml(final String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private static String mime(final MediaFormat f, final boolean audio) {
        final String m = f.getMimeType();
        if (audio && m.startsWith("video/")) {
            return "audio/" + m.substring(6);
        }
        return m;
    }

    private static String codec(final ItagItem i, final Stream s) {
        final String c = i.getCodec();
        if (c != null && !c.isEmpty()) {
            return c;
        }
        return s instanceof AudioStream ? "mp4a.40.2" : "avc1.4d401e";
    }

    /**
     * @param audioOnly leave out the picture (NewPipe's background / audio-only play)
     */
    static String build(final StreamInfo info, final String mediaPrefix, final boolean audioOnly) {
        return build(info, mediaPrefix, audioOnly, null);
    }

    /** @param only the one sound stream to list (its {@link #key}: it was loaded ahead), or null for all */
    static String build(final StreamInfo info, final String mediaPrefix, final boolean audioOnly,
                        final String only) {
        long durationMs = 0;
        final List<Stream> all = new ArrayList<>(info.getAudioStreams());
        if (!audioOnly) {
            all.addAll(info.getVideoOnlyStreams());
        }
        for (final Stream s : all) {
            if (usable(s)) {
                durationMs = Math.max(durationMs, s.getItagItem().getApproxDurationMs());
            }
        }
        if (durationMs <= 0) {
            durationMs = Math.max(1, info.getDuration()) * 1000;
        }

        // group into adaptation sets: one per container (+ language for audio tracks)
        final Map<String, List<Stream>> sets = new LinkedHashMap<>();
        if (!audioOnly) {
            for (final VideoStream v : info.getVideoOnlyStreams()) {
                if (usable(v)) {
                    sets.computeIfAbsent("v|" + mime(v.getFormat(), false), k -> new ArrayList<>()).add(v);
                }
            }
        }
        // the original track first: YouTube lists dubs alphabetically (Arabic first), and a
        // player with no language to go by takes the first track
        final List<AudioStream> audios = new ArrayList<>(info.getAudioStreams());
        audios.sort(java.util.Comparator.comparingInt(a ->
                a.getAudioTrackType() == null || a.getAudioTrackType() == AudioTrackType.ORIGINAL ? 0 : 1));
        final boolean there = only != null && audios.stream().anyMatch(a -> usable(a) && key(a).equals(only));
        for (final AudioStream a : audios) {
            if (usable(a) && (!there || key(a).equals(only))) {
                final String track = a.getAudioTrackId() == null ? "" : a.getAudioTrackId();
                sets.computeIfAbsent("a|" + mime(a.getFormat(), true) + "|" + track,
                        k -> new ArrayList<>()).add(a);
            }
        }

        final StringBuilder b = new StringBuilder();
        b.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\"")
                .append(" profiles=\"urn:mpeg:dash:profile:isoff-on-demand:2011\" type=\"static\"")
                .append(" minBufferTime=\"PT1.5S\" mediaPresentationDuration=\"PT")
                .append(String.format(Locale.ROOT, "%.3f", durationMs / 1000.0)).append("S\">\n")
                .append(" <Period id=\"0\">\n");
        int setId = 0;
        for (final Map.Entry<String, List<Stream>> e : sets.entrySet()) {
            final boolean audio = e.getKey().startsWith("a|");
            final Stream first = e.getValue().get(0);
            b.append("  <AdaptationSet id=\"").append(setId++).append("\" contentType=\"")
                    .append(audio ? "audio" : "video").append("\" mimeType=\"")
                    .append(mime(first.getFormat(), audio)).append("\" subsegmentAlignment=\"true\"");
            if (audio && first instanceof AudioStream a) {
                final Locale loc = a.getAudioLocale();
                if (loc != null) {
                    b.append(" lang=\"").append(xml(loc.toLanguageTag())).append("\"");
                }
                if (a.getAudioTrackName() != null) {
                    b.append(" label=\"").append(xml(a.getAudioTrackName())).append("\"");
                }
            }
            b.append(">\n");
            if (audio && first instanceof AudioStream a && a.getAudioTrackType() != null) {
                final String role = switch (a.getAudioTrackType()) {
                    case ORIGINAL -> "main";
                    case DUBBED -> "dub";
                    case DESCRIPTIVE -> "description";
                    default -> "alternate";
                };
                b.append("   <Role schemeIdUri=\"urn:mpeg:dash:role:2011\" value=\"").append(role)
                        .append("\"/>\n");
            }
            for (final Stream s : e.getValue()) {
                final ItagItem i = s.getItagItem();
                b.append("   <Representation id=\"").append(i.id)
                        .append(audio ? "a" : "v").append(setId).append("\" codecs=\"")
                        .append(xml(codec(i, s))).append("\" bandwidth=\"")
                        .append(Math.max(1, i.getBitrate())).append("\"");
                if (!audio) {
                    b.append(" width=\"").append(i.getWidth()).append("\" height=\"")
                            .append(i.getHeight()).append("\"");
                    if (i.getFps() > 0) {
                        b.append(" frameRate=\"").append(i.getFps()).append("\"");
                    }
                } else if (i.getSampleRate() > 0) {
                    b.append(" audioSamplingRate=\"").append(i.getSampleRate()).append("\"");
                }
                b.append(">\n");
                if (audio) {
                    b.append("    <AudioChannelConfiguration schemeIdUri=\"urn:mpeg:dash:23003:3:audio_channel_configuration:2011\" value=\"")
                            .append(Math.max(1, i.getAudioChannels())).append("\"/>\n");
                }
                b.append("    <BaseURL>").append(xml(mediaUrl(mediaPrefix, s)))
                        .append("</BaseURL>\n")
                        .append("    <SegmentBase indexRange=\"").append(i.getIndexStart()).append("-")
                        .append(i.getIndexEnd()).append("\"><Initialization range=\"")
                        .append(i.getInitStart()).append("-").append(i.getInitEnd())
                        .append("\"/></SegmentBase>\n")
                        .append("   </Representation>\n");
            }
            b.append("  </AdaptationSet>\n");
        }
        b.append(" </Period>\n</MPD>\n");
        return b.toString();
    }

    /** Chapters as a WebVTT file, which the player shows on its seek bar. */
    static String chapters(final StreamInfo info) {
        final var segs = info.getStreamSegments();
        final StringBuilder b = new StringBuilder("WEBVTT\n\n");
        for (int n = 0; n < segs.size(); n++) {
            final int start = segs.get(n).getStartTimeSeconds();
            final long end = n + 1 < segs.size() ? segs.get(n + 1).getStartTimeSeconds()
                    : Math.max(start + 1, info.getDuration());
            b.append(ts(start)).append(" --> ").append(ts(end)).append("\n")
                    .append(segs.get(n).getTitle().replace("\n", " ").replace("-->", "->"))
                    .append("\n\n");
        }
        return b.toString();
    }

    private static String ts(final long sec) {
        return String.format(Locale.ROOT, "%02d:%02d:%02d.000", sec / 3600, sec / 60 % 60, sec % 60);
    }
}
