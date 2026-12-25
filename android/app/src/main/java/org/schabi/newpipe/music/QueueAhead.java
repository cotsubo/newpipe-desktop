package org.schabi.newpipe.music;

import android.util.Log;

import androidx.annotation.NonNull;

import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.player.Player;
import org.schabi.newpipe.player.playback.PlaybackListener;
import org.schabi.newpipe.player.playqueue.PlayQueue;
import org.schabi.newpipe.player.playqueue.PlayQueueItem;

import java.util.ArrayList;
import java.util.List;

/**
 * A buffer for whatever queue plays as sound: the song playing and the next three are loaded
 * whole, so that each starts at once and plays through a connection that drops.
 *
 * <p>ExoPlayer loads a queue in order by itself, the song playing first, as far ahead as it is
 * allowed to; NewPipe allows it 50 seconds, and looks up only one song ahead. This gives it more
 * room and more songs. Wired in by android/apply.py: {@code LoadController} asks
 * {@link #mayLoad}, {@code MediaSourceManager} looks up {@link #next}.</p>
 *
 * <p>With a picture nothing changes: three videos would be hundreds of megabytes.</p>
 */
public final class QueueAhead {
    /** Songs loaded ahead of the one playing. */
    public static final int SONGS = 3;
    private static final String TAG = "QueueAhead";
    /**
     * What the player may hold in memory. Four songs are about 20 MB; of an hour-long talk this is
     * the next part, and what comes after it loads as the talk goes on.
     */
    private static final long MOST_BYTES = 48L << 20;
    private static final long ROOM = Math.min(MOST_BYTES, Runtime.getRuntime().maxMemory() / 5);

    private QueueAhead() {
    }

    /**
     * Whether the player may load more, beyond its usual 50 seconds.
     *
     * @param pictures whether what loads now has a picture
     * @param held     the bytes the player holds
     */
    public static boolean mayLoad(final boolean pictures, final long held) {
        return !pictures && held < ROOM;
    }

    /**
     * The songs to look up now, besides NewPipe's own one on each side: up to {@link #SONGS}
     * after the one playing. Asks for the queue's next page in time.
     */
    @NonNull
    public static List<PlayQueueItem> next(@NonNull final PlaybackListener listener,
                                           @NonNull final PlayQueue queue) {
        final List<PlayQueueItem> songs = new ArrayList<>();
        final PlayQueueItem now = queue.getItem();
        if (now == null || !(listener instanceof Player)) {
            return songs;
        }
        final Player player = (Player) listener;
        if (!isSound(player, now)) {
            return songs;
        }
        final List<PlayQueueItem> all = queue.getStreams();
        final boolean again = queue.isComplete() && player.getRepeatMode()
                == com.google.android.exoplayer2.Player.REPEAT_MODE_ALL;
        for (final int i : places(queue.getIndex(), all.size(), again)) {
            songs.add(all.get(i));
        }
        if (!queue.isComplete() && all.size() - queue.getIndex() <= SONGS) {
            queue.fetch();
        }
        Log.i(TAG, songs.size() + " songs after " + (queue.getIndex() + 1) + " of " + all.size());
        return songs;
    }

    /** Whether that one plays without a picture. */
    public static boolean isSound(@NonNull final PlaybackListener listener,
                                  @NonNull final PlayQueueItem item) {
        return item.getStreamType() == StreamType.AUDIO_STREAM
                || listener instanceof Player && ((Player) listener).isAudioOnly();
    }

    /** Which places of the queue come after {@code index}, once more from the top if it repeats. */
    static List<Integer> places(final int index, final int size, final boolean again) {
        final List<Integer> places = new ArrayList<>();
        for (int k = 1; k <= SONGS && k < size; k++) {
            if (index + k < size) {
                places.add(index + k);
            } else if (again) {
                places.add((index + k) % size);
            }
        }
        return places;
    }
}
