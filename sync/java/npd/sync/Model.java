package npd.sync;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * What phone sync carries: subscriptions, saved (remote) playlists and local playlists, as
 * NewPipe stores them. The same classes are used by NewPipe Desktop (the Mac side) and by
 * NewPipe Sync on the phone; both keep these things in NewPipe's own database layout.
 */
public final class Model {
    private Model() {
    }

    /** service_id and URL: what identifies a channel, a video or a saved playlist. */
    public static String key(final int service, final String url) {
        return service + "|" + url;
    }

    /** A video (a row of NewPipe's {@code streams} table). */
    public static final class Stream {
        public int service;
        public String url;
        public String title;
        public String type;
        public long duration;
        public String uploader;
        public String uploaderUrl;
        public String thumbnail;
        public Long views;
        public String textualDate;
        public Long uploadDate;
        public Boolean dateApprox;

        public String key() {
            return Model.key(service, url);
        }
    }

    /** A subscription (a row of {@code subscriptions}). */
    public static final class Sub {
        public int service;
        public String url;
        public String name;
        public String avatar;
        public Long subscribers;
        public String description;
        public int notifyMode;

        public String key() {
            return Model.key(service, url);
        }
    }

    /** A saved playlist from the site (a row of {@code remote_playlists}). */
    public static final class Remote {
        public int service;
        public String url;
        public String name;
        public String thumbnail;
        public String uploader;
        public Long count;

        public String key() {
            return Model.key(service, url);
        }
    }

    /**
     * A local playlist. Local playlists have no identity of their own in NewPipe's database (only
     * a number that differs per device), so sync gives each one an id that both sides keep.
     */
    public static final class Playlist {
        /** The sync id; null for a playlist the phone made since the last sync. */
        public String id;
        /** Its row number in the database of the device that sent it. */
        public Long local;
        public String name;
        /** A picture chosen by hand: the key of the video whose picture it is. */
        public String thumbKey;
        public List<Stream> items = new ArrayList<>();

        public List<String> itemKeys() {
            final List<String> out = new ArrayList<>(items.size());
            for (final Stream s : items) {
                out.add(s.key());
            }
            return out;
        }

        /** Same name, picture and videos in the same order. */
        public boolean sameContent(final Playlist o) {
            return o != null && Objects.equals(name, o.name) && Objects.equals(thumbKey, o.thumbKey)
                    && itemKeys().equals(o.itemKeys());
        }
    }

    /** Everything one side has. */
    public static final class State {
        public List<Sub> subs = new ArrayList<>();
        public List<Remote> remotes = new ArrayList<>();
        public List<Playlist> playlists = new ArrayList<>();

        public Playlist playlist(final String id) {
            for (final Playlist p : playlists) {
                if (id != null && id.equals(p.id)) {
                    return p;
                }
            }
            return null;
        }
    }
}
