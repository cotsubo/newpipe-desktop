package org.schabi.newpipe.torrents;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Find torrents' sources, its "picking the best match" settings and what was saved, kept on the
 * phone (Torrent Finder's config.py). Settings are what {@link TorrentRulesActivity} edits.
 */
public final class TorrentStore {
    static final String PREFS = "torrent_finder";
    private static final String K_SOURCES = "sources";
    private static final String K_HISTORY = "history";
    static final String K_MIN_MATCH = "tf_min_match";
    static final String K_MIN_SEEDERS = "tf_min_seeders";
    static final String K_MAX_SIZE = "tf_max_size_gb";
    static final String K_PREFER = "tf_prefer_words";
    static final String K_EXCLUDE = "tf_exclude_words";
    static final String K_SKIP = "tf_skip_downloaded";
    static final String K_DELAY = "tf_request_delay";
    static final String K_FOLLOW = "tf_max_follow";
    private static final int HISTORY_MAX = 2000;

    private TorrentStore() {
    }

    /** Also read and written by backup/Backup (Export and Import database). */
    public static SharedPreferences prefs(final Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Sources
    //////////////////////////////////////////////////////////////////////////*/

    /** The Internet Archive, on: the one source there is before you add yours. */
    static Sources.Source internetArchive() {
        final Sources.Source s = new Sources.Source();
        s.id = "archive";
        s.name = "Internet Archive";
        s.type = "archive";
        return s;
    }

    public static synchronized List<Sources.Source> sources(final Context context) {
        final String raw = prefs(context).getString(K_SOURCES, null);
        final List<Sources.Source> out = new ArrayList<>();
        if (raw == null) {
            out.add(internetArchive());
            return out;
        }
        try {
            final JSONArray a = new JSONArray(raw);
            for (int i = 0; i < a.length(); i++) {
                final JSONObject o = a.getJSONObject(i);
                final Sources.Source s = new Sources.Source();
                s.id = o.optString("id", UUID.randomUUID().toString().substring(0, 8));
                s.name = o.optString("name", "");
                s.type = o.optString("type", "web");
                s.enabled = o.optBoolean("enabled", true);
                s.url = o.optString("url", "");
                s.pages = Math.max(1, Math.min(10, o.optInt("pages", 1)));
                s.follow = o.optString("follow", "");
                s.maxFollow = o.has("max_follow") ? o.optInt("max_follow") : null;
                s.mediatype = o.optString("mediatype", "");
                s.trackers = o.optString("trackers", "");
                s.resultPage = o.optString("result_page", "");
                out.add(s);
            }
        } catch (final JSONException e) {
            out.clear();
            out.add(internetArchive());
        }
        return out;
    }

    public static synchronized void saveSources(final Context context,
                                                final List<Sources.Source> sources) {
        final JSONArray a = new JSONArray();
        try {
            for (final Sources.Source s : sources) {
                if (s.id == null || s.id.isEmpty()) {
                    s.id = UUID.randomUUID().toString().substring(0, 8);
                }
                final JSONObject o = new JSONObject().put("id", s.id).put("name", s.name)
                        .put("type", s.type).put("enabled", s.enabled);
                if ("archive".equals(s.type)) {
                    o.put("mediatype", s.mediatype == null ? "" : s.mediatype);
                } else {
                    o.put("url", s.url == null ? "" : s.url).put("pages", s.pages)
                            .put("follow", s.follow == null ? "" : s.follow);
                    if (s.maxFollow != null) {
                        o.put("max_follow", s.maxFollow);
                    }
                    if (s.trackers != null && !s.trackers.isEmpty()) {
                        o.put("trackers", s.trackers);
                    }
                    if (s.resultPage != null && !s.resultPage.isEmpty()) {
                        o.put("result_page", s.resultPage);
                    }
                }
                a.put(o);
            }
        } catch (final JSONException ignored) {
            return;
        }
        prefs(context).edit().putString(K_SOURCES, a.toString()).apply();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Settings
    //////////////////////////////////////////////////////////////////////////*/

    private static double number(final SharedPreferences p, final String key, final double def) {
        try {
            final String v = p.getString(key, null);
            return v == null || v.trim().isEmpty() ? def : Double.parseDouble(v.trim());
        } catch (final NumberFormatException | ClassCastException e) {
            return def;
        }
    }

    public static FinderSettings settings(final Context context) {
        final SharedPreferences p = prefs(context);
        final FinderSettings s = new FinderSettings();
        s.minMatch = number(p, K_MIN_MATCH, 1.0);
        s.minSeeders = (int) Math.max(0, number(p, K_MIN_SEEDERS, 1));
        s.maxSizeGb = Math.max(0, number(p, K_MAX_SIZE, 0));
        s.preferWords = p.getString(K_PREFER, "");
        s.excludeWords = p.getString(K_EXCLUDE, "");
        s.skipDownloaded = p.getBoolean(K_SKIP, true);
        s.requestDelay = Math.max(0, number(p, K_DELAY, 1.0));
        s.maxFollow = (int) Math.max(1, Math.min(30, number(p, K_FOLLOW, 8)));
        return s;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // What was saved
    //////////////////////////////////////////////////////////////////////////*/

    /** Newest last. Each: item (what you looked for), title, infohash, source, page_url, time. */
    public static synchronized List<JSONObject> history(final Context context) {
        final List<JSONObject> out = new ArrayList<>();
        try {
            final JSONArray a = new JSONArray(prefs(context).getString(K_HISTORY, "[]"));
            for (int i = 0; i < a.length(); i++) {
                final JSONObject o = a.optJSONObject(i);
                if (o != null) {
                    out.add(o);
                }
            }
        } catch (final JSONException ignored) {
            // empty, then
        }
        return out;
    }

    public static synchronized void addHistory(final Context context, final String item,
                                               final TorrentResult r, final String kind) {
        final List<JSONObject> h = history(context);
        try {
            h.add(new JSONObject().put("item", item == null ? "" : item).put("title", r.title)
                    .put("infohash", r.infohash == null ? "" : r.infohash)
                    .put("source", r.source).put("page_url", r.pageUrl).put("kind", kind)
                    .put("time", System.currentTimeMillis() / 1000));
        } catch (final JSONException ignored) {
            return;
        }
        final JSONArray a = new JSONArray();
        for (final JSONObject o : h.subList(Math.max(0, h.size() - HISTORY_MAX), h.size())) {
            a.put(o);
        }
        prefs(context).edit().putString(K_HISTORY, a.toString()).apply();
    }

    public static synchronized void clearHistory(final Context context) {
        prefs(context).edit().putString(K_HISTORY, "[]").apply();
    }

    /** What was saved, as a search needs it (read once when a search starts). */
    static Finder.History historyView(final Context context) {
        final Set<String> items = new HashSet<>();
        final Set<String> hashes = new HashSet<>();
        for (final JSONObject o : history(context)) {
            final String item = o.optString("item", "");
            if (!item.isEmpty()) {
                items.add(Matching.norm(item));
            }
            final String ih = o.optString("infohash", "");
            if (!ih.isEmpty()) {
                hashes.add(ih);
            }
        }
        return new Finder.History() {
            @Override
            public boolean itemDoneBefore(final String item) {
                return items.contains(Matching.norm(item));
            }

            @Override
            public Set<String> infohashes() {
                return hashes;
            }
        };
    }
}
