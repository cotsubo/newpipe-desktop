package org.schabi.newpipe.homemedia;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How each Save to Home Media request is doing, for the progress bars (Saving to Home Media,
 * {@link SavesActivity}): still on this phone, sent but not picked up by the laptop yet, in the
 * laptop's queue, downloading (how far), saved, or failed.
 *
 * <p>It reads what the phone sent (kept on the phone, {@link Sent}) and what the laptop says
 * (~/HomeMedia/youtube_inbox.py writes {id: {state, title, kind, message, at}} into the Jellyfin
 * preferences npsync-inbox-status: its newest 30, "at" = when it took the request). A torrent
 * reads "finding the files…", then "33% of 16.9 GB", then done or failed with a sentence.
 * Newer laptops add state "queued" with "position" (1 = next), "progress" (0–1), "done" and
 * "size" (bytes), "speed" (bytes/s), "eta" (s), "peers" (connections), "seeders" and "updated"
 * (unix s, refreshed every 10 s while it works); without them the bar reads "33%" or "3 of 12"
 * from the message, or just moves.</p>
 *
 * <p>Stop and delete ({@link Command}): the phone asks the laptop (npsync-inbox "commands") to
 * stop a request (it stops downloading and deletes what it got) or to delete what one saved; the
 * laptop answers on the target's entry: state "stopped" or "deleted", and "command": {id, ok,
 * message}. Until then the row says it is stopping or deleting. Rows you remove from the list
 * are only hidden on this phone.</p>
 *
 * <p>Moves ({@link Command} with action "move"): a save that went to the wrong place can be moved
 * whole ("target": the request; the laptop answers on its entry like a stop, and changes its
 * "kind"), and one video already in the library can be moved by itself ("item": its id on the
 * server). Such a move has a row of its own: asked, then what the laptop answered in "moves"
 * ({command id: {ok, message, to}}).</p>
 *
 * <p>Plain Java (no Android), so android/saves-test checks it on a computer.</p>
 */
public final class SaveProgress {
    public enum Phase { ON_PHONE, SENT, QUEUED, DOWNLOADING, DONE, FAILED, STOPPED, DELETED }

    /** A stop, delete or move the phone asked for, and whether it still waits on the phone. */
    public static final class Command {
        public final String id;
        /** "stop", "delete" or "move". */
        public final String action;
        /** The save it is about (its request id); "" for the move of one video. */
        public final String target;
        public final long at;
        public final boolean onPhone;
        /** A move of one video: its id on the server, else "". */
        public final String item;
        /** A move: where to ("movie", "show", "video"), else "". */
        public final String to;
        /** A move of one video: its name, for the row. */
        public final String title;

        public Command(final String id, final String action, final String target, final long at,
                       final boolean onPhone) {
            this(id, action, target, at, onPhone, "", "", "");
        }

        public Command(final String id, final String action, final String target, final long at,
                       final boolean onPhone, final String item, final String to,
                       final String title) {
            this.id = id;
            this.action = action == null ? "" : action;
            this.target = target == null ? "" : target;
            this.at = at;
            this.onPhone = onPhone;
            this.item = item == null ? "" : item;
            this.to = to == null ? "" : to;
            this.title = title == null ? "" : title;
        }

        /** The move of one video (a row of its own), not of a whole save. */
        public boolean movesOneVideo() {
            return "move".equals(action) && !item.isEmpty();
        }
    }

    /** A request the phone made (SaveToHome's own list), and whether it still waits here. */
    public static final class Sent {
        public final String id;
        public final String title;
        public final String kind;
        public final long at;
        public final boolean playlist;
        public final boolean onPhone;

        public Sent(final String id, final String title, final String kind, final long at,
                    final boolean playlist, final boolean onPhone) {
            this.id = id;
            this.title = title == null ? "" : title;
            this.kind = kind == null ? "" : kind;
            this.at = at;
            this.playlist = playlist;
            this.onPhone = onPhone;
        }
    }

    /** One row: what it is, where it goes, and how it is doing. */
    public static final class Entry {
        public final String id;
        public final String title;
        public final String where;
        public final Phase phase;
        /** 0–1, or -1 when it is busy but how far isn't known (a moving bar). */
        public final double fraction;
        public final String line;
        /** When it was asked for (unix s), 0 when not known. */
        public final long at;
        /** A whole playlist. */
        public final boolean playlist;
        /** "stop", "delete" or "move" while the laptop hasn't done it yet, else "". */
        public final String pending;
        /** That stop, delete or move has waited long for an answer: it may be asked again. */
        public final boolean late;
        /** The move of one video already in the library (its id: the command's), not a save. */
        public final boolean move;

