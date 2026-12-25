package org.schabi.newpipe.music;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.schabi.newpipe.extractor.Image;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.homemedia.SongPlay;
import org.schabi.newpipe.player.Player;
import org.schabi.newpipe.player.PlayerService;
import org.schabi.newpipe.player.playqueue.PlayQueue;
import org.schabi.newpipe.player.playqueue.SinglePlayQueue;
import org.schabi.newpipe.util.NavigationHelper;

import java.util.ArrayList;
import java.util.List;

/** Plays the music player's songs in NewPipe's own player, and follows what it plays. */
public final class MusicPlay {
    /** What the playing queue came from ("Christmas mix"), for Now Playing's title. */
    static volatile String from = "";

    private MusicPlay() {
    }

    /** NewPipe's list items for these songs (what its player plays). */
    static List<StreamInfoItem> items(@NonNull final List<MusicSong> songs) {
        final List<StreamInfoItem> out = new ArrayList<>(songs.size());
        for (final MusicSong s : songs) {
            final StreamInfoItem item = new StreamInfoItem(s.serviceId, s.url,
                    s.title.isEmpty() ? s.name : s.title,
                    s.audioOnly ? StreamType.AUDIO_STREAM : StreamType.VIDEO_STREAM);
            item.setUploaderName(s.uploader);
            item.setDuration(s.duration);
            if (!s.thumbnail.isEmpty()) {
                item.setThumbnails(List.of(new Image(s.thumbnail, Image.HEIGHT_UNKNOWN,
                        Image.WIDTH_UNKNOWN, Image.ResolutionLevel.MEDIUM)));
            }
            out.add(item);
        }
        return out;
    }

    /**
     * Plays {@code songs} from {@code start}: in the background (sound only), opening Now
     * Playing, or with video in the main player.
     */
    public static void play(@NonNull final Activity activity, @NonNull final List<MusicSong> songs,
                            final int start, final boolean video, @NonNull final String what) {
        if (songs.isEmpty()) {
            Toast.makeText(activity, "Nothing to play here yet", Toast.LENGTH_SHORT).show();
            return;
        }
        final PlayQueue queue = new SinglePlayQueue(items(songs),
                Math.max(0, Math.min(start, songs.size() - 1)));
        from = what;
        RadioQueue.other();
        if (video) {
            NavigationHelper.playOnMainPlayer(activity, queue, false);
        } else {
            if (queue.getItem() != null) {
                SongPlay.tapped(queue.getItem());
            }
            NavigationHelper.playOnBackgroundPlayer(activity, queue, false);
            activity.startActivity(new Intent(activity, NowPlayingActivity.class));
        }
    }

    /**
     * Plays a song's radio, or a mix the app made for you: these songs of yours, and among them
     * songs like them that you don't have ({@link RadioQueue}), unless that is turned off.
     */
    public static void radio(@NonNull final Activity activity,
                             @NonNull final List<MusicSong> songs, final int start,
                             final boolean video, @NonNull final String what) {
        play(activity, songs, start, video, what);
        RadioQueue.join(activity, songs, start);
    }

    /** Adds songs to what is playing: next, or at the end (starts the player if none). */
    public static void enqueue(@NonNull final Context context,
                               @NonNull final List<MusicSong> songs, final boolean next) {
        if (songs.isEmpty()) {
            return;
        }
        final PlayQueue queue = new SinglePlayQueue(items(songs), 0);
        if (next) {
            NavigationHelper.enqueueNextOnPlayer(context, queue);
        } else {
            NavigationHelper.enqueueOnPlayer(context, queue);
        }
    }

    /**
     * Follows NewPipe's player from a screen: binds to its service when it runs (never starts
     * it) and calls {@link Listener#onTick} about every 400 ms with the player, or null when
     * nothing plays. Polling, so it doesn't take the player's one screen listener from NewPipe's
     * own play-queue screen.
     */
    static final class Link implements ServiceConnection {
        interface Listener {
            void onTick(@Nullable Player player);
        }

        private final Context context;
        private final Listener listener;
        private final Handler handler = new Handler(Looper.getMainLooper());
        @Nullable
        private PlayerService service;
        private boolean bound;
        private boolean running;
        private int sinceBind;
        private final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (!running) {
                    return;
                }
                final Player p = player();
                // not connected yet (the player is starting): ask again now and then
                if (p == null && ++sinceBind % 8 == 0) {
                    unbind();
                    bind();
                }
                listener.onTick(p);
                handler.postDelayed(this, 400);
            }
        };

        Link(@NonNull final Context context, @NonNull final Listener listener) {
            this.context = context;
            this.listener = listener;
        }

        void start() {
            if (running) {
                return;
            }
            running = true;
            bind();
            handler.post(tick);
        }

        void stop() {
            running = false;
            handler.removeCallbacks(tick);
            unbind();
        }

        private void bind() {
            final Intent intent = new Intent(context, PlayerService.class);
            intent.setAction(PlayerService.BIND_PLAYER_HOLDER_ACTION);
            try {
                bound = context.bindService(intent, this, 0);
            } catch (final RuntimeException e) {
                bound = false;
            }
            sinceBind = 0;
        }

        private void unbind() {
            if (bound) {
                try {
                    context.unbindService(this);
                } catch (final RuntimeException e) {
                    // already gone
                }
                bound = false;
            }
            service = null;
        }

        /** The player when something is loaded in it, else null. */
        @Nullable
        Player player() {
            final PlayerService s = service;
            if (s == null) {
                return null;
            }
            final Player p = s.getPlayer();
            if (p == null || p.exoPlayerIsNull() || p.getPlayQueue() == null) {
                return null;
            }
            return p;
        }

        @Override
        public void onServiceConnected(final ComponentName name, final IBinder binder) {
            if (binder instanceof PlayerService.LocalBinder) {
                service = ((PlayerService.LocalBinder) binder).getService();
            }
        }

        @Override
        public void onServiceDisconnected(final ComponentName name) {
            service = null;
        }
    }
}
