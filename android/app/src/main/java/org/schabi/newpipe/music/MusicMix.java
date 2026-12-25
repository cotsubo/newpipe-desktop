package org.schabi.newpipe.music;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import npd.shuffle.SmartOrder;

/**
 * The music player's mixes: queues made from your songs for right now, for a holiday in its
 * season, for one genre, and songs to rediscover. Plain Java, checked by android/music-test.
 *
 * <p>A mix plays in runs: a few songs of one genre (no artist twice in a row, songs not played
 * lately first: Smart shuffle's order, {@link SmartOrder}), then a genre that sounds like it
 * (worship → hymns → gospel → country), never a jump such as classical → rock → Christmas.
 * Which genres, and how many songs of each, follow your listening at this hour and day
 * ({@link MusicPatterns}) more as the log grows, and what your library holds until then. A
 * holiday in its season takes its share ({@link MusicSeasons}: about 60% of the mix a week
 * before Christmas, 80% on the day), split into Christmas carols and hymns, next to worship and
 * hymns, and Christmas classics, next to oldies, pop and jazz. Outside its season a holiday's
 * songs stay out.</p>
 */
public final class MusicMix {
    /** Songs in a mix (about three hours). */
    public static final int LENGTH = 50;
    /** Songs in one genre's mix. */
    static final int GENRE_LENGTH = 40;
    /** A run of one genre is at most this long before another genre comes in. */
    static final int RUN = 7;

    /** A mix: what to call it, what it holds, and the genres it moves through. */
    public static final class Mix {
        public final String key;
        public final String title;
        public final String subtitle;
        public final List<MusicSong> songs;
        public final List<String> groups;

        Mix(final String key, final String title, final String subtitle,
            final List<MusicSong> songs, final List<String> groups) {
            this.key = key;
            this.title = title;
            this.subtitle = subtitle;
            this.songs = songs;
            this.groups = groups;
        }
    }

    private MusicMix() {
    }

