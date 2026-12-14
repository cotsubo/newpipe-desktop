package npd;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import org.schabi.newpipe.extractor.Image;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.channel.ChannelInfoItem;
import org.schabi.newpipe.extractor.localization.DateWrapper;
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem;
import org.schabi.newpipe.extractor.stream.Description;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/** Turns engine results and database rows into the JSON the window shows. */
final class Items {
    private Items() {
    }

    /** Pick the image whose height is closest to the wanted one (preferring larger). */
    static String image(final List<Image> images, final int wantHeight) {
        if (images == null || images.isEmpty()) {
            return null;
        }
        Image best = null;
        int bestScore = Integer.MAX_VALUE;
        for (final Image i : images) {
            int h = i.getHeight();
            if (h <= 0) {
                h = switch (i.getEstimatedResolutionLevel()) {
                    case LOW -> 90;
                    case MEDIUM -> 360;
                    case HIGH -> 720;
                    default -> wantHeight;
                };
            }
            final int score = h >= wantHeight ? h - wantHeight : (wantHeight - h) * 3;
            if (score < bestScore) {
                best = i;
                bestScore = score;
            }
        }
        return best == null ? null : fixUrl(best.getUrl());
    }

    static String fixUrl(final String url) {
        return url != null && url.startsWith("//") ? "https:" + url : url;
    }

    static Long millis(final DateWrapper d) {
        if (d == null) {
            return null;
        }
        try {
            return d.offsetDateTime().toInstant().toEpochMilli();
        } catch (final Exception e) {
            return null;
        }
    }

    static String description(final Description d) {
        return d == null ? "" : d.content();
    }

    static String descriptionType(final Description d) {
        return d == null ? "PLAIN_TEXT" : d.type().name();
    }

    static JsonObject stream(final StreamInfoItem s) {
        final JsonObject o = new JsonObject();
        o.put("type", "stream");
        o.put("url", s.getUrl());
        o.put("title", s.getName());
        o.put("thumbnail", image(s.getThumbnails(), 360));
        o.put("duration", s.getDuration());
        o.put("uploader", s.getUploaderName());
        o.put("uploaderUrl", s.getUploaderUrl());
        o.put("uploaderAvatar", image(s.getUploaderAvatars(), 68));
        o.put("verified", s.isUploaderVerified());
        o.put("viewCount", s.getViewCount());
        o.put("textualUploadDate", s.getTextualUploadDate());
        o.put("uploadDate", millis(s.getUploadDate()));
        o.put("uploadDateApprox", s.getUploadDate() == null ? null : s.getUploadDate().isApproximation());
        o.put("streamType", s.getStreamType().name());
        o.put("isShort", s.isShortFormContent());
        return o;
    }

    static JsonObject channel(final ChannelInfoItem c) {
        final JsonObject o = new JsonObject();
        o.put("type", "channel");
        o.put("url", c.getUrl());
        o.put("title", c.getName());
        o.put("thumbnail", image(c.getThumbnails(), 176));
        o.put("subscriberCount", c.getSubscriberCount());
        o.put("streamCount", c.getStreamCount());
        o.put("description", c.getDescription());
        o.put("verified", c.isVerified());
        return o;
    }

    static JsonObject playlist(final PlaylistInfoItem p) {
        final JsonObject o = new JsonObject();
        o.put("type", "playlist");
        o.put("url", p.getUrl());
        o.put("title", p.getName());
        o.put("thumbnail", image(p.getThumbnails(), 360));
        o.put("uploader", p.getUploaderName());
        o.put("uploaderUrl", p.getUploaderUrl());
        o.put("streamCount", p.getStreamCount());
        o.put("playlistType", p.getPlaylistType() == null ? null : p.getPlaylistType().name());
        return o;
    }

