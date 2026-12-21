package npd;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonWriter;

import org.schabi.newpipe.extractor.services.home.HomeMediaConfig;
import org.schabi.newpipe.extractor.services.home.MacHome;
import org.schabi.newpipe.homemedia.SaveProgress;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Save to Home Media from the Mac, as NewPipe Sync does it on the phone: a YouTube or Internet
 * Archive video (as a video, a song or an audiobook), a whole YouTube playlist, or a torrent goes
 * into the family's Jellyfin preferences (npsync-inbox), and the laptop downloads and files it.
 * A request made while the server can't be reached waits here (home-saves.json) and goes later.
 * The list with bars is NewPipe Sync's own ({@link SaveProgress}), read from the laptop's answers
 * (npsync-inbox-status), so saves made on the phone show here too.
 */
final class HomeSaves {
    private static final Pattern YOUTUBE_PLAYLIST =
            Pattern.compile("[?&]list=([A-Za-z0-9_-]+)");
    private static final int RECENT_KEPT = 40;
    private static final int COMMANDS_KEPT = 50;
    private static final int HIDDEN_KEPT = 300;
    /**
     * What something can be saved as, as on the phone (SaveToHome.KINDS): {the laptop's word,
     * how the choice reads}. Ebook and files only for torrents; movie and show only for torrents
     * and archive.org's films; nothing with a picture for a song.
     */
    static final String[][] KINDS = {
            {"movie", "Movie — Home Media › Movies"},
            {"show", "TV show — Home Media › Shows"},
            {"video", "Video — Home Media › Saved videos"},
            {"song", "Song or music — Home Media › Music"},
            {"audiobook", "Audiobook — Audiobookshelf"},
            {"ebook", "Ebook — Audiobookshelf › Ebooks"},
            {"files", "Just the files — the laptop's Downloads"},
    };
    static final String[][] PLAYLIST_KINDS = {
            {"song", "Songs — Home Media › Music"},
            {"video", "Videos — Home Media › Saved videos"},
    };

