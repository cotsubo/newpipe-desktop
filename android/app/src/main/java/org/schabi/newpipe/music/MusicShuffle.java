package org.schabi.newpipe.music;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.schabi.newpipe.player.playqueue.PlayQueueItem;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Smart shuffle (org.schabi.newpipe.shuffle) for a list of songs of several genres: in runs of
 * one genre that move to genres that sound alike ({@link MusicMix#flow}), not classical, then
 * rock, then Christmas. Within a run it is Smart shuffle's own order (no artist twice in a row,
 * not played lately first). A list that is mostly one genre, or mostly not music, is left to
 * Smart shuffle as it was.
 */
public final class MusicShuffle {
    private MusicShuffle() {
    }

    /**
     * Every one of {@code items} once, in runs of genres; or null when that doesn't apply (then
     * Smart shuffle orders them as before).
     *
     * @param played when each was last played (NewPipe's history), by "serviceId url"
     */
    @Nullable
    public static List<PlayQueueItem> flow(@NonNull final List<PlayQueueItem> items,
                                           @Nullable final PlayQueueItem before,
                                           @NonNull final Map<String, Long> played) {
        if (items.size() < 6) {
            return null;
        }
        final MusicLibrary.Snapshot lib = MusicLibrary.current();
        final Map<PlayQueueItem, MusicSong> songOf = new IdentityHashMap<>();
        final List<MusicSong> unknown = new ArrayList<>();
        final List<PlayQueueItem> all = new ArrayList<>(items);
        if (before != null) {
            all.add(before);
        }
        for (final PlayQueueItem item : all) {
            final MusicSong known = lib == null ? null : lib.find(item.getServiceId(),
                    item.getUrl());
            if (known != null) {
                songOf.put(item, known);
                continue;
            }
            final MusicSong s = new MusicSong(item.getServiceId(), item.getUrl(),
                    item.getTitle(), item.getUploader());
            s.duration = item.getDuration();
            final Long at = played.get(item.getServiceId() + " " + item.getUrl());
            s.lastPlayed = at == null ? 0 : at;
            songOf.put(item, s);
            unknown.add(s);
        }
        if (!unknown.isEmpty()) {
            MusicGenres.classify(unknown);
        }
        int music = 0;
        final Map<String, Integer> groups = new HashMap<>();
        for (final PlayQueueItem item : items) {
            final MusicSong s = songOf.get(item);
            if (s.music) {
                music++;
                groups.merge(s.flowGroup(), 1, Integer::sum);
            }
        }
        int bigGroups = 0;
        for (final int n : groups.values()) {
            if (n >= 2) {
                bigGroups++;
            }
        }
        if (music < items.size() * .6 || bigGroups < 2) {
            return null;
        }
        // each song stands for its items (the same song can be in the list twice)
        final Map<MusicSong, Deque<PlayQueueItem>> itemsOf = new IdentityHashMap<>();
        final List<MusicSong> songs = new ArrayList<>(items.size());
        for (final PlayQueueItem item : items) {
            final MusicSong s = songOf.get(item);
            if (!s.music) {
                s.genre = MusicGenres.OTHER;
            }
            itemsOf.computeIfAbsent(s, k -> new ArrayDeque<>()).add(item);
            songs.add(s);
        }
        final List<MusicSong> order = MusicMix.flow(songs,
                before == null ? null : songOf.get(before),
                lib == null ? MusicPatterns.none() : lib.patterns,
                System.currentTimeMillis(), new Random());
        final List<PlayQueueItem> out = new ArrayList<>(items.size());
        for (final MusicSong s : order) {
            final Deque<PlayQueueItem> q = itemsOf.get(s);
            if (q != null && !q.isEmpty()) {
                out.add(q.poll());
            }
        }
        return out.size() == items.size() ? out : null;
    }
}