        Entry(final String id, final String title, final String where, final Phase phase,
              final double fraction, final String line, final long at) {
            this(id, title, where, phase, fraction, line, at, false, "");
        }

        Entry(final String id, final String title, final String where, final Phase phase,
              final double fraction, final String line, final long at, final boolean playlist,
              final String pending) {
            this(id, title, where, phase, fraction, line, at, playlist, pending, false);
        }

        Entry(final String id, final String title, final String where, final Phase phase,
              final double fraction, final String line, final long at, final boolean playlist,
              final String pending, final boolean late) {
            this(id, title, where, phase, fraction, line, at, playlist, pending, late, false);
        }

        Entry(final String id, final String title, final String where, final Phase phase,
              final double fraction, final String line, final long at, final boolean playlist,
              final String pending, final boolean late, final boolean move) {
            this.id = id;
            this.title = title;
            this.where = where;
            this.phase = phase;
            this.fraction = fraction;
            this.line = line;
            this.at = at;
            this.playlist = playlist;
            this.pending = pending;
            this.late = late;
            this.move = move;
        }

        Entry with(final double newFraction, final String newLine, final String newPending) {
            return new Entry(id, title, where, phase, newFraction, newLine, at, playlist,
                    newPending, false, move);
        }

        Entry late(final String newLine) {
            return new Entry(id, title, where, phase, -1, newLine, at, playlist, pending, true,
                    move);
        }

        Entry asPlaylist(final boolean isPlaylist) {
            return new Entry(id, title, where, phase, fraction, line, at, isPlaylist, pending,
                    late, move);
        }

        Entry asMove() {
            return new Entry(id, title, where, phase, fraction, line, at, playlist, pending,
                    late, true);
        }

        /** Still on its way (on the phone, sent, queued or downloading). */
        public boolean active() {
            return phase == Phase.ON_PHONE || phase == Phase.SENT || phase == Phase.QUEUED
                    || phase == Phase.DOWNLOADING;
        }

        /** Shows a bar: on its way, or being stopped or deleted. */
        public boolean busy() {
            return active() || !pending.isEmpty();
        }
    }

    /** Sent this long ago and still not picked up: say the laptop may be off. */
    static final long SLOW_PICKUP = 5 * 60;
    /** The laptop said nothing new about a download for this long: say so. */
    static final long QUIET = 2 * 60;
    /** A request the laptop never mentions is dropped from the list after this long. */
    static final long FORGET = 2 * 24 * 3600;
    /** A stop or delete the laptop hasn't answered for this long: say so. */
    static final long SLOW_COMMAND = 2 * 60;
    /**
     * One video's move without an answer is dropped from the list after this long: the laptop
     * keeps its answers a day, so an answered move's answer goes missing no sooner than this.
     */
    static final long MOVE_FORGET = 20 * 3600;

    private static final Pattern PERCENT = Pattern.compile("(\\d{1,3}(?:[.,]\\d+)?)\\s*%");
    private static final Pattern OF = Pattern.compile("\\b(\\d+) of (\\d+)\\b");

    private SaveProgress() {
    }

    /**
     * The rows, in the order things happen: downloading, then the laptop's queue, then sent but
     * not picked up, then still on the phone, then the last {@code finished} saved or failed,
     * newest first. {@code status}: the laptop's answer, or null when it couldn't be read (then
     * only the phone's own list is shown).
     */
    public static List<Entry> build(final List<Sent> sent, final Map<String, ?> status,
                                    final long now, final int finished) {
        return build(sent, status, now, finished, false);
    }

    /**
     * {@code checking}: the first look, before the phone has tried to send or ask (then what it
     * sent reads "checking" and what waits on it "sending", rather than "can't reach").
     */
    public static List<Entry> build(final List<Sent> sent, final Map<String, ?> status,
                                    final long now, final int finished, final boolean checking) {
        return build(sent, status, now, finished, checking, new ArrayList<>(), new HashSet<>());
    }

