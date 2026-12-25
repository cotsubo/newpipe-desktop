package org.schabi.newpipe.extractor.services.home;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The sound of a film's pieces, where one quality goes over into another. Each conversion of the
 * server begins its sound some 45 ms before its picture (an encoder needs that to get going), and
 * the piece before has that part already. A web engine goes by the times; ExoPlayer plays what
 * comes one after the other. There, with every change of quality, the sound would be 45 ms later
 * than the picture, until it is 200 ms late and jumps. So what is there already is left out.
 *
 * <p>The pieces are MPEG transport streams with AAC sound, as the server makes them. One that
 * looks different stays as it is. Plain Java, for any thread.</p>
 */
public final class HomeSound {
    private static final int PACKET = 188;
    private static final int ROOM = 184;                 // of a packet, after its first 4 bytes
    private static final int SAMPLES = 1024;             // in a frame of AAC
    private static final long CLOCK = 90_000;            // of the times, per second
    private static final int[] RATES = {96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000,
        22_050, 16_000, 12_000, 11_025, 8_000, 7_350};
    /** More than this isn't what a conversion begins with. */
    private static final long MOST = CLOCK / 4;

    /**
     * When the sound of the pieces that came lately is over, by film and piece: as they are
     * played, one after the other, not as their times say. (It is cut between frames, so there
     * is always a little too much or too little: that mustn't add up.)
     */
    private final Map<String, Long> ends = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<String, Long> eldest) {
            return size() > 200;
        }
    };

    /**
     * A piece has come, all of it, and is played after the one before it, as that came last. Its
     * sound will begin where that one's ends ({@code ts} is changed in place).
     */
    public void join(final String session, final int piece, final byte[] ts) {
        final Long before;
        synchronized (ends) {
            before = ends.get(session + " " + (piece - 1));
        }
        Long end = null;
        try {
            final List<Part> parts = parts(ts);
            if (!parts.isEmpty()) {
                end = parts.get(parts.size() - 1).end();
            }
            for (int i = 0; before != null && i < parts.size(); i++) {
                final Part p = parts.get(i);
                if (!p.cut(ts, before)) {
                    final long late = before - p.time;
                    end += Math.abs(late) < MOST ? late : 0;
                    break;
                }
            }
        } catch (final IndexOutOfBoundsException e) {
            // no such stream: it stays as it is
        }
        synchronized (ends) {
            if (end == null) {
                ends.remove(session + " " + piece);
            } else {
                ends.put(session + " " + piece, end);
            }
        }
    }

    /** Some frames of sound with a time, in some of the stream's packets. */
    private static final class Part {
        private final List<Integer> packets = new ArrayList<>();     // where they begin
        private final ByteArrayOutputStream all = new ByteArrayOutputStream();
        private byte[] data;
        private int head;                                            // bytes before the frames
        private final List<Integer> frames = new ArrayList<>();      // where they begin, and end
        private long time;                                           // when they begin
        private long rate;

        private void add(final byte[] ts, final int at) {
            packets.add(at);
            final int from = at + body(ts, at);
            all.write(ts, from, at + PACKET - from);
        }

        /** Whether it is all there, and what it should be. */
        private boolean read() {
            data = all.toByteArray();
            if (data.length < 14 || data[0] != 0 || data[1] != 0 || data[2] != 1
                    || (data[7] & 0x80) == 0) {
                return false;
            }
            time = (long) (data[9] >> 1 & 7) << 30 | (data[10] & 0xff) << 22
                    | (data[11] & 0xfe) << 14 | (data[12] & 0xff) << 7 | (data[13] & 0xff) >> 1;
            head = 9 + (data[8] & 0xff);
            int at = head;
            while (at < data.length) {
                if (at + 7 > data.length || (data[at] & 0xff) != 0xff
                        || (data[at + 1] & 0xf6) != 0xf0) {
                    return false;
                }
                frames.add(at);
                rate = RATES[data[at + 2] >> 2 & 15];
                final int size = (data[at + 3] & 3) << 11 | (data[at + 4] & 0xff) << 3
                        | (data[at + 5] & 0xff) >> 5;
                if (size < 7) {
                    return false;
                }
                at += size;
            }
            frames.add(at);
            return at == data.length && frames.size() > 1;
        }

        private long after(final int count) {
            return time + count * SAMPLES * CLOCK / rate;
        }

        long end() {
            return after(frames.size() - 1);
        }

        /**
         * Leaves out the frames that are over by then, more or less. It begins later after that.
         *
         * @return whether nothing is left, and the next part may begin before that as well
         */
        boolean cut(final byte[] ts, final long until) {
            final int count = frames.size() - 1;
            int gone = 0;
            while (gone < count && (after(gone) + after(gone + 1)) / 2 < until) {
                gone++;
            }
            if (gone == 0 || until - time > MOST) {
                return false;
            }
            final byte[] rest = new byte[gone == count ? 0
                    : head + data.length - frames.get(gone)];
            if (rest.length > 0) {
                System.arraycopy(data, 0, rest, 0, head);
                System.arraycopy(data, frames.get(gone), rest, head, rest.length - head);
                final long begins = after(gone);
                rest[9] = (byte) (rest[9] & 0xf1 | (int) (begins >> 29) & 0xe);
                rest[10] = (byte) (begins >> 22);
                rest[11] = (byte) (begins >> 14 | 1);
                rest[12] = (byte) (begins >> 7);
                rest[13] = (byte) (begins << 1 | 1);
                final int length = (rest[4] & 0xff) << 8 | rest[5] & 0xff;
                if (length > 0) {
                    rest[4] = (byte) (rest.length - 6 >> 8);
                    rest[5] = (byte) (rest.length - 6);
                }
            }
            write(ts, rest);
            time = after(gone);
            return gone == count;
        }

        /** Into the packets it came in: what isn't needed of them is filled up. */
        private void write(final byte[] ts, final byte[] rest) {
            int from = 0;
            for (int i = 0; i < packets.size(); i++) {
                final int at = packets.get(i);
                final int left = rest.length - from;
                if (left == 0) {                         // a packet of nothing
                    ts[at + 1] = 0x1f;
                    ts[at + 2] = (byte) 0xff;
                    ts[at + 3] = 0x10;
                    continue;
                }
                // (a mark of the first packet's: here one can begin)
                final int marks = i == 0 && (ts[at + 3] & 0x20) != 0 && ts[at + 4] != 0
                        ? ts[at + 5] & 0x40 : 0;
                final int size = Math.min(marks == 0 ? ROOM : ROOM - 2,
                        Math.max(1, left - (packets.size() - 1 - i)));
                final int fill = ROOM - size;
                ts[at + 3] = (byte) (ts[at + 3] & 0xcf | (fill == 0 ? 0x10 : 0x30));
                for (int k = 0; k < fill; k++) {
                    ts[at + 4 + k] = (byte) (k == 0 ? fill - 1 : k == 1 ? marks : 0xff);
                }
                System.arraycopy(rest, from, ts, at + 4 + fill, size);
                from += size;
            }
        }
    }

    /** Where the contents of a packet begin in it: 188 when it has none. */
    private static int body(final byte[] ts, final int at) {
        final int kind = ts[at + 3] >> 4 & 3;
        return (kind & 1) == 0 ? PACKET
                : Math.min(PACKET, 4 + ((kind & 2) == 0 ? 0 : 1 + (ts[at + 4] & 0xff)));
    }

    private static int pid(final byte[] ts, final int at) {
        return (ts[at] & 0x1f) << 8 | ts[at + 1] & 0xff;
    }

    /** The sound in a piece, or nothing when it isn't understood. */
    private static List<Part> parts(final byte[] ts) {
        final List<Part> parts = new ArrayList<>();
        int tables = -1;
        int sound = -1;
        for (int at = 0; at < ts.length; at += PACKET) {
            if (ts[at] != 0x47 || at + PACKET > ts.length) {
                return List.of();
            }
            final int pid = pid(ts, at + 1);
            final boolean first = (ts[at + 1] & 0x40) != 0;
            final int body = at + body(ts, at);
            if (body >= at + PACKET) {
                continue;
            }
            if (pid == 0 && first && tables < 0) {
                tables = pid(ts, body + 1 + (ts[body] & 0xff) + 10);
            } else if (pid == tables && first && sound < 0) {
                sound = soundIn(ts, body + 1 + (ts[body] & 0xff));
            } else if (pid == sound) {
                if (first) {
                    parts.add(new Part());
                }
                if (!parts.isEmpty()) {
                    parts.get(parts.size() - 1).add(ts, at);
                }
            }
        }
        for (final Part p : parts) {
            if (!p.read()) {
                return List.of();
            }
        }
        return parts;
    }

    /** Which stream is the sound, by the table that begins at {@code t}; -1: there is no AAC. */
    private static int soundIn(final byte[] ts, final int t) {
        final int end = t + 3 + ((ts[t + 1] & 15) << 8 | ts[t + 2] & 0xff) - 4;
        int at = t + 12 + ((ts[t + 10] & 15) << 8 | ts[t + 11] & 0xff);
        while (at < end) {
            if (ts[at] == 0x0f) {
                return pid(ts, at + 1);
            }
            at += 5 + ((ts[at + 3] & 15) << 8 | ts[at + 4] & 0xff);
        }
        return -1;
    }
}
