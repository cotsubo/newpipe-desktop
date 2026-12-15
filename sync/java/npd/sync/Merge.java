package npd.sync;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Three-way merge of the phone's and the Mac's libraries against the last state both agreed on
 * (the base). Comparing with the base tells a deletion on one side from an addition on the other:
 * something both had at the last sync and one side no longer has was deleted there, so it goes on
 * the other side too; something neither had at the last sync is new and is added to the other side.
 * With no base (the first sync with a phone) nothing is deleted: the result is everything from both.
 */
public final class Merge {
    private Merge() {
    }

    /**
     * Gives every playlist an id: the phone's playlists that have none yet are matched by name to a
     * Mac playlist this phone has not synced with before (so the same playlist made on both does not
     * end up twice), or get a new id. Among playlists of the same name, the one with the most videos
     * in common is the match. With no base (a first sync, or after either library was replaced),
     * ids the Mac doesn't know are matched again too. Returns the phone's row number → id for every
     * playlist whose id was given or changed here.
     */
    public static Map<Long, String> assignIds(final Model.State base, final Model.State phone,
                                              final Model.State mac) {
        if (base == null) {
            for (final Model.Playlist p : phone.playlists) {
                if (p.id != null && mac.playlist(p.id) == null) {
                    p.id = null;
                }
            }
        }
        final Set<String> taken = new HashSet<>();
        for (final Model.Playlist p : phone.playlists) {
            if (p.id != null) {
                taken.add(p.id);
            }
        }
        final Map<Long, String> out = new LinkedHashMap<>();
        for (final Model.Playlist p : phone.playlists) {
            if (p.id != null) {
                continue;
            }
            String match = null;
            for (int pass = 0; pass < 2 && match == null; pass++) {
                int best = -1;
                for (final Model.Playlist m : mac.playlists) {
                    if (taken.contains(m.id) || (base != null && base.playlist(m.id) != null)) {
                        continue;
                    }
                    final boolean same = pass == 0 ? Objects.equals(m.name, p.name)
                            : m.name != null && p.name != null && m.name.trim().equalsIgnoreCase(p.name.trim());
                    if (same) {
                        final int common = common(p, m);
                        if (common > best) {
                            best = common;
                            match = m.id;
                        }
                    }
                }
            }
            p.id = match != null ? match : newId();
            taken.add(p.id);
            if (p.local != null) {
                out.put(p.local, p.id);
            }
        }
        return out;
    }

    private static int common(final Model.Playlist a, final Model.Playlist b) {
        final Set<String> keys = new HashSet<>(a.itemKeys());
        int n = 0;
        for (final String k : b.itemKeys()) {
            if (keys.contains(k)) {
                n++;
            }
        }
        return n;
    }

    public static String newId() {
        return Crypto.b64(Crypto.random(12));
    }

    /** The merged library. Every playlist must have an id (see {@link #assignIds}). */
    public static Model.State merge(final Model.State base, final Model.State phone,
                                    final Model.State mac) {
        final Model.State r = new Model.State();

        // subscriptions
        final Map<String, Model.Sub> bs = new HashMap<>();
        if (base != null) {
            for (final Model.Sub x : base.subs) {
                bs.put(x.key(), x);
            }
        }
        final Map<String, Model.Sub> ps = new LinkedHashMap<>();
        for (final Model.Sub x : phone.subs) {
            ps.put(x.key(), x);
        }
        final Map<String, Model.Sub> ms = new LinkedHashMap<>();
        for (final Model.Sub x : mac.subs) {
            ms.put(x.key(), x);
        }
        for (final String k : union(ms.keySet(), ps.keySet())) {
            final Model.Sub p = ps.get(k);
            final Model.Sub m = ms.get(k);
            final Model.Sub b = bs.get(k);
            if (!keep(base != null, b != null, p != null, m != null)) {
                continue;
            }
            final Model.Sub v = copy(m != null ? m : p);
            if (p != null && m != null) {
                v.notifyMode = pick(b == null ? null : b.notifyMode, p.notifyMode, m.notifyMode);
            }
            r.subs.add(v);
        }

        // saved playlists
        final Map<String, Model.Remote> br = new HashMap<>();
        if (base != null) {
            for (final Model.Remote x : base.remotes) {
                br.put(x.key(), x);
            }
        }
        final Map<String, Model.Remote> pr = new LinkedHashMap<>();
        for (final Model.Remote x : phone.remotes) {
            pr.put(x.key(), x);
        }
        final Map<String, Model.Remote> mr = new LinkedHashMap<>();
        for (final Model.Remote x : mac.remotes) {
            mr.put(x.key(), x);
        }
        for (final String k : union(mr.keySet(), pr.keySet())) {
            final Model.Remote p = pr.get(k);
            final Model.Remote m = mr.get(k);
            if (keep(base != null, br.containsKey(k), p != null, m != null)) {
                r.remotes.add(m != null ? m : p);
            }
        }

        // local playlists
        final Map<String, Model.Playlist> pp = new LinkedHashMap<>();
        for (final Model.Playlist x : phone.playlists) {
            pp.put(x.id, x);
        }
        final Map<String, Model.Playlist> mp = new LinkedHashMap<>();
        for (final Model.Playlist x : mac.playlists) {
            mp.put(x.id, x);
        }
        for (final String id : union(mp.keySet(), pp.keySet())) {
            final Model.Playlist p = pp.get(id);
            final Model.Playlist m = mp.get(id);
            final Model.Playlist b = base == null ? null : base.playlist(id);
            if (p != null && m != null) {
                r.playlists.add(mergePlaylist(b, p, m));
            } else {
                final Model.Playlist only = p != null ? p : m;
                // deleted on the other side: gone, unless it was changed here since (then it stays)
                if (b == null || !only.sameContent(b)) {
                    r.playlists.add(copy(only));
                }
            }
        }
        return r;
    }

