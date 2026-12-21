package org.schabi.newpipe.shuffle;

import android.content.Context;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.PreferenceManager;

import org.schabi.newpipe.App;
import org.schabi.newpipe.R;
import org.schabi.newpipe.databinding.PlaylistControlBinding;
import org.schabi.newpipe.fragments.list.playlist.PlaylistControlViewHolder;
import org.schabi.newpipe.player.PlayerType;
import org.schabi.newpipe.player.playqueue.PlayQueue;
import org.schabi.newpipe.player.playqueue.PlayQueueEvent;
import org.schabi.newpipe.player.playqueue.PlayQueueItem;
import org.schabi.newpipe.util.NavigationHelper;

import npd.shuffle.SmartOrder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

/**
 * NewPipe Sync's Smart shuffle, mainly for music: every song once before any repeats, songs not
 * played lately first and the ones just played last (NewPipe's own history), and no two songs by
 * one artist or uploader back to back when the list allows it (the order: {@link SmartOrder}).
 * <ul>
 * <li>Every playlist (yours, YouTube's and other services', Home Media's; also a channel's videos
 * and History) has two buttons under Play all ({@code R.layout.playlist_control}): "Smart
 * shuffle" plays the whole list smart-shuffled in the background (sound only), "Smart shuffle
 * with video" in the main player. Holding one adds the smart-shuffled list to the queue.</li>
 * <li>The player's own shuffle button ({@code PlayQueue.shuffle()}) is Smart shuffle too, keeping
 * the song that is playing; Settings → Video and audio → Smart shuffle off makes it plain random
 * again.</li>
 * <li>A list of songs of several genres plays in runs of one genre that move to genres that
 * sound alike (worship → hymns → gospel → country), not classical → rock → Christmas
 * ({@link org.schabi.newpipe.music.MusicShuffle}); a list that is mostly one genre is ordered
 * as above.</li>
 * </ul>
 */
public final class SmartShuffle {
    private static final String TAG = "SmartShuffle";
    /** Settings → Video and audio → Smart shuffle (on unless turned off). */
    public static final String SETTING = "npsync_smart_shuffle";
    /** A remote playlist is read to its end, or this far (a YouTube Mix never ends). */
    private static final int MOST_SONGS = 1500;
    private static final int MOST_PAGES = 40;
    private static final long LOADING_SECONDS = 45;

    /** A playlist's button was tapped and its songs are being read: more taps wait. */
    private static boolean busy;

    private SmartShuffle() {
    }

    public static boolean isOn(@NonNull final Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(SETTING, true);
    }

    /**
     * The player's shuffle button ({@code PlayQueue.shuffle()}): the item playing first, then the
     * rest in Smart shuffle's order (plain random when switched off in Settings). The same items,
     * so the queue keeps its size.
     */
    @NonNull
    public static List<PlayQueueItem> order(@NonNull final List<PlayQueueItem> streams,
                                            @Nullable final PlayQueueItem playing) {
        final List<PlayQueueItem> rest = new ArrayList<>(streams);
        final List<PlayQueueItem> out = new ArrayList<>(streams.size());
        if (playing != null && rest.remove(playing)) {
            out.add(playing);
        }
        out.addAll(arrange(rest, playing, false));
        return out;
    }

    /**
     * {@code PlayQueue.append()} on a shuffled queue (more of a playlist, or what you add): the
     * new items in Smart shuffle's order after the queue's last item (or at random when off).
     */
    @NonNull
    public static List<PlayQueueItem> orderAppended(@NonNull final List<PlayQueueItem> items,
                                                    @Nullable final PlayQueueItem last) {
        if (items.size() < 2) {
            return items;
        }
        return arrange(items, last, false);
    }

    /** Smart shuffle's order of these items, after {@code before}; never fails (random then). */
    @NonNull
    private static List<PlayQueueItem> arrange(@NonNull final List<PlayQueueItem> items,
                                               @Nullable final PlayQueueItem before,
                                               final boolean always) {
        try {
            final Context context = App.getInstance();
            if (always || isOn(context)) {
                final Map<String, Long> played = lastPlayed(context, items);
                // songs of several genres: in runs that move between genres that sound alike
                // (the music player's sorting); else as before
                final List<PlayQueueItem> runs =
                        org.schabi.newpipe.music.MusicShuffle.flow(items, before, played);
                if (runs != null) {
                    return runs;
                }
                return SmartOrder.order(items, before, facts(played),
                        System.currentTimeMillis(), new Random());
            }
        } catch (final Exception e) {
            Log.w(TAG, "Smart shuffle failed; shuffling at random instead", e);
        }
        final List<PlayQueueItem> out = new ArrayList<>(items);
        Collections.shuffle(out);
        return out;
    }

    private static Map<String, Long> lastPlayed(@NonNull final Context context,
                                                @NonNull final List<PlayQueueItem> items) {
        final Map<Integer, Set<String>> urls = new HashMap<>();
        for (final PlayQueueItem item : items) {
            urls.computeIfAbsent(item.getServiceId(), s -> new LinkedHashSet<>())
                    .add(item.getUrl());
        }
        // on the main thread (the player's button) the screen waits, so not for long
        final boolean main = Looper.myLooper() == Looper.getMainLooper();
        return SmartShuffleHistory.lastPlayed(context, urls, main ? 800 : 10_000);
    }

