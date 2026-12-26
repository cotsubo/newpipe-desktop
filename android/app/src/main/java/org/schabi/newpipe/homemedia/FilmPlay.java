package org.schabi.newpipe.homemedia;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.source.hls.HlsMediaSource;
import com.google.android.exoplayer2.video.VideoSize;

import org.schabi.newpipe.database.stream.model.StreamStateEntity;
import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.services.home.HomeFilm;
import org.schabi.newpipe.extractor.services.home.HomeFilms;
import org.schabi.newpipe.extractor.services.home.HomeMediaConfig;
import org.schabi.newpipe.extractor.services.home.HomeQuality;
import org.schabi.newpipe.extractor.services.home.HomeStreamExtractor;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.Stream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.extractor.stream.VideoStream;
import org.schabi.newpipe.local.history.HistoryRecordManager;
import org.schabi.newpipe.player.PlayerType;
import org.schabi.newpipe.player.helper.PlayerHelper;
import org.schabi.newpipe.player.helper.PlayerHolder;
import org.schabi.newpipe.player.mediaitem.MediaItemTag;
import org.schabi.newpipe.player.playback.PlaybackListener;
import org.schabi.newpipe.player.playqueue.PlayQueue;
import org.schabi.newpipe.player.playqueue.PlayQueueItem;
import org.schabi.newpipe.player.resolver.PlaybackResolver;
import org.schabi.newpipe.util.DependentPreferenceHelper;
import org.schabi.newpipe.util.ListHelper;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * "Auto", the choice a Home Media video plays in unless you pick a size yourself: the picture
 * follows the connection. The server converts the film in several sizes while it plays, and it is
 * loaded in pieces of three seconds, each in the best size the connection carries at the moment.
 * So a film starts within a few seconds, at once in the best size that won't make it wait, gets
 * better or worse while it plays, and doesn't stop to load. The rules are the same in both apps
 * ({@link org.schabi.newpipe.extractor.services.home.HomeFilms}); {@link FilmTrack} lets ExoPlayer
 * follow them, and {@link FilmLoad} gets it the pieces.
 *
 * <p>Where the connection is much faster than the film's own file (at home), "Auto" plays that,
 * through {@link SmartPlay} but without its waiting; if it doesn't keep up after all, the film
 * goes on in the sizes that follow the connection.</p>
 *
 * <p>Full screen, the app left and opened again: NewPipe looked up what plays anew each time, to
 * go over from a film to its sound alone or back. That stopped it for seconds. Now it goes on as
 * it is, with its picture switched off while nobody looks ({@link #reloads}).</p>
 *
 * <p>How fast the connection is, is known from everything the server sends: opening Home Media
 * loads pictures, and when they don't tell, a short test ({@link #opened}). And the server begins
 * with a film as soon as its page is looked up, before there is a player ({@link #opening}).</p>
 */
public final class FilmPlay {
    private static final String TAG = "FilmPlay";
    /** Its name in the list of qualities (and what is left of it: the sizes begin with digits). */
    public static final String AUTO = "Auto";
    /** Marks the address of a film's own file, for {@link SmartPlay}, when "Auto" plays it. */
    private static final String FREE = "&auto=1";
    /** The same for one that is on the phone, from another time. */
    private static final String SAVED = "&auto=2";
    private static final String K_SPEED = "speed_bps";
    private static final String K_SPEED_AT = "speed_at";
    private static final String K_SPEED_METERED = "speed_metered";
    /** A speed from the last time the app ran is better than nothing for this long. */
    private static final long SPEED_TTL_MS = 3 * 3600_000L;
    private static final long SAVE_EVERY_MS = 30_000;
    /** The film's own file isn't tried again for this long once it didn't keep up. */
    private static final long BEHIND_MS = 30 * 60_000L;
    /** … and the server isn't asked to convert again once it wouldn't. */
    private static final long REFUSED_MS = 10 * 60_000L;
    private static final long START_WITHIN_MS = 3_000;
    private static final long DRY_MS = 2_500;
    private static final long SAY_AFTER_MS = 12_000;
    /** A film that was begun early and isn't played within this time isn't wanted after all. */
    private static final long EARLY_MS = 12_000;
    /** A page that is opened is looked up within this time. */
    private static final long OPENS_MS = 30_000;
    /** What a page said about where you stopped is true for this long. */
    private static final long PAGE_MS = 60_000;
    /** After this long Android knows what a new network costs. */
    private static final long SETTLES_MS = 3_000;
    /** A place this near to where a film is, is where it is. */
    private static final long THERE_MS = 1_000;

    private static Context app;
    private static volatile long behindAt;       // SystemClock.elapsedRealtime(), 0: never
    private static volatile boolean moves;
    private static volatile long waitingSince;   // 0: it doesn't wait
    private static long savedAt;
    /** The biggest picture this phone shows, as the last film told; 0: not known. */
    static volatile int biggest;
    /** The page that is being opened to play it, by the server's id, and since when. */
    @Nullable
    private static volatile String opens;
    private static volatile long opensAt;
    /** What it is the turn of in the player's queue. */
    @Nullable
    private static volatile String turn;
    /** When films' pages were asked for, and where you had stopped: by the server's ids. */
    private static final Map<String, long[]> PAGES = latest();
    /** The sizes films come in, as NewPipe lists them. */
    private static final Map<String, List<VideoStream>> SIZES = latest();
    /** Films the server wouldn't convert, and when that was (SystemClock.elapsedRealtime()). */
    private static final Map<String, Long> REFUSED = latest();
    // main thread only:
    @Nullable
    private static Handler mainHandler;
    @Nullable
    private static volatile Runnable reload;
    @Nullable
    private static String played;                // what has played (not only been waited for)
    private static long beginsAt;                // where what is to play now begins
    private static long saidAt;

    private FilmPlay() {
    }

    private static <T> Map<String, T> latest() {
        return Collections.synchronizedMap(new LinkedHashMap<String, T>() {
            @Override
            protected boolean removeEldestEntry(final Map.Entry<String, T> eldest) {
                return size() > 30;
            }
        });
    }

    /** At start-up: the speed that was measured last, until there is a newer one. */
    static void init(final Context context) {
        app = context;
        final SharedPreferences p = HomeMedia.prefs(app);
        if (Math.abs(System.currentTimeMillis() - p.getLong(K_SPEED_AT, 0)) < SPEED_TTL_MS
                && p.getBoolean(K_SPEED_METERED, false) == SmartPlay.metered()) {
            FilmLoad.SPEED.lastTime(p.getLong(K_SPEED, 0));
        }
        HomeStreamExtractor.whenOpened(FilmPlay::opening);
    }

    static void saveSpeed() {
        final long now = SystemClock.elapsedRealtime();
        if (app != null && FilmLoad.SPEED.known()
                && (savedAt == 0 || now - savedAt > SAVE_EVERY_MS)) {
            savedAt = now;
            HomeMedia.prefs(app).edit().putLong(K_SPEED, FilmLoad.SPEED.bps())
                    .putBoolean(K_SPEED_METERED, SmartPlay.metered())
                    .putLong(K_SPEED_AT, System.currentTimeMillis()).apply();
        }
    }

    /** Home Media was opened: finds out how fast the connection is, if nothing has told yet. */
    public static void opened(final int serviceId) {
        if (serviceId == ServiceList.HomeMedia.getServiceId() && HomeMediaConfig.isSignedIn()) {
            FilmLoad.FILMS.test(SmartPlay.metered());
        }
    }

    /** Another network: what was found out about the way to the server is over. */
    static void moved() {
        behindAt = 0;
        FilmLoad.moved();
        FilmTrack.moved();
        settles();
    }

    /** … or one more: a moment later it is clear which one the phone goes by. */
    static void settles() {
        main().removeCallbacks(SETTLED);
        main().postDelayed(SETTLED, SETTLES_MS);
    }

    private static final Runnable SETTLED = () -> {
        FilmTrack.moved();
        dropPicture();
    };

    /**
     * A film's own file, or a size you picked, has its picture in it, also while nobody looks.
     * On mobile data only its sound is loaded from here on: when the phone has gone over to
     * that, or when it goes on after a pause. (Paused, it stays as it is: you may be back
     * before it does.)
     */
    private static void dropPicture() {
        final ExoPlayer exo = SmartPlay.player();
        if (exo == null || reload == null || !exo.getPlayWhenReady()
                || exo.getPlaybackState() != Player.STATE_READY
                && exo.getPlaybackState() != Player.STATE_BUFFERING) {
            return;
        }
        if (isUnseen(exo) && reloads(false, pictureOf(exo), true)) {
            Log.i(TAG, "nobody looks, and it costs money: goes on with its sound alone");
            reload.run();
        }
    }

    /**
     * Whether what is loaded costs money. Without any network, Android says so as well: but then
     * what is here plays on, and nothing could be looked up. ({@link #settles} hears of the next
     * one.)
     */
    private static boolean costs() {
        return SmartPlay.metered() && LanRoute.isOnline();
    }

    private static boolean since(final long at, final long ms) {
        return at != 0 && SystemClock.elapsedRealtime() - at < ms;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Its page is opened: before there is a player
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * A page is being opened (VideoDetailFragment).
     *
     * @param page its address if it is to play by itself, else null: when you went back to it,
     *             say. (Nor does it when you turned that off, or while something plays in the
     *             background or in a small window: NavigationHelper.openVideoDetailFragment)
     */
    public static void opens(final int serviceId, @Nullable final String page) {
        final PlayerType player = PlayerHolder.getInstance().getType();
        final boolean plays = serviceId == ServiceList.HomeMedia.getServiceId()
                && (player == null || player == PlayerType.MAIN)
                && PlayerHelper.isAutoplayAllowedByUser(app);
        final String item = plays ? SmartPlay.itemIdOf(page) : null;
        if (item == null || !item.equals(opens)) {
            FilmLoad.FILMS.notEarly(null);      // you left the page before this one
        }
        opens = item;
        opensAt = SystemClock.elapsedRealtime();
    }

    /** Whether the page of that one was opened a moment ago, to play by itself. */
    static boolean opensNow(final String item) {
        return item.equals(opens) && since(opensAt, OPENS_MS);
    }

    /** The queue looks up what it is to play now (MediaSourceManager), and then what follows. */
    public static void turnOf(@NonNull final PlayQueueItem item) {
        turn = item.getServiceId() == ServiceList.HomeMedia.getServiceId()
                ? SmartPlay.itemIdOf(item.getUrl()) : null;
    }

    /**
     * A film's page is being looked up. If that is because the film is to play now, the server
     * begins with it at once, where it will start: until NewPipe has the rest of the page and a
     * player ready, a second or two pass, and the server takes as long to begin converting. (On
     * the thread that loads the page.)
     */
    private static void opening(final String id, final String page, final String film,
                                final List<VideoStream> sizes, final long ownBps,
                                final long stoppedAt, final long begun) {
        final String item = id.toLowerCase(Locale.ROOT);
        PAGES.put(item, new long[]{begun, stoppedAt});
        SIZES.put(item, sizes);
        if (!item.equals(turn) && !opensNow(item)) {
            return;         // it is for later, or for something else (to save it, say)
        }
        try {
            begin(page, HomeFilm.asked(film), film, ownBps, stoppedAt);
        } catch (final RuntimeException e) {
            Log.w(TAG, "can't begin before the player is there", e);
        }
    }

    private static void begin(final String page, @Nullable final HomeFilm.Asked any,
                              final String address, final long ownBps, final long stoppedAt) {
        if (any == null || isRefused(any.film.id())
                || isEnoughFor(ownBps, any.film.seconds(), SmartPlay.metered())) {
            return;                             // it won't play in pieces
        }
        final int piece = any.film.pieceAt(startOf(page, any.film.seconds(), stoppedAt) / 1000.0
                + 0.01);
        final String session = newSession();
        final int most = most(any.film.id());
        if (FilmLoad.FILMS.early(HomeFilm.asked(named(address, any.film, session)),
                most > 0 && biggest > 0 ? Math.min(most, biggest) : Math.max(most, biggest),
                piece, HomeMediaConfig.deviceId()) == null) {
            return;
        }
        Log.i(TAG, "begins with piece " + piece + " before there is a player");
        main().postDelayed(() -> FilmLoad.FILMS.notEarly(session), EARLY_MS);
    }

    /** Where NewPipe will start it, in milliseconds: where you stopped here, else elsewhere. */
    private static long startOf(final String page, final long seconds, final long stoppedAt) {
        if (DependentPreferenceHelper.getResumePlaybackEnabled(app)) {
            final StreamStateEntity here = new HistoryRecordManager(app).loadStreamState(
                    new StreamInfoItem(ServiceList.HomeMedia.getServiceId(), page, "",
                            StreamType.VIDEO_STREAM)).blockingGet();
            if (here != null && here.isValid(seconds) && !here.isFinished(seconds)) {
                return here.getProgressMillis();
            }
        }
        return stoppedAt * 1000;
    }

    private static String newSession() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /** The film's address under the name of one playing of it. */
    private static String named(final String address, final HomeFilm film, final String session) {
        final int query = address.indexOf('?');
        return address.substring(0, address.lastIndexOf("/Videos/")) + film.folder(session)
                + "film.m3u8" + (query < 0 ? "" : address.substring(query));
    }

    /** What the page of that item (the server's id) said a moment ago, or null. */
    @Nullable
    private static long[] pageOf(@Nullable final String id) {
        final long[] page = id == null ? null : PAGES.get(id);
        return page == null || System.nanoTime() - page[0] > PAGE_MS * 1_000_000 ? null : page;
    }

    /** Where you had stopped it when its page was opened a moment ago, in seconds, or -1. */
    static long stoppedAt(final String id) {
        final long[] page = pageOf(id);
        return page == null ? -1 : page[1];
    }

    /**
     * Where an item of the queue begins, in milliseconds: where NewPipe goes on with it, else
     * where you stopped on another device (the TV, say), else below 0: at its beginning.
     */
    private static long placeOf(final PlayQueueItem item) {
        final long here = item.getRecoveryPosition();
        if (here >= 0) {
            return from(item.getUrl(), here);
        }
        // None, or not a place: NewPipe also saves one while it doesn't know how long the video
        // is, and that is far below 0 as well.
        final long seconds = stoppedAt(SmartPlay.itemIdOf(item.getUrl()));
        return seconds > 0 ? from(item.getUrl(), seconds * 1000) : C.TIME_UNSET;
    }

    /**
     * The player is about to load what the queue has now (Player.onPlaybackUnblock). A film's
     * place it has to know before: NewPipe tells it right after, and until then it asks for the
     * film's beginning, which the server would convert instead of what it has begun already.
     */
    public static void prepares(@NonNull final ExoPlayer exo, @Nullable final PlayQueue queue) {
        final PlayQueueItem item = queue == null ? null : queue.getItem();
        if (item != null && isAuto(item.getUrl())) {
            begins(exo, queue.getIndex(), placeOf(item));
        }
    }

    /** NewPipe goes to where an item of the queue begins (Player.onPlaybackSynchronize). */
    public static void goes(@NonNull final ExoPlayer exo, final int index,
                            @NonNull final PlayQueueItem item) {
        final long place = placeOf(item);
        if (!isAuto(item.getUrl()) || index != exo.getCurrentMediaItemIndex()
                || Math.max(0, place) != exo.getCurrentPosition()) {
            begins(exo, index, place);
        }                                       // (else it is there already: prepares)
        if (item.getRecoveryPosition() < 0 && place > 0) {
            SmartPlay.sayPickedUp(stoppedAt(SmartPlay.itemIdOf(item.getUrl())));
        }
    }

    /** What plays now goes on where you stopped on another device: that is known only now. */
    static void begins(final ExoPlayer exo, final long seconds) {
        begins(exo, exo.getCurrentMediaItemIndex(),
                from(SmartPlay.currentItem(exo), seconds * 1000));
    }

    private static void begins(final ExoPlayer exo, final int index, final long place) {
        beginsAt = Math.max(0, place);
        exo.seekTo(index, place < 0 ? C.TIME_UNSET : place);
    }

    /**
     * How long you had been waiting for this film when the player began to: its page was looked
     * up first, if it plays by itself.
     */
    static double lookedUp(final String address) {
        final long[] page = pageOf(SmartPlay.itemIdOf(address));
        final double before = page == null ? 0
                : (System.nanoTime() - page[0]) / 1e9 - waited();
        return before > 0 && before < 10 && PlayerHelper.isAutoplayAllowedByUser(app) ? before : 0;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Whether you look (Player)
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * The app was left or opened again, or the phone turned (Player.useVideoAndSubtitles):
     * whether a video from Home Media, whose sound also comes alone, has to be looked up anew. It
     * hasn't when its picture is there already; nor when nobody looks: it goes on, with its
     * picture switched off, and a film in pieces takes small ones from then on
     * ({@link FilmTrack}). But where it costs money, only the sound of any other is loaded.
     *
     * @param seen    whether you look
     * @param picture what plays, if its picture comes with it; null: only its sound does
     * @param known   whether the player knows by now what is in it. Until then nothing of it plays;
     *                and it would load the biggest picture, as it isn't asked for any
     */
    public static boolean reloads(final boolean seen, @Nullable final VideoStream picture,
                                  final boolean known) {
        if (seen || picture == null) {
            return seen && picture == null;
        }
        return !known || HomeFilm.asked(picture.getContent()) == null && costs();
    }

    /**
     * A video goes on that was paused when you left the app (MainPlayerUi). NewPipe leaves its
     * picture on then, and switches it off only if its own button in the notification lets it go
     * on, not that of your headphones: a film would be loaded as if you looked.
     */
    public static void goesOnUnseen(@NonNull final org.schabi.newpipe.player.Player player,
                                    @NonNull final BooleanSupplier unseen) {
        main().post(() -> {             // (the player tells others first that it plays)
            if (unseen.getAsBoolean() && player.isPlaying() && !player.isAudioOnly()
                    && player.getCurrentStreamInfo().filter(SmartPlay::hasSoundAlone)
                    .isPresent()) {
                Log.i(TAG, "it was paused when you left: goes on without its picture");
                player.useVideoAndSubtitles(false);
            }
        });
    }

    /** Whether nobody looks at what plays: the app is in the background. */
    private static boolean isUnseen(final ExoPlayer exo) {
        return exo.getTrackSelectionParameters().disabledTrackTypes.contains(C.TRACK_TYPE_VIDEO);
    }

    /** What plays, if it is a video whose sound also comes alone, and has its picture with it. */
    @Nullable
    private static VideoStream pictureOf(final ExoPlayer exo) {
        final MediaItemTag tag = MediaItemTag.from(exo.getCurrentMediaItem()).orElse(null);
        return tag == null || !tag.getMaybeStreamInfo().filter(SmartPlay::hasSoundAlone).isPresent()
                ? null : tag.getMaybeQuality().map(MediaItemTag.Quality::getSelectedVideoStream)
                .orElse(null);
    }

    /**
     * Whether what the queue has looked up for later is of the wrong kind by now
     * (MediaSourceManager): a video from Home Media with its picture, though nobody looks, or
     * only its sound, though you are back.
     */
    public static boolean isOfOtherKind(@NonNull final MediaSource found,
                                        @NonNull final PlaybackListener listener) {
        final MediaItemTag tag = MediaItemTag.from(found.getMediaItem()).orElse(null);
        return tag != null && listener instanceof org.schabi.newpipe.player.Player
                && tag.getMaybeStreamInfo().filter(SmartPlay::hasSoundAlone).isPresent()
                && tag.getMaybeQuality().isPresent()
                == ((org.schabi.newpipe.player.Player) listener).isAudioOnly();
    }

    /**
     * Whether it is its turn now, you look, and only its sound is there (MediaSourceManager puts
     * it into the queue anew then). When the one before it has just ended, the player is at it
     * by itself: if it was taken away there, the player would go on to the one after it. So it
     * is looked up anew where it is, like a film that you come back to.
     */
    public static boolean lacksPicture(@NonNull final MediaSource found,
                                       @NonNull final PlaybackListener listener) {
        if (!isOfOtherKind(found, listener)
                || ((org.schabi.newpipe.player.Player) listener).isAudioOnly()) {
            return false;
        }
        final PlayQueue queue = ((org.schabi.newpipe.player.Player) listener).getPlayQueue();
        final ExoPlayer exo = SmartPlay.player();
        if (exo == null || queue == null || exo.getCurrentMediaItemIndex() != queue.getIndex()) {
            return true;
        }
        Log.i(TAG, "it plays already, and you look: goes on with its picture");
        main().post(() -> {
            if (reload != null) {
                reload.run();
            }
        });
        return false;
    }

    /**
     * Whether the player is where that item is to go on (Player.handleIntent). When a film goes
     * over to the background by its button, NewPipe notes its place, and jumps there right after:
     * a jump back, by a few hundredths of a second, to what the player has just thrown away.
     */
    public static boolean isAt(@NonNull final ExoPlayer exo, @NonNull final PlayQueueItem item) {
        return item.getServiceId() == ServiceList.HomeMedia.getServiceId()
                && Math.abs(exo.getCurrentPosition() - item.getRecoveryPosition()) < THERE_MS;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The choice (VideoPlaybackResolver, VideoPlayerUi)
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * You haven't picked a size (or picked "Auto"): puts "Auto" on top of a film's sizes, and
     * plays that.
     *
     * @param streams       highest quality first, as NewPipe sorts them
     * @param newPipeChoice the one NewPipe would play. On mobile data nothing better does (that is
     *                      your limit there: {@link #most})
     * @return which one plays
     */
    public static int pick(@NonNull final StreamInfo info, @NonNull final List<VideoStream> streams,
                           final int newPipeChoice) {
        final String film = filmIn(info, streams);
        if (film == null) {
            return SmartPlay.pickQuality(info, streams, newPipeChoice);
        }
        final int own = ownFile(streams);
        streams.add(0, auto(info, streams, film, own));
        return own < 0 || !isRefused(HomeFilm.asked(film).film.id()) ? 0
                : 1 + (SmartPlay.metered() ? Math.max(own, newPipeChoice) : own);
    }

    /** Whether the server wouldn't convert this film, a moment ago. */
    private static boolean isRefused(final String id) {
        final Long at = REFUSED.get(id.toLowerCase(Locale.ROOT));
        return at != null && since(at, REFUSED_MS);
    }

    /** You picked a size: "Auto" is there to go back to, above it. */
    public static int picked(@NonNull final StreamInfo info,
                             @NonNull final List<VideoStream> streams, final int choice) {
        final String film = filmIn(info, streams);
        if (film == null) {
            return choice;
        }
        streams.add(0, auto(info, streams, film, ownFile(streams)));
        return choice + 1;
    }

    /** The address of the film in all sizes at once, or null. */
    @Nullable
    private static String filmIn(final StreamInfo info, final List<VideoStream> streams) {
        if (info.getServiceId() != ServiceList.HomeMedia.getServiceId()) {
            return null;
        }
        for (final VideoStream s : streams) {
            final String all = s.getManifestUrl();
            if (all != null && HomeFilm.asked(all) != null) {
                return all;
            }
        }
        return null;
    }

    /** The film's own file, sent as it is, or -1. */
    private static int ownFile(final List<VideoStream> streams) {
        for (int i = 0; i < streams.size(); i++) {
            if (streams.get(i).getId().startsWith("original-")
                    && streams.get(i).getDeliveryMethod() == DeliveryMethod.PROGRESSIVE_HTTP) {
                return i;
            }
        }
        return -1;
    }

    /**
     * "Auto" for this film: its own file, when that starts at once and stays well ahead, or is on
     * the phone from another time; else all its sizes.
     */
    private static VideoStream auto(final StreamInfo info, final List<VideoStream> streams,
                                    final String film, final int own) {
        SIZES.put(HomeFilm.asked(film).film.id().toLowerCase(Locale.ROOT), info.getVideoStreams());
        final VideoStream.Builder b = new VideoStream.Builder().setResolution(AUTO)
                .setIsVideoOnly(false);
        final VideoStream file = own < 0 ? null : streams.get(own);
        final boolean saved = file != null
                && SmartPlay.isSaved(PlaybackResolver.cacheKeyOf(info, file));
        if (saved || file != null && isEnoughFor(SmartPlay.bitrateOf(file), info.getDuration(),
                SmartPlay.metered())) {
            return b.setId("auto-" + SmartPlay.bitrateOf(file))
                    .setContent(file.getContent() + (saved ? SAVED : FREE), true)
                    .setDeliveryMethod(DeliveryMethod.PROGRESSIVE_HTTP).build();
        }
        return b.setId("auto-0").setContent(film, true).setDeliveryMethod(DeliveryMethod.HLS)
                .build();
    }

    /**
     * On mobile data a film gets no bigger than what NewPipe would play of it there: that is your
     * limit. (The phone may go over to mobile data, or back, while it plays.)
     *
     * @param id the server's
     * @return 720, say, or 0: any size
     */
    static int most(final String id) {
        final List<VideoStream> sizes = SIZES.get(id.toLowerCase(Locale.ROOT));
        if (sizes == null || !SmartPlay.metered()) {
            return 0;
        }
        final List<VideoStream> sorted = ListHelper.getSortedStreamVideosList(app, sizes, null,
                false, true);
        final int choice = PlayerHolder.getInstance().getType() == PlayerType.POPUP
                ? ListHelper.getPopupDefaultResolutionIndex(app, sorted)
                : ListHelper.getDefaultResolutionIndex(app, sorted);
        final String size = choice < 0 ? ""
                : sorted.get(choice).getResolution().replaceAll("p.*", "");
        return size.matches("\\d{2,5}") ? Integer.parseInt(size) : 0;
    }

    /** Whether the connection is, by far. (0: there is no file to play as it is) */
    private static boolean isEnoughFor(final long ownBps, final long seconds,
                                       final boolean metered) {
        return ownBps > 0 && !metered && !since(behindAt, BEHIND_MS) && FilmLoad.SPEED.known()
                && HomeQuality.originalFits(FilmLoad.SPEED.bps(), ownBps, seconds);
    }

    /** Which key its own file is kept under on the phone, when "Auto" plays that. */
    static String keyOfOwnFile(final StreamInfo info, final String usual) {
        final int own = ownFile(info.getVideoStreams());
        return own < 0 ? usual : PlaybackResolver.cacheKeyOf(info, info.getVideoStreams().get(own));
    }

    /** Whether that is the film's own file, played by "Auto". */
    static boolean isFree(@Nullable final String address) {
        return address != null && (address.endsWith(FREE) || address.endsWith(SAVED));
    }

    /** Whether it is, and comes from the server. */
    private static boolean isStreamed(@Nullable final String address) {
        return address != null && address.endsWith(FREE);
    }

    /** What the button says: "Auto 480p", with the size of the picture at the moment. */
    @NonNull
    public static String label(@NonNull final VideoStream stream) {
        if (!AUTO.equals(stream.getResolution())) {
            return stream.getResolution();
        }
        final ExoPlayer exo = SmartPlay.player();
        final VideoSize size = exo == null ? VideoSize.UNKNOWN : exo.getVideoSize();
        return size.width <= 0 || size.height <= 0 ? AUTO
                : AUTO + " " + HomeFilm.label(size.width, size.height);
    }

    /** What the list to choose from says: "MPEG-4 720p", or "Auto". */
    @NonNull
    public static String name(@NonNull final VideoStream stream) {
        return (MediaFormat.getNameById(stream.getFormatId()) + " " + stream.getResolution())
                .trim();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // What ExoPlayer plays (SmartPlay.buildMediaSource)
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * A film in "Auto" as ExoPlayer wants it, or null: it is something else. Each time under a
     * new name (session): what the server was converting for the time before is being stopped.
     * But when it was begun early, that goes on.
     */
    @Nullable
    static MediaItem item(final Stream stream, @Nullable final Object tag) {
        final String address = stream.getContent();
        final HomeFilm.Asked asked = HomeFilm.asked(address);
        if (asked == null) {
            return null;
        }
        final String early = FilmLoad.FILMS.begunAs(asked.film);
        return new MediaItem.Builder().setTag(tag).setUri(named(address, asked.film,
                early == null ? newSession() : early)).build();
    }

    static MediaSource source(final MediaItem film) {
        return new HlsMediaSource.Factory(FilmLoad.Source::new)
                .setAllowChunklessPreparation(true)
                .setLoadErrorHandlingPolicy(new FilmLoad.Patience())
                .createMediaSource(film);
    }

    /**
     * Where to begin with a film, to go on at {@code ms}: at the start of its piece, up to three
     * seconds earlier. From inside a piece the next one would have to be there as well before
     * there is enough to play.
     *
     * @param page the film's page or address
     */
    public static long from(@Nullable final String page, final long ms) {
        final String address = page == null ? null : SmartPlay.playedAt(page);
        final HomeFilm.Asked asked = address == null ? null : HomeFilm.asked(address);
        if (asked == null || ms <= 0) {
            return ms;
        }
        return (asked.film.pieceMicros(asked.film.pieceAt(ms / 1000.0 + 0.01)) + 999) / 1000;
    }

    /** The same for a jump, unless that place is loaded. */
    public static long to(@NonNull final ExoPlayer exo, final long ms) {
        return ms >= exo.getCurrentPosition() && ms <= exo.getBufferedPosition() ? ms
                : from(SmartPlay.currentItem(exo), ms);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // While it plays (main thread)
    //////////////////////////////////////////////////////////////////////////*/

    private static synchronized Handler main() {
        if (mainHandler == null) {
            mainHandler = new Handler(Looper.getMainLooper());
        }
        return mainHandler;
    }

    /** @param again makes the player look up what plays anew, and go on from where it is */
    static void attach(final ExoPlayer exo, final Runnable again) {
        reload = again;
        moves = false;
        waitingSince = 0;
        played = null;
        exo.addListener(new Player.Listener() {
            @Override
            public void onIsPlayingChanged(final boolean isPlaying) {
                moves = isPlaying;
                if (isPlaying) {
                    played = SmartPlay.currentItem(exo);
                }
            }

            @Override
            public void onPlaybackStateChanged(final int state) {
                final long now = SystemClock.elapsedRealtime();
                final boolean waits = state == Player.STATE_BUFFERING;
                if (waits == (waitingSince != 0)) {
                    return;
                }
                if (isAuto(SmartPlay.currentItem(exo))) {
                    Log.i(TAG, waits ? "waits at " + exo.getCurrentPosition() / 1000.0
                            : String.format(Locale.ROOT, "enough after %.2f s, at %.1f",
                            (now - waitingSince) / 1000.0, exo.getCurrentPosition() / 1000.0));
                }
                waitingSince = waits ? now : 0;
                watch(exo);
            }

            @Override
            public void onPositionDiscontinuity(@NonNull final Player.PositionInfo before,
                                                @NonNull final Player.PositionInfo after,
                                                final int why) {
                // It waits for another place now. (Where a film begins isn't another one: you
                // are waiting for it since it was opened.)
                if (waitingSince != 0 && after.positionMs != beginsAt) {
                    waitingSince = SystemClock.elapsedRealtime();
                    watch(exo);
                }
            }

            @Override
            public void onPlayWhenReadyChanged(final boolean playWhenReady, final int why) {
                watch(exo);
                if (playWhenReady) {
                    main().post(FilmPlay::dropPicture);
                }
            }
        });
    }

    /** The player is gone. (There may be a new one already.) */
    static void released() {
        turn = null;
        final Runnable gone = reload;
        main().post(() -> {
            if (reload == gone) {
                reload = null;
            }
        });
    }

    static boolean moves() {
        return moves;
    }

    /** For how many seconds the player has been waiting for something to play. */
    static double waited() {
        final long since = waitingSince;
        return since == 0 ? 0 : (SystemClock.elapsedRealtime() - since) / 1000.0;
    }

    private static boolean isAuto(@Nullable final String item) {
        final String address = item == null ? null : SmartPlay.playedAt(item);
        return address != null && (isFree(address) || HomeFilm.asked(address) != null);
    }

    /**
     * "Auto" plays the film's own file, from the server: when that doesn't begin, or runs dry
     * after all, the film goes on in the sizes that follow the connection.
     */
    private static void watch(final ExoPlayer exo) {
        main().removeCallbacksAndMessages(BEHIND);
        if (waitingSince == 0 || !exo.getPlayWhenReady()
                || !isStreamed(SmartPlay.playedAt(SmartPlay.currentItem(exo)))) {
            return;
        }
        final long most = SmartPlay.currentItem(exo).equals(played) ? DRY_MS : START_WITHIN_MS;
        final Runnable behind = () -> {
            if (waitingSince != 0 && exo.getPlayWhenReady() && reload != null
                    && isStreamed(SmartPlay.playedAt(SmartPlay.currentItem(exo)))) {
                Log.i(TAG, "the film's own file doesn't keep up");
                behindAt = SystemClock.elapsedRealtime();
                reload.run();
            }
        };
        main().postAtTime(behind, BEHIND, SystemClock.uptimeMillis() + Math.max(0,
                most - (SystemClock.elapsedRealtime() - waitingSince)));
    }

    private static final Object BEHIND = new Object();

    /** Every second (SmartPlay). */
    static void tick(final ExoPlayer exo) {
        saveSpeed();
        final String address = SmartPlay.playedAt(SmartPlay.currentItem(exo));
        final HomeFilm.Asked film = address == null ? null : HomeFilm.asked(address);
        if (film == null || waitingSince == 0 || !exo.getPlayWhenReady()) {
            return;
        }
        if (FilmLoad.refused(film) > 5 && reload != null && !isRefused(film.film.id())) {
            // It answers, but doesn't convert the film: its own file may still play.
            Log.i(TAG, "the server doesn't convert the film");
            REFUSED.put(film.film.id().toLowerCase(Locale.ROOT), SystemClock.elapsedRealtime());
            reload.run();
        } else if (FilmLoad.failing(film) > SAY_AFTER_MS / 2 && waited() * 1000 > SAY_AFTER_MS
                && !since(saidAt, 60_000)) {
            saidAt = SystemClock.elapsedRealtime();
            Toast.makeText(app, "Your home media server isn't answering. The film goes on by "
                    + "itself when it does.", Toast.LENGTH_LONG).show();
        }
    }
}
