package npd.sync;

import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonParserException;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The phone's side of sync: pairing data, talking to the Mac, and one full sync. */
public final class PhoneClient {
    public static final String PATH = "/npd-sync/1";

    private PhoneClient() {
    }

    /** The Mac this phone is paired with (from the pairing QR code). */
    public static final class Pairing {
        public String keyId;
        public byte[] key;
        public String macId;
        public String macName;
        public int port;
        public List<String> hosts = new ArrayList<>();
        /** Where the Mac answered last time. */
        public String lastHost;
        public int lastPort;
    }

    /** This phone, as the Mac lists it. */
    public static final class Device {
        public String id;
        public String name;
        public String app;
    }

    /** Where the phone keeps sync's own data (on Android: a private preferences file). */
    public interface Store {
        Pairing pairing();

        void setPairing(Pairing p);

        /** A number that grows with every request (the Mac refuses replayed requests). */
        long nextSeq();

        Map<Long, String> playlistIds();

        void setPlaylistIds(Map<Long, String> ids);

        /** The last sync result this phone saved (the Mac merges against it next time). */
        String appliedToken();

        void setAppliedToken(String token);

        /** After NewPipe's "Import database" the playlist numbers changed: sync afresh. */
        boolean needsReset();

        void setNeedsReset(boolean reset);
    }

    /** NewPipe's database: reads and writes (a write runs in one transaction). */
    public interface Db {
        <T> T read(Work<T> work) throws Exception;

        <T> T write(Work<T> work) throws Exception;
    }

    public interface Work<T> {
        T run(Sql sql) throws Exception;
    }

    public static final class SyncException extends Exception {
        public enum Kind { NOT_PAIRED, UNREACHABLE, REFUSED, FAILED }

        public final Kind kind;

        public SyncException(final Kind kind, final String message, final Throwable cause) {
            super(message, cause);
            this.kind = kind;
        }
    }

    public static final class Result {
        public String macName;
        public LibraryDb.Changes phone;
        public String mac;
        /** What the music player's log got and gave; null when it didn't go along. */
        public MusicLog.Took music;
        /** The computer says it shares the music player's log (NewPipe Desktop 1.6.0 on). */
        int musicVersion;
    }

    // ------------------------------------------------------------------ pairing link

