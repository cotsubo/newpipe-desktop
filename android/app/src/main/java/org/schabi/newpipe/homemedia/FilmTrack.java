package org.schabi.newpipe.homemedia;

import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.Timeline;
import com.google.android.exoplayer2.source.MediaPeriodId;
import com.google.android.exoplayer2.source.chunk.Chunk;
import com.google.android.exoplayer2.source.chunk.MediaChunk;
import com.google.android.exoplayer2.source.chunk.MediaChunkIterator;
import com.google.android.exoplayer2.source.hls.HlsManifest;
import com.google.android.exoplayer2.trackselection.BaseTrackSelection;
import com.google.android.exoplayer2.trackselection.ExoTrackSelection;

import org.schabi.newpipe.extractor.services.home.HomeFilm;
import org.schabi.newpipe.extractor.services.home.HomeFilms;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Chooses the size of each piece of a film in "Auto" ({@link FilmPlay}) for ExoPlayer, by the
 * rules both apps share ({@link HomeFilms}), and says how far to load and when there is enough to
 * play. ExoPlayer asks before each piece; while one is on its way (it can still be left for a
 * smaller one); and when one has come (what is loaded ahead may be replaced by something better).
 *
 * <p>In the background a film goes on as it is, with its picture switched off (NewPipe's Player,
 * useVideoAndSubtitles): to look up and load its sound alone would take seconds of silence, and
 * coming back as long again. ExoPlayer still asks here for its pieces. So it plays what it has
 * first, which is all there when you look again soon, and then small ones: only their sound
 * counts. When you are back, better ones take the place of those that haven't played.</p>
 *
 * <p>Lives on ExoPlayer's playback thread. Pieces and qualities are numbered as in
 * {@link HomeFilm}: the list ExoPlayer gets is in that order.</p>
 */
public final class FilmTrack extends BaseTrackSelection {
    private static final String TAG = "FilmPlay";
    /** How far ahead a film is loaded, and how far that goes down before it loads on. */
    private static final long MOST_US = 180_000_000;
    private static final long AGAIN_US = 150_000_000;
    /** As far as the memory goes; but this much always. */
    private static final long MOST_BYTES = Math.min(64L << 20,
            Runtime.getRuntime().maxMemory() / 4);
    private static final long LEAST_US = 10_000_000;
    /** While nobody looks, that goes down further before it loads on. */
    private static final long UNSEEN_AGAIN_US = 60_000_000;
    /** … and this size: the smallest one with the sound that a film has in the background. */
    private static final int UNSEEN_LINES = 360;
    /** So much of the small ones (seconds) stays when you are back: until better ones are here. */
    private static final double STAYS = 8;
    /** While a piece loads, it is looked at this often. */
    private static final long LOOK_MS = 200;