    /** Whether something on one or both sides stays, given whether the base had it. */
    private static boolean keep(final boolean haveBase, final boolean inBase, final boolean onPhone,
                                final boolean onMac) {
        if (onPhone && onMac) {
            return true;
        }
        // on one side only: new there (keep), or deleted on the other side since the base (drop)
        return !haveBase || !inBase;
    }

    /** The three-way choice for one value: whichever side changed it wins (the phone on a tie). */
    static <T> T pick(final T base, final T phone, final T mac) {
        if (Objects.equals(phone, mac)) {
            return phone;
        }
        if (Objects.equals(phone, base)) {
            return mac;
        }
        return phone;
    }

    static Model.Playlist mergePlaylist(final Model.Playlist b, final Model.Playlist p,
                                       final Model.Playlist m) {
        final Model.Playlist r = new Model.Playlist();
        r.id = m.id;
        r.local = m.local;
        r.name = pick(b == null ? null : b.name, p.name, m.name);
        r.items = mergeItems(b == null ? null : b.items, p.items, m.items);
        String thumb = pick(b == null ? null : b.thumbKey, p.thumbKey, m.thumbKey);
        if (thumb != null && !r.itemKeys().contains(thumb)) {
            thumb = null;
        }
        r.thumbKey = thumb;
        return r;
    }

    /**
     * Three-way merge of two versions of a playlist's videos. Each video appears as often as the
     * side that changed its count says (a video can be in a playlist more than once). The order is
     * that of the side that rearranged the playlist (the Mac's if both or neither did); videos only
     * the other side has go right after the video they follow there (at the end on a first sync,
     * when the two lists have nothing to do with each other yet).
     */
    static List<Model.Stream> mergeItems(final List<Model.Stream> base, final List<Model.Stream> phone,
                                         final List<Model.Stream> mac) {
        final List<String> bk = keys(base);
        final List<String> pk = keys(phone);
        final List<String> mk = keys(mac);
        final Map<String, Integer> target = new HashMap<>();
        for (final String k : union(union(new HashSet<>(pk), new HashSet<>(mk)), new HashSet<>(bk))) {
            final int b = count(bk, k);
            final int p = count(pk, k);
            final int m = count(mk, k);
            final int n = p == m ? p : b == p ? m : b == m ? p : Math.max(p, m);
            if (n > 0) {
                target.put(k, n);
            }
        }
        final boolean phoneLeads = base != null && !pk.equals(bk) && mk.equals(bk);
        final List<Model.Stream> first = phoneLeads ? phone : mac;
        final List<Model.Stream> second = phoneLeads ? mac : phone;

        final List<Model.Stream> out = new ArrayList<>();
        final Map<String, Integer> used = new HashMap<>();
        for (final Model.Stream s : first) {
            final int u = used.getOrDefault(s.key(), 0);
            if (u < target.getOrDefault(s.key(), 0)) {
                out.add(s);
                used.put(s.key(), u + 1);
            }
        }
        int at = -1;
        final Map<String, Integer> seen = new HashMap<>();
        for (final Model.Stream s : second) {
            final String k = s.key();
            final int nth = seen.getOrDefault(k, 0);
            seen.put(k, nth + 1);
            final int u = used.getOrDefault(k, 0);
            if (u < target.getOrDefault(k, 0)) {
                if (base == null) {
                    out.add(s);
                } else {
                    out.add(at + 1, s);
                    at++;
                }
                used.put(k, u + 1);
            } else {
                final int found = nthIndex(out, k, nth);
                if (found >= 0) {
                    at = found;
                }
            }
        }
        return out;
    }

    private static int nthIndex(final List<Model.Stream> list, final String key, final int nth) {
        int c = 0;
        int last = -1;
        for (int i = 0; i < list.size(); i++) {
            if (key.equals(list.get(i).key())) {
                last = i;
                if (c++ == nth) {
                    return i;
                }
            }
        }
        return last;
    }

    private static List<String> keys(final List<Model.Stream> l) {
        final List<String> out = new ArrayList<>();
        if (l != null) {
            for (final Model.Stream s : l) {
                out.add(s.key());
            }
        }
        return out;
    }

    private static int count(final List<String> l, final String k) {
        int n = 0;
        for (final String x : l) {
            if (x.equals(k)) {
                n++;
            }
        }
        return n;
    }

    private static <T> List<T> union(final Set<T> a, final Set<T> b) {
        final List<T> out = new ArrayList<>(a);
        for (final T x : b) {
            if (!a.contains(x)) {
                out.add(x);
            }
        }
        return out;
    }

    private static Set<String> union(final List<String> a, final Set<String> b) {
        final Set<String> out = new HashSet<>(a);
        out.addAll(b);
        return out;
    }

    private static Model.Sub copy(final Model.Sub x) {
        final Model.Sub v = new Model.Sub();
        v.service = x.service;
        v.url = x.url;
        v.name = x.name;
        v.avatar = x.avatar;
        v.subscribers = x.subscribers;
        v.description = x.description;
        v.notifyMode = x.notifyMode;
        return v;
    }

    private static Model.Playlist copy(final Model.Playlist x) {
        final Model.Playlist v = new Model.Playlist();
        v.id = x.id;
        v.local = x.local;
        v.name = x.name;
        v.thumbKey = x.thumbKey;
        v.items = new ArrayList<>(x.items);
        return v;
    }
}
