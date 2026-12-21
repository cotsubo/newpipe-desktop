package npd;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonWriter;

import org.schabi.newpipe.torrents.Finder;
import org.schabi.newpipe.torrents.FinderSettings;
import org.schabi.newpipe.torrents.MacTorrents;
import org.schabi.newpipe.torrents.Matching;
import org.schabi.newpipe.torrents.Sources;
import org.schabi.newpipe.torrents.TorrentResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Find torrents on the Mac, as NewPipe Sync has it on the phone (Torrent Finder ported): the
 * search engine is the phone's own (org.schabi.newpipe.torrents, shared as it is); this class
 * keeps this Mac's sources, its "picking the best match" settings and what was saved
 * (torrents.json, the phone's TorrentStore), runs the searches, and saves what you pick to Home
 * Media the way a magnet link is saved ({@link HomeSaves}). The Mac starts with the Internet
 * Archive as its only source, as the phone does; its sources are its own, not the phone's.
 */
final class Torrents {
    private static final int HISTORY_MAX = 2000;
    static final String[][] MEDIATYPES = {
            {"", "Everything"}, {"movies", "Films & video"}, {"audio", "Audio & music"},
            {"etree", "Live concerts"}, {"texts", "Books & texts"}, {"software", "Software"},
            {"image", "Images"}};

    private final Path file;
    private final HomeSaves saves;
    private JsonObject state;
    /** Searches running or done lately, by id (the window asks how they are going). */
    private final Map<String, Finder.Job> jobs = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<String, Finder.Job> e) {
            return size() > 8;
        }
    });

    Torrents(final Path dataDir, final HomeSaves saves) {
        this.file = dataDir.resolve("torrents.json");
        this.saves = saves;
        JsonObject s;
        try {
            s = Files.exists(file) ? JsonParser.object().from(Files.readString(file)) : new JsonObject();
        } catch (final Exception e) {
            s = new JsonObject();
        }
        state = s;
    }

    // ------------------------------------------------------------------ sources

    private static Sources.Source internetArchive() {
        final Sources.Source s = new Sources.Source();
        s.id = "archive";
        s.name = "Internet Archive";
        s.type = "archive";
        return s;
    }

    synchronized List<Sources.Source> sources() {
        final List<Sources.Source> out = new ArrayList<>();
        final JsonArray a = state.getArray("sources", null);
        if (a == null) {
            out.add(internetArchive());
            return out;
        }
        for (final Object o : a) {
            if (o instanceof JsonObject j) {
                out.add(source(j));
            }
        }
        return out;
    }

    private static Sources.Source source(final JsonObject o) {
        final Sources.Source s = new Sources.Source();
        s.id = o.getString("id", UUID.randomUUID().toString().substring(0, 8));
        s.name = o.getString("name", "");
        s.type = "archive".equals(o.getString("type")) ? "archive" : "web";
        s.enabled = o.getBoolean("enabled", true);
        s.url = o.getString("url", "");
        s.pages = Math.max(1, Math.min(10, o.getInt("pages", 1)));
        s.follow = o.getString("follow", "");
        s.maxFollow = o.get("maxFollow") instanceof Number n ? n.intValue() : null;
        s.mediatype = o.getString("mediatype", "");
        s.trackers = o.getString("trackers", "");
        s.resultPage = o.getString("resultPage", "");
        return s;
    }

    private static JsonObject json(final Sources.Source s) {
        final JsonObject o = new JsonObject();
        o.put("id", s.id);
        o.put("name", s.name);
        o.put("type", s.type);
        o.put("enabled", s.enabled);
        o.put("url", s.url);
        o.put("pages", s.pages);
        o.put("follow", s.follow);
        o.put("maxFollow", s.maxFollow);
        o.put("mediatype", s.mediatype);
        o.put("trackers", s.trackers);
        o.put("resultPage", s.resultPage);
        o.put("displayName", s.displayName());
        o.put("kind", s.kind());
        return o;
    }

    private synchronized void saveSources(final List<Sources.Source> list) {
        final JsonArray a = new JsonArray();
        for (final Sources.Source s : list) {
            if (s.id == null || s.id.isEmpty()) {
                s.id = UUID.randomUUID().toString().substring(0, 8);
            }
            final JsonObject o = json(s);
            o.remove("displayName");
            o.remove("kind");
            a.add(o);
        }
        state.put("sources", a);
        write();
    }

    JsonObject sourcesJson() {
        final JsonArray a = new JsonArray();
        for (final Sources.Source s : sources()) {
            a.add(json(s));
        }
        final JsonArray types = new JsonArray();
        for (final String[] t : MEDIATYPES) {
            final JsonObject o = new JsonObject();
            o.put("id", t[0]);
            o.put("label", t[1]);
            types.add(o);
        }
        final JsonObject o = new JsonObject();
        o.put("sources", a);
        o.put("mediatypes", types);
        return o;
    }

    /** Adds a source ({@code index} &lt; 0) or replaces the one at {@code index}. */
    synchronized JsonObject putSource(final int index, final JsonObject j) {
        final Sources.Source s = source(j);
        if ("web".equals(s.type) && (s.url == null || !s.url.matches("(?i)^https?://.+"))) {
            throw new IllegalArgumentException("Type the search address first (it starts with http:// or https://).");
        }
        final List<Sources.Source> list = sources();
        if (index >= 0 && index < list.size()) {
            s.id = list.get(index).id;
            list.set(index, s);
        } else {
            list.add(s);
        }
        saveSources(list);
        return sourcesJson();
    }

    synchronized JsonObject deleteSource(final int index) {
        final List<Sources.Source> list = sources();
        if (index >= 0 && index < list.size()) {
            list.remove(index);
            saveSources(list);
        }
        return sourcesJson();
    }

    synchronized JsonObject moveSource(final int index, final int by) {
        final List<Sources.Source> list = sources();
        final int to = index + by;
        if (index >= 0 && index < list.size() && to >= 0 && to < list.size()) {
            Collections.swap(list, index, to);
            saveSources(list);
        }
        return sourcesJson();
    }

    synchronized JsonObject enableSource(final int index, final boolean on) {
        final List<Sources.Source> list = sources();
        if (index >= 0 && index < list.size()) {
            list.get(index).enabled = on;
            saveSources(list);
        }
        return sourcesJson();
    }

    /** A site's address → its search address, name and a note (OpenSearch, its search box…). Network. */
    static JsonObject detect(final String address) throws Exception {
        if (address == null || address.isBlank()) {
            throw new IllegalArgumentException("Paste the site's address first.");
        }
        final Sources.Detected d;
        try {
            d = Sources.detectSearch(address.trim());
        } catch (final Sources.SourceException e) {
            throw new IllegalArgumentException(e.getMessage());
        }
        final JsonObject o = new JsonObject();
        o.put("url", d.url);
        o.put("name", d.name);
        o.put("note", d.note);
        o.put("trackers", d.trackers);
        o.put("resultPage", d.resultPage);
        return o;
    }

    /** Searches one source (as it would be saved) and says what came back, as the phone's Test does. Network. */
    JsonObject test(final JsonObject j, final String words) {
        final Sources.Source s = source(j);
        final JsonObject out = new JsonObject();
        if ((words == null || words.isBlank()) && s.url != null && s.url.contains("{query}")) {
            out.put("text", "Type some test search words first.");
            return out;
        }
        final FinderSettings settings = settings();
        try {
            MacTorrents.setDelay(settings.requestDelay);
            final List<TorrentResult> found = Sources.search(s, words == null ? "" : words.trim(), settings);
            final Matching.Ranked r = Matching.rank(found, words == null ? "" : words.trim(), settings);
            int good = 0;
            for (final TorrentResult x : r.results) {
                good += x.eligible ? 1 : 0;
            }
            final StringBuilder sb = new StringBuilder(plural(r.results.size(), "result")).append(", ")
                    .append(good).append(" good enough to pick");
            if (r.hidden > 0) {
                sb.append(", ").append(r.hidden).append(" hidden by your filters");
            }
            sb.append('.');
            final JsonArray top = new JsonArray();
            for (int i = 0; i < Math.min(5, r.results.size()); i++) {
                top.add(result(r.results.get(i)));
            }
            if (found.isEmpty()) {
                sb.append(" The page was read but had no magnet or .torrent links. If the site shows its"
                        + " results with JavaScript, add it through Jackett or Prowlarr.");
            }
            out.put("text", sb.toString());
            out.put("results", top);
        } catch (final Sources.SourceException e) {
            out.put("text", e.getMessage());
        } catch (final RuntimeException e) {
            out.put("text", "Unexpected problem: " + e);
        }
        return out;
    }

    // ------------------------------------------------------------------ picking the best match

    synchronized FinderSettings settings() {
        final JsonObject j = state.getObject("settings", new JsonObject());
        final FinderSettings s = new FinderSettings();
        s.minMatch = number(j, "minMatch", 1.0);
        s.minSeeders = (int) Math.max(0, number(j, "minSeeders", 1));
        s.maxSizeGb = Math.max(0, number(j, "maxSizeGb", 0));
        s.preferWords = j.getString("preferWords", "");
        s.excludeWords = j.getString("excludeWords", "");
        s.skipDownloaded = j.getBoolean("skipDownloaded", true);
        s.requestDelay = Math.max(0, number(j, "requestDelay", 1.0));
        s.maxFollow = (int) Math.max(1, Math.min(30, number(j, "maxFollow", 8)));
        return s;
    }

    private static double number(final JsonObject j, final String key, final double dflt) {
        final Object v = j.get(key);
        if (v instanceof Number n) {
            return n.doubleValue();
        }
        try {
            return v == null || String.valueOf(v).isBlank() ? dflt : Double.parseDouble(String.valueOf(v).trim());
        } catch (final NumberFormatException e) {
            return dflt;
        }
    }

    JsonObject settingsJson() {
        final FinderSettings s = settings();
        final JsonObject o = new JsonObject();
        o.put("minMatch", s.minMatch);
        o.put("minSeeders", s.minSeeders);
        o.put("maxSizeGb", s.maxSizeGb);
        o.put("preferWords", s.preferWords);
        o.put("excludeWords", s.excludeWords);
        o.put("skipDownloaded", s.skipDownloaded);
        o.put("requestDelay", s.requestDelay);
        o.put("maxFollow", s.maxFollow);
        return o;
    }

    synchronized JsonObject setSettings(final JsonObject changes) {
        final JsonObject j = state.getObject("settings", new JsonObject());
        for (final String key : new String[]{"minMatch", "minSeeders", "maxSizeGb", "preferWords", "excludeWords",
                "skipDownloaded", "requestDelay", "maxFollow"}) {
            if (changes.containsKey(key)) {
                j.put(key, changes.get(key));
            }
        }
        state.put("settings", j);
        write();
        return settingsJson();
    }

    // ------------------------------------------------------------------ what was saved

    synchronized JsonArray history() {
        final JsonArray a = state.getArray("history", null);
        return a == null ? new JsonArray() : new JsonArray(a);
    }

    private synchronized void addHistory(final String item, final TorrentResult r, final String kind) {
        JsonArray a = state.getArray("history", null);
        if (a == null) {
            a = new JsonArray();
            state.put("history", a);
        }
        final JsonObject o = new JsonObject();
        o.put("item", item == null ? "" : item);
        o.put("title", r.title);
        o.put("infohash", r.infohash == null ? "" : r.infohash);
        o.put("source", r.source);
        o.put("pageUrl", r.pageUrl);
        o.put("kind", kind);
        o.put("time", System.currentTimeMillis() / 1000);
        a.add(o);
        while (a.size() > HISTORY_MAX) {
            a.remove(0);
        }
        write();
    }

    synchronized void clearHistory() {
        state.put("history", new JsonArray());
        write();
    }

    private Finder.History historyView() {
        final Set<String> items = new HashSet<>();
        final Set<String> hashes = new HashSet<>();
        for (final Object o : history()) {
            if (o instanceof JsonObject h) {
                if (!h.getString("item", "").isEmpty()) {
                    items.add(MacTorrents.norm(h.getString("item")));
                }
                if (!h.getString("infohash", "").isEmpty()) {
                    hashes.add(h.getString("infohash"));
                }
            }
        }
        return new Finder.History() {
            @Override
            public boolean itemDoneBefore(final String item) {
                return items.contains(MacTorrents.norm(item));
            }

            @Override
            public Set<String> infohashes() {
                return hashes;
            }
        };
    }

    // ------------------------------------------------------------------ searching

    /**
     * Starts searching one item or a list (one per line). {@code autoKind}: save the best match of
     * each by itself, as that kind ("Save the best match by itself"); null: you pick.
     */
    JsonObject start(final String text, final String autoKind) {
        final List<String> items = Finder.items(text);
        if (items.isEmpty()) {
            throw new IllegalArgumentException("Type what to look for first.");
        }
        if (autoKind != null && !saves.homeSignedIn()) {
            throw new IllegalArgumentException("Sign in to Home Media first (Settings → Home Media).");
        }
        final String id = HexFormat.of().formatHex(new SecureRandom().generateSeed(6));
        final Finder.Job job = Finder.start(items, autoKind != null, sources(), settings(), historyView(),
                (r, item) -> save(r, autoKind, item), new Finder.Listener() {
                    @Override
                    public void changed(final Finder.Job j, final Finder.Item it) {
                        // the window asks
                    }

                    @Override
                    public void finished(final Finder.Job j) {
                        // the window asks
                    }
                });
        jobs.put(id, job);
        return job(id);
    }

    JsonObject job(final String id) {
        final Finder.Job job = jobs.get(id);
        if (job == null) {
            throw new IllegalArgumentException("That search is over. Search again.");
        }
        final JsonArray items = new JsonArray();
        for (final Finder.Item it : job.items) {
            final JsonObject o = new JsonObject();
            o.put("query", it.query);
            o.put("state", it.state);
            o.put("hidden", it.hidden);
            o.put("outcome", it.outcome);
            o.put("outcomeMessage", it.outcomeMessage);
            o.put("eligible", it.eligibleCount());
            final JsonArray results = new JsonArray();
            for (final TorrentResult r : it.results) {
                results.add(result(r));
            }
            o.put("results", results);
            final JsonArray errors = new JsonArray();
            for (final Finder.SourceError e : it.errors) {
                final JsonObject x = new JsonObject();
                x.put("source", e.source);
                x.put("error", e.error);
                errors.add(x);
            }
            o.put("errors", errors);
            items.add(o);
        }
        final JsonObject o = new JsonObject();
        o.put("id", id);
        o.put("state", job.state);
        o.put("notice", job.notice);
        o.put("auto", job.auto);
        o.put("done", job.done());
        o.put("total", job.items.size());
        o.put("items", items);
        return o;
    }

    void cancel(final String id) {
        final Finder.Job job = jobs.get(id);
        if (job != null) {
            job.cancel();
        }
    }

    private static JsonObject result(final TorrentResult r) {
        final JsonObject o = new JsonObject();
        o.put("title", r.title);
        o.put("size", r.size);
        o.put("sizeText", r.size == null ? null : MacTorrents.humanSize(r.size));
        o.put("seeders", r.seeders);
        o.put("leechers", r.leechers);
        o.put("source", r.source);
        o.put("pageUrl", r.pageUrl);
        o.put("link", r.link());
        o.put("hasLink", r.hasLink());
        o.put("webseed", r.webseed);
        o.put("date", r.date);
        o.put("match", r.match);
        o.put("eligible", r.eligible);
        o.put("seen", r.seen);
        o.put("picked", r.picked);
        return o;
    }

    /** You picked results (job, item index, result index), saved as {@code kind}. Network. */
    JsonObject pick(final String jobId, final JsonArray picks, final String kind) {
        final Finder.Job job = jobs.get(jobId);
        if (job == null) {
            throw new IllegalArgumentException("That search is over. Search again.");
        }
        int ok = 0;
        final List<String> problems = new ArrayList<>();
        for (final Object o : picks) {
            final JsonObject p = (JsonObject) o;
            final int i = p.getInt("item", -1);
            final int k = p.getInt("result", -1);
            if (i < 0 || i >= job.items.size() || k < 0 || k >= job.items.get(i).results.size()) {
                problems.add("That result isn't there any more.");
                continue;
            }
            final Finder.Item it = job.items.get(i);
            final TorrentResult r = it.results.get(k);
            try {
                save(r, kind, it.query);
                ok++;
            } catch (final Exception e) {
                problems.add("Couldn't save " + r.title + ": " + e.getMessage());
            }
        }
        final JsonObject out = new JsonObject();
        out.put("saved", ok);
        out.put("problems", new JsonArray(problems));
        out.put("job", job(jobId));
        return out;
    }

    /** Saves one result to Home Media (as a torrent link is saved) and notes it. Network. */
    private String save(final TorrentResult r, final String kind, final String item) throws Exception {
        final String link = MacTorrents.linkFor(r, HomeSaves.isTorrent(r.torrentUrl));
        saves.save(link, kind, r.title, false);
        if (r.infohash == null) {
            r.infohash = Matching.infohashFromMagnet(link);
        }
        addHistory(item, r, kind);
        r.picked = true;
        r.seen = true;
        return "Saving to Home Media: " + r.title;
    }

    static String plural(final int n, final String word) {
        if (n == 1) {
            return n + " " + word;
        }
        final boolean es = word.endsWith("ch") || word.endsWith("sh") || word.endsWith("s") || word.endsWith("x");
        return n + " " + word + (es ? "es" : "s");
    }

    // ------------------------------------------------------------------ storage

    private synchronized void write() {
        try {
            final Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, JsonWriter.string(state));
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (final IOException e) {
            System.err.println("torrents.json not saved: " + e);
        }
    }
}