    /**
     * With what the phone asked to stop or delete ({@code commands}) and the rows removed from
     * the list on this phone ({@code hidden}: finished ones only stay hidden).
     */
    public static List<Entry> build(final List<Sent> sent, final Map<String, ?> status,
                                    final long now, final int finished, final boolean checking,
                                    final List<Command> commands, final Set<String> hidden) {
        return build(sent, status, now, finished, checking, commands, hidden, null);
    }

    /**
     * With the laptop's answers to the moves of single videos ({@code moves}: {command id: {ok,
     * message, to}}, or null when they couldn't be read): each such move is a row of its own.
     */
    public static List<Entry> build(final List<Sent> sent, final Map<String, ?> status,
                                    final long now, final int finished, final boolean checking,
                                    final List<Command> commands, final Set<String> hidden,
                                    final Map<String, ?> moves) {
        final Map<String, Command> latest = new HashMap<>();
        for (final Command c : commands) {
            if (c.movesOneVideo() || c.target.isEmpty()) {
                continue;                     // a row of its own, below
            }
            final Command before = latest.get(c.target);
            if (before == null || c.at >= before.at) {
                latest.put(c.target, c);
            }
        }
        final List<Entry> downloading = new ArrayList<>();
        final List<Entry> queued = new ArrayList<>();
        final List<Integer> queuePlaces = new ArrayList<>();
        final List<Entry> waiting = new ArrayList<>();
        final List<Entry> onPhone = new ArrayList<>();
        final List<Entry> done = new ArrayList<>();
        final Set<String> seen = new HashSet<>();
        final Map<String, Sent> mine = new HashMap<>();
        for (final Sent s : sent) {
            mine.put(s.id, s);
        }

        double oldest = Double.MAX_VALUE;
        if (status != null) {
            for (final Map.Entry<String, ?> e : status.entrySet()) {
                if (!(e.getValue() instanceof Map)) {
                    continue;
                }
                final Map<?, ?> s = (Map<?, ?>) e.getValue();
                final Sent own = mine.get(e.getKey());
                seen.add(e.getKey());
                final double taken = num(s, "at", 0);
                if (taken > 0) {
                    oldest = Math.min(oldest, taken > 100_000_000_000L ? taken / 1000 : taken);
                }
                Entry entry = fromLaptop(e.getKey(), s, own, now);
                final Command c = latest.get(e.getKey());
                if (c != null) {
                    entry = command(entry, c, s, now);
                }
                if (!entry.busy() && hidden.contains(e.getKey())) {
                    continue;                 // removed from the list on this phone
                }
                switch (entry.phase) {
                    case DOWNLOADING:
                        downloading.add(entry);
                        break;
                    case QUEUED:
                        queued.add(entry);
                        queuePlaces.add((int) num(s, "position", Integer.MAX_VALUE));
                        break;
                    default:
                        done.add(entry);
                }
            }
        }
        final boolean laptopBusy = !downloading.isEmpty() || !queued.isEmpty();
        final boolean fullList = status != null && status.size() >= 20;
        for (final Sent s : sent) {
            if (seen.contains(s.id) || hidden.contains(s.id)) {
                continue;
            }
            final Command c = latest.get(s.id);
            if (s.onPhone) {
                onPhone.add(checking
                        ? new Entry(s.id, name(s.title), where(s.kind, s.playlist),
                        Phase.ON_PHONE, -1, "Sending it to your home media server…", s.at)
                        : new Entry(s.id, name(s.title), where(s.kind, s.playlist),
                        Phase.ON_PHONE, 0, "Waiting on this phone: it goes to Home Media as soon "
                        + "as your server can be reached (Tailscale on, or the home Wi-Fi).",
                        s.at));
            } else if (checking) {
                waiting.add(new Entry(s.id, name(s.title), where(s.kind, s.playlist),
                        Phase.SENT, -1, "Sent. Asking the laptop how it is going…", s.at));
            } else if (status != null && (now - s.at > FORGET
                    || fullList && s.at + 60 < oldest)) {
                continue;                     // gone from the laptop's list (it keeps 30)
            } else {
                final long age = now - s.at;
                final String line = status == null
                        ? "Sent. Can't reach your home media server right now to see how it's "
                        + "going."
                        : laptopBusy && age >= 60
                        ? "Sent. The laptop takes it after what it is downloading now."
                        : age >= SLOW_PICKUP
                        ? "Sent " + ago(age) + "; the laptop hasn't picked it up yet. Is it on "
                        + "and online?"
                        : "Sent. Waiting for the laptop to pick it up…";
                final Entry entry = new Entry(s.id, name(s.title), where(s.kind, s.playlist),
                        Phase.SENT, -1, line, s.at, s.playlist, "");
                waiting.add(c == null ? entry : command(entry, c, null, now));
            }
        }

        // one video's moves: the newest for each video (asked again: the earlier one gives way)
        final Map<String, Command> newestMove = new HashMap<>();
        for (final Command c : commands) {
            if (c.movesOneVideo()) {
                final Command before = newestMove.get(c.item);
                if (before == null || c.at >= before.at) {
                    newestMove.put(c.item, c);
                }
            }
        }
        for (final Command c : commands) {
            if (!c.movesOneVideo() || newestMove.get(c.item) != c) {
                continue;
            }
            final Object answer = moves == null ? null : moves.get(c.id);
            final Entry entry = moveRow(c, answer instanceof Map ? (Map<?, ?>) answer : null,
                    moves == null, checking, now);
            if (entry == null || !entry.busy() && hidden.contains(c.id)) {
                continue;
            }
            if (entry.phase == Phase.ON_PHONE) {
                onPhone.add(entry);
            } else if (entry.phase == Phase.SENT) {
                waiting.add(entry);
            } else {
                done.add(entry);
            }
        }

        downloading.sort((a, b) -> Long.compare(a.at, b.at));
        final List<Integer> order = new ArrayList<>();
        for (int i = 0; i < queued.size(); i++) {
            order.add(i);
        }
        order.sort((a, b) -> {
            final int c = Integer.compare(queuePlaces.get(a), queuePlaces.get(b));
            return c != 0 ? c : Long.compare(queued.get(a).at, queued.get(b).at);
        });
        waiting.sort((a, b) -> Long.compare(a.at, b.at));
        onPhone.sort((a, b) -> Long.compare(a.at, b.at));
        done.sort((a, b) -> Long.compare(b.at, a.at));

        final List<Entry> out = new ArrayList<>(downloading);
        for (final int i : order) {
            out.add(queued.get(i));
        }
        out.addAll(waiting);
        out.addAll(onPhone);
        out.addAll(done.subList(0, Math.min(Math.max(finished, 0), done.size())));
        return out;
    }

