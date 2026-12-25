package org.schabi.newpipe.music;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceManager;

import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.homemedia.LanRoute;
import org.schabi.newpipe.player.playqueue.PlayQueue;
import org.schabi.newpipe.player.playqueue.PlayQueueItem;
import org.schabi.newpipe.player.playqueue.SinglePlayQueue;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * The radio's new songs: when a song's radio or a mix made for you starts, your own songs play at
 * once, and songs like them that you haven't saved, downloaded or heard join the queue a few
 * seconds later ({@link MusicRadio} chooses and places them, {@link SongsLike} asks YouTube).
 * Settings → Video and audio, or the music player's ⋮: on unless turned off.
 */
public final class RadioQueue {
    /** The setting's key (android/apply.py puts it into NewPipe's settings). */
    public static final String SETTING = "npsync_music_new_songs";
    private static final String TAG = "RadioQueue";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** How often the player is looked for, every 400 ms, until the new songs are given up. */
    private static final int MOST_LOOKS = 150;
    private static final int MOST_REMEMBERED = 400;
    /** New songs looked up until one can play; when none of them can, none is added. */
    private static final int TRIES = 3;

    /** The new songs found since the app started, by "serviceId url": their names and genres. */
    private static final Map<String, MusicSong> FOUND = Collections.synchronizedMap(
            new LinkedHashMap<>());
    /** Counts the queues the music player started: a later one ends the search for this one. */
    private static int turn;

    private RadioQueue() {
    }

    static boolean isOn(@NonNull final Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(SETTING, true);
    }

    static void set(@NonNull final Context context, final boolean on) {
        PreferenceManager.getDefaultSharedPreferences(context).edit().putBoolean(SETTING, on)
                .apply();
    }

    /** The song at this address: one of yours, or one the radio found; null when neither. */
    @Nullable
    static MusicSong song(final int serviceId, @NonNull final String url) {
        final MusicLibrary.Snapshot lib = MusicLibrary.current();
        final MusicSong own = lib == null ? null : lib.find(serviceId, url);
        return own != null ? own : FOUND.get(serviceId + " " + url);
    }

    /** "Worship", or "New · Worship" for a song the radio found. */
    @NonNull
    static String label(@NonNull final MusicSong s) {
        final String genre = MusicGenres.label(s.flowGroup());
        return !FOUND.containsKey(s.id()) ? genre : genre.isEmpty() ? "New" : "New · " + genre;
    }

    /** You chose another genre for a song: one the radio found shows it from now on. */
    static void chosen(@NonNull final String id, @NonNull final String genre) {
        final MusicSong s = FOUND.get(id);
        if (s != null) {
            MusicRadio.choose(s, genre);
        }
    }

    /** Another queue starts (on the main thread). */
    static void other() {
        turn++;
    }

    /** A radio of these songs has just been started: finds what is new and adds it. */
    static void join(@NonNull final Context context, @NonNull final List<MusicSong> songs,
                     final int start) {
        final Context app = context.getApplicationContext();
        final MusicLibrary.Snapshot lib = MusicLibrary.current();
        if (!isOn(app) || lib == null || songs.isEmpty()) {
            return;
        }
        final int mine = turn;
        final MusicSong first = songs.get(start);
        final List<MusicSong> coming = new ArrayList<>(songs.subList(start + 1, songs.size()));
        new Thread(() -> {
            try {
                final long t0 = System.currentTimeMillis();
                if (LanRoute.internetOut()) {
                    return;
                }
                final List<MusicSong> fresh = find(app, lib, first, coming);
                Log.i(TAG, fresh.size() + " new songs for " + songs.size() + " of yours in "
                        + (System.currentTimeMillis() - t0) + " ms");
                if (!fresh.isEmpty()) {
                    MAIN.post(() -> add(app, mine, lib, songs, fresh));
                }
            } catch (final Exception e) {
                Log.w(TAG, "No new songs this time", e);        // yours play on
            }
        }, "music-radio-queue").start();
    }

    private static List<MusicSong> find(final Context app, final MusicLibrary.Snapshot lib,
                                        final MusicSong first, final List<MusicSong> coming)
            throws Exception {
        final MusicRadio.Known known = new MusicRadio.Known();
        for (final MusicSong s : lib.songs) {
            known.add(s);
        }
        for (final String id : lib.ids) {
            known.add(id);
        }
        for (final PlayLog.Entry e : PlayLog.plays(app)) {
            known.add(e.id());                      // (since the library was read)
        }
        for (final String url : downloads(app)) {
            known.add(ServiceList.YouTube.getServiceId() + " " + url);
        }
        final List<MusicSong> queue = new ArrayList<>(coming);
        queue.add(first);
        final List<MusicSong> fresh = MusicRadio.fresh(
                SongsLike.all(MusicRadio.seeds(first, coming, new Random())), queue, known,
                PlayLog.choices(app));
        return canPlay(fresh) ? fresh : new ArrayList<>();
    }

    /**
     * Takes out new songs until the first one can play. Where YouTube refuses this phone's address
     * (a VPN's) or can't be reached none would, and the radio stays your own songs.
     */
    private static boolean canPlay(final List<MusicSong> fresh) {
        for (int n = 0; n < TRIES && !fresh.isEmpty(); n++) {
            try {
                StreamInfo.getInfo(ServiceList.YouTube, fresh.get(0).url);
                return true;
            } catch (final SignInConfirmNotBotException e) {
                Log.i(TAG, "YouTube refuses this connection: only your own songs");
                return false;
            } catch (final Exception e) {
                Log.i(TAG, "One new song can't play: " + e);
                fresh.remove(0);
            }
        }
        return false;
    }

