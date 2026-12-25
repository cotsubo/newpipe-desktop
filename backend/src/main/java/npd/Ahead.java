package npd;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.http.HttpResponse;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A buffer for the play queue's sound: the next songs are downloaded whole, one after the other in
 * the queue's order, while the one before them plays. The player then reads them from this
 * computer, so a song starts at once and plays through a connection that drops.
 *
 * <p>The window says what comes next ({@code POST api/ahead}); the engine's media routes ask
 * {@link #slice} before they go to the network. The files are a cache: a few songs at most, gone
 * when the app closes.</p>
 */
final class Ahead {
    /** Songs loaded ahead of the one playing. */
    static final int SONGS = 3;
    /** Of something longer than a song (an hour-long talk) only the start is loaded. */
    static final long WHOLE = 60L << 20;
    static final long START = 16L << 20;
    private static final long PIECE = 1L << 20;
    /** Songs played or skipped lately stay for going back to, up to this many and this much. */
    private static final int KEEP = 8;
    private static final long KEEP_BYTES = 300L << 20;
    static final Pattern RANGE = Pattern.compile("bytes=(\\d*)-(\\d*)");
    private static final Pattern CONTENT_RANGE = Pattern.compile("bytes (\\d+)-\\d+/(\\d+)");

    /** What to download for a song: the name its requests are known by, and where it is now. */
    interface Song {
        String key();

        HttpResponse<InputStream> open(String range) throws Exception;
    }

    interface Finder {
        /**
         * @param like the sound format playing now (YouTube's itag), or null
         * @return null: nothing that can be loaded ahead (a live stream, a converted file)
         */
        Song find(String url, String like) throws Exception;
    }

    /** Part of a song that is here: {@code from}..{@code to} (inclusive) of {@code size} bytes. */
    record Slice(Path file, long from, long to, long size, String mime, boolean ranged) {
        long length() {
            return to - from + 1;
        }

        void copy(final OutputStream out) throws IOException {
            try (FileChannel in = FileChannel.open(file, StandardOpenOption.READ)) {
                in.position(from);
                final InputStream s = Channels.newInputStream(in);
                final byte[] buf = new byte[64 * 1024];
                long left = length();
                while (left > 0) {
                    final int n = s.read(buf, 0, (int) Math.min(buf.length, left));
                    if (n < 0) {
                        throw new IOException("the loaded song ended early");
                    }
                    out.write(buf, 0, n);
                    left -= n;
                }
            }
        }
    }

    private static final class Entry {
        final String url;
        final Path file;
        String key = "";
        String mime;
        long size = -1;
        long have;
        boolean nothing;           // can't be loaded ahead: plays as before
        int failures;
        long notBefore;
        long used = System.nanoTime();

        Entry(final String url, final Path file) {
            this.url = url;
            this.file = file;
        }

        long goal() {
            return size > WHOLE ? START : size;
        }

        boolean ready() {
            return size > 0 && have >= goal();
        }

        boolean whole() {
            return size > 0 && have >= size;
        }
    }

    private final Path dir;
    private final Finder finder;
    private final long patience;                                    // after a failure, doubled each time
    private final Map<String, Entry> entries = new LinkedHashMap<>();   // by url; guarded by this
    private List<String> wanted = List.of();
    private String playing = "";
    private String like;
    private int files;
    private boolean stopped;
    private long heldUntil;                                         // System.currentTimeMillis()
    private Thread worker;

    Ahead(final Path dir, final Finder finder) {
        this(dir, finder, 4000);
    }

    Ahead(final Path dir, final Finder finder, final long patienceMs) {
        this.dir = dir;
        this.finder = finder;
        this.patience = patienceMs;
        empty();        // left behind by a crash
    }

    /** What the queue plays now and next, in order; nothing next stops the downloading. */
    synchronized JsonArray want(final String now, final List<String> next, final String format) {
        playing = now == null ? "" : now;
        if (format != null && !format.isBlank()) {
            like = format;
        }
        wanted = next.stream().distinct().filter(u -> !u.equals(playing)).limit(SONGS).toList();
        for (final String u : wanted) {
            final Entry e = entries.computeIfAbsent(u, k -> new Entry(k, dir.resolve("song-" + ++files)));
            e.used = System.nanoTime();
        }
        final Entry p = entries.get(playing);
        if (p != null) {
            p.used = System.nanoTime();
        }
        tidy();
        if (worker == null && !wanted.isEmpty() && !stopped) {
            worker = new Thread(this::work, "songs-ahead");
            worker.setDaemon(true);
            worker.start();
        }
        notifyAll();
        return state();
    }

    /** Leaves the connection to a song that is starting, for so long at most (0: carry on). */
    synchronized void hold(final long ms) {
        heldUntil = ms <= 0 ? 0 : System.currentTimeMillis() + ms;
        notifyAll();
    }

    /** What failed may work now: no more waiting. */
    synchronized void again() {
        for (final Entry e : entries.values()) {
            e.failures = 0;
            e.notBefore = 0;
        }
        notifyAll();
    }

    /** The songs wanted, in order: {url, have, size, ready, whole, nothing}. */
    synchronized JsonArray state() {
        final JsonArray a = new JsonArray();
        for (final String u : wanted) {
            final Entry e = entries.get(u);
            if (e != null) {
                final JsonObject o = new JsonObject();
                o.put("url", u);
                o.put("have", e.have);
                o.put("size", e.size);
                o.put("ready", e.ready());
                o.put("whole", e.whole());
                o.put("nothing", e.nothing);
                a.add(o);
            }
        }
        return a;
    }

    /** The songs that are here from start to end, also the ones played lately. */
    synchronized JsonArray here() {
        final JsonArray a = new JsonArray();
        for (final Entry e : entries.values()) {
            if (e.whole()) {
                a.add(e.url);
            }
        }
        return a;
    }

    /** Whether this song is here from start to end. */
    synchronized boolean whole(final String url) {
        final Entry e = entries.get(url);
        return e != null && e.whole();
    }

    /** The key of a song that is here whole and whose key starts so, or null. */
    synchronized String wholeKey(final String start) {
        for (final Entry e : entries.values()) {
            if (e.whole() && e.key.startsWith(start)) {
                return e.key;
            }
        }
        return null;
    }

    /** How big the file is, when it is here whole; else -1. */
    synchronized long sizeOf(final String key) {
        final Entry e = byKey(key);
        return e != null && e.whole() ? e.size : -1;
    }

    /** What a request for {@code range} of this stream gets from here; null: ask the network. */
    synchronized Slice slice(final String key, final String range) {
        final Entry e = byKey(key);
        if (e == null || e.size <= 0 || !Files.exists(e.file)) {
            return null;
        }
        long from = 0;
        long to = e.size - 1;
        if (range != null) {
            final Matcher m = RANGE.matcher(range.trim());
            if (!m.matches() || m.group(1).isEmpty() && m.group(2).isEmpty()) {
                return null;       // several ranges, or not a range
            }
            if (m.group(1).isEmpty()) {
                from = Math.max(0, e.size - Long.parseLong(m.group(2)));
            } else {
                from = Long.parseLong(m.group(1));
                if (!m.group(2).isEmpty()) {
                    to = Math.min(to, Long.parseLong(m.group(2)));
                }
            }
        }
        if (from > to || to >= e.have) {
            return null;
        }
        e.used = System.nanoTime();
        return new Slice(e.file, from, to, e.size, e.mime, range != null);
    }

    private Entry byKey(final String key) {
        for (final Entry e : entries.values()) {
            if (!e.key.isEmpty() && e.key.equals(key)) {
                return e;
            }
        }
        return null;
    }

    synchronized void shutdown() {
        stopped = true;
        wanted = List.of();
        notifyAll();
        if (worker != null) {
            worker.interrupt();
        }
        entries.clear();
        empty();
    }

    private void empty() {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (DirectoryStream<Path> old = Files.newDirectoryStream(dir, "song-*")) {
            for (final Path f : old) {
                Files.deleteIfExists(f);
            }
        } catch (final IOException e) {
            System.err.println("songs ahead: " + e);
        }
    }

    /** Lets go of songs that are neither next nor playing: the unfinished ones, then the oldest. */
    private void tidy() {
        final List<Entry> rest = new ArrayList<>();
        for (final Entry e : entries.values()) {
            if (!wanted.contains(e.url) && !e.url.equals(playing)) {
                rest.add(e);
            }
        }
        rest.sort(Comparator.comparingLong((Entry e) -> e.used).reversed());
        int count = 0;
        long bytes = 0;
        for (final Entry e : rest) {
            if (e.whole()) {
                count++;
                bytes += e.size;
            }
            if (!e.whole() || count > KEEP - SONGS || bytes > KEEP_BYTES) {
                entries.remove(e.url);
                try {
                    Files.deleteIfExists(e.file);
                } catch (final IOException ignored) {
                    // still being read (Windows): emptied when the app closes or starts
                }
            }
        }
    }

    // ------------------------------------------------------------------ downloading

    private void work() {
        while (true) {
            final Entry e;
            final String format;
            synchronized (this) {
                try {
                    Entry next = null;
                    while (!stopped && next == null) {
                        final long now = System.currentTimeMillis();
                        long wait = Math.max(0, heldUntil - now);       // 0: until something changes
                        for (final String u : wait > 0 ? List.<String>of() : wanted) {
                            final Entry x = entries.get(u);
                            if (x == null || x.ready() || x.nothing) {
                                continue;
                            }
                            if (x.notBefore <= now) {
                                next = x;
                                break;
                            }
                            wait = wait == 0 ? x.notBefore - now : Math.min(wait, x.notBefore - now);
                        }
                        if (next == null) {
                            wait(wait);
                        }
                    }
                    if (stopped) {
                        return;
                    }
                    e = next;
                    format = like;
                } catch (final InterruptedException stop) {
                    return;
                }
            }
            try {
                load(e, format);
                synchronized (this) {
                    e.failures = 0;
                }
            } catch (final InterruptedException stop) {
                return;
            } catch (final Exception ex) {
                synchronized (this) {
                    e.failures++;
                    // a network that is out comes back, and YouTube's no to a connection (Route) passes
                    // too; a video that isn't there doesn't come
                    final boolean refused = Route.refusal(ex);
                    e.notBefore = System.currentTimeMillis() + (refused || ex instanceof IOException
                            ? Math.min(60_000, patience << (refused ? 4 : Math.min(e.failures - 1, 4))) : 600_000);
                    if (!stopped) {
                        System.err.println("songs ahead: " + e.url + ": " + ex);
                    }
                }
            }
        }
    }

    private synchronized boolean on(final Entry e) {
        return !stopped && wanted.contains(e.url) && entries.get(e.url) == e && heldUntil <= System.currentTimeMillis();
    }

    private void load(final Entry e, final String format) throws Exception {
        final Song song = finder.find(e.url, format);
        synchronized (this) {
            if (song == null) {
                e.nothing = true;
                return;
            }
            if (!song.key().equals(e.key)) {     // the first time, or it comes in another format now
                e.key = song.key();
                e.have = 0;
                e.size = -1;
            }
        }
        Files.createDirectories(dir);
        try (FileChannel out = FileChannel.open(e.file, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            while (on(e) && !e.ready()) {
                piece(e, song, out);
            }
        }
    }

    private void piece(final Entry e, final Song song, final FileChannel out) throws Exception {
        final long from = e.have;
        final long to = (e.size > 0 ? Math.min(e.goal(), from + PIECE) : from + PIECE) - 1;
        final HttpResponse<InputStream> r = song.open("bytes=" + from + "-" + to);
        try (InputStream in = r.body()) {
            final long size;
            if (r.statusCode() == 206) {
                final Matcher m = CONTENT_RANGE.matcher(r.headers().firstValue("content-range").orElse(""));
                if (!m.matches() || Long.parseLong(m.group(1)) != from) {
                    throw new IOException("the server sent another part than the one asked for");
                }
                size = Long.parseLong(m.group(2));
            } else if (r.statusCode() == 200 && from == 0) {
                size = r.headers().firstValueAsLong("content-length").orElse(-1);
                if (size <= 0 || size > WHOLE) {
                    throw new IllegalStateException("the server doesn't send it in parts");
                }
            } else if (r.statusCode() == 416 && from > 0) {
                size = 0;                                 // it ends before the part that is here
            } else {
                throw new IOException("HTTP " + r.statusCode());
            }
            synchronized (this) {
                if (e.size > 0 && e.size != size) {       // the file changed on the server: start over
                    e.have = 0;
                    e.size = -1;
                    throw new IOException("the file changed");
                }
                e.size = size;
                e.mime = r.headers().firstValue("content-type").orElse(null);
            }
            out.position(from);
            Net.copy(in, new OutputStream() {
                @Override
                public void write(final int b) throws IOException {
                    write(new byte[]{(byte) b}, 0, 1);
                }

                @Override
                public void write(final byte[] b, final int off, final int len) throws IOException {
                    final java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(b, off, len);
                    while (buf.hasRemaining()) {
                        out.write(buf);
                    }
                    synchronized (Ahead.this) {
                        e.have += len;
                    }
                    if (!on(e)) {
                        throw new Left();
                    }
                }
            });
        } catch (final Left gone) {
            return;                    // skipped, taken out of the queue, or held
        }
        if (e.have == from) {
            throw new IOException("the server sent nothing");
        }
    }

    /** The song isn't one of the next ones any more, or has to wait (what is here of it stays). */
    private static final class Left extends IOException {
        private static final long serialVersionUID = 1L;

        Left() {
            super("not next any more");
        }
    }
}
