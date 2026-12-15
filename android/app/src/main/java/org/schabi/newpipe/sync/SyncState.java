package org.schabi.newpipe.sync;

import android.content.Context;
import android.util.Log;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonWriter;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import npd.sync.Crypto;
import npd.sync.PhoneClient;

/**
 * Sync's own data on this phone: the pairing with the Mac, which playlist is which, and the last
 * result. It is kept in a private file that neither Android's backup nor NewPipe's "Export
 * database" includes (it holds the pairing key).
 */
final class SyncState implements PhoneClient.Store {
    private static final String FILE = "npd-sync.json";
    private static final String REPLACED = "npd-sync-library-replaced";

    private final File file;

    String deviceId;
    PhoneClient.Pairing pairing;
    long seq;
    final Map<Long, String> ids = new LinkedHashMap<>();
    String applied;
    boolean reset;

    long lastSync;
    long lastAttempt;
    String lastResult;
    String lastError;
    String lastErrorKind;

    long upstreamChecked;
    String upstreamTag;
    String upstreamUrl;
    String upstreamNotified;

    private SyncState(final File file) {
        this.file = file;
    }

    static void markReplaced(final Context context) {
        try {
            if (!new File(context.getNoBackupFilesDir(), REPLACED).createNewFile()) {
                Log.i(NpdSync.TAG, "library replaced again");
            }
        } catch (final IOException e) {
            Log.e(NpdSync.TAG, "could not mark the library as replaced", e);
        }
    }

    /** With {@link NpdSync#LOCK} held: after NewPipe's "Import database", sync afresh. */
    void takeReplacedMark(final Context context) {
        final File mark = new File(context.getNoBackupFilesDir(), REPLACED);
        if (mark.exists()) {
            ids.clear();
            applied = null;
            reset = true;
            save();
            if (!mark.delete()) {
                Log.e(NpdSync.TAG, "could not remove " + mark);
            }
        }
    }

    /** Call with {@link NpdSync#LOCK} held when the result is saved again. */
    static SyncState load(final Context context) {
        final SyncState s = new SyncState(new File(context.getNoBackupFilesDir(), FILE));
        if (s.file.exists()) {
            try (InputStream in = new FileInputStream(s.file)) {
                final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                final byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bytes.write(buf, 0, n);
                }
                s.read(JsonParser.object().from(new String(bytes.toByteArray(), StandardCharsets.UTF_8)));
            } catch (final Exception e) {
                Log.w(NpdSync.TAG, "could not read " + s.file, e);
            }
        }
        if (s.deviceId == null) {
            s.deviceId = Crypto.b64(Crypto.random(12));
            s.save();
        }
        return s;
    }

    private void read(final JsonObject o) {
        deviceId = o.getString("device");
        seq = o.getLong("seq", 0);
        applied = o.getString("applied");
        reset = o.getBoolean("reset", false);
        lastSync = o.getLong("lastSync", 0);
        lastAttempt = o.getLong("lastAttempt", 0);
        lastResult = o.getString("lastResult");
        lastError = o.getString("lastError");
        lastErrorKind = o.getString("lastErrorKind");
        upstreamChecked = o.getLong("upstreamChecked", 0);
        upstreamTag = o.getString("upstreamTag");
        upstreamUrl = o.getString("upstreamUrl");
        upstreamNotified = o.getString("upstreamNotified");
        final JsonObject idMap = o.getObject("ids");
        for (final Map.Entry<String, Object> e : idMap.entrySet()) {
            ids.put(Long.parseLong(e.getKey()), String.valueOf(e.getValue()));
        }
        final JsonObject p = o.getObject("pairing");
        if (p.has("k")) {
            final PhoneClient.Pairing x = new PhoneClient.Pairing();
            x.keyId = p.getString("k");
            x.key = Crypto.unb64(p.getString("s"));
            x.macId = p.getString("m");
            x.macName = p.getString("n", "Mac");
            x.port = p.getInt("p", 0);
            for (final Object h : p.getArray("h")) {
                x.hosts.add(String.valueOf(h));
            }
            x.lastHost = p.getString("lh");
            x.lastPort = p.getInt("lp", 0);
            pairing = x;
        }
    }

    void save() {
        final JsonObject o = new JsonObject();
        o.put("device", deviceId);
        o.put("seq", seq);
        o.put("applied", applied);
        o.put("reset", reset);
        o.put("lastSync", lastSync);
        o.put("lastAttempt", lastAttempt);
        o.put("lastResult", lastResult);
        o.put("lastError", lastError);
        o.put("lastErrorKind", lastErrorKind);
        o.put("upstreamChecked", upstreamChecked);
        o.put("upstreamTag", upstreamTag);
        o.put("upstreamUrl", upstreamUrl);
        o.put("upstreamNotified", upstreamNotified);
        final JsonObject idMap = new JsonObject();
        for (final Map.Entry<Long, String> e : ids.entrySet()) {
            idMap.put(String.valueOf(e.getKey()), e.getValue());
        }
        o.put("ids", idMap);
        if (pairing != null) {
            final JsonObject p = new JsonObject();
            p.put("k", pairing.keyId);
            p.put("s", Crypto.b64(pairing.key));
            p.put("m", pairing.macId);
            p.put("n", pairing.macName);
            p.put("p", pairing.port);
            p.put("h", new JsonArray(pairing.hosts));
            p.put("lh", pairing.lastHost);
            p.put("lp", pairing.lastPort);
            o.put("pairing", p);
        }
        final File tmp = new File(file.getPath() + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            out.write(JsonWriter.string(o).getBytes(StandardCharsets.UTF_8));
        } catch (final IOException e) {
            Log.e(NpdSync.TAG, "could not save " + file, e);
            return;
        }
        if (!tmp.renameTo(file)) {
            Log.e(NpdSync.TAG, "could not replace " + file);
        }
    }

    // ------------------------------------------------------------------ PhoneClient.Store

    @Override
    public PhoneClient.Pairing pairing() {
        return pairing;
    }

    @Override
    public void setPairing(final PhoneClient.Pairing p) {
        pairing = p;
        save();
    }

    @Override
    public long nextSeq() {
        seq++;
        save();
        return seq;
    }

    @Override
    public Map<Long, String> playlistIds() {
        return new LinkedHashMap<>(ids);
    }

    @Override
    public void setPlaylistIds(final Map<Long, String> m) {
        ids.clear();
        ids.putAll(m);
        save();
    }

    @Override
    public String appliedToken() {
        return applied;
    }

    @Override
    public void setAppliedToken(final String token) {
        applied = token;
        save();
    }

    @Override
    public boolean needsReset() {
        return reset;
    }

    @Override
    public void setNeedsReset(final boolean r) {
        reset = r;
        save();
    }
}