    /** The pages of what NewPipe has downloaded. */
    private static List<String> downloads(final Context app) {
        final List<String> urls = new ArrayList<>();
        final File file = app.getDatabasePath("downloads.db");
        if (!file.exists()) {
            return urls;
        }
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null,
                SQLiteDatabase.OPEN_READONLY);
             Cursor c = db.rawQuery("SELECT url FROM finished_missions", null)) {
            while (c.moveToNext()) {
                urls.add(c.getString(0));
            }
        } catch (final RuntimeException e) {
            Log.w(TAG, "Couldn't read the downloads", e);
        }
        return urls;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Into the queue that plays
    //////////////////////////////////////////////////////////////////////////*/

    /** Waits for the player to have this radio's queue, and puts the new songs into it. */
    private static void add(final Context app, final int mine, final MusicLibrary.Snapshot lib,
                            final List<MusicSong> songs, final List<MusicSong> fresh) {
        final MusicPlay.Link[] link = new MusicPlay.Link[1];
        final int[] looks = new int[1];
        link[0] = new MusicPlay.Link(app, player -> {
            final PlayQueue queue = player == null ? null : player.getPlayQueue();
            if (turn != mine || ++looks[0] > MOST_LOOKS) {
                link[0].stop();
            } else if (queue != null && isRadio(queue, songs)) {
                link[0].stop();
                weaveInto(queue, lib, fresh);
            }
        });
        link[0].start();
    }

    /** Whether the player plays this radio, perhaps shuffled, or with something added to it. */
    private static boolean isRadio(final PlayQueue queue, final List<MusicSong> songs) {
        final Set<String> ids = new HashSet<>();
        for (final MusicSong s : songs) {
            ids.add(s.id());
        }
        final PlayQueueItem now = queue.getItem();
        if (now == null || !ids.contains(id(now))) {
            return false;
        }
        int own = 0;
        for (final PlayQueueItem item : queue.getStreams()) {
            own += ids.contains(id(item)) ? 1 : 0;
        }
        return own * 2 > songs.size();
    }

    private static String id(final PlayQueueItem item) {
        return item.getServiceId() + " " + item.getUrl();
    }

    private static MusicSong songOf(final MusicLibrary.Snapshot lib, final PlayQueueItem item) {
        final MusicSong own = lib.find(item.getServiceId(), item.getUrl());
        if (own != null) {
            return own;
        }
        final MusicSong s = new MusicSong(item.getServiceId(), item.getUrl(), item.getTitle(),
                item.getUploader());
        s.duration = item.getDuration();
        MusicGenres.classify(Collections.singletonList(s));
        return s;
    }

    /**
     * Adds the new songs at the queue's end, as "Add to queue" does, and moves each to its place
     * after the song playing now, as "Play next" does. On the main thread, where the player moves
     * on, so the song playing can't change halfway.
     */
    private static void weaveInto(final PlayQueue queue, final MusicLibrary.Snapshot lib,
                                  final List<MusicSong> fresh) {
        final int index = queue.getIndex();
        final List<MusicSong> coming = new ArrayList<>();
        final List<PlayQueueItem> streams = queue.getStreams();
        for (int i = index + 1; i < streams.size(); i++) {
            // (one that NewPipe queued by itself at the end goes when something is appended)
            if (i < streams.size() - 1 || !streams.get(i).isAutoQueued()) {
                coming.add(songOf(lib, streams.get(i)));
            }
        }
        final List<MusicSong> order = MusicRadio.weave(songOf(lib, streams.get(index)), coming,
                fresh, lib.patterns, System.currentTimeMillis(), new Random());
        final List<MusicSong> added = new ArrayList<>();
        final List<Integer> places = new ArrayList<>();
        final Map<MusicSong, Boolean> isFresh = new IdentityHashMap<>();
        for (final MusicSong s : fresh) {
            isFresh.put(s, true);
        }
        for (int i = 0; i < order.size(); i++) {
            if (isFresh.containsKey(order.get(i))) {
                added.add(order.get(i));
                places.add(index + 1 + i);
            }
        }
        if (added.isEmpty()) {
            return;
        }
        remember(added);
        final List<PlayQueueItem> items = new ArrayList<>(
                new SinglePlayQueue(MusicPlay.items(added), 0).getStreams());
        queue.append(items);
        // front to back: what comes before a place is right by the time it is that place's turn
        for (int i = 0; i < items.size(); i++) {
            final int at = queue.indexOf(items.get(i));
            if (at >= 0 && at != places.get(i)) {
                queue.move(at, places.get(i));
            }
        }
        Log.i(TAG, "Added " + items.size() + " new songs after " + (index + 1) + ", at " + places);
    }

    private static void remember(final List<MusicSong> songs) {
        synchronized (FOUND) {
            for (final MusicSong s : songs) {
                FOUND.remove(s.id());
                FOUND.put(s.id(), s);
            }
            while (FOUND.size() > MOST_REMEMBERED) {
                FOUND.remove(FOUND.keySet().iterator().next());
            }
        }
    }
}