    /** Music, and not a holiday song outside its season. */
    public static boolean inSeason(final MusicSong s, final Map<String, Double> holidays) {
        if (!s.music || s.genre.isEmpty()) {
            return false;
        }
        final MusicGenres.Genre g = MusicGenres.get(s.genre);
        return g == null || !g.holiday || holidays.containsKey(s.genre);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The mixes
    //////////////////////////////////////////////////////////////////////////*/

    /** "Your evening mix": what fits now, by your listening, the day and the season. */
    public static Mix forNow(final List<MusicSong> library, final MusicPatterns patterns,
                             final long now, final ZoneId zone, final Random random) {
        final ZonedDateTime t = Instant.ofEpochMilli(now).atZone(zone);
        final Map<String, Double> holidays = MusicSeasons.weights(t.toLocalDate());
        final Map<String, List<MusicSong>> byGroup = groups(library, holidays);
        final Map<String, Double> weights = focus(weights(byGroup, patterns, now, t, holidays),
                patterns.currentGroup(now), random, byGroup);
        int available = 0;
        for (final String g : weights.keySet()) {
            available += byGroup.get(g).size();
        }
        final int length = Math.min(LENGTH, available);
        final Map<String, Integer> counts = allocate(weights, byGroup, length);
        final Map<String, List<MusicSong>> picked = new LinkedHashMap<>();
        for (final Map.Entry<String, Integer> e : counts.entrySet()) {
            picked.put(e.getKey(), pick(byGroup.get(e.getKey()), e.getValue(), now, random));
        }
        String start = patterns.currentGroup(now);
        if (!picked.containsKey(start)) {
            start = null;
            int most = 0;
            for (final Map.Entry<String, Integer> e : counts.entrySet()) {
                if (e.getValue() > most) {
                    most = e.getValue();
                    start = e.getKey();
                }
            }
        }
        final List<Block> order = order(blocks(picked), start, patterns, random);
        final String part = MusicSeasons.partOfDay(t.getHour());
        return mix("now", "Your " + part + " mix", order, now, random, true);
    }

    /** "Christmas mix": every song of a holiday (up to 80), carols and classics in runs. */
    public static Mix holiday(final String holiday, final List<MusicSong> library,
                              final MusicPatterns patterns, final long now,
                              final Random random) {
        final List<MusicSong> songs = new ArrayList<>();
        for (final MusicSong s : library) {
            if (s.music && holiday.equals(s.genre) && !s.passedOver()) {
                songs.add(s);
            }
        }
        final List<MusicSong> chosen = pick(songs, Math.min(80, songs.size()), now, random);
        final List<Block> order = order(blocks(byGroup(chosen)), null, patterns, random);
        return mix(holiday, MusicGenres.label(holiday) + " mix", order, now, random, false);
    }

    /**
     * One genre's mix: mostly that genre, with runs of the one or two genres most like it
     * (Worship mix: worship, then hymns, then worship…). Holiday genres: {@link #holiday}.
     */
    public static Mix genre(final String genre, final List<MusicSong> library,
                            final MusicPatterns patterns, final long now, final ZoneId zone,
                            final Random random) {
        final MusicGenres.Genre g = MusicGenres.get(genre);
        if (g != null && g.holiday) {
            return holiday(genre, library, patterns, now, random);
        }
        final Map<String, Double> holidays = MusicSeasons.weights(
                Instant.ofEpochMilli(now).atZone(zone).toLocalDate());
        final Map<String, List<MusicSong>> byGroup = groups(library, holidays);
        final List<MusicSong> main = byGroup.getOrDefault(genre, List.of());
        final List<String> near = new ArrayList<>();
        for (final String other : byGroup.keySet()) {
            if (!other.equals(genre) && !MusicGenres.isHoliday(other)
                    && MusicGenres.similarity(genre, other) >= .5
                    && byGroup.get(other).size() >= 3) {
                near.add(other);
            }
        }
        near.sort(Comparator.comparingDouble((String o) -> -MusicGenres.similarity(genre, o)
                * Math.sqrt(byGroup.get(o).size())));
        final List<String> neighbours = near.subList(0, Math.min(2, near.size()));
        int nearSongs = 0;
        for (final String o : neighbours) {
            nearSongs += byGroup.get(o).size();
        }
        final int length = Math.min(GENRE_LENGTH, main.size() + nearSongs);
        // about 30% from the neighbours, more only when the genre itself has too few
        final int fromNear = neighbours.isEmpty() ? 0 : Math.min(nearSongs,
                Math.max((int) Math.round(.3 * length), length - main.size()));
        final int fromMain = Math.min(main.size(), length - fromNear);
        final Map<String, List<MusicSong>> picked = new LinkedHashMap<>();
        picked.put(genre, pick(main, fromMain, now, random));
        int left = fromNear;
        for (int i = 0; i < neighbours.size(); i++) {
            final String o = neighbours.get(i);
            final int k = Math.min(byGroup.get(o).size(),
                    i == neighbours.size() - 1 ? left : (left + 1) / 2);
            picked.put(o, pick(byGroup.get(o), k, now, random));
            left -= k;
        }
        final List<Block> order = order(blocks(picked), genre, patterns, random);
        return mix("genre:" + genre, MusicGenres.label(genre) + " mix", order, now, random,
                false);
    }

    /** Songs you played often and not for six weeks or more. */
    public static Mix rediscover(final List<MusicSong> library, final MusicPatterns patterns,
                                 final long now, final ZoneId zone, final Random random) {
        final Map<String, Double> holidays = MusicSeasons.weights(
                Instant.ofEpochMilli(now).atZone(zone).toLocalDate());
        final List<MusicSong> songs = new ArrayList<>();
        for (final MusicSong s : library) {
            if (inSeason(s, holidays) && s.plays >= 3 && s.lastPlayed > 0
                    && now - s.lastPlayed > 45L * 86_400_000L) {
                songs.add(s);
            }
        }
        final List<MusicSong> chosen = pick(songs, Math.min(30, songs.size()), now, random);
        final List<Block> order = order(blocks(byGroup(chosen)), null, patterns, random);
        return mix("rediscover", "Rediscover", order, now, random, false);
    }

    /**
     * The newest songs in your library: saved, or played more than once (what the radio played
     * you once isn't something you added).
     */
    public static Mix recentlyAdded(final List<MusicSong> library, final MusicPatterns patterns,
                                    final long now, final ZoneId zone, final Random random) {
        final Map<String, Double> holidays = MusicSeasons.weights(
                Instant.ofEpochMilli(now).atZone(zone).toLocalDate());
        final List<MusicSong> songs = new ArrayList<>();
        for (final MusicSong s : library) {
            if (inSeason(s, holidays) && (s.saved() || s.plays > 1) && !s.passedOver()) {
                songs.add(s);
            }
        }
        songs.sort(Comparator.comparingLong((MusicSong s) -> -s.order));
        final List<MusicSong> newest = new ArrayList<>(songs.subList(0, Math.min(40,
                songs.size())));
        final List<Block> order = order(blocks(byGroup(newest)), null, patterns, random);
        return mix("recent", "Recently added", order, now, random, false);
    }

    /**
     * The mixes for the music player's front page: right now, each holiday in its season, the
     * genres you play most (up to six), Rediscover and Recently added. Mixes stay the same
     * through a day ({@code seed}), and right now's through an hour.
     */
    public static List<Mix> madeForYou(final List<MusicSong> library,
                                       final MusicPatterns patterns, final long now,
                                       final ZoneId zone) {
        final ZonedDateTime t = Instant.ofEpochMilli(now).atZone(zone);
        final long day = t.toLocalDate().toEpochDay();
        final List<Mix> out = new ArrayList<>();
        final Mix forNow = forNow(library, patterns, now, zone,
                new Random(day * 24 + t.getHour()));
        if (!forNow.songs.isEmpty()) {
            out.add(forNow);
        }
        final Map<String, Double> holidays = MusicSeasons.weights(t.toLocalDate());
        final List<String> inSeason = new ArrayList<>(holidays.keySet());
        inSeason.sort(Comparator.comparingDouble((String h) -> -holidays.get(h)));
        for (final String h : inSeason) {
            final Mix m = holiday(h, library, patterns, now, new Random(day ^ h.hashCode()));
            if (m.songs.size() >= 5) {
                out.add(m);
            }
        }
        final Map<String, List<MusicSong>> byGroup = groups(library, holidays);
        final Map<String, Double> weights = weights(byGroup, patterns, now, t, Map.of());
        final List<String> genres = new ArrayList<>();
        for (final String group : weights.keySet()) {
            if (!MusicGenres.isHoliday(group) && !MusicGenres.OTHER.equals(group)
                    && byGroup.get(group).size() >= 8) {
                genres.add(group);
            }
        }
        genres.sort(Comparator.comparingDouble((String g) -> -weights.get(g)));
        for (final String g : genres.subList(0, Math.min(6, genres.size()))) {
            out.add(genre(g, library, patterns, now, zone, new Random(day ^ g.hashCode())));
        }
        final Mix again = rediscover(library, patterns, now, zone, new Random(day + 7));
        if (again.songs.size() >= 10) {
            out.add(again);
        }
        final Mix recent = recentlyAdded(library, patterns, now, zone, new Random(day + 11));
        if (recent.songs.size() >= 15) {
            out.add(recent);
        }
        return out;
    }

    /**
     * Every one of {@code songs} once, in runs of a genre that move to genres like it: a
     * playlist's or genre's "Mix" shuffle. Holiday songs stay in (you chose these songs).
     *
     * @param before the song playing before them (the first run follows its genre), or null
     */
    public static List<MusicSong> flow(final List<MusicSong> songs, final MusicSong before,
                                       final MusicPatterns patterns, final long now,
                                       final Random random) {
        final Map<String, List<MusicSong>> byGroup = byGroup(songs);
        final String start = before != null && byGroup.containsKey(before.flowGroup())
                ? before.flowGroup() : null;
        final List<MusicSong> out = new ArrayList<>(songs.size());
        MusicSong last = before;
        for (final Block b : order(blocks(byGroup), start, patterns, random)) {
            final List<MusicSong> run = smart(b.songs, last, now, random);
            out.addAll(run);
            if (!run.isEmpty()) {
                last = run.get(run.size() - 1);
            }
        }
        return out;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // How a mix is made
    //////////////////////////////////////////////////////////////////////////*/

    /** A run of songs of one flow group. */
    static final class Block {
        final String group;
        final List<MusicSong> songs;

        Block(final String group, final List<MusicSong> songs) {
            this.group = group;
            this.songs = songs;
        }
    }

    /**
     * The songs that may go in an automatic mix now, by flow group: not a holiday's outside its
     * season, not songs whose genre is unknown (in a mix they would be jumps), and not what you
     * never saved and left early every time.
     */
    static Map<String, List<MusicSong>> groups(final List<MusicSong> library,
                                               final Map<String, Double> holidays) {
        final Map<String, List<MusicSong>> out = new LinkedHashMap<>();
        for (final MusicSong s : library) {
            if (inSeason(s, holidays) && !MusicGenres.OTHER.equals(s.genre)
                    && !s.passedOver()) {
                out.computeIfAbsent(s.flowGroup(), k -> new ArrayList<>()).add(s);
            }
        }
        return out;
    }

    private static Map<String, List<MusicSong>> byGroup(final List<MusicSong> songs) {
        final Map<String, List<MusicSong>> out = new LinkedHashMap<>();
        for (final MusicSong s : songs) {
            out.computeIfAbsent(s.flowGroup().isEmpty() ? MusicGenres.OTHER : s.flowGroup(),
                    k -> new ArrayList<>()).add(s);
        }
        return out;
    }

    private static int size(final Map<String, List<MusicSong>> byGroup) {
        int n = 0;
        for (final List<MusicSong> l : byGroup.values()) {
            n += l.size();
        }
        return n;
    }

    /**
     * Each group's share of a mix now: what you play at this hour and day (more as the log
     * grows) and what your library holds (less than in proportion, so a big genre doesn't
     * swamp the rest); a little more worship and hymns on Sunday mornings; each holiday in
     * season its own share (80% of its weight, split between its two kinds by their songs).
     */
    static Map<String, Double> weights(final Map<String, List<MusicSong>> byGroup,
                                       final MusicPatterns patterns, final long now,
                                       final ZonedDateTime t,
                                       final Map<String, Double> holidays) {
        final Map<String, Double> prior = new LinkedHashMap<>();
        double priorTotal = 0;
        for (final Map.Entry<String, List<MusicSong>> e : byGroup.entrySet()) {
            if (MusicGenres.isHoliday(e.getKey())) {
                continue;
            }
            final double w = Math.sqrt(e.getValue().size());
            prior.put(e.getKey(), w);
            priorTotal += w;
        }
        final Map<String, Double> learned = patterns.groupWeights(now);
        double learnedTotal = 0;
        for (final String g : prior.keySet()) {
            learnedTotal += learned.getOrDefault(g, 0.0);
        }
        final double alpha = learnedTotal > 0 ? patterns.knowledge(now) : 0;
        final boolean sundayMorning = t.getDayOfWeek() == DayOfWeek.SUNDAY && t.getHour() < 13;
        final Map<String, Double> out = new LinkedHashMap<>();
        double total = 0;
        for (final Map.Entry<String, Double> e : prior.entrySet()) {
            double w = (1 - alpha) * e.getValue() / priorTotal
                    + (learnedTotal > 0 ? alpha * learned.getOrDefault(e.getKey(), 0.0)
                    / learnedTotal : 0);
            final MusicGenres.Genre genre = MusicGenres.get(e.getKey());
            if (sundayMorning && genre != null && genre.sacred) {
                w *= 1.4;
            }
            out.put(e.getKey(), w);
            total += w;
        }
        // the holidays in season
        double holidayShare = 0;
        final Map<String, Double> holidayWeights = new LinkedHashMap<>();
        for (final Map.Entry<String, Double> h : holidays.entrySet()) {
            int songs = 0;
            for (final Map.Entry<String, List<MusicSong>> e : byGroup.entrySet()) {
                if (MusicGenres.holidayOf(e.getKey()).equals(h.getKey())) {
                    songs += e.getValue().size();
                }
            }
            if (songs < 3) {
                continue;
            }
            final double share = .8 * h.getValue();
            holidayShare += share;
            for (final Map.Entry<String, List<MusicSong>> e : byGroup.entrySet()) {
                if (MusicGenres.holidayOf(e.getKey()).equals(h.getKey())) {
                    holidayWeights.put(e.getKey(), share * e.getValue().size() / songs);
                }
            }
        }
        final double scale = holidayShare > .85 ? .85 / holidayShare : 1;
        holidayShare *= scale;
        for (final Map.Entry<String, Double> e : out.entrySet()) {
            e.setValue(total > 0 ? e.getValue() / total * (1 - holidayShare) : 0);
        }
        for (final Map.Entry<String, Double> e : holidayWeights.entrySet()) {
            out.put(e.getKey(), e.getValue() * scale);
        }
        return out;
    }

    /**
     * A mix for now keeps to one mood: the holidays in season, the genre you play most now (or
     * what is playing), and up to three more that sound like the ones chosen and that you play
     * at this time (worship, hymns and gospel; or pop, rock and oldies), not a tour of every
     * genre you have. The other genres have mixes of their own.
     */
    static Map<String, Double> focus(final Map<String, Double> weights, final String current,
                                     final Random random,
                                     final Map<String, List<MusicSong>> byGroup) {
        final List<String> chosen = new ArrayList<>();
        final List<String> candidates = new ArrayList<>();
        for (final Map.Entry<String, Double> e : weights.entrySet()) {
            if (e.getValue() <= 0) {
                continue;
            }
            if (MusicGenres.isHoliday(e.getKey())) {
                chosen.add(e.getKey());
            } else {
                candidates.add(e.getKey());
            }
        }
        if (candidates.isEmpty()) {
            return weights;
        }
        // what is playing; else a genre you play now, the ones you play most most often
        String first = candidates.contains(current) ? current : null;
        if (first == null) {
            double total = 0;
            for (final String g : candidates) {
                total += weights.get(g) * weights.get(g);
            }
            double r = random.nextDouble() * total;
            for (final String g : candidates) {
                first = g;
                r -= weights.get(g) * weights.get(g);
                if (r <= 0) {
                    break;
                }
            }
        }
        chosen.add(first);
        candidates.remove(first);
        int genres = 1;
        while (genres < 4 && !candidates.isEmpty()) {
            String best = null;
            double bestScore = 0;
            for (final String g : candidates) {
                // like the first genre (the mood), or a little less like one chosen since; a
                // holiday's songs never bring in a genre of their own
                double near = MusicGenres.similarity(g, first);
                for (final String c : chosen) {
                    if (!c.equals(first) && !MusicGenres.isHoliday(c)) {
                        near = Math.max(near, .8 * MusicGenres.similarity(g, c));
                    }
                }
                final double score = near < .4 ? 0 : weights.get(g) * near * near;
                if (score > bestScore) {
                    bestScore = score;
                    best = g;
                }
            }
            if (best == null || weights.get(best) < .03) {
                break;
            }
            chosen.add(best);
            candidates.remove(best);
            genres++;
        }
        // a holiday's kinds that fit the mood (carols with worship, classics with pop); its share
        // goes to them, and to the closest kind when none fits
        final Map<String, List<String>> kinds = new LinkedHashMap<>();
        for (final String g : chosen) {
            if (MusicGenres.isHoliday(g)) {
                kinds.computeIfAbsent(MusicGenres.holidayOf(g), k -> new ArrayList<>()).add(g);
            }
        }
        for (final List<String> ofHoliday : kinds.values()) {
            double share = 0;
            String closest = null;
            double closestSim = -1;
            final List<String> fit = new ArrayList<>();
            for (final String h : ofHoliday) {
                share += weights.get(h);
                double sim = 0;
                for (final String c : chosen) {
                    if (!MusicGenres.isHoliday(c)) {
                        sim = Math.max(sim, MusicGenres.similarity(h, c));
                    }
                }
                if (sim >= .35) {
                    fit.add(h);
                }
                if (sim > closestSim) {
                    closestSim = sim;
                    closest = h;
                }
            }
            if (fit.isEmpty()) {
                fit.add(closest);
            }
            // too few songs of the kinds that fit for the holiday's share: the others come too
            // (placed next to the kind that fits)
            int fitSongs = 0;
            for (final String h : fit) {
                fitSongs += byGroup.containsKey(h) ? byGroup.get(h).size() : 0;
            }
            if (fitSongs < share * LENGTH) {
                for (final String h : ofHoliday) {
                    if (!fit.contains(h)) {
                        fit.add(h);
                    }
                }
            }
            double fitWeight = 0;
            for (final String h : fit) {
                fitWeight += weights.get(h);
            }
            for (final String h : ofHoliday) {
                if (!fit.contains(h)) {
                    chosen.remove(h);
                }
            }
            for (final String h : fit) {
                weights.put(h, fitWeight > 0 ? share * weights.get(h) / fitWeight
                        : share / fit.size());
            }
        }
        final Map<String, Double> out = new LinkedHashMap<>();
        double nonHoliday = 0;
        double holiday = 0;
        for (final String g : chosen) {
            if (MusicGenres.isHoliday(g)) {
                holiday += weights.get(g);
            } else {
                nonHoliday += weights.get(g);
            }
        }
        for (final String g : chosen) {
            out.put(g, MusicGenres.isHoliday(g) ? weights.get(g)
                    : weights.get(g) / nonHoliday * (1 - holiday));
        }
        return out;
    }

    /**
     * How many songs each group gets of {@code length}: by weight, never more than it has (the
     * rest goes to the others), and no group with a single song when there are others.
     */
    static Map<String, Integer> allocate(final Map<String, Double> weights,
                                         final Map<String, List<MusicSong>> byGroup,
                                         final int length) {
        final Map<String, Integer> out = new LinkedHashMap<>();
        final Map<String, Double> w = new LinkedHashMap<>();
        for (final Map.Entry<String, Double> e : weights.entrySet()) {
            if (e.getValue() > 0 && byGroup.containsKey(e.getKey())) {
                w.put(e.getKey(), e.getValue());
                out.put(e.getKey(), 0);
            }
        }
        int left = length;
        // fill by weight, capping full groups, until all is given or nothing has room
        while (left > 0) {
            double total = 0;
            for (final Map.Entry<String, Double> e : w.entrySet()) {
                if (out.get(e.getKey()) < byGroup.get(e.getKey()).size()) {
                    total += e.getValue();
                }
            }
            if (total <= 0) {
                break;
            }
            final Map<String, Double> want = new LinkedHashMap<>();
            int given = 0;
            for (final Map.Entry<String, Double> e : w.entrySet()) {
                final String g = e.getKey();
                final int room = byGroup.get(g).size() - out.get(g);
                if (room <= 0) {
                    continue;
                }
                final double exact = left * e.getValue() / total;
                final int n = Math.min(room, (int) Math.floor(exact));
                out.put(g, out.get(g) + n);
                given += n;
                want.put(g, exact - n);
            }
            if (given == 0) {
                // remainders: one each to the largest
                final List<String> byRemainder = new ArrayList<>(want.keySet());
                byRemainder.sort(Comparator.comparingDouble((String g) -> -want.get(g)));
                for (final String g : byRemainder) {
                    if (left - given <= 0) {
                        break;
                    }
                    if (out.get(g) < byGroup.get(g).size()) {
                        out.put(g, out.get(g) + 1);
                        given++;
                    }
                }
                if (given == 0) {
                    break;
                }
            }
            left -= given;
        }
        // a single song of a genre is a jump, not a run: give it to the most similar group
        final List<String> singles = new ArrayList<>();
        int groupsWithSongs = 0;
        for (final Map.Entry<String, Integer> e : out.entrySet()) {
            if (e.getValue() > 0) {
                groupsWithSongs++;
            }
            if (e.getValue() == 1) {
                singles.add(e.getKey());
            }
        }
        if (groupsWithSongs > 1) {
            for (final String g : singles) {
                String best = null;
                double bestSim = -1;
                for (final Map.Entry<String, Integer> e : out.entrySet()) {
                    final String o = e.getKey();
                    if (o.equals(g) || e.getValue() < 2
                            || e.getValue() >= byGroup.get(o).size()) {
                        continue;
                    }
                    final double s = MusicGenres.similarity(g, o);
                    if (s > bestSim) {
                        bestSim = s;
                        best = o;
                    }
                }
                if (best != null) {
                    out.put(best, out.get(best) + 1);
                    out.put(g, 0);
                }
            }
        }
        out.values().removeIf(v -> v == 0);
        return out;
    }

    /**
     * {@code k} songs of {@code pool}, chosen at random with more weight for songs you play
     * more and less for songs played in the last hours or days, or skipped.
     */
    static List<MusicSong> pick(final List<MusicSong> pool, final int k, final long now,
                                final Random random) {
        if (k >= pool.size()) {
            return new ArrayList<>(pool);
        }
        final List<double[]> keys = new ArrayList<>(pool.size());
        for (int i = 0; i < pool.size(); i++) {
            final double w = Math.max(1e-6, pickWeight(pool.get(i), now));
            // Efraimidis–Spirakis: the k largest u^(1/w) are a weighted sample
            keys.add(new double[]{Math.pow(random.nextDouble(), 1.0 / w), i});
        }
        keys.sort((a, b) -> Double.compare(b[0], a[0]));
        final List<MusicSong> out = new ArrayList<>(k);
        for (int i = 0; i < k; i++) {
            out.add(pool.get((int) keys.get(i)[1]));
        }
        return out;
    }

    static double pickWeight(final MusicSong s, final long now) {
        double w = 1 + .6 * Math.log1p(Math.max(0, s.plays));
        if (s.lastPlayed > 0) {
            final double hours = (now - s.lastPlayed) / 3_600_000.0;
            if (hours < 2) {
                w *= .05;
            } else if (hours < 12) {
                w *= .25;
            } else if (hours < 48) {
                w *= .55;
            } else if (hours < 168) {
                w *= .8;
            }
        } else {
            w *= .9;
        }
        w /= 1 + .5 * s.skips;
        w *= .7 + .3 * Math.max(0, Math.min(1, s.confidence));
        return w;
    }

    /** Runs of at most {@link #RUN} songs; a big group comes back in several runs. */
    static List<Block> blocks(final Map<String, List<MusicSong>> picked) {
        final List<Block> out = new ArrayList<>();
        for (final Map.Entry<String, List<MusicSong>> e : picked.entrySet()) {
            final List<MusicSong> songs = e.getValue();
            if (songs.isEmpty()) {
                continue;
            }
            final int runs = songs.size() <= RUN + 1 ? 1
                    : Math.min(3, (int) Math.ceil(songs.size() / (double) RUN));
            final int per = (int) Math.ceil(songs.size() / (double) runs);
            for (int i = 0; i < songs.size(); i += per) {
                out.add(new Block(e.getKey(), new ArrayList<>(songs.subList(i,
                        Math.min(songs.size(), i + per)))));
            }
        }
        return out;
    }

    /**
     * The runs in an order that moves between genres that sound alike: each next run is the
     * one most like the last (and that you often play after it), not the same genre again, and
     * with somewhere to go after it; a genre unlike anything left comes last.
     */
    static List<Block> order(final List<Block> blocks, final String start,
                             final MusicPatterns patterns, final Random random) {
        List<Block> best = null;
        double bestCost = Double.POSITIVE_INFINITY;
        for (int attempt = 0; attempt < 4; attempt++) {
            final List<Block> o = improve(greedy(blocks, start, patterns, random), start,
                    patterns, random);
            final double c = cost(o, patterns);
            if (c < bestCost) {
                bestCost = c;
                best = o;
            }
        }
        return best;
    }

    private static List<Block> improve(final List<Block> greedyOrder, final String start,
                                       final MusicPatterns patterns, final Random random) {
        List<Block> order = greedyOrder;
        final int n = order.size();
        if (n < 3) {
            return order;
        }
        // then better as a whole: swap runs or turn stretches around while the jumps get
        // fewer and smaller (the first run stays when it continues what is playing)
        final int fixed = start != null && order.get(0).group.equals(start) ? 1 : 0;
        double cost = cost(order, patterns);
        for (int round = 0; round < 3000 && n - fixed >= 2; round++) {
            int i = fixed + random.nextInt(n - fixed);
            int j = fixed + random.nextInt(n - fixed);
            if (i == j) {
                continue;
            }
            if (i > j) {
                final int x = i;
                i = j;
                j = x;
            }
            final List<Block> next = new ArrayList<>(order);
            if (random.nextBoolean()) {
                Collections.reverse(next.subList(i, j + 1));
            } else {
                Collections.swap(next, i, j);
            }
            final double c = cost(next, patterns);
            if (c < cost - 1e-9) {
                order = next;
                cost = c;
            }
        }
        return order;
    }

    /** How jumpy an order is: unlike neighbours cost more, the same genre twice in a row most. */
    static double cost(final List<Block> order, final MusicPatterns patterns) {
        double c = 0;
        for (int k = 1; k < order.size(); k++) {
            final String a = order.get(k - 1).group;
            final String b = order.get(k).group;
            if (a.equals(b)) {
                c += 1;           // a longer run: better than a jump, worse than a close genre
                continue;
            }
            final double sim = MusicGenres.similarity(a, b);
            c += 1 - sim - .3 * patterns.transition(a, b);
            if (sim < .3) {
                c += 1.5;
            }
        }
        return c;
    }

    private static List<Block> greedy(final List<Block> blocks, final String start,
                                      final MusicPatterns patterns, final Random random) {
        final List<Block> left = new ArrayList<>(blocks);
        final List<Block> out = new ArrayList<>(blocks.size());
        if (left.isEmpty()) {
            return out;
        }
        Block first = null;
        if (start != null) {
            for (final Block b : left) {
                if (b.group.equals(start)) {
                    first = b;
                    break;
                }
            }
        }
        if (first == null) {
            // the biggest group's run, so smaller ones come between its runs
            final Map<String, Integer> sizes = new HashMap<>();
            for (final Block b : left) {
                sizes.merge(b.group, b.songs.size(), Integer::sum);
            }
            for (final Block b : left) {
                if (first == null || sizes.get(b.group) > sizes.get(first.group)) {
                    first = b;
                }
            }
        }
        left.remove(first);
        out.add(first);
        while (!left.isEmpty()) {
            final String cur = out.get(out.size() - 1).group;
            final String prev = out.size() > 1 ? out.get(out.size() - 2).group : null;
            boolean anyClose = false;
            for (final Block b : left) {
                if (!b.group.equals(cur) && MusicGenres.similarity(cur, b.group) >= .3) {
                    anyClose = true;
                    break;
                }
            }
            Block best = null;
            double bestScore = Double.NEGATIVE_INFINITY;
            for (final Block b : left) {
                final double sim = MusicGenres.similarity(cur, b.group);
                double score = sim + .5 * patterns.transition(cur, b.group)
                        + .15 * random.nextDouble();
                if (b.group.equals(cur)) {
                    score -= 1.5;
                } else if (b.group.equals(prev)) {
                    score -= .3;
                }
                if (anyClose && sim < .3 && !b.group.equals(cur)) {
                    score -= 1;
                }
                double ahead = 0;
                for (final Block o : left) {
                    if (o != b && !o.group.equals(b.group)) {
                        ahead = Math.max(ahead, MusicGenres.similarity(b.group, o.group));
                    }
                }
                score += .3 * ahead;
                if (score > bestScore) {
                    bestScore = score;
                    best = b;
                }
            }
            left.remove(best);
            out.add(best);
        }
        return out;
    }

    /** A run in Smart shuffle's order (no artist twice in a row, not played lately first). */
    static List<MusicSong> smart(final List<MusicSong> songs, final MusicSong before,
                                 final long now, final Random random) {
        return SmartOrder.order(songs, before, FACTS, now, random);
    }

    private static final SmartOrder.Facts<MusicSong> FACTS = new SmartOrder.Facts<>() {
        @Override
        public String id(final MusicSong song) {
            return song.id();
        }

        @Override
        public String uploader(final MusicSong song) {
            return song.artist.isEmpty() ? song.uploader : song.artist;
        }

        @Override
        public String title(final MusicSong song) {
            return song.title;
        }

        @Override
        public long lastPlayed(final MusicSong song) {
            return song.lastPlayed;
        }
    };

    private static Mix mix(final String key, final String title, final List<Block> order,
                           final long now, final Random random, final boolean genresLine) {
        final List<MusicSong> songs = new ArrayList<>();
        final List<String> groups = new ArrayList<>();
        MusicSong last = null;
        for (final Block b : order) {
            final List<MusicSong> run = smart(b.songs, last, now, random);
            songs.addAll(run);
            if (!run.isEmpty()) {
                last = run.get(run.size() - 1);
            }
            if (groups.isEmpty() || !groups.get(groups.size() - 1).equals(b.group)) {
                groups.add(b.group);
            }
        }
        return new Mix(key, title, genresLine ? genresLine(groups) : artistsLine(songs), songs,
                groups);
    }

    /** "Christmas carols & hymns · Worship · Christmas classics · Oldies". */
    static String genresLine(final List<String> groups) {
        final List<String> labels = new ArrayList<>();
        final Set<String> seen = new HashSet<>();
        for (final String g : groups) {
            final String label = MusicGenres.label(g);
            if (!label.isEmpty() && seen.add(label) && labels.size() < 4) {
                labels.add(label);
            }
        }
        return String.join(" · ", labels);
    }

    /** "Casting Crowns, Hillsong UNITED, Chris Tomlin and more". */
    static String artistsLine(final List<MusicSong> songs) {
        final Map<String, Integer> counts = new LinkedHashMap<>();
        final Map<String, String> names = new HashMap<>();
        for (final MusicSong s : songs) {
            final String a = MusicGenres.firstArtist(s.artist).trim();
            final String key = MusicGenres.compact(a);
            if (key.isEmpty()) {
                continue;
            }
            counts.merge(key, 1, Integer::sum);
            names.putIfAbsent(key, a);
        }
        final List<String> keys = new ArrayList<>(counts.keySet());
        keys.sort(Comparator.comparingInt((String k) -> -counts.get(k)));
        final List<String> top = new ArrayList<>();
        for (final String k : keys.subList(0, Math.min(3, keys.size()))) {
            top.add(names.get(k));
        }
        if (top.isEmpty()) {
            return songs.size() + " songs";
        }
        return String.join(", ", top) + (keys.size() > 3 ? " and more" : "");
    }

    /** For tests: today's holidays. */
    static Map<String, Double> holidaysOn(final LocalDate day) {
        return Collections.unmodifiableMap(MusicSeasons.weights(day));
    }
}