    private static SmartOrder.Facts<PlayQueueItem> facts(final Map<String, Long> played) {
        return new SmartOrder.Facts<>() {
            @Override
            public String id(final PlayQueueItem song) {
                return song.getServiceId() + " " + song.getUrl();
            }

            @Override
            public String uploader(final PlayQueueItem song) {
                return song.getUploader();
            }

            @Override
            public String title(final PlayQueueItem song) {
                return song.getTitle();
            }

            @Override
            public long lastPlayed(final PlayQueueItem song) {
                final Long at = played.get(id(song));
                return at == null ? 0 : at;
            }
        };
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The playlist screens' buttons
    //////////////////////////////////////////////////////////////////////////*/

    /** Called by {@code PlayButtonHelper.initPlaylistControlClickListener}. */
    public static void initButtons(@NonNull final AppCompatActivity activity,
                                   @NonNull final PlaylistControlBinding binding,
                                   @NonNull final PlaylistControlViewHolder holder) {
        binding.playlistCtrlSmartShuffleButton.setOnClickListener(v ->
                start(activity, holder, PlayerType.AUDIO, false));
        binding.playlistCtrlSmartShuffleVideoButton.setOnClickListener(v ->
                start(activity, holder, PlayerType.MAIN, false));
        binding.playlistCtrlSmartShuffleButton.setOnLongClickListener(v -> {
            start(activity, holder, PlayerType.AUDIO, true);
            return true;
        });
        binding.playlistCtrlSmartShuffleVideoButton.setOnLongClickListener(v -> {
            start(activity, holder, PlayerType.MAIN, true);
            return true;
        });
    }

    private static void start(@NonNull final AppCompatActivity activity,
                              @NonNull final PlaylistControlViewHolder holder,
                              @NonNull final PlayerType type, final boolean enqueue) {
        if (busy) {
            return;
        }
        final PlayQueue queue;
        try {
            queue = holder.getPlayQueue();
        } catch (final RuntimeException e) {   // the list isn't there yet
            Log.w(TAG, "No play queue yet", e);
            return;
        }
        if (queue == null || queue.isEmpty()) {
            return;
        }
        busy = true;
        final Context app = activity.getApplicationContext();
        if (!queue.isComplete()) {
            Toast.makeText(app, R.string.smart_shuffle_reading, Toast.LENGTH_SHORT).show();
        }
        final int loaded = queue.size();
        final Disposable ignored = readToTheEnd(queue)
                .observeOn(Schedulers.io())
                .map(q -> {
                    dropRepeatsRead(q, loaded);
                    q.startShuffled(arrange(new ArrayList<>(q.getStreams()), null, true));
                    return q;
                })
                .observeOn(AndroidSchedulers.mainThread())
                .doFinally(() -> busy = false)
                .subscribe(q -> play(activity, app, q, type, enqueue), e -> {
                    Log.e(TAG, "Smart shuffle failed", e);
                    Toast.makeText(app, R.string.smart_shuffle_failed, Toast.LENGTH_LONG).show();
                });
    }

    /**
     * The whole playlist (or channel), not just what the screen has loaded so far: its next pages,
     * read the way the player itself would ({@link PlayQueue#fetch()}), up to
     * {@link #MOST_SONGS}. On the main thread; the queue is disposed afterwards (the player
     * gets a copy of it).
     */
    private static Single<PlayQueue> readToTheEnd(@NonNull final PlayQueue queue) {
        if (queue.isComplete()) {
            return Single.just(queue);
        }
        return Single.<PlayQueue>create(emitter -> {
            queue.init();
            final int[] pages = {0};
            final Disposable events = queue.getBroadcastReceiver().subscribe(event -> {
                if (queue.isComplete() || queue.size() >= MOST_SONGS || pages[0] >= MOST_PAGES) {
                    emitter.onSuccess(queue);
                } else if (event.type() == PlayQueueEvent.Type.INIT
                        || event.type() == PlayQueueEvent.Type.APPEND) {
                    pages[0]++;
                    queue.fetch();
                }
            }, emitter::tryOnError);
            emitter.setCancellable(() -> {
                events.dispose();
                queue.dispose();
            });
        })
                .subscribeOn(AndroidSchedulers.mainThread())
                // slow or stuck: shuffle what was read
                .timeout(LOADING_SECONDS, TimeUnit.SECONDS, AndroidSchedulers.mainThread(),
                        Single.just(queue));
    }

    /**
     * Songs that reading on brought again (a page read twice, a Mix's repeats) are left out; the
     * ones already on the screen stay as they are.
     */
    private static void dropRepeatsRead(@NonNull final PlayQueue queue, final int loaded) {
        final Set<String> seen = new HashSet<>();
        final List<Integer> repeats = new ArrayList<>();
        final List<PlayQueueItem> items = queue.getStreams();
        for (int i = 0; i < items.size(); i++) {
            final PlayQueueItem item = items.get(i);
            if (!seen.add(item.getServiceId() + " " + item.getUrl()) && i >= loaded) {
                repeats.add(i);
            }
        }
        for (int k = repeats.size() - 1; k >= 0; k--) {
            queue.remove(repeats.get(k));
        }
    }

    private static void play(@NonNull final AppCompatActivity activity,
                             @NonNull final Context app, @NonNull final PlayQueue queue,
                             @NonNull final PlayerType type, final boolean enqueue) {
        if (enqueue) {
            NavigationHelper.enqueueOnPlayer(app, queue, type);
        } else if (type == PlayerType.MAIN && !activity.isFinishing() && !activity.isDestroyed()
                && !activity.getSupportFragmentManager().isStateSaved()) {
            NavigationHelper.playOnMainPlayer(activity, queue);
        } else {
            // also the main player's when the screen has gone meanwhile
            NavigationHelper.playOnBackgroundPlayer(app, queue, false);
        }
    }
}
