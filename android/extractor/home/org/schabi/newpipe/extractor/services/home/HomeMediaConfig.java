package org.schabi.newpipe.extractor.services.home;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonParserException;
import com.grack.nanojson.JsonWriter;

import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.exceptions.ParsingException;
import org.schabi.newpipe.extractor.utils.Utils;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.annotation.Nonnull;

/**
 * Where the family's home media server (Jellyfin) is and who is signed in to it. NewPipe Sync
 * sets this from Settings → Home media; the Home Media extractors only read it.
 *
 * <p>Links that NewPipe stores (history, playlists) always use {@link #linkBase()}, so they keep
 * working when the phone reaches the server another way. Requests go to the first of
 * {@link #configure addresses} that answers (for example Tailscale first, then the home Wi-Fi
 * address).</p>
 */
public final class HomeMediaConfig {
    public static final String KIOSK_MOVIES = "Movies";
    public static final String KIOSK_CONTINUE = "Continue watching";
    public static final String KIOSK_SAVED = "Saved videos";
    /** The Jellyfin library that videos saved from YouTube go to (~/HomeMedia/youtube_inbox.py). */
    public static final String SAVED_LIBRARY = "Saved Videos";
    public static final String KIOSK_COURSES = "Courses";
    public static final String KIOSK_SHOWS = "Shows";
    public static final String KIOSK_MUSIC = "Music";
    /** Your Jellyfin playlists, such as whole YouTube playlists saved to Home Media. */
    public static final String KIOSK_PLAYLISTS = "Playlists";
    public static final String KIOSK_RECENT = "Recently added";
    public static final List<String> ALL_KIOSKS = List.of(KIOSK_MOVIES, KIOSK_CONTINUE,
            KIOSK_SAVED, KIOSK_COURSES, KIOSK_SHOWS, KIOSK_MUSIC, KIOSK_PLAYLISTS, KIOSK_RECENT);
    /** Movies' "Recently added" (a list of its own, not an item on the server). */
    public static final String RECENT_MOVIES_ID = "00000000000000000000000000000001";

    /*//////////////////////////////////////////////////////////////////////////
    // How Movies is shown: one category (all, Kids & family, a genre) in one order
    //////////////////////////////////////////////////////////////////////////*/

    private static volatile String moviesCategory = MovieShelf.ALL;
    private static volatile String moviesSort = MovieShelf.SORT_AZ;

    /** The app sets what you chose (kept on the phone); Movies reads it when it loads. */
    public static void setMoviesView(final String category, final String sort) {
        moviesCategory = category == null ? MovieShelf.ALL : category;
        moviesSort = sort == null || sort.isEmpty() ? MovieShelf.SORT_AZ : sort;
    }

    public static String moviesCategory() {
        return moviesCategory;
    }

    public static String moviesSort() {
        return moviesSort;
    }

    /** "All movies", "Kids & family", "Action"… */
    public static String movieCategoryLabel(final String category) {
        return category == null || category.isEmpty() ? "All movies" : category;
    }

    /** The categories the last look at Movies found: {category, count}, All first. */
    public static List<String[]> movieCategories() {
        return HomeMovies.categories();
    }

    /** The orders Movies can be in: {id, label}. */
    public static String[][] movieSorts() {
        return MovieShelf.SORTS.clone();
    }

    public static String movieSortLabel(final String sort) {
        return MovieShelf.sortLabel(sort);
    }

    static final String CLIENT = "NewPipe Sync";
    private static final long ADDRESS_CACHE_MS = 120_000;
    private static final int PROBE_TIMEOUT_MS = 2500;

    private static volatile String linkBase = "";
    private static volatile List<String> addresses = List.of();
    private static volatile String token = "";
    private static volatile String userId = "";
    private static volatile String deviceId = "newpipe-sync";
    private static volatile String deviceName = "Android";
    private static volatile String clientVersion = "1";
    private static volatile List<String> kiosks = ALL_KIOSKS;
    private static volatile String serverId = "";
    private static volatile String chosen;
    private static volatile long chosenAt;
    private static final Map<String, String> PARENT_NAMES =
            Collections.synchronizedMap(new HashMap<>());

