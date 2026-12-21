package org.schabi.newpipe.music;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What your listening says (the music player's own log of what played, and when): which
 * genres you play at a time like now (the hour, and Sunday, Saturday or a weekday), lately more
 * than long ago; which genre usually follows which; what is playing these minutes. Songs you
 * skip in their first half count against their genre. Plain Java, checked by android/music-test.
 */
public final class MusicPatterns {
    /** One song that started playing. */
    public static final class Play {
        public final long at;
        public final String songId;
        /** Its flow group then ({@link MusicSong#flowGroup()}). */
        public final String group;
        /** Left before half of it had played (and within its first two minutes). */
        public final boolean skipped;

        public Play(final long at, final String songId, final String group,
                    final boolean skipped) {
            this.at = at;
            this.songId = songId;
            this.group = group;
            this.skipped = skipped;
        }
    }

    /** Plays this many days ago count half. */
    static final double HALF_LIFE_DAYS = 21;
    /** Two songs this close follow each other (the same listening). */
    static final long SAME_LISTENING_MS = 30 * 60_000L;
    /** The last song this recent says what is playing now. */
    static final long NOW_MS = 45 * 60_000L;

    private final List<Play> plays;
    private final ZoneId zone;
    private final Map<String, Map<String, Integer>> follows = new HashMap<>();

    public MusicPatterns(final List<Play> plays, final ZoneId zone) {
        this.plays = new ArrayList<>(plays);
        this.plays.sort(Comparator.comparingLong(p -> p.at));
        this.zone = zone;
        Play last = null;
        for (final Play p : this.plays) {
            if (p.group.isEmpty()) {
                continue;
            }
            if (last != null && !p.skipped && p.at - last.at < SAME_LISTENING_MS
                    && !p.songId.equals(last.songId)) {
                follows.computeIfAbsent(last.group, k -> new HashMap<>())
                        .merge(p.group, 1, Integer::sum);
            }
            last = p;
        }
    }

    public static MusicPatterns none() {
        return new MusicPatterns(List.of(), ZoneId.systemDefault());
    }

    public int size() {
        return plays.size();
    }

    /**
     * How much each flow group is played at a time like {@code now}: shares that add up to 1, or
     * empty when nothing is known. Also how much is known ({@link #knowledge(long)}).
     */
    public Map<String, Double> groupWeights(final long now) {
        final Map<String, Double> raw = new HashMap<>();
        final ZonedDateTime t = Instant.ofEpochMilli(now).atZone(zone);
        final int hour = t.getHour();
        final int kind = dayKind(t.getDayOfWeek());
        for (final Play p : plays) {
            if (p.group.isEmpty() || p.at > now) {
                continue;
            }
            final double ageDays = (now - p.at) / 86_400_000.0;
            final double decay = Math.pow(.5, ageDays / HALF_LIFE_DAYS);
            final ZonedDateTime pt = Instant.ofEpochMilli(p.at).atZone(zone);
            int dh = Math.abs(pt.getHour() - hour);
            dh = Math.min(dh, 24 - dh);
            final double hourLike = Math.exp(-(dh * dh) / 18.0);
            final double dayLike = dayKind(pt.getDayOfWeek()) == kind ? 2.0 : 1.0;
            final double value = p.skipped ? -.4 : 1.0;
            raw.merge(p.group, decay * (.15 + .85 * hourLike) * dayLike * value, Double::sum);
        }
        double total = 0;
        for (final Map.Entry<String, Double> e : raw.entrySet()) {
            if (e.getValue() < 0) {
                e.setValue(0.0);
            }
            total += e.getValue();
        }
        final Map<String, Double> out = new HashMap<>();
        if (total <= 0) {
            return out;
        }
        for (final Map.Entry<String, Double> e : raw.entrySet()) {
            if (e.getValue() > 0) {
                out.put(e.getKey(), e.getValue() / total);
            }
        }
        return out;
    }

    /**
     * How much the log knows, 0 (nothing) to .75 (plenty): how far a mix follows your listening
     * rather than what your library holds. About 40 recent plays is plenty.
     */
    public double knowledge(final long now) {
        double recent = 0;
        for (final Play p : plays) {
            if (p.at <= now && !p.group.isEmpty()) {
                recent += Math.pow(.5, (now - p.at) / 86_400_000.0 / HALF_LIFE_DAYS);
            }
        }
        return Math.min(.75, recent / 40.0 * .75);
    }

    /** How often {@code b} followed {@code a} in your listening, of all that followed a (0–1). */
    public double transition(final String a, final String b) {
        final Map<String, Integer> next = follows.get(a);
        if (next == null) {
            return 0;
        }
        int total = 0;
        for (final int c : next.values()) {
            total += c;
        }
        final Integer c = next.get(b);
        return c == null || total == 0 ? 0 : c / (double) total;
    }

    /** The group of what is playing these minutes (a song started in the last 45), or "". */
    public String currentGroup(final long now) {
        for (int i = plays.size() - 1; i >= 0; i--) {
            final Play p = plays.get(i);
            if (p.at > now) {
                continue;
            }
            if (now - p.at > NOW_MS) {
                return "";
            }
            if (!p.group.isEmpty() && !p.skipped) {
                return p.group;
            }
        }
        return "";
    }

    /** When each song last started, and how often it was skipped, from this log. */
    public void addTo(final Map<String, long[]> lastAndSkips) {
        for (final Play p : plays) {
            final long[] v = lastAndSkips.computeIfAbsent(p.songId, k -> new long[2]);
            v[0] = Math.max(v[0], p.at);
            if (p.skipped) {
                v[1]++;
            }
        }
    }

    /** Sunday (church), Saturday, or a weekday. */
    private static int dayKind(final DayOfWeek d) {
        if (d == DayOfWeek.SUNDAY) {
            return 0;
        }
        return d == DayOfWeek.SATURDAY ? 1 : 2;
    }
}