    private static Entry fromLaptop(final String id, final Map<?, ?> s, final Sent own,
                                    final long now) {
        final String state = str(s, "state").toLowerCase(Locale.ROOT);
        final String message = str(s, "message").trim();
        String kind = str(s, "kind");
        if (kind.isEmpty() && own != null) {
            kind = own.kind;
        }
        final boolean playlist = own != null ? own.playlist : s.get("playlist") == Boolean.TRUE;
        String title = str(s, "title").trim();
        if (title.isEmpty() && own != null) {
            title = own.title;
        }
        long at = own != null && own.at > 0 ? own.at : num(s, "at", 0);
        if (at > 100_000_000_000L) {         // milliseconds
            at /= 1000;
        }
        final String where = where(kind, playlist);
        final Phase phase = phase(state);
        return laptopEntry(id, s, title, where, phase, message, at, now).asPlaylist(playlist);
    }

    private static Entry laptopEntry(final String id, final Map<?, ?> s, final String title,
                                     final String where, final Phase phase, final String message,
                                     final long at, final long now) {
        switch (phase) {
            case DONE:
                return new Entry(id, name(title), where, phase, 1,
                        "✓ " + (message.isEmpty() ? "Saved in " + where + "." : message), at);
            case FAILED:
                return new Entry(id, name(title), where, phase, 0,
                        "✗ " + (message.isEmpty() ? "Didn't work." : message), at);
            case STOPPED:
                return new Entry(id, name(title), where, phase, 0,
                        "■ " + (message.isEmpty() ? "Stopped." : message), at);
            case DELETED:
                return new Entry(id, name(title), where, phase, 0,
                        "🗑 " + (message.isEmpty() ? "Deleted from Home Media." : message), at);
            case QUEUED: {
                final long place = num(s, "position", 0);
                final StringBuilder line = new StringBuilder("In the laptop's queue");
                if (place == 1) {
                    line.append(": next in line");
                } else if (place > 1) {
                    line.append(": number ").append(place).append(" in line");
                } else if (!message.isEmpty()) {
                    line.append(": ").append(message);
                }
                // a torrent waiting for a slot may have part of it already
                final boolean known = s.get("progress") instanceof Number
                        || num(s, "size", 0) > 0;
                final double f = known ? fraction(s) : -1;
                if (f > 0) {
                    line.append(" (").append(percent(f)).append(" downloaded)");
                }
                return new Entry(id, name(title), where, phase, f, quiet(line, s, now), at);
            }
            default: {
                final double f = fraction(s);
                final List<String> parts = new ArrayList<>();
                final long size = num(s, "size", 0);
                // the message, unless the numbers below say it already ("55% of 16.9 GB"):
                // "finding the files…", "2 of 3", "adding it to Home Media…", "starting…"
                final boolean percentMessage = PERCENT.matcher(message).find();
                if (f >= 0 && !(percentMessage && size <= 0)) {
                    parts.add(percent(f));
                }
                if (!message.isEmpty() && (!percentMessage || size <= 0)) {
                    parts.add(message);
                }
                final long got = num(s, "done", 0);
                if (size > 0) {
                    parts.add(bytes(Math.min(got, size)) + " of " + bytes(size));
                }
                final long speed = num(s, "speed", 0);
                if (speed > 0) {
                    parts.add((speed >= 1_000_000 && speed < 10_000_000
                            ? String.format(Locale.ROOT, "%.1f MB", speed / 1e6)
                            : bytes(speed)) + "/s");
                }
                final long eta = num(s, "eta", 0);
                if (eta > 0) {
                    parts.add("about " + duration(eta) + " left");
                }
                final long seeders = num(s, "seeders", -1);
                final long peers = num(s, "peers", -1);
                if (seeders == 0 && speed <= 0) {
                    parts.add("no one is sharing it right now");
                } else if (seeders == 0) {
                    if (peers > 0) {          // no full copy around, but parts come in
                        parts.add(peers + (peers == 1 ? " peer" : " peers"));
                    }
                } else if (seeders > 0) {
                    parts.add(seeders + (seeders == 1 ? " seeder" : " seeders"));
                } else if (peers == 0) {
                    parts.add("looking for peers");
                } else if (peers > 0) {
                    parts.add(peers + (peers == 1 ? " peer" : " peers"));
                }
                final boolean structured = size > 0 || speed > 0 || eta > 0 || peers >= 0
                        || seeders >= 0 || s.get("progress") instanceof Number;
                final StringBuilder line = new StringBuilder("Downloading on the laptop");
                if (structured) {
                    line.append(": ").append(String.join(" · ", parts));
                } else if (!message.isEmpty()) {
                    line.append(": ").append(message);
                } else {
                    line.append("…");
                }
                return new Entry(id, name(title), where, phase, f, quiet(line, s, now), at);
            }
        }
    }