    private HomeMediaConfig() {
    }

    /**
     * @param newLinkBase  the address links are stored with (normally the first address)
     * @param newAddresses the server's addresses, tried in this order
     * @param newToken     the access token from signing in ("" when signed out)
     * @param newUserId    the signed-in user's id ("" when signed out)
     */
    public static synchronized void configure(final String newLinkBase,
                                              final List<String> newAddresses,
                                              final String newToken,
                                              final String newUserId,
                                              final String newDeviceId,
                                              final String newDeviceName,
                                              final String newClientVersion) {
        final List<String> list = new ArrayList<>();
        for (final String a : newAddresses) {
            if (!Utils.isBlank(a)) {
                list.add(stripSlash(a.trim()));
            }
        }
        addresses = List.copyOf(list);
        linkBase = Utils.isBlank(newLinkBase) ? (list.isEmpty() ? "" : list.get(0))
                : stripSlash(newLinkBase.trim());
        token = newToken == null ? "" : newToken;
        userId = newUserId == null ? "" : newUserId;
        deviceId = Utils.isBlank(newDeviceId) ? "newpipe-sync" : newDeviceId;
        deviceName = Utils.isBlank(newDeviceName) ? "Android" : newDeviceName;
        clientVersion = Utils.isBlank(newClientVersion) ? "1" : newClientVersion;
        chosen = null;
        PARENT_NAMES.clear();
    }

    /** The server's own id (from its /System/Info/Public): discovery on the Wi-Fi accepts only it. */
    public static void setServerId(final String id) {
        serverId = id == null ? "" : id;
    }

    public static boolean isSignedIn() {
        return !token.isEmpty() && !userId.isEmpty() && !addresses.isEmpty();
    }

    @Nonnull
    public static String linkBase() {
        return linkBase.isEmpty() ? "https://home-media.invalid" : linkBase;
    }

    public static String token() {
        return token;
    }

    static String userId() {
        return userId;
    }

    static String deviceId() {
        return deviceId;
    }

    /** The categories shown for Home Media (those that have something in them). */
    public static List<String> getKiosks() {
        return kiosks;
    }

    public static void setKiosks(final List<String> available) {
        final List<String> list = new ArrayList<>();
        for (final String k : ALL_KIOSKS) {
            if (available.contains(k)) {
                list.add(k);
            }
        }
        kiosks = list.isEmpty() ? ALL_KIOSKS : List.copyOf(list);
    }

    /** Asks the server which categories have something in them (network; not on the UI thread). */
    public static List<String> fetchAvailableKiosks() throws IOException, ExtractionException {
        final List<String> found = new ArrayList<>();
        if (count("IncludeItemTypes=Movie") > 0) {
            found.add(KIOSK_MOVIES);
        }
        if (!HomeKioskExtractor.courseFolders().isEmpty()) {
            found.add(KIOSK_COURSES);
        }
        if (count("IncludeItemTypes=Series") > 0) {
            found.add(KIOSK_SHOWS);
        }
        if (count("IncludeItemTypes=MusicAlbum") > 0) {
            found.add(KIOSK_MUSIC);
        }
        if (count("IncludeItemTypes=Playlist") > 0) {
            found.add(KIOSK_PLAYLISTS);
        }
        if (!found.isEmpty()) {
            found.add(1, KIOSK_CONTINUE);     // where you stopped, on any device
            if (HomeKioskExtractor.savedLibraryId() != null) {
                found.add(2, KIOSK_SAVED);    // saved from YouTube, even before the first one
            }
            found.add(KIOSK_RECENT);
        }
        return found;
    }