    private final Path file;
    private final HomeMedia home;
    private final Object sending = new Object();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread t = new Thread(r, "home-saves");
        t.setDaemon(true);
        return t;
    });
    private JsonObject state;

    HomeSaves(final Path dataDir, final HomeMedia home) {
        this.file = dataDir.resolve("home-saves.json");
        this.home = home;
        JsonObject s;
        try {
            s = Files.exists(file) ? JsonParser.object().from(Files.readString(file)) : new JsonObject();
        } catch (final Exception e) {
            s = new JsonObject();
        }
        state = s;
        // what waits here goes as soon as the server can be reached
        timer.scheduleWithFixedDelay(() -> {
            if (waiting() > 0 && home.signedIn()) {
                flush();
            }
        }, 20, 60, TimeUnit.SECONDS);
    }

    // ------------------------------------------------------------------ what can be saved

    static boolean isTorrent(final String url) {
        final String u = url == null ? "" : url.trim().toLowerCase(Locale.ROOT);
        return u.startsWith("magnet:?") || u.matches("^https?://\\S+\\.torrent([?#]\\S*)?$");
    }

    /** The playlist id of a youtube.com playlist link, or null (also for mixes: they never end). */
    static String youtubePlaylistId(final String url) {
        if (url == null || !Services.isYouTube(url) || !url.contains("list=")) {
            return null;
        }
        final var m = YOUTUBE_PLAYLIST.matcher(url);
        if (!m.find()) {
            return null;
        }
        final String id = m.group(1);
        return id.startsWith("RD") || id.equals("WL") || id.equals("LL") ? null : id;
    }

    /** The choices the window offers for this link ({@code soundOnly}: it has no picture). */
    static JsonObject choices(final String url, final boolean playlist, final boolean soundOnly) {
        final boolean torrent = isTorrent(url);
        final boolean archive = Services.isArchive(url == null ? "" : url);
        final JsonArray a = new JsonArray();
        for (final String[] k : playlist ? PLAYLIST_KINDS : KINDS) {
            final boolean torrentOnly = "ebook".equals(k[0]) || "files".equals(k[0]);
            final boolean film = "movie".equals(k[0]) || "show".equals(k[0]);
            final boolean picture = film || "video".equals(k[0]);
            if (!playlist && (torrentOnly && !torrent || film && !torrent && !archive || soundOnly && picture)) {
                continue;
            }
            final JsonObject o = new JsonObject();
            o.put("kind", k[0]);
            o.put("label", k[1]);
            a.add(o);
        }
        final JsonObject o = new JsonObject();
        o.put("kinds", a);
        return o;
    }

    // ------------------------------------------------------------------ asking

    /** Keeps the request here and sends it (now, or once the server can be reached). */
    JsonObject save(final String url, final String kind, final String title, final boolean playlist) {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("Nothing to save.");
        }
        final String link;
        if (playlist) {
            final String id = youtubePlaylistId(url);
            if (id == null) {
                throw new IllegalArgumentException("Only YouTube playlists can be saved whole (not mixes).");
            }
            link = "https://www.youtube.com/playlist?list=" + id;
        } else if (!isTorrent(url) && !Services.isArchive(url) && !url.contains("youtube.com/")
                && !url.contains("youtu.be/")) {
            throw new IllegalArgumentException("Only YouTube and Internet Archive videos, and torrents, can be saved.");
        } else {
            link = url.trim();
        }
        boolean known = false;
        for (final String[][] kinds : new String[][][]{KINDS, PLAYLIST_KINDS}) {
            for (final String[] k : kinds) {
                known |= k[0].equals(kind);
            }
        }
        if (!known) {
            throw new IllegalArgumentException("Unknown kind of save.");
        }
        final JsonObject r = new JsonObject();
        r.put("id", UUID.randomUUID().toString());
        r.put("url", link);
        r.put("kind", kind);
        r.put("title", title == null || title.isBlank() ? (isTorrent(link) ? "This torrent" : link) : title.trim());
        r.put("at", System.currentTimeMillis() / 1000);
        if (playlist) {
            r.put("playlist", true);
        }
        synchronized (this) {
            array("pending").add(r);
            final JsonArray recent = array("recent");
            recent.add(new JsonObject(r));
            while (recent.size() > RECENT_KEPT) {
                recent.remove(0);
            }
            write();
        }
        timer.execute(this::flush);
        return r;
    }

    /** Sends what waits here. Network. Returns how many still wait. */
    int flush() {
        synchronized (sending) {
            final List<JsonObject> list;
            synchronized (this) {
                list = objects(array("pending"));
            }
            final Set<String> sent = new HashSet<>();
            if (!list.isEmpty()) {
                try {
                    home.address();
                } catch (final Exception e) {
                    return list.size();
                }
            }
            for (final JsonObject r : list) {
                try {
                    // written, then read back: a write lost on the way (the phone writing to the
                    // same list at that moment) is written again
                    for (int attempt = 0; attempt < 2 && !sent.contains(r.getString("id")); attempt++) {
                        HomeMediaConfig.requestSave(r.getString("id"), r.getString("url"), r.getString("kind"),
                                r.getString("title", ""), r.getLong("at", 0), r.getBoolean("playlist", false));
                        if (MacHome.inboxHas(r.getString("id"))) {
                            sent.add(r.getString("id"));
                        }
                    }
                } catch (final Exception e) {
                    System.err.println("save to home media not sent yet: " + e.getMessage());
                }
            }
            sendCommands();
            synchronized (this) {
                final JsonArray left = new JsonArray();
                for (final JsonObject r : objects(array("pending"))) {
                    if (!sent.contains(r.getString("id"))) {
                        left.add(r);
                    }
                }
                state.put("pending", left);
                write();
                return left.size();
            }
        }
    }

    private void sendCommands() {
        final List<JsonObject> list;
        synchronized (this) {
            list = objects(array("commandsPending"));
        }
        final Set<String> sent = new HashSet<>();
        for (final JsonObject c : list) {
            try {
                if ("move".equals(c.getString("action"))) {
                    HomeMediaConfig.sendMove(c.getString("id"), c.getString("item", ""), c.getString("target", ""),
                            c.getString("to"), c.getString("title", ""), c.getInt("year", 0),
                            c.getInt("season", 0), c.getInt("episode", 0), c.getLong("at", 0));
                } else {
                    HomeMediaConfig.sendCommand(c.getString("id"), c.getString("action"), c.getString("target"),
                            c.getLong("at", 0));
                }
                sent.add(c.getString("id"));
            } catch (final Exception e) {
                System.err.println("stop/delete not sent yet: " + e.getMessage());
            }
        }
        if (!sent.isEmpty()) {
            synchronized (this) {
                final JsonArray left = new JsonArray();
                for (final JsonObject c : objects(array("commandsPending"))) {
                    if (!sent.contains(c.getString("id"))) {
                        left.add(c);
                    }
                }
                state.put("commandsPending", left);
                write();
            }
        }
    }

    synchronized int waiting() {
        return array("pending").size() + array("commandsPending").size();
    }

    /** Asks the laptop to stop a save ("stop") or delete what one saved ("delete"). */
    JsonObject command(final String action, final String target) {
        if (!"stop".equals(action) && !"delete".equals(action)) {
            throw new IllegalArgumentException("Unknown action.");
        }
        final JsonObject c = new JsonObject();
        c.put("id", UUID.randomUUID().toString());
        c.put("action", action);
        c.put("target", target);
        c.put("at", System.currentTimeMillis() / 1000);
        synchronized (this) {
            array("commandsPending").add(c);
            final JsonArray all = array("commands");
            all.add(new JsonObject(c));
            while (all.size() > COMMANDS_KEPT) {
                all.remove(0);
            }
            write();
        }
        timer.execute(this::flush);
        return c;
    }

    /**
     * Asks the laptop to move one video already in Home Media ({@code itemId}) to Movies, Shows or
     * Saved videos ({@code to}: "movie", "show", "video"), filed as {@code title} ({@code year};
     * for a show: its name, {@code season}, {@code episode}), as on the phone (LibraryMenu).
     * {@code name}: what the row calls it.
     */
    JsonObject moveItem(final String itemId, final String to, final String name, final String title,
                        final int year, final int season, final int episode) {
        final JsonObject c = new JsonObject();
        c.put("action", "move");
        c.put("item", itemId);
        c.put("to", to);
        c.put("name", name == null ? "" : name);
        c.put("title", title == null ? "" : title);
        c.put("year", year);
        c.put("season", season);
        c.put("episode", episode);
        return keep(c);
    }

    /** Moves everything one save put in the library ({@code requestId}): a torrent of films saved as Video. */
    JsonObject moveSave(final String requestId, final String to) {
        final JsonObject c = new JsonObject();
        c.put("action", "move");
        c.put("target", requestId);
        c.put("to", to);
        return keep(c);
    }

    /** Asks again for the newest move with this command id (one video) or of this save. */
    JsonObject moveAgain(final String idOrSave) {
        JsonObject found = null;
        synchronized (this) {
            for (final JsonObject c : objects(array("commands"))) {
                if ("move".equals(c.getString("action")) && (idOrSave.equals(c.getString("id"))
                        || idOrSave.equals(c.getString("target")))) {
                    found = c;
                }
            }
        }
        if (found == null) {
            throw new IllegalArgumentException("That move isn't on this Mac's list.");
        }
        final JsonObject again = new JsonObject(found);
        again.remove("id");
        again.remove("at");
        return keep(again);
    }

    private JsonObject keep(final JsonObject c) {
        c.put("id", UUID.randomUUID().toString());
        c.put("at", System.currentTimeMillis() / 1000);
        synchronized (this) {
            array("commandsPending").add(c);
            final JsonArray all = array("commands");
            all.add(new JsonObject(c));
            while (all.size() > COMMANDS_KEPT) {
                all.remove(0);
            }
            write();
        }
        timer.execute(this::flush);
        return c;
    }

    boolean homeSignedIn() {
        return home.signedIn();
    }

    /** "Don't send it": drops a request still waiting here. False when it had gone already. */
    synchronized boolean dontSend(final String id) {
        final JsonArray left = new JsonArray();
        boolean found = false;
        for (final JsonObject r : objects(array("pending"))) {
            if (id.equals(r.getString("id"))) {
                found = true;
            } else {
                left.add(r);
            }
        }
        if (found) {
            state.put("pending", left);
            final JsonArray kept = new JsonArray();
            for (final JsonObject r : objects(array("recent"))) {
                if (!id.equals(r.getString("id"))) {
                    kept.add(r);
                }
            }
            state.put("recent", kept);
            write();
        }
        return found;
    }

    /** Takes a finished one off this list (here only). */
    synchronized void hide(final String id) {
        final JsonArray hidden = array("hidden");
        if (!hidden.contains(id)) {
            hidden.add(id);
        }
        while (hidden.size() > HIDDEN_KEPT) {
            hidden.remove(0);
        }
        write();
    }

    // ------------------------------------------------------------------ the list with bars

    /** The rows (NewPipe Sync's own order and wording, "this Mac" for "this phone"). Network. */
    JsonObject rows(final boolean send) {
        if (send && waiting() > 0) {
            flush();
        }
        JsonObject status = null;
        JsonObject moves = null;
        String error = null;
        if (home.signedIn()) {
            try {
                home.address();
                final JsonObject[] both = HomeMediaConfig.saveStatusAndMoves();
                status = both[0];
                moves = both[1];
            } catch (final Exception e) {
                error = e.getMessage();
            }
        } else {
            error = "Sign in to Home Media first (Settings → Home Media).";
        }
        final List<SaveProgress.Sent> sent = new ArrayList<>();
        final List<SaveProgress.Command> commands = new ArrayList<>();
        final Set<String> hidden = new HashSet<>();
        synchronized (this) {
            final Set<String> pending = new HashSet<>();
            for (final JsonObject r : objects(array("pending"))) {
                pending.add(r.getString("id"));
            }
            for (final JsonObject r : objects(array("recent"))) {
                sent.add(new SaveProgress.Sent(r.getString("id"), r.getString("title", ""), r.getString("kind", ""),
                        r.getLong("at", 0), r.getBoolean("playlist", false), pending.contains(r.getString("id"))));
            }
            final Set<String> waitingCommands = new HashSet<>();
            for (final JsonObject c : objects(array("commandsPending"))) {
                waitingCommands.add(c.getString("id"));
            }
            for (final JsonObject c : objects(array("commands"))) {
                commands.add(new SaveProgress.Command(c.getString("id"), c.getString("action"),
                        c.getString("target", ""), c.getLong("at", 0), waitingCommands.contains(c.getString("id")),
                        c.getString("item", ""), c.getString("to", ""), c.getString("name", "")));
            }
            for (final Object o : array("hidden")) {
                hidden.add(String.valueOf(o));
            }
        }
        final List<SaveProgress.Entry> entries = SaveProgress.build(sent, status,
                System.currentTimeMillis() / 1000, 30, false, commands, hidden, moves);
        final JsonArray rows = new JsonArray();
        for (final SaveProgress.Entry e : entries) {
            final JsonObject o = new JsonObject();
            o.put("id", e.id);
            o.put("title", e.title);
            o.put("where", e.where);
            o.put("phase", e.phase.name());
            o.put("fraction", e.fraction);
            // the rows' own words for what waits here say "this phone"; the laptop's words stay as they are
            o.put("line", e.phase == SaveProgress.Phase.ON_PHONE || e.phase == SaveProgress.Phase.SENT
                    ? mac(e.line) : e.line);
            o.put("at", e.at);
            o.put("playlist", e.playlist);
            o.put("pending", e.pending);
            o.put("late", e.late);
            o.put("move", e.move);
            o.put("active", e.active());
            o.put("busy", e.busy());
            rows.add(o);
        }
        final JsonObject out = new JsonObject();
        out.put("rows", rows);
        out.put("error", error);
        out.put("waiting", waiting());
        return out;
    }

    private static String mac(final String line) {
        return line == null ? "" : line.replace("this phone", "this Mac").replace("This phone", "This Mac")
                .replace("the phone", "this Mac");
    }

    // ------------------------------------------------------------------ storage

    private JsonArray array(final String key) {
        // (getArray(key) hands back a new empty list when there is none: it must be kept in state)
        JsonArray a = state.getArray(key, null);
        if (a == null) {
            a = new JsonArray();
            state.put(key, a);
        }
        return a;
    }

    private static List<JsonObject> objects(final JsonArray a) {
        final List<JsonObject> out = new ArrayList<>();
        for (final Object o : a) {
            if (o instanceof JsonObject j) {
                out.add(new JsonObject(j));
            }
        }
        return out;
    }

    private void write() {
        try {
            final Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, JsonWriter.string(state));
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (final IOException e) {
            System.err.println("home-saves.json not saved: " + e);
        }
    }

    void shutdown() {
        timer.shutdownNow();
    }
}
