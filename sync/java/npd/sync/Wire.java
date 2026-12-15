package npd.sync;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/** The JSON form of {@link Model.State}, as sent between the phone and the Mac. */
public final class Wire {
    private Wire() {
    }

    public static JsonObject state(final Model.State s) {
        final JsonArray subs = new JsonArray();
        for (final Model.Sub x : s.subs) {
            final JsonObject o = new JsonObject();
            o.put("s", x.service);
            o.put("u", x.url);
            o.put("n", x.name);
            o.put("a", x.avatar);
            o.put("c", x.subscribers);
            o.put("d", x.description);
            o.put("m", x.notifyMode);
            subs.add(o);
        }
        final JsonArray remotes = new JsonArray();
        for (final Model.Remote x : s.remotes) {
            final JsonObject o = new JsonObject();
            o.put("s", x.service);
            o.put("u", x.url);
            o.put("n", x.name);
            o.put("t", x.thumbnail);
            o.put("up", x.uploader);
            o.put("c", x.count);
            remotes.add(o);
        }
        final JsonArray pls = new JsonArray();
        for (final Model.Playlist p : s.playlists) {
            pls.add(playlist(p));
        }
        final JsonObject o = new JsonObject();
        o.put("subs", subs);
        o.put("remotes", remotes);
        o.put("playlists", pls);
        return o;
    }

    public static JsonObject playlist(final Model.Playlist p) {
        final JsonObject o = new JsonObject();
        o.put("id", p.id);
        o.put("l", p.local);
        o.put("n", p.name);
        o.put("tk", p.thumbKey);
        final JsonArray items = new JsonArray();
        for (final Model.Stream x : p.items) {
            items.add(stream(x));
        }
        o.put("items", items);
        return o;
    }

    public static JsonObject stream(final Model.Stream x) {
        final JsonObject o = new JsonObject();
        o.put("s", x.service);
        o.put("u", x.url);
        o.put("t", x.title);
        o.put("ty", x.type);
        o.put("d", x.duration);
        o.put("up", x.uploader);
        o.put("uu", x.uploaderUrl);
        o.put("th", x.thumbnail);
        o.put("v", x.views);
        o.put("td", x.textualDate);
        o.put("ud", x.uploadDate);
        o.put("ua", x.dateApprox);
        return o;
    }

    public static Model.State state(final JsonObject o) {
        final Model.State s = new Model.State();
        if (o == null) {
            return s;
        }
        for (final JsonObject x : objects(o.getArray("subs"))) {
            final Model.Sub v = new Model.Sub();
            v.service = (int) num(x, "s", 0);
            v.url = x.getString("u");
            v.name = x.getString("n");
            v.avatar = x.getString("a");
            v.subscribers = numOrNull(x, "c");
            v.description = x.getString("d");
            v.notifyMode = (int) num(x, "m", 0);
            if (v.url != null) {
                s.subs.add(v);
            }
        }
        for (final JsonObject x : objects(o.getArray("remotes"))) {
            final Model.Remote v = new Model.Remote();
            v.service = (int) num(x, "s", 0);
            v.url = x.getString("u");
            v.name = x.getString("n");
            v.thumbnail = x.getString("t");
            v.uploader = x.getString("up");
            v.count = numOrNull(x, "c");
            if (v.url != null) {
                s.remotes.add(v);
            }
        }
        for (final JsonObject x : objects(o.getArray("playlists"))) {
            s.playlists.add(playlist(x));
        }
        return s;
    }

    public static Model.Playlist playlist(final JsonObject x) {
        final Model.Playlist p = new Model.Playlist();
        p.id = x.getString("id");
        p.local = numOrNull(x, "l");
        p.name = x.getString("n");
        p.thumbKey = x.getString("tk");
        for (final JsonObject i : objects(x.getArray("items"))) {
            final Model.Stream s = stream(i);
            if (s.url != null) {
                p.items.add(s);
            }
        }
        return p;
    }

    public static Model.Stream stream(final JsonObject x) {
        final Model.Stream s = new Model.Stream();
        s.service = (int) num(x, "s", 0);
        s.url = x.getString("u");
        s.title = x.getString("t");
        s.type = x.getString("ty");
        s.duration = num(x, "d", 0);
        s.uploader = x.getString("up");
        s.uploaderUrl = x.getString("uu");
        s.thumbnail = x.getString("th");
        s.views = numOrNull(x, "v");
        s.textualDate = x.getString("td");
        s.uploadDate = numOrNull(x, "ud");
        final Object a = x.get("ua");
        s.dateApprox = a instanceof Boolean ? (Boolean) a : null;
        return s;
    }

    static List<JsonObject> objects(final JsonArray a) {
        final List<JsonObject> out = new ArrayList<>();
        if (a != null) {
            for (final Object o : a) {
                if (o instanceof JsonObject) {
                    out.add((JsonObject) o);
                }
            }
        }
        return out;
    }

    public static long num(final JsonObject o, final String k, final long dflt) {
        final Object v = o.get(k);
        return v instanceof Number ? ((Number) v).longValue() : dflt;
    }

    public static Long numOrNull(final JsonObject o, final String k) {
        final Object v = o.get(k);
        return v instanceof Number ? ((Number) v).longValue() : null;
    }
}
