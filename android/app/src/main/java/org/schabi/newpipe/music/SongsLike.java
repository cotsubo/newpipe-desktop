package org.schabi.newpipe.music;

import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.playlist.PlaylistInfo;
import org.schabi.newpipe.extractor.search.SearchInfo;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Songs like a song, for the radio ({@link MusicRadio}): YouTube's own mix of it, the list its site
 * plays on with after a song. YouTube is asked about the song only, without an account, as when
 * you open its page. A song that isn't from YouTube (Home Media's) is looked for there by its name
 * and artist first. The same on the phone and the computer; not on the main thread.
 */
public final class SongsLike {
    /** A song's answer is good for an hour (the queue may change while it is on its way). */
    private static final long FRESH_MS = 3_600_000L;
    private static final int MOST_KEPT = 60;
    private static final int AT_ONCE = 3;
    private static final Map<String, Answer> KEPT = new LinkedHashMap<>();

    private static final class Answer {
        final long at = System.currentTimeMillis();
        final List<MusicSong> songs;

        Answer(final List<MusicSong> songs) {
            this.songs = songs;
        }
    }

    private SongsLike() {
    }

    /**
     * What is like each of these songs, the closest first; a song YouTube doesn't know, or gives no
     * answer for, has none.
     *
     * @throws Exception when nothing came for any of them, and why
     */
    public static Map<MusicSong, List<MusicSong>> all(final List<MusicSong> seeds)
            throws Exception {
        final ExecutorService threads = Executors.newFixedThreadPool(AT_ONCE, r -> {
            final Thread t = new Thread(r, "music-radio");
            t.setDaemon(true);
            return t;
        });
        try {
            final Map<MusicSong, Future<List<MusicSong>>> asked = new LinkedHashMap<>();
            for (final MusicSong s : seeds) {
                asked.put(s, threads.submit(() -> of(s)));
            }
            final Map<MusicSong, List<MusicSong>> out = new LinkedHashMap<>();
            Exception problem = null;
            for (final Map.Entry<MusicSong, Future<List<MusicSong>>> e : asked.entrySet()) {
                try {
                    out.put(e.getKey(), e.getValue().get());
                } catch (final java.util.concurrent.ExecutionException x) {
                    problem = x;
                }
            }
            if (out.isEmpty() && problem != null) {
                throw problem;
            }
            return out;
        } finally {
            threads.shutdownNow();
        }
    }

    /** What is like this song, or an empty list when YouTube doesn't know it. */
    static List<MusicSong> of(final MusicSong seed) throws Exception {
        synchronized (KEPT) {
            final Answer known = KEPT.get(seed.id());
            if (known != null && System.currentTimeMillis() - known.at < FRESH_MS) {
                return copies(known.songs);
            }
        }
        final String id = onYouTube(seed);
        final Map<String, MusicSong> songs = new LinkedHashMap<>();
        if (id != null) {
            // the site's mix of the song (many artists), then YouTube Music's (closer to it)
            add(songs, id, "RD");
            try {
                add(songs, id, "RDAMVM");
            } catch (final Exception e) {
                if (songs.isEmpty()) {
                    throw e;
                }
            }
        }
        final List<MusicSong> out = new ArrayList<>(songs.values());
        synchronized (KEPT) {
            KEPT.remove(seed.id());
            KEPT.put(seed.id(), new Answer(out));
            if (KEPT.size() > MOST_KEPT) {
                KEPT.remove(KEPT.keySet().iterator().next());
            }
        }
        return copies(out);
    }

    private static void add(final Map<String, MusicSong> songs, final String id,
                            final String mix) throws Exception {
        final PlaylistInfo list = PlaylistInfo.getInfo(ServiceList.YouTube,
                "https://www.youtube.com/watch?v=" + id + "&list=" + mix + id);
        for (final StreamInfoItem v : list.getRelatedItems()) {
            final StreamType type = v.getStreamType();
            if (type != StreamType.VIDEO_STREAM && type != StreamType.AUDIO_STREAM
                    || v.isShortFormContent()) {
                continue;
            }
            final String its = idOf(v.getUrl());
            if (its == null || its.equals(id) || songs.containsKey(its)) {
                continue;
            }
            // (the address as everything else in the app writes it)
            final MusicSong s = new MusicSong(ServiceList.YouTube.getServiceId(),
                    "https://www.youtube.com/watch?v=" + its, v.getName(), v.getUploaderName());
            s.duration = v.getDuration();
            if (!v.getThumbnails().isEmpty()) {
                s.thumbnail = v.getThumbnails().get(v.getThumbnails().size() - 1).getUrl();
            }
            songs.put(its, s);
        }
    }

    /** The song's id on YouTube: its own, or that of the song by this name and artist; or null. */
    private static String onYouTube(final MusicSong s) throws Exception {
        final StreamingService youtube = ServiceList.YouTube;
        if (s.serviceId == youtube.getServiceId()) {
            return idOf(s.url);
        }
        final String name = s.name.isEmpty() ? s.title : s.name;
        if (name.isEmpty() || s.artist.isEmpty()) {
            return null;
        }
        final SearchInfo found = SearchInfo.getInfo(youtube, youtube.getSearchQHFactory()
                .fromQuery(MusicGenres.withoutBrackets(name) + " "
                        + MusicGenres.firstArtist(s.artist), List.of("music_songs"), ""));
        int looked = 0;
        for (final InfoItem item : found.getRelatedItems()) {
            if (++looked > 5) {
                break;
            }
            if (item instanceof StreamInfoItem && MusicRadio.sameSong(s, item.getName(),
                    ((StreamInfoItem) item).getUploaderName())) {
                return idOf(item.getUrl());
            }
        }
        return null;
    }

    private static String idOf(final String url) {
        try {
            return ServiceList.YouTube.getStreamLHFactory().fromUrl(url).getId();
        } catch (final Exception e) {
            return null;
        }
    }

    /** The sorting writes on the songs it is given. */
    private static List<MusicSong> copies(final List<MusicSong> songs) {
        final List<MusicSong> out = new ArrayList<>(songs.size());
        for (final MusicSong s : songs) {
            final MusicSong c = new MusicSong(s.serviceId, s.url, s.title, s.uploader);
            c.duration = s.duration;
            c.thumbnail = s.thumbnail;
            out.add(c);
        }
        return out;
    }
}