    static JsonObject item(final InfoItem i) {
        if (i instanceof StreamInfoItem s) {
            return stream(s);
        } else if (i instanceof ChannelInfoItem c) {
            return channel(c);
        } else if (i instanceof PlaylistInfoItem p) {
            return playlist(p);
        }
        final JsonObject o = new JsonObject();
        o.put("type", "other");
        o.put("url", i.getUrl());
        o.put("title", i.getName());
        o.put("thumbnail", image(i.getThumbnails(), 360));
        return o;
    }

    static JsonArray items(final Collection<? extends InfoItem> list) {
        final JsonArray a = new JsonArray();
        if (list != null) {
            for (final InfoItem i : list) {
                a.add(item(i));
            }
        }
        return a;
    }

    /** A video row from the database, in the same shape as {@link #stream}. */
    static JsonObject row(final Map<String, Object> r) {
        final JsonObject o = new JsonObject();
        o.put("type", "stream");
        o.put("uid", r.get("uid"));
        o.put("url", r.get("url"));
        o.put("title", r.get("title"));
        o.put("thumbnail", r.get("thumbnail_url"));
        o.put("duration", r.get("duration"));
        o.put("uploader", r.get("uploader"));
        o.put("uploaderUrl", r.get("uploader_url"));
        o.put("viewCount", r.get("view_count"));
        o.put("textualUploadDate", r.get("textual_upload_date"));
        o.put("uploadDate", r.get("upload_date"));
        final Object approx = r.get("is_upload_date_approximation");
        o.put("uploadDateApprox", approx == null ? null : Db.asLong(approx) != 0);
        o.put("streamType", r.get("stream_type"));
        o.put("progressMs", r.get("progress_time"));
        if (r.containsKey("access_date")) {
            o.put("accessDate", r.get("access_date"));
            o.put("repeatCount", r.get("repeat_count"));
        }
        if (r.containsKey("join_index")) {
            o.put("joinIndex", r.get("join_index"));
        }
        return o;
    }

    static JsonArray rows(final List<Map<String, Object>> rows) {
        final JsonArray a = new JsonArray();
        for (final Map<String, Object> r : rows) {
            a.add(row(r));
        }
        return a;
    }

    /** A database row from the JSON the window sends back (same shape as {@link #stream}). */
    static Db.StreamRow fromJson(final JsonObject o) {
        final String url = o.getString("url");
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("item has no url");
        }
        return new Db.StreamRow(url, o.getString("title", ""), o.getString("streamType", "VIDEO_STREAM"),
                o.has("duration") && o.get("duration") != null ? o.getLong("duration") : -1,
                o.getString("uploader", ""), o.getString("uploaderUrl"), o.getString("thumbnail"),
                o.get("viewCount") == null ? null : o.getLong("viewCount"),
                o.getString("textualUploadDate"),
                o.get("uploadDate") == null ? null : o.getLong("uploadDate"),
                o.get("uploadDateApprox") == null ? null : o.getBoolean("uploadDateApprox"));
    }

    static Db.StreamRow fromInfo(final StreamInfo i) {
        return new Db.StreamRow(i.getUrl(), i.getName(), i.getStreamType().name(), i.getDuration(),
                i.getUploaderName(), i.getUploaderUrl(), image(i.getThumbnails(), 360),
                i.getViewCount() < 0 ? null : i.getViewCount(), i.getTextualUploadDate(),
                millis(i.getUploadDate()),
                i.getUploadDate() == null ? null : i.getUploadDate().isApproximation());
    }

    static Db.StreamRow fromItem(final StreamInfoItem s) {
        return new Db.StreamRow(s.getUrl(), s.getName(), s.getStreamType().name(), s.getDuration(),
                s.getUploaderName(), s.getUploaderUrl(), image(s.getThumbnails(), 360),
                s.getViewCount() < 0 ? null : s.getViewCount(), s.getTextualUploadDate(),
                millis(s.getUploadDate()),
                s.getUploadDate() == null ? null : s.getUploadDate().isApproximation());
    }
}