    private static long count(final String filter) throws IOException, ExtractionException {
        return getJson("/Items?userId=" + userId + "&Recursive=true&Limit=0&" + filter)
                .getLong("TotalRecordCount", 0);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Links
    //////////////////////////////////////////////////////////////////////////*/

    static String itemUrl(final String id) {
        return linkBase() + "/web/#/details?id=" + id;
    }

    static String listUrl(final String id) {
        return linkBase() + "/web/#/list?parentId=" + id;
    }

    static String kioskUrl(final String kioskId) {
        return linkBase() + "/web/#/home?category=" + Utils.encodeUrlUtf8(kioskId);
    }

    static String searchUrl(final String query) {
        return linkBase() + "/web/#/search?query=" + Utils.encodeUrlUtf8(query);
    }

    /** Whether a link points at this server (by any of its addresses). */
    static boolean isOurs(final String url) {
        final String host = host(url);
        if (host == null) {
            return false;
        }
        if (host.equals(host(linkBase()))) {
            return true;
        }
        for (final String a : addresses) {
            if (host.equals(host(a))) {
                return true;
            }
        }
        return false;
    }

    /** The value of {@code key} in the part of a link after "#" (or "?"), or null. */
    static String fragmentParam(final String url, final String key) {
        final int q = url.lastIndexOf('?');
        if (q < 0) {
            return null;
        }
        for (final String pair : url.substring(q + 1).split("&")) {
            final int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equals(key)) {
                return Utils.decodeUrlUtf8(pair.substring(eq + 1));
            }
        }
        return null;
    }

    private static String host(final String url) {
        try {
            return new URL(url).getHost().toLowerCase(Locale.ROOT);
        } catch (final Exception e) {
            return null;
        }
    }

    private static String stripSlash(final String s) {
        String r = s;
        while (r.endsWith("/")) {
            r = r.substring(0, r.length() - 1);
        }
        return r;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Talking to the server
    //////////////////////////////////////////////////////////////////////////*/

    /** The first address that answers right now (remembered for two minutes). */
    public static String address() throws ExtractionException {
        final String c = chosen;
        if (c != null && System.currentTimeMillis() - chosenAt < ADDRESS_CACHE_MS) {
            return c;
        }
        for (final String a : addresses) {
            if (reachable(a)) {
                chosen = a;
                chosenAt = System.currentTimeMillis();
                return a;
            }
        }
        // At home without Tailscale: ask the Wi-Fi where the server is now (its address changes)
        final String found = discover(serverId);
        if (found != null && reachable(found)) {
            chosen = found;
            chosenAt = System.currentTimeMillis();
            return found;
        }
        chosen = null;
        throw new HomeMediaException("Can't reach your home media server. Turn on "
                + "Tailscale, or join your home Wi-Fi, then try again.");
    }

    static void forgetAddress() {
        chosen = null;
    }

    /**
     * Jellyfin's own discovery on the local network (UDP 7359, the TV uses it too): returns the
     * address of the server with id {@code wantedId} (any server when it's empty), or null.
     * Neighbours on a shared Wi-Fi may run a Jellyfin too, hence the id check.
     */
    public static String discover(final String wantedId) {
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            socket.setSoTimeout(700);
            final byte[] ask = "Who is JellyfinServer?".getBytes(StandardCharsets.UTF_8);
            socket.send(new DatagramPacket(ask, ask.length,
                    InetAddress.getByName("255.255.255.255"), 7359));
            final long until = System.currentTimeMillis() + 2000;
            final byte[] buf = new byte[4096];
            while (System.currentTimeMillis() < until) {
                final DatagramPacket reply = new DatagramPacket(buf, buf.length);
                try {
                    socket.receive(reply);
                } catch (final SocketTimeoutException e) {
                    continue;
                }
                try {
                    final JsonObject o = JsonParser.object().from(new String(reply.getData(), 0,
                            reply.getLength(), StandardCharsets.UTF_8));
                    final String address = o.getString("Address", "");
                    if (!address.isEmpty()
                            && (wantedId.isEmpty() || wantedId.equalsIgnoreCase(o.getString("Id")))) {
                        return stripSlash(address);
                    }
                } catch (final JsonParserException ignored) {
                    // not a Jellyfin answer
                }
            }
        } catch (final IOException | RuntimeException e) {
            return null;
        }
        return null;
    }