    /**
     * The row of one video's move: waiting on the phone, asked, moved or not (the laptop's own
     * sentence). Null: so old and unanswered that it is dropped.
     */
    private static Entry moveRow(final Command c, final Map<?, ?> answer, final boolean unread,
                                 final boolean checking, final long now) {
        final String title = name(c.title);
        final String where = where(c.to, false);
        final String place = where.replace(" › ", " → ");
        if (answer != null) {
            final String message = str(answer, "message").trim();
            if (answer.get("ok") == Boolean.FALSE) {
                return new Entry(c.id, title, where, Phase.FAILED, 0, "✗ "
                        + (message.isEmpty() ? "The laptop couldn't move it." : message), c.at)
                        .asMove();
            }
            return new Entry(c.id, title, where, Phase.DONE, 1, "✓ "
                    + (message.isEmpty() ? "Moved to " + place + "." : message), c.at).asMove();
        }
        if (c.onPhone) {
            return new Entry(c.id, title, where, Phase.ON_PHONE, checking ? -1 : 0, checking
                    ? "Asking the laptop to move it…"
                    : "Waiting on this phone: the laptop is asked to move it as soon as your "
                    + "server can be reached (Tailscale on, or the home Wi-Fi).", c.at).asMove();
        }
        final long age = now - c.at;
        if (age > (unread || checking ? FORGET : MOVE_FORGET)) {
            return null;
        }
        final Entry asked = new Entry(c.id, title, where, Phase.SENT, -1,
                checking ? "Asked. Looking for the laptop's answer…"
                        : unread ? "Asked. Can't reach your home media server right now to see "
                        + "how it went."
                        : "The laptop is moving it to " + place + "…", c.at, false, "move",
                false, true);
        if (!unread && !checking && age >= SLOW_COMMAND) {
            return asked.late("Asked the laptop " + ago(age) + " to move it; no answer yet. Is "
                    + "it on? (Its Home Media software may need an update.) Tap to ask again.");
        }
        return asked;
    }