    /**
     * {@code newpipesync://pair?v=1&k=<key id>&s=<secret>&m=<mac id>&n=<mac name>&p=<port>&h=<ip,ip>}
     */
    public static Pairing parseLink(final String link) {
        if (link == null || !link.startsWith("newpipesync://pair?")) {
            throw new IllegalArgumentException("Not a NewPipe pairing link");
        }
        final Map<String, String> q = new HashMap<>();
        for (final String part : link.substring(link.indexOf('?') + 1).split("&")) {
            final int eq = part.indexOf('=');
            if (eq > 0) {
                try {
                    q.put(part.substring(0, eq), URLDecoder.decode(part.substring(eq + 1), "UTF-8"));
                } catch (final java.io.UnsupportedEncodingException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
        if (!"1".equals(q.get("v"))) {
            throw new IllegalArgumentException("This pairing code is from a newer NewPipe; update this app");
        }
        for (final String k : new String[]{"k", "s", "m", "p", "h"}) {
            if (q.get(k) == null || q.get(k).isEmpty()) {
                throw new IllegalArgumentException("Incomplete pairing code");
            }
        }
        final Pairing p = new Pairing();
        p.keyId = q.get("k");
        p.key = Crypto.unb64(q.get("s"));
        p.macId = q.get("m");
        p.macName = q.containsKey("n") && !q.get("n").trim().isEmpty() ? q.get("n").trim() : "Mac";
        if (p.macName.length() > 80) {
            p.macName = p.macName.substring(0, 80);
        }
        try {
            p.port = Integer.parseInt(q.get("p"));
        } catch (final NumberFormatException e) {
            throw new IllegalArgumentException("Incomplete pairing code");
        }
        if (p.port < 1 || p.port > 65535) {
            throw new IllegalArgumentException("Incomplete pairing code");
        }
        if (q.get("h") != null) {
            for (final String h : q.get("h").split(",")) {
                if (!h.trim().isEmpty()) {
                    p.hosts.add(h.trim());
                }
            }
        }
        if (p.keyId == null || p.key.length != 32 || p.hosts.isEmpty()) {
            throw new IllegalArgumentException("Incomplete pairing code");
        }
        return p;
    }

    // ------------------------------------------------------------------ requests

    /**
     * One sealed request to the Mac. {@code extra} are more places to try (found on the network).
     * Returns the reply's contents; a refusal from the Mac is thrown as {@link SyncException}.
     */
    public static JsonObject call(final Pairing p, final Device dev, final Store store,
                                  final List<String[]> extra, final String op, final JsonObject fields)
            throws SyncException {
        final JsonObject body = fields == null ? new JsonObject() : new JsonObject(fields);
        body.put("op", op);
        body.put("t", System.currentTimeMillis());
        body.put("seq", store.nextSeq());
        final JsonObject d = new JsonObject();
        d.put("id", dev.id);
        d.put("name", dev.name);
        d.put("app", dev.app);
        body.put("dev", d);
        final String[] nonce = new String[1];
        final byte[] env;
        try {
            env = Crypto.sealRequest(p.keyId, p.key, body, nonce).getBytes(StandardCharsets.UTF_8);
        } catch (final GeneralSecurityException e) {
            throw new SyncException(SyncException.Kind.FAILED, "Could not seal the request", e);
        }
        IOException last = null;
        for (final String[] where : places(p, extra)) {
            final Http.Reply r;
            try {
                r = Http.post(where[0], Integer.parseInt(where[1]), PATH, env, 2500,
                        "sync".equals(op) || "music".equals(op) ? 120_000 : 20_000);
            } catch (final IOException e) {
                last = e;
                continue;
            }
            p.lastHost = where[0];
            p.lastPort = Integer.parseInt(where[1]);
            if (r.status == 401 || r.status == 403) {
                throw new SyncException(SyncException.Kind.NOT_PAIRED,
                        "Your Mac does not know this phone any more. Pair again.", null);
            }
            if (r.status != 200) {
                throw new SyncException(SyncException.Kind.FAILED,
                        "The Mac answered with an error (HTTP " + r.status + ")", null);
            }
            final JsonObject reply;
            try {
                reply = Crypto.openReply(p.keyId, nonce[0], p.key, JsonParser.object().from(r.text()));
            } catch (final GeneralSecurityException | JsonParserException | RuntimeException e) {
                throw new SyncException(SyncException.Kind.FAILED, "The Mac's answer could not be read", e);
            }
            if (!reply.getBoolean("ok", false)) {
                throw new SyncException(SyncException.Kind.REFUSED,
                        reply.getString("error", "The Mac refused the request"), null);
            }
            return reply;
        }
        throw new SyncException(SyncException.Kind.UNREACHABLE,
                "Could not reach " + p.macName + ". Is NewPipe open on it, on the same Wi-Fi?", last);
    }

    private static List<String[]> places(final Pairing p, final List<String[]> extra) {
        final List<String[]> out = new ArrayList<>();
        final Set<String> seen = new HashSet<>();
        if (p.lastHost != null) {
            add(out, seen, p.lastHost, p.lastPort > 0 ? p.lastPort : p.port);
        }
        if (extra != null) {
            for (final String[] e : extra) {
                add(out, seen, e[0], Integer.parseInt(e[1]));
            }
        }
        for (final String h : p.hosts) {
            add(out, seen, h, p.port);
        }
        return out;
    }

    private static void add(final List<String[]> out, final Set<String> seen, final String host,
                            final int port) {
        if (host != null && seen.add(host + ":" + port)) {
            out.add(new String[]{host, String.valueOf(port)});
        }
    }

    // ------------------------------------------------------------------ sync

    /**
     * One full sync: read this phone's library, send it, write the merged result back, confirm.
     * The next sync names the result this phone saved, so the Mac merges against the right base
     * even if the confirmation was lost (or the result was never saved here).
     */
    public static Result sync(final Pairing p, final Device dev, final Store store, final Db db,
                              final List<String[]> extra) throws SyncException {
        return sync(p, dev, store, db, extra, null);
    }

    /**
     * One full sync, and after it the music player's log ({@code music}; null: without it), if
     * the computer shares it. An older computer is not asked, and answers a sync as it always
     * did. Whatever goes wrong with the music, the sync itself has succeeded.
     */
    public static Result sync(final Pairing p, final Device dev, final Store store, final Db db,
                              final List<String[]> extra, final MusicLog music)
            throws SyncException {
        final Result r = library(p, dev, store, db, extra);
        if (music != null && r.musicVersion >= 1) {
            try {
                r.music = music(p, dev, store, extra, music);
            } catch (final SyncException | RuntimeException e) {
                // it goes along with the next sync: nothing is marked as sent until answered
                System.err.println("sync: the music player's log did not go along: " + e);
            }
        }
        return r;
    }

    /**
     * The music player's log ({@link MusicLog}): what played on this phone, its genre choices
     * and what it learned about songs go to the computer, and what the phone lacks of the
     * computer's (its own, and other phones') comes back. Only what is new since last time,
     * unless one of the two has nothing of the other's yet.
     */
    public static MusicLog.Took music(final Pairing p, final Device dev, final Store store,
                                      final List<String[]> extra, final MusicLog music)
            throws SyncException {
        MusicLog.Took all = null;
        for (int round = 1; round <= 2; round++) {
            final MusicLog.Took took;
            try {
                final MusicLog.Outbox out = music.outbox(p.keyId);
                final JsonObject req = new JsonObject();
                req.put("music", out.request);
                final JsonObject reply = call(p, dev, store, extra, "music", req);
                took = music.reply(out, reply.getObject("music"), System.currentTimeMillis());
            } catch (final IOException e) {
                throw new SyncException(SyncException.Kind.FAILED,
                        "Could not read or save the music player's log", e);
            }
            all = all == null ? took : all.and(took);
            if (!MusicLog.again(took)) {
                break;                              // (again: the computer asks for everything)
            }
        }
        return all;
    }

    private static Result library(final Pairing p, final Device dev, final Store store,
                                  final Db db, final List<String[]> extra) throws SyncException {
        for (int attempt = 1; ; attempt++) {
            try {
                return syncOnce(p, dev, store, db, extra);
            } catch (final ChangedMeanwhile e) {
                // the library changed here while the Mac merged: nothing was saved; merge again
                if (attempt == 3) {
                    throw new SyncException(SyncException.Kind.FAILED,
                            "The library kept changing during the sync; it syncs again later", null);
                }
            }
        }
    }

    /** The phone's library changed between reading it and saving the Mac's answer. */
    private static final class ChangedMeanwhile extends RuntimeException {
        ChangedMeanwhile() {
            super("changed meanwhile");
        }
    }

    private static Result syncOnce(final Pairing p, final Device dev, final Store store, final Db db,
                                   final List<String[]> extra) throws SyncException {
        final Map<Long, String> ids = new LinkedHashMap<>(store.playlistIds());
        final Model.State sent;
        try {
            sent = db.read(sql -> LibraryDb.read(sql, ids));
        } catch (final Exception e) {
            throw new SyncException(SyncException.Kind.FAILED, "Could not read the library", e);
        }
        final boolean reset = store.needsReset();
        final JsonObject req = new JsonObject();
        req.put("reset", reset);
        req.put("applied", reset ? null : store.appliedToken());
        req.put("state", Wire.state(sent));
        final JsonObject reply = call(p, dev, store, extra, "sync", req);

        final Model.State result = Wire.state(reply.getObject("state"));
        final JsonObject newIds = reply.getObject("ids");
        final Set<Long> keep = new HashSet<>();
        for (final Model.Playlist pl : sent.playlists) {
            // ids the Mac gave (new playlists) or changed (matched again after a library was replaced)
            final String given = newIds == null ? null : newIds.getString(String.valueOf(pl.local));
            if (given != null && !given.equals(pl.id)) {
                pl.id = given;
                ids.put(pl.local, pl.id);
            }
            keep.add(pl.local);
        }
        final Set<Long> before = new HashSet<>(ids.keySet());
        final Map<Long, String> idsBefore = new LinkedHashMap<>(store.playlistIds());
        final LibraryDb.Changes changes;
        try {
            changes = db.write(sql -> {
                // in the same transaction: still what was sent? (else this would undo edits)
                if (!LibraryDb.same(LibraryDb.read(sql, new LinkedHashMap<>(idsBefore)), sent)) {
                    throw new ChangedMeanwhile();
                }
                return LibraryDb.apply(sql, sent, result, ids);
            });
        } catch (final ChangedMeanwhile e) {
            throw e;
        } catch (final Exception e) {
            throw new SyncException(SyncException.Kind.FAILED, "Could not save what came from the Mac", e);
        }
        for (final Long k : ids.keySet()) {
            if (!before.contains(k)) {
                keep.add(k);
            }
        }
        ids.keySet().retainAll(keep);
        store.setPlaylistIds(ids);
        store.setAppliedToken(reply.getString("token"));
        if (reset) {
            store.setNeedsReset(false);
        }
        store.setPairing(p); // where the Mac answered

        final JsonObject ack = new JsonObject();
        ack.put("token", reply.getString("token"));
        ack.put("phoneChanges", changes.toString());
        try {
            call(p, dev, store, extra, "ack", ack);
        } catch (final SyncException e) {
            // fine: the next sync names the result this phone saved
        }
        final Result out = new Result();
        out.macName = reply.getString("macName", p.macName);
        out.phone = changes;
        out.mac = reply.getString("macChanges", "");
        out.musicVersion = reply.getInt("music", 0);
        return out;
    }
}