    /** The server's id, from its public info (network). */
    public static String serverIdOf(final String base) {
        try {
            final Response r = NewPipe.getDownloader().get(stripSlash(base) + "/System/Info/Public",
                    headers(""));
            return r.responseCode() == 200 ? parse(r.responseBody()).getString("Id", "") : "";
        } catch (final IOException | ExtractionException | RuntimeException e) {
            return "";
        }
    }

    public static boolean reachable(final String base) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(stripSlash(base) + "/System/Info/Public")
                    .openConnection();
            c.setConnectTimeout(PROBE_TIMEOUT_MS);
            c.setReadTimeout(PROBE_TIMEOUT_MS);
            return c.getResponseCode() == 200;
        } catch (final IOException | RuntimeException e) {
            return false;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    private static String authorization(final String withToken) {
        return "MediaBrowser Client=\"" + CLIENT + "\", Device=\"" + quoteSafe(deviceName)
                + "\", DeviceId=\"" + quoteSafe(deviceId) + "\", Version=\""
                + quoteSafe(clientVersion) + "\""
                + (withToken.isEmpty() ? "" : ", Token=\"" + withToken + "\"");
    }

    private static String quoteSafe(final String s) {
        return s.replace("\"", "'").replace(",", " ");
    }

    private static Map<String, List<String>> headers(final String withToken) {
        return Map.of("Authorization", List.of(authorization(withToken)),
                "Accept", List.of("application/json"));
    }

    static JsonObject getJson(final String pathAndQuery) throws IOException, ExtractionException {
        return parse(get(ungrouped(pathAndQuery)));
    }

    /**
     * A list of items is asked for as it is, a series' movies one by one: with the server's
     * "Group movies into collections" on (for Jellyfin's own apps), a list that doesn't say so
     * comes back with collections in place of their movies, and Movies does its own grouping
     * (HomeMovies), as do the other lists (courses, Saved videos, search).
     */
    static String ungrouped(final String pathAndQuery) {
        if (pathAndQuery == null || !pathAndQuery.startsWith("/Items?")
                || pathAndQuery.contains("CollapseBoxSetItems=")) {
            return pathAndQuery;
        }
        return pathAndQuery + "&CollapseBoxSetItems=false";
    }

    static String get(final String pathAndQuery) throws IOException, ExtractionException {
        if (!isSignedIn()) {
            throw new HomeMediaException(
                    "Sign in to your home media server first: Settings → Home media");
        }
        IOException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            final String base = address();
            try {
                final Response r = NewPipe.getDownloader().get(base + pathAndQuery,
                        headers(token));
                if (r.responseCode() == 401) {
                    throw new HomeMediaException("Your home media sign-in has "
                            + "ended. Sign in again: Settings → Home media");
                }
                if (r.responseCode() == 404) {
                    throw new HomeMediaException(
                            "This is no longer on your home media server");
                }
                if (r.responseCode() >= 400) {
                    throw new ExtractionException("Home media server answered "
                            + r.responseCode());
                }
                return r.responseBody();
            } catch (final IOException e) {
                last = e;           // the network changed: look for the server again
                forgetAddress();
            }
        }
        throw last;
    }

    /** POSTs {@code json} ("" for none) and returns what the server answered ("" for nothing). */
    static String post(final String pathAndQuery, final String json)
            throws IOException, ExtractionException {
        return send("POST", pathAndQuery, json == null ? "" : json);
    }

    static String delete(final String pathAndQuery) throws IOException, ExtractionException {
        return send("DELETE", pathAndQuery, null);
    }

    /**
     * A change on the server (not sent twice: a change that got there but whose answer was lost
     * must not be made again).
     */
    private static String send(final String method, final String pathAndQuery, final String json)
            throws IOException, ExtractionException {
        if (!isSignedIn()) {
            throw new HomeMediaException(
                    "Sign in to your home media server first: Settings → Home media");
        }
        final Map<String, List<String>> headers = new HashMap<>(headers(token));
        if (json != null) {
            headers.put("Content-Type", List.of("application/json"));
        }
        final Response r;
        try {
            r = NewPipe.getDownloader().execute(new Request.Builder().httpMethod(method)
                    .url(address() + pathAndQuery).headers(headers)
                    .dataToSend(json == null ? null : json.getBytes(StandardCharsets.UTF_8))
                    .automaticLocalizationHeader(false).build());
        } catch (final IOException e) {
            forgetAddress();                 // the network changed: look for the server again
            throw e;
        }
        if (r.responseCode() == 401) {
            throw new HomeMediaException("Your home media sign-in has ended. Sign in again: "
                    + "Settings → Home media");
        }
        if (r.responseCode() == 403) {
            throw new HomeMediaException("Your account on the home media server isn't allowed "
                    + "to change that");
        }
        if (r.responseCode() == 404) {
            throw new HomeMediaException("This is no longer on your home media server");
        }
        if (r.responseCode() >= 400) {
            throw new ExtractionException("Home media server answered " + r.responseCode());
        }
        return r.responseBody() == null ? "" : r.responseBody();
    }

    static JsonObject parse(final String body) throws ParsingException {
        try {
            return JsonParser.object().from(body);
        } catch (final JsonParserException e) {
            throw new ParsingException("Home media server sent something unreadable", e);
        }
    }

    /**
     * Tells the server about playback (start, progress, stop), so "Continue watching" and the
     * other apps (the TV) know where you stopped. Network: not on the UI thread.
     */
    public static void report(final String path, final String json)
            throws IOException, ExtractionException {
        if (!isSignedIn()) {
            return;
        }
        NewPipe.getDownloader().postWithContentTypeJson(address() + path, headers(token),
                json.getBytes(StandardCharsets.UTF_8));
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Save to Home Media: requests for the laptop (~/HomeMedia/youtube_inbox.py), kept in the
    // person's Jellyfin preferences, so they get there wherever the phone reaches the server
    //////////////////////////////////////////////////////////////////////////*/

    private static final String INBOX = "/DisplayPreferences/npsync-inbox";
    private static final String INBOX_STATUS = "/DisplayPreferences/npsync-inbox-status";

    /** Ask the laptop to save a YouTube video, as a video or a song ("video" / "song"). */
    public static void requestSave(final String id, final String url, final String kind,
                                   final String title, final long atSeconds)
            throws IOException, ExtractionException {
        requestSave(id, url, kind, title, atSeconds, false);
    }

    /**
     * Ask the laptop to save something. {@code playlist}: {@code url} is a whole YouTube playlist
     * (https://www.youtube.com/playlist?list=…, {@code title} its name): every video in it, in
     * its order, into a folder of its own, and a Jellyfin playlist of the same name and order.
     */
    public static void requestSave(final String id, final String url, final String kind,
                                   final String title, final long atSeconds,
                                   final boolean playlist)
            throws IOException, ExtractionException {
        final JsonObject req = new JsonObject();
        req.put("id", id);
        req.put("url", url);
        req.put("kind", kind);
        req.put("title", title);
        req.put("at", atSeconds);
        if (playlist) {
            req.put("playlist", true);
        }
        addRequest(req);
    }

    private static void addRequest(final JsonObject req) throws IOException, ExtractionException {
        final String id = req.getString("id");
        final String path = INBOX + "?userId=" + userId + "&client=newpipe-sync";
        final JsonObject prefs = getJson(path);
        JsonObject custom = prefs.getObject("CustomPrefs");
        if (custom == null) {
            custom = new JsonObject();
            prefs.put("CustomPrefs", custom);
        }
        JsonArray list;
        try {
            list = JsonParser.array().from(custom.getString("requests", "[]"));
        } catch (final JsonParserException e) {
            list = new JsonArray();
        }
        for (final Object o : list) {
            if (id.equals(((JsonObject) o).getString("id"))) {
                return;                      // already there (sent before, answer lost)
            }
        }
        list.add(req);
        while (list.size() > 50) {
            list.remove(0);
        }
        custom.put("requests", JsonWriter.string(list));
        final Response r = NewPipe.getDownloader().postWithContentTypeJson(address() + path,
                headers(token), JsonWriter.string(prefs).getBytes(StandardCharsets.UTF_8));
        if (r.responseCode() >= 400) {
            throw new ExtractionException("The server answered " + r.responseCode());
        }
    }

    /**
     * Ask the laptop to stop a request ({@code "stop"}: it stops downloading and deletes what it
     * got so far) or to delete what one saved ({@code "delete"}). Kept beside the requests, under
     * "commands" (the laptop reads the last 50); it answers on the target's status entry
     * ("command": {id, ok, message}). Network.
     */
    public static void sendCommand(final String id, final String action, final String target,
                                   final long atSeconds) throws IOException, ExtractionException {
        final JsonObject cmd = new JsonObject();
        cmd.put("id", id);
        cmd.put("action", action);
        cmd.put("target", target);
        cmd.put("at", atSeconds);
        sendCommand(cmd);
    }

    /**
     * Ask the laptop to move something that is already in the library into another part of it:
     * {@code to} "movie" (Movies), "show" (Shows) or "video" (Saved videos). Either one video,
     * {@code itemId} (its id on the server; answered in "moves", see {@link #moveAnswers}), or
     * everything an earlier save put there, {@code requestId} (a torrent of many films saved as
     * Video; answered on that save's status entry, as a stop is). {@code title} and
     * {@code year}: what to file one video as ("" and 0: the laptop works it out); for a show,
     * {@code title} is the show's name, with {@code season} and {@code episode} (0: not given).
     * Network.
     */
    public static void sendMove(final String id, final String itemId, final String requestId,
                                final String to, final String title, final int year,
                                final int season, final int episode, final long atSeconds)
            throws IOException, ExtractionException {
        final JsonObject cmd = new JsonObject();
        cmd.put("id", id);
        cmd.put("action", "move");
        if (!Utils.isNullOrEmpty(itemId)) {
            cmd.put("item", itemId);
        } else {
            cmd.put("target", requestId);
        }
        cmd.put("to", to);
        if (!Utils.isBlank(title)) {
            cmd.put("title", title.trim());
        }
        if (year > 0) {
            cmd.put("year", year);
        }
        if (season > 0) {
            cmd.put("season", season);
        }
        if (episode > 0) {
            cmd.put("episode", episode);
        }
        cmd.put("at", atSeconds);
        sendCommand(cmd);
    }

    private static void sendCommand(final JsonObject cmd) throws IOException, ExtractionException {
        // written, then read back: twice at most, so a write lost on the way isn't taken as sent
        for (int attempt = 0; attempt < 2; attempt++) {
            writeCommand(cmd);
            if (hasCommand(cmd.getString("id"))) {
                return;
            }
        }
        throw new ExtractionException("The server didn't keep the request; it is tried again");
    }

    /**
     * What the laptop answered to the moves of single videos: {command id: {item, ok, message,
     * to, new_item, at}} (it keeps its newest 50 for a day). Network.
     */
    public static JsonObject moveAnswers() throws IOException, ExtractionException {
        return moves(getJson(INBOX_STATUS + "?userId=" + userId + "&client=newpipe-sync")
                .getObject("CustomPrefs"));
    }

    /**
     * {@link #saveStatus} and {@link #moveAnswers} read together (one request): {how the saves
     * are doing, the answers to the moves}. Network.
     */
    public static JsonObject[] saveStatusAndMoves() throws IOException, ExtractionException {
        final JsonObject custom = getJson(INBOX_STATUS + "?userId=" + userId
                + "&client=newpipe-sync").getObject("CustomPrefs");
        return new JsonObject[]{status(custom), moves(custom)};
    }

    private static JsonObject moves(final JsonObject custom) {
        final JsonObject out = new JsonObject();
        if (custom == null) {
            return out;
        }
        try {
            for (final Object o : JsonParser.array().from(custom.getString("moves", "[]"))) {
                if (o instanceof JsonObject && !((JsonObject) o).getString("id", "").isEmpty()) {
                    out.put(((JsonObject) o).getString("id"), o);
                }
            }
        } catch (final JsonParserException e) {
            return out;
        }
        return out;
    }

    private static boolean hasCommand(final String id) throws IOException, ExtractionException {
        final JsonObject custom = getJson(INBOX + "?userId=" + userId + "&client=newpipe-sync")
                .getObject("CustomPrefs");
        if (custom == null) {
            return false;
        }
        try {
            for (final Object o : JsonParser.array().from(custom.getString("commands", "[]"))) {
                if (o instanceof JsonObject && id.equals(((JsonObject) o).getString("id"))) {
                    return true;
                }
            }
        } catch (final JsonParserException e) {
            return false;
        }
        return false;
    }

    private static void writeCommand(final JsonObject cmd)
            throws IOException, ExtractionException {
        final String id = cmd.getString("id");
        final String path = INBOX + "?userId=" + userId + "&client=newpipe-sync";
        final JsonObject prefs = getJson(path);
        JsonObject custom = prefs.getObject("CustomPrefs");
        if (custom == null) {
            custom = new JsonObject();
            prefs.put("CustomPrefs", custom);
        }
        JsonArray list;
        try {
            list = JsonParser.array().from(custom.getString("commands", "[]"));
        } catch (final JsonParserException e) {
            list = new JsonArray();
        }
        for (final Object o : list) {
            if (o instanceof JsonObject && id.equals(((JsonObject) o).getString("id"))) {
                return;                      // already there (sent before, answer lost)
            }
        }
        list.add(cmd);
        while (list.size() > 50) {
            list.remove(0);
        }
        custom.put("commands", JsonWriter.string(list));
        final Response r = NewPipe.getDownloader().postWithContentTypeJson(address() + path,
                headers(token), JsonWriter.string(prefs).getBytes(StandardCharsets.UTF_8));
        if (r.responseCode() >= 400) {
            throw new ExtractionException("The server answered " + r.responseCode());
        }
    }

    /** How the requests are doing: {id: {state, title, kind, message, at}}. Network. */
    public static JsonObject saveStatus() throws IOException, ExtractionException {
        return status(getJson(INBOX_STATUS + "?userId=" + userId + "&client=newpipe-sync")
                .getObject("CustomPrefs"));
    }

    private static JsonObject status(final JsonObject custom) {
        try {
            return custom == null ? new JsonObject()
                    : JsonParser.object().from(custom.getString("status", "{}"));
        } catch (final JsonParserException e) {
            return new JsonObject();
        }
    }

    /** Where you stopped this item last (seconds, any device), or 0. Network. */
    public static long resumeSeconds(final String itemId) throws IOException, ExtractionException {
        final JsonObject item = getJson("/Items/" + itemId + "?userId=" + userId);
        final JsonObject data = item.getObject("UserData");
        return data == null ? 0 : data.getLong("PlaybackPositionTicks", 0) / 10_000_000L;
    }

    /** The name of a library or folder by id (for "uploader" lines), or "". */
    static String parentName(final String parentId) {
        if (Utils.isNullOrEmpty(parentId)) {
            return "";
        }
        final String known = PARENT_NAMES.get(parentId);
        if (known != null) {
            return known;
        }
        try {
            final JsonObject views = getJson("/UserViews?userId=" + userId);
            for (final Object o : views.getArray("Items")) {
                final JsonObject v = (JsonObject) o;
                final String viewId = v.getString("Id", "");
                final String name = v.getString("Name", "");
                PARENT_NAMES.put(viewId, name);
                if (!"homevideos".equals(v.getString("CollectionType", ""))) {
                    continue;
                }
                // A library's videos have the library's folder on disk as their parent, which
                // has an id of its own: name those folders after the library (the course).
                for (final Object i : items(getJson("/Items?userId=" + userId + "&ParentId="
                        + viewId + "&Fields=ParentId&EnableImages=false&Limit=500"))) {
                    final String pid = ((JsonObject) i).getString("ParentId", "");
                    if (!pid.isEmpty() && !pid.equals(viewId)) {
                        PARENT_NAMES.put(pid, name);
                    }
                }
            }
            if (!PARENT_NAMES.containsKey(parentId)) {
                final JsonObject p = getJson("/Items/" + parentId + "?userId=" + userId);
                PARENT_NAMES.put(parentId, p.getString("Name", ""));
            }
        } catch (final IOException | ExtractionException | RuntimeException e) {
            return "";
        }
        final String name = PARENT_NAMES.get(parentId);
        return name == null ? "" : name;
    }

    static void rememberParentName(final String id, final String name) {
        if (!Utils.isNullOrEmpty(id) && name != null) {
            PARENT_NAMES.put(id, name);
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Signing in (used by NewPipe Sync's settings screen; network, not on the UI thread)
    //////////////////////////////////////////////////////////////////////////*/

    /** What signing in gives back. */
    public static final class Account {
        public final String token;
        public final String userId;
        public final String userName;

        Account(final String token, final String userId, final String userName) {
            this.token = token;
            this.userId = userId;
            this.userName = userName;
        }
    }

    public static Account signIn(final String address, final String user, final String password)
            throws IOException, ExtractionException {
        final String body = JsonWriter.string().object()
                .value("Username", user).value("Pw", password).end().done();
        final Response r = NewPipe.getDownloader().postWithContentTypeJson(
                stripSlash(address) + "/Users/AuthenticateByName", headers(""),
                body.getBytes(StandardCharsets.UTF_8));
        if (r.responseCode() == 401) {
            throw new HomeMediaException("That user name or password is not right");
        }
        return account(r);
    }

    /** Starts Quick Connect. Returns {secret, code}: show the code; approve it elsewhere. */
    public static String[] quickConnectStart(final String address)
            throws IOException, ExtractionException {
        final Response r = NewPipe.getDownloader().postWithContentTypeJson(
                stripSlash(address) + "/QuickConnect/Initiate", headers(""), new byte[0]);
        if (r.responseCode() >= 400) {
            throw new HomeMediaException("Quick Connect is turned off on the server");
        }
        final JsonObject o = parse(r.responseBody());
        return new String[]{o.getString("Secret"), o.getString("Code")};
    }

    public static boolean quickConnectApproved(final String address, final String secret)
            throws IOException, ExtractionException {
        final Response r = NewPipe.getDownloader().get(stripSlash(address)
                + "/QuickConnect/Connect?secret=" + Utils.encodeUrlUtf8(secret), headers(""));
        return r.responseCode() == 200 && parse(r.responseBody()).getBoolean("Authenticated");
    }

    public static Account quickConnectFinish(final String address, final String secret)
            throws IOException, ExtractionException {
        final String body = JsonWriter.string().object().value("Secret", secret).end().done();
        final Response r = NewPipe.getDownloader().postWithContentTypeJson(
                stripSlash(address) + "/Users/AuthenticateWithQuickConnect", headers(""),
                body.getBytes(StandardCharsets.UTF_8));
        return account(r);
    }

    private static Account account(final Response r) throws ExtractionException {
        if (r.responseCode() >= 400) {
            throw new ExtractionException("Signing in failed: the server answered "
                    + r.responseCode());
        }
        final JsonObject o = parse(r.responseBody());
        final JsonObject user = o.getObject("User");
        return new Account(o.getString("AccessToken", ""), user.getString("Id", ""),
                user.getString("Name", ""));
    }

    static JsonArray items(final JsonObject page) {
        final JsonArray a = page.getArray("Items");
        return a == null ? new JsonArray() : a;
    }
}