    /** A whole save's move: on its way, or why the laptop couldn't. */
    private static Entry moving(final Entry entry, final Command c, final Map<?, ?> s,
                                final long now) {
        final String place = where(c.to, false).replace(" › ", " → ");
        final Object answer = s == null ? null : s.get("command");
        if (answer instanceof Map && c.id.equals(str((Map<?, ?>) answer, "id"))) {
            final Map<?, ?> a = (Map<?, ?>) answer;
            if (a.get("ok") == Boolean.FALSE) {
                final String why = str(a, "message").trim();
                return entry.with(entry.fraction, "Couldn't move it"
                        + (why.isEmpty() ? "." : ": " + why), "");
            }
            final String message = str(a, "message").trim();
            return entry.phase == Phase.DONE && !message.isEmpty()
                    ? entry.with(entry.fraction, "✓ " + message, "") : entry;
        }
        if (entry.phase != Phase.DONE) {
            return entry;                     // only what is saved can be moved
        }
        if (c.onPhone) {
            return entry.with(0, "Moving it to " + place + ": waits on this phone until your "
                    + "server can be reached.", c.action);
        }
        final long age = now - c.at;
        if (age >= SLOW_COMMAND) {
            return entry.with(-1, "", c.action).late("Asked the laptop " + ago(age) + " to move "
                    + "it; no answer yet. Is it on? (Its Home Media software may need an "
                    + "update.) Tap to ask again.");
        }
        return entry.with(-1, "The laptop is moving it to " + place + "…", c.action);
    }

    /** The row while a stop or delete is on its way, or when the laptop couldn't do it. */
    private static Entry command(final Entry entry, final Command c, final Map<?, ?> s,
                                 final long now) {
        if ("move".equals(c.action)) {
            return moving(entry, c, s, now);
        }
        final boolean stop = "stop".equals(c.action);
        final Object answer = s == null ? null : s.get("command");
        if (answer instanceof Map && c.id.equals(str((Map<?, ?>) answer, "id"))) {
            final Map<?, ?> a = (Map<?, ?>) answer;
            if (a.get("ok") == Boolean.FALSE) {
                final String why = str(a, "message").trim();
                return entry.with(entry.fraction, (stop ? "Couldn't stop it" : "Couldn't delete it")
                        + (why.isEmpty() ? "." : ": " + why), "");
            }
            // the laptop says it did it, but the entry says otherwise (it went on, or came
            // back): say so, and let it be asked again
            if (stop && entry.active()) {
                return entry.with(entry.fraction, "The laptop said it stopped this, but it is "
                        + (entry.phase == Phase.QUEUED ? "still in its queue" : "still going")
                        + ". Tap to stop it again.", "");
            }
            if (!stop && entry.phase != Phase.DELETED && entry.phase != Phase.STOPPED) {
                return entry.with(entry.fraction, "The laptop said it deleted this, but it still "
                        + "lists it as " + (entry.active() ? "on its way" : "saved")
                        + ". Tap to try again.", "");
            }
            return entry;                     // done: the state says stopped or deleted
        }
        if (stop && entry.phase == Phase.STOPPED || !stop && entry.phase == Phase.DELETED
                || stop && !entry.active()) {
            return entry;                     // already so (another phone, or it finished)
        }
        final String doing = stop ? "Stopping it" : "Deleting it";
        if (c.onPhone) {
            return entry.with(0, doing + ": waits on this phone until your server can be "
                    + "reached.", c.action);
        }
        final long age = now - c.at;
        if (age >= SLOW_COMMAND) {
            return entry.with(-1, "", c.action).late("Asked the laptop " + ago(age) + " to "
                    + (stop ? "stop it" : "delete it") + "; no answer yet. Is it on? (Its Home "
                    + "Media software may need an update.) Tap to ask again.");
        }
        return entry.with(-1, stop ? "Stopping it on the laptop…" : "Deleting it from Home "
                + "Media…", c.action);
    }