    /** The films the player has now, by their sessions: the one that plays, and the next. */
    private static final Map<String, FilmTrack> TRACKS = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<String, FilmTrack> eldest) {
            return size() > 8;
        }
    };

    private final HomeFilm film;
    private final HomeFilms.Showing showing;
    private final MediaPeriodId period;
    private final int best;                // the biggest size this phone can show (1080)
    private final double lookedUp;         // seconds you waited before the player began to
    private int selected;                  // in the order of this selection
    private int reason = C.SELECTION_REASON_INITIAL;
    private float speed = 1;
    private long lookedAt;
    private long cameLast = -1;            // the piece after which it was asked what to replace
    private int better = -1;               // the quality for what is loaded again, until piece …
    private int betterUntil;
    private boolean whole;                 // loaded to its end
    private boolean full;                  // … or as far as there is room
    private boolean begun;
    private boolean off;                   // its picture is switched off: nobody looks
    private volatile boolean unseen;       // … and the pieces are chosen for that
    private boolean small;                 // … and some of those are loaded
    private boolean back;                  // you are, and better ones are to take their place

    private FilmTrack(final HomeFilm.Asked asked, final String address,
                      final MediaPeriodId period, final ExoTrackSelection.Definition from) {
        super(from.group, from.tracks, from.type);
        film = asked.film;
        this.period = period;
        best = film.qualities().get(getIndexInTrackGroup(0)).lines;
        FilmPlay.biggest = best < film.qualities().get(0).lines ? best : 0;
        showing = FilmLoad.FILMS.play(asked, most());
        SmartPlay.stopDownload();
        lookedUp = FilmPlay.lookedUp(address);
        selected = indexFor(showing.quality());
    }

    /** {@code usual}, but for a film in "Auto" one of these (Player's track selector). */
    @NonNull
    public static ExoTrackSelection.Factory factory(
            @NonNull final ExoTrackSelection.Factory usual) {
        return (definitions, meter, period, timeline) -> {
            final ExoTrackSelection[] chosen = usual.createTrackSelections(definitions, meter,
                    period, timeline);
            final String address = addressOf(timeline, period);
            final HomeFilm.Asked asked = address == null ? null : HomeFilm.asked(address);
            for (int i = 0; asked != null && i < chosen.length; i++) {
                final ExoTrackSelection.Definition d = definitions[i];
                if (d != null && d.tracks.length > 0 && d.group.type == C.TRACK_TYPE_VIDEO) {
                    FilmTrack track;
                    synchronized (TRACKS) {
                        track = TRACKS.get(asked.session);
                    }
                    if (track == null || !track.isFor(period, d)) {
                        track = new FilmTrack(asked, address, period, d);
                        synchronized (TRACKS) {
                            TRACKS.put(asked.session, track);
                        }
                    }
                    chosen[i] = track;
                }
            }
            return chosen;
        };
    }

    /**
     * Whether this is what would be chosen there. (ExoPlayer chooses anew when captions are
     * turned on or off, say, and keeps what it had if that is the same. There is one of these for
     * a film then: the one that is asked whether to begin has to know what the other was told.)
     */
    private boolean isFor(final MediaPeriodId there, final ExoTrackSelection.Definition d) {
        boolean same = period.equals(there) && group == d.group && length == d.tracks.length;
        for (int i = 0; same && i < d.tracks.length; i++) {
            same = indexOf(d.tracks[i]) != C.INDEX_UNSET;
        }
        return same;
    }

    /**
     * No bigger than this phone can show; nor, on mobile data, than your limit there. While
     * nobody looks, a small one, and the smallest there is where it costs money.
     */
    private int most() {
        final int limit = FilmPlay.most(film.id());
        final int seen = limit > 0 ? Math.min(limit, best) : best;
        return !unseen ? seen : SmartPlay.metered() ? 1 : Math.min(seen, UNSEEN_LINES);
    }

    /** ExoPlayer has its picture now. (Or had it, and went through its tracks once more.) */
    @Override
    public void enable() {
        off = false;
    }

    /** … and now it hasn't: the app is in the background, unless {@link #enable} follows. */
    @Override
    public void disable() {
        off = true;
    }

    /** Before a size is chosen: whether anybody looks, which may have changed since the last. */
    private void look() {
        if (unseen != off) {
            unseen = off;
            back = !off && small;
            showing.atMost(most());
            Log.i(TAG, off ? "nobody looks: small pieces, once what is loaded runs low"
                    : "you look again");
        }
    }

    /** The phone went over to another network, where another limit may count. */
    static void moved() {
        final List<FilmTrack> all;
        synchronized (TRACKS) {
            all = new ArrayList<>(TRACKS.values());
        }
        for (final FilmTrack track : all) {
            track.showing.atMost(track.most());
        }
    }

    /** The address of what plays there, if the player knows it by now. */
    @Nullable
    private static String addressOf(final Timeline timeline, final MediaPeriodId period) {
        if (timeline.isEmpty() || timeline.getIndexOfPeriod(period.periodUid) == C.INDEX_UNSET) {
            return null;
        }
        final Timeline.Window w = timeline.getWindow(timeline.getPeriodByUid(period.periodUid,
                new Timeline.Period()).windowIndex, new Timeline.Window());
        if (w.manifest instanceof HlsManifest) {
            return ((HlsManifest) w.manifest).multivariantPlaylist.baseUri;
        }
        final MediaItem.LocalConfiguration local = w.mediaItem.localConfiguration;
        return local == null ? null : SmartPlay.playedAt(local.uri.toString());
    }

    /*//////////////////////////////////////////////////////////////////////////
    // How far to load, and when to play (LoadController)
    //////////////////////////////////////////////////////////////////////////*/

    /** The film among the tracks that were chosen, or null. */
    @Nullable
    public static FilmTrack in(@NonNull final ExoTrackSelection[] chosen) {
        for (final ExoTrackSelection track : chosen) {
            if (track instanceof FilmTrack) {
                return (FilmTrack) track;
            }
        }
        return null;
    }

    /** The film that plays there, or null. */
    @Nullable
    public static FilmTrack at(@NonNull final Timeline timeline,
                               @NonNull final MediaPeriodId period) {
        final String address = addressOf(timeline, period);
        final HomeFilm.Asked asked = address == null ? null : HomeFilm.asked(address);
        if (asked == null) {
            return null;
        }
        synchronized (TRACKS) {
            return TRACKS.get(asked.session);
        }
    }

    /**
     * Whether to load on. Once there is no more room, it waits until some has played: the phone's
     * radio can rest then. It waits as well from when you leave the app, with a minute loaded:
     * those pieces are as good as they were, if you are back soon. And when you are, until it was
     * looked through what came meanwhile ({@link #evaluateQueueSize}): the next piece may be one
     * of those.
     */
    public boolean mayLoad(final long aheadUs, final long bytes) {
        if (off != unseen) {
            full = off;
        }
        full = aheadUs >= (!full ? MOST_US : off ? UNSEEN_AGAIN_US : AGAIN_US)
                || bytes >= (full ? MOST_BYTES * 3 / 4 : MOST_BYTES);
        return !full && (off || !unseen || length < 2) || aheadUs < LEAST_US;
    }

    /** Whether there is enough of it to begin, or to go on after a stop. */
    public boolean mayPlay(final long aheadUs) {
        showing.has(showing.quality(), Math.max(0, aheadUs) / 1e6, false, speed);
        if (!whole && !showing.enough(FilmPlay.waited() + (begun ? 0 : lookedUp))) {
            return false;
        }
        if (!begun) {
            Log.i(TAG, String.format(Locale.ROOT, "starts %.2f s after it was opened, with %.1f s"
                    + " loaded", FilmPlay.waited() + lookedUp, aheadUs / 1e6));
        }
        begun = true;
        return true;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Which size
    //////////////////////////////////////////////////////////////////////////*/

    /** The number of this piece's quality: it is in its address (HomeFilm). */
    private static int qualityOf(final Chunk piece) {
        final List<String> path = piece.dataSpec.uri.getPathSegments();
        return Integer.parseInt(path.get(path.size() - 2));
    }

    /** This quality, or the next one below it that this phone can play. */
    private int indexFor(final int quality) {
        for (int q = quality; q < group.length; q++) {
            final int i = indexOf(q);
            if (i != C.INDEX_UNSET) {
                return i;
            }
        }
        return length - 1;
    }

    private void select(final int quality, final int why) {
        final int to = indexFor(quality);
        if (to != selected) {
            selected = to;
            reason = why;
        }
    }

    private void log(final int n, final double ahead, final String what) {
        Log.i(TAG, String.format(Locale.ROOT, "piece %d: %s, %.1f s ahead, %.2f Mbit/s%s", n,
                getSelectedFormat().height + "p " + getSelectedFormat().bitrate / 1000 + "k",
                ahead, FilmLoad.SPEED.bps() / 1e6, what));
    }

    @Override
    public void updateSelectedTrack(final long positionUs, final long aheadUs,
                                    final long availableUs,
                                    @NonNull final List<? extends MediaChunk> queue,
                                    @NonNull final MediaChunkIterator[] iterators) {
        final int was = selected;
        look();
        small = unseen || small && !queue.isEmpty();
        if (queue.isEmpty()) {                          // at the start, or after a jump
            final int n = film.pieceAt((positionUs + aheadUs) / 1e6);
            whole = false;
            better = -1;
            back = false;
            showing.has(showing.quality(), 0, false, speed);
            select(showing.from(n), C.SELECTION_REASON_INITIAL);
            log(n, 0, " (from here)");
            return;
        }
        final MediaChunk last = queue.get(queue.size() - 1);
        final int n = (int) last.chunkIndex + (last.isLoadCompleted() ? 1 : 0);
        whole = n >= film.pieces();
        if (whole) {
            // (must stay what it was: else ExoPlayer would load the last piece once more)
            select(qualityOf(last), reason);
            return;
        }
        final double ahead = Math.max(0, aheadUs) / 1e6;
        showing.has(qualityOf(last), ahead, FilmPlay.moves(), speed);
        if (back) {
            back = small = false;
            goesOn(showing.jump(), last);
        }
        if (better >= 0) {
            if (n < betterUntil) {
                showing.comes(n, better);
            }
            better = -1;
        }
        select(showing.next(n), C.SELECTION_REASON_ADAPTIVE);
        if (selected != was) {
            log(n, ahead, "");
        }
    }

    /** While a piece is on its way: whether to leave it for a smaller one, that comes in time. */
    @Override
    public boolean shouldCancelChunkLoad(final long positionUs, @NonNull final Chunk piece,
                                         @NonNull final List<? extends MediaChunk> queue) {
        final long now = SystemClock.elapsedRealtime();
        if (now - lookedAt < LOOK_MS || !(piece instanceof MediaChunk)) {
            return false;
        }
        lookedAt = now;
        final int n = (int) ((MediaChunk) piece).chunkIndex;
        final int on = qualityOf(piece);
        final double ahead = Math.max(0, piece.startTimeUs - positionUs) / 1e6;
        showing.has(on, ahead, FilmPlay.moves(), speed);
        final int to = showing.instead(n, on);
        if (to == on || indexFor(to) == indexFor(on)) {
            return false;
        }
        select(to, C.SELECTION_REASON_ADAPTIVE);
        log(n, ahead, " (instead)");
        showing.cancel(n);
        return true;
    }

    /** The next piece comes in that quality, if it is better than the last one that is loaded. */
    private void goesOn(final int quality, final MediaChunk last) {
        if (quality < qualityOf(last)) {
            better = quality;
            betterUntil = (int) last.chunkIndex + 2;
        }
    }

    /**
     * A piece has come: how many of those that are loaded stay, now that a better size comes.
     * When you are back in the app, that is what the film would begin in now.
     */
    @Override
    public int evaluateQueueSize(final long positionUs,
                                 @NonNull final List<? extends MediaChunk> queue) {
        look();
        final int size = queue.size();
        final MediaChunk last = size == 0 ? null : queue.get(size - 1);
        if (last == null || !last.isLoadCompleted()
                || !back && (better >= 0 || unseen || last.chunkIndex == cameLast)) {
            return size;
        }
        cameLast = last.chunkIndex;
        final int n = (int) last.chunkIndex + 1;
        if (n >= film.pieces() && !back) {
            return size;
        }
        final int on = qualityOf(last);
        final double ahead = Math.max(0, last.endTimeUs - positionUs) / 1e6;
        showing.has(on, ahead, FilmPlay.moves(), speed);
        final int to = back ? showing.jump() : showing.next(n);
        final double keep = back ? STAYS : showing.keep(on);
        int stay = size;
        while (stay > 1 && keep < ahead && qualityOf(queue.get(stay - 1)) > to
                && queue.get(stay - 1).startTimeUs >= positionUs + keep * 1e6) {
            stay--;
        }
        if (stay < size) {
            better = to;
            betterUntil = n;
        } else if (back && n < film.pieces()) {
            goesOn(to, last);
        }
        small &= !back;
        back = false;
        return stay;
    }

    @Override
    public void onPlaybackSpeed(final float playbackSpeed) {
        speed = playbackSpeed;
    }

    @Override
    public int getSelectedIndex() {
        return selected;
    }

    @Override
    public int getSelectionReason() {
        return reason;
    }

    @Nullable
    @Override
    public Object getSelectionData() {
        return null;
    }
}