    static Phase phase(final String state) {
        switch (state) {
            case "stopped":
            case "cancelled":
            case "canceled":
                return Phase.STOPPED;
            case "deleted":
            case "removed":
                return Phase.DELETED;
            case "done":
            case "saved":
            case "seeding":
            case "complete":
            case "completed":
                return Phase.DONE;
            case "failed":
            case "error":
                return Phase.FAILED;
            case "queued":
            case "waiting":
            case "pending":
                return Phase.QUEUED;
            default:
                return Phase.DOWNLOADING;    // "downloading", "fetching", "processing", …
        }
    }

    /** How far along: "progress", else done/size, else "42%" or "3 of 12" in the message. */
    static double fraction(final Map<?, ?> s) {
        final Object p = s.get("progress");
        if (p instanceof Number) {
            final double v = ((Number) p).doubleValue();
            return clamp(v > 1 ? v / 100 : v);
        }
        final long size = num(s, "size", 0);
        if (size > 0) {
            return clamp(num(s, "done", 0) / (double) size);
        }
        final String message = str(s, "message");
        final Matcher m = PERCENT.matcher(message);
        if (m.find()) {
            try {
                return clamp(Double.parseDouble(m.group(1).replace(',', '.')) / 100);
            } catch (final NumberFormatException ignored) {
                // fall through
            }
        }
        final Matcher of = OF.matcher(message);
        if (of.find()) {
            final long a = Long.parseLong(of.group(1));
            final long b = Long.parseLong(of.group(2));
            if (b > 0 && a <= b) {
                return clamp(a / (double) b);
            }
        }
        return -1;
    }

    private static String quiet(final StringBuilder line, final Map<?, ?> s, final long now) {
        long updated = num(s, "updated", 0);
        if (updated > 100_000_000_000L) {
            updated /= 1000;
        }
        if (updated > 0 && now - updated >= QUIET) {
            line.append(" (no news from the laptop for ").append(duration(now - updated))
                    .append(")");
        }
        return line.toString();
    }

    /** Where it ends up, as the phone's save choices say it. */
    public static String where(final String kind, final boolean playlist) {
        if (playlist) {
            return "Home Media › Playlists";
        }
        switch (kind == null ? "" : kind) {
            case "movie":
                return "Home Media › Movies";
            case "show":
                return "Home Media › Shows";
            case "song":
                return "Home Media › Music";
            case "audiobook":
                return "Audiobookshelf";
            case "ebook":
                return "Audiobookshelf › Ebooks";
            case "files":
                return "the laptop's Downloads";
            default:
                return "Home Media › Saved videos";
        }
    }

    private static String name(final String title) {
        return title == null || title.trim().isEmpty() ? "(no name)" : title.trim();
    }

    static String percent(final double f) {
        final double p = f * 100;
        return p > 0 && p < 10 && p != Math.floor(p)
                ? String.format(Locale.ROOT, "%.1f%%", p)
                : String.format(Locale.ROOT, "%d%%", (int) Math.floor(p));
    }

    static String bytes(final long b) {
        if (b >= 1_000_000_000L) {
            return String.format(Locale.ROOT, "%.1f GB", b / 1e9);
        }
        if (b >= 1_000_000L) {
            return String.format(Locale.ROOT, "%.0f MB", b / 1e6);
        }
        if (b >= 1_000L) {
            return String.format(Locale.ROOT, "%.0f kB", b / 1e3);
        }
        return b + " B";
    }

    static String duration(final long seconds) {
        if (seconds < 60) {
            return seconds + " s";
        }
        final long minutes = Math.round(seconds / 60.0);
        if (minutes < 60) {
            return minutes + " min";
        }
        final long h = minutes / 60;
        final long m = minutes % 60;
        return m == 0 ? h + " h" : h + " h " + m + " min";
    }

    private static String ago(final long seconds) {
        return duration(Math.max(seconds, 0)) + " ago";
    }

    private static double clamp(final double v) {
        return Double.isNaN(v) ? -1 : Math.max(0, Math.min(1, v));
    }

    private static String str(final Map<?, ?> m, final String key) {
        final Object o = m.get(key);
        return o == null ? "" : o.toString();
    }

    private static long num(final Map<?, ?> m, final String key, final long otherwise) {
        final Object o = m.get(key);
        if (o instanceof Number) {
            return ((Number) o).longValue();
        }
        if (o instanceof String) {
            try {
                return (long) Double.parseDouble((String) o);
            } catch (final NumberFormatException ignored) {
                return otherwise;
            }
        }
        return otherwise;
    }
}
