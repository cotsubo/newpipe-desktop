"""
A long film as the family's server converts it while it plays, and the connection to that server,
as slow as a test wants it. For server.py.

The pieces are MPEG transport streams of 72 pictures (3.003 seconds), in the size asked for and as
heavy as asked for: filled up with empty packets, as the pictures are simple. The pictures and the
tone are in pieces/ (make-pieces.swift made them); their times are those of the piece asked for,
so any piece of a film of any length can be made at once.
"""
import pathlib
import threading
import time

FPS = 24000 / 1001
PICTURES = 72
SECONDS = PICTURES / FPS
WIDTHS = (256, 426, 640, 854, 1280, 1920)
LATER = 10 * 90_000          # the server's pieces are timed ten seconds later than the film is
EMPTY = b"\x47\x1f\xff\x10" + b"\xff" * 184
VIDEO, AUDIO, TABLE = 0x100, 0x101, 0x1000

HERE = pathlib.Path(__file__).resolve().parent / "pieces"
DELIMITER = b"\0\0\0\1\x09"
PICTURE = {w: [DELIMITER + p for p in (HERE / f"{w}.h264").read_bytes().split(DELIMITER)[1:]]
           for w in WIDTHS}
TONE = (HERE / "tone.aac").read_bytes()
TONE_TIME = 1920             # 1,024 of 48,000 samples a second, on a clock of 90,000
EARLY = 3930                 # a conversion's sound begins that much before its picture
END = 5                      # seconds: none begins nearer to the film's end, wherever asked to


def crc(data):
    c = 0xffffffff
    for b in data:
        c ^= b << 24
        for _ in range(8):
            c = (c << 1 ^ (0x04c11db7 if c & 0x80000000 else 0)) & 0xffffffff
    return c.to_bytes(4, "big")


def table(pid, kind, number, body):
    t = bytes([kind]) + (0xb000 | len(body) + 9).to_bytes(2, "big") + number.to_bytes(2, "big") + b"\xc1\0\0" + body
    return (bytes([0x47, 0x40 | pid >> 8, pid & 0xff, 0x10, 0]) + t + crc(t)).ljust(188, b"\xff")


HEAD = (table(0, 0, 1, b"\0\1" + (0xe000 | TABLE).to_bytes(2, "big"))
        + table(TABLE, 2, 1, (0xe000 | VIDEO).to_bytes(2, "big") + b"\xf0\0"
                + b"\x1b" + (0xe000 | VIDEO).to_bytes(2, "big") + b"\xf0\0"
                + b"\x0f" + (0xe000 | AUDIO).to_bytes(2, "big") + b"\xf0\0"))
SOUND_HEAD = (table(0, 0, 1, b"\0\1" + (0xe000 | TABLE).to_bytes(2, "big"))
              + table(TABLE, 2, 1, (0xe000 | AUDIO).to_bytes(2, "big") + b"\xf0\0"
                      + b"\x0f" + (0xe000 | AUDIO).to_bytes(2, "big") + b"\xf0\0"))
SOUND_SECONDS = 3            # a piece of a film's sound alone


class Stream:
    """The packets of one picture after the other, or of the sound."""

    def __init__(self, pid, kind):
        self.pid, self.kind, self.count = pid, kind, 0

    def packets(self, at, data, clock=False, key=False):
        length = 0 if self.kind == 0xe0 else len(data) + 8
        data = (b"\0\0\1" + bytes([self.kind]) + length.to_bytes(2, "big") + b"\x84\x80\5"
                + bytes([0x21 | at >> 29 & 0xe, at >> 22 & 0xff, 1 | at >> 14 & 0xfe, at >> 7 & 0xff,
                         1 | at << 1 & 0xfe]) + data)
        out, first = bytearray(), True
        while data:
            field = b""
            if first and clock:
                t = at - 9000        # (the clock is a tenth of a second ahead)
                field = bytes([0x50 if key else 0x10, t >> 25 & 0xff, t >> 17 & 0xff, t >> 9 & 0xff,
                               t >> 1 & 0xff, (t & 1) << 7 | 0x7e, 0])
            room = 184 - (len(field) + 1 if field else 0)
            part, data = data[:room], data[room:]
            left = room - len(part)
            if left and not field:
                field = b"\0" + b"\xff" * (left - 2) if left > 1 else b""
            elif left:
                field += b"\xff" * left
            has = field or left
            out += bytes([0x47, (0x40 if first else 0) | self.pid >> 8, self.pid & 0xff,
                          (0x30 if has else 0x10) | self.count]) + (bytes([len(field)]) + field if has else b"") + part
            self.count = self.count + 1 & 15
            first = False
        return out


def piece(n, width, bps, film_seconds, since=0, off=0):
    """Piece n of a film: about bps bits a second, or as few as the pictures and the tone take.
    since: the piece its run began with, whose sound begins a little before its picture; off: how
    many pictures before that piece."""
    first = n * PICTURES - off
    pictures = min(PICTURES, round(film_seconds * FPS) - first)
    if pictures <= 0:
        return None
    clock = lambda i: round(i * 1001 * 90_000 / 24000)
    out, video, audio = bytearray(HEAD), Stream(VIDEO, 0xe0), Stream(AUDIO, 0xc0)
    begins = clock(since * PICTURES - off) - EARLY
    before = lambda t: max(0, -(-(t - begins) // TONE_TIME))      # frames of sound until then
    sound = 0 if n == since else before(clock(first))
    for k in range(pictures):
        until = clock(first + k + 1)
        out += video.packets(LATER + clock(first + k), PICTURE[width][k], True, k == 0)
        frames = max(0, before(until) - sound)
        if frames:
            out += audio.packets(LATER + begins + sound * TONE_TIME, TONE * frames)
            sound += frames
        out += EMPTY * max(0, (int(bps * (k + 1) / FPS / 8) - len(out)) // 188)
    return bytes(out)


def sound(n, film_seconds, bps):
    """Piece n of a film's sound alone: about bps bits a second of the tone."""
    frames = [-(-i * SOUND_SECONDS * 90_000 // TONE_TIME) for i in (n, n + 1)]
    last = min(frames[1], int(film_seconds * 90_000 / TONE_TIME))
    if last <= frames[0]:
        return None
    out, audio = bytearray(SOUND_HEAD), Stream(AUDIO, 0xc0)
    for f in range(frames[0], last, 12):
        out += audio.packets(LATER + f * TONE_TIME, TONE * min(12, last - f), True)
        done = (min(f + 12, last) - frames[0]) * TONE_TIME / 90_000
        out += EMPTY * max(0, (int(bps * done / 8) - len(out)) // 188)
    return bytes(out)


class Line:
    """The way from the server: bps bits a second for everything together (0: as fast as it goes,
    less than 0: nothing gets through), trip seconds there and back."""

    PIPE = 45_000        # bytes that are on their way: they still come when nobody wants them any more

    def __init__(self):
        self.bps, self.trip, self.free, self.lock = 0, 0.0, 0.0, threading.Lock()

    def wait(self, size):
        """Until so many bytes are through: in small steps, so that several answers share the way,
        and another speed shows at once."""
        left = size * 8
        while left > 0:
            with self.lock:
                now = time.monotonic()
                if self.bps == 0:
                    return
                bits, pause = min(left, max(self.bps, 0) / 20), 0.05
                if bits > 0:
                    # (sleeping takes a little longer than asked for: that is made up for)
                    self.free = max(self.free, now - 0.03) + bits / self.bps
                    pause = max(0, self.free - now)
            left -= bits
            time.sleep(pause)

    def send(self, write, data):
        data = memoryview(data)
        step = 65536 if self.bps == 0 else 4096
        for i in range(0, len(data), step):
            self.wait(len(data[i:i + step]))
            try:
                write(data[i:i + step])
            except OSError:
                self.wait(min(len(data) - i, self.PIPE))
                raise


class Conversion:
    """The pieces made under one name (play session): those that are there, and the run that goes on."""

    def __init__(self):
        self.lock = threading.Lock()     # held while a piece is waited for: one after the other
        self.there = {}                  # the pieces, and what their run began with (see wait)
        self.newest = None               # the one that was written last
        self.run = None                  # what is being made, or None: nothing (any more)

    def write(self):
        """What there is by now."""
        if self.run is None:
            return
        first, off, last, began, begin, pace = self.run
        done = time.monotonic() - began - begin
        if done > -begin / 2:            # (until then, there is no file of it)
            upto = first + (1 + int(done * pace / SECONDS) if done >= 0 else 0)
            self.newest = min(upto, last)
            self.there.update({n: (first, off) for n in range(first, self.newest + 1)})
            if upto > last:
                self.run = None

    def ready(self, n):
        """Whether piece n is whole: the next one is there, or a later one, or nothing is made."""
        return n in self.there and (self.run is None or n + 1 in self.there or n < self.newest)


class Conversions:
    """What the server converts, by the player's names for it (play sessions), with the rules of
    Jellyfin's DynamicHlsController.GetDynamicSegment. A piece that is there is sent once the next
    one is there too. For one before the newest, or more than 24 seconds after it, a new run begins
    there. What a run before that made stays, and its last piece waits until the new run has come
    by there: a player that goes back and forth under one name stands still for minutes."""

    def __init__(self):
        self.all, self.seen, self.log, self.stopped, self.runs, self.again = {}, {}, [], [], [], []
        self.guard = threading.Lock()
        self.begin, self.idle = 0.9, 60      # seconds
        self.pace = {}                       # seconds of film a second, by the width of the picture

    def wait(self, session, n, width, film_seconds, short=0):
        """Until piece n of a film is there. Comes back with the piece its run began with, and how
        many pictures before that piece: it was nearer to the end than END. Or None: it can't be
        made (there is less of the film than the server says: short, in seconds)."""
        with self.guard:
            if session in self.stopped:
                self.again.append(session)       # (what is under that name is being deleted)
            if session in self.all and time.time() - self.seen[session] > self.idle:
                self.stop(session, " (idle)")
            c = self.all.setdefault(session, Conversion())
            self.playing(session)
        with c.lock:
            c.write()
            if n not in c.there and (c.run is None or c.newest is None or n < c.newest
                                     or n - c.newest > 24 / SECONDS):
                off = max(0, n * PICTURES - max(0, round((film_seconds - END) * FPS)))
                pictures = round((film_seconds - short) * FPS) - n * PICTURES + off
                if pictures <= 0:
                    return None
                if c.run is not None:
                    c.there.pop(c.newest, None)
                pace = self.pace.get(width, 10)
                c.run = (n, off, n + (pictures - 1) // PICTURES, time.monotonic(),
                         self.begin + max(0, SECONDS / pace - 0.3), pace)
                self.runs.append([session, n])
            while not c.ready(n):
                if c.run is None:
                    return None
                time.sleep(0.02)
                c.write()
            self.playing(session)
            return c.there[n]

    def playing(self, session):
        """The player says that it plays this one."""
        self.seen[session] = time.time()

    def stop(self, session, why=""):
        self.stopped.append(session + why)
        c = self.all.pop(session, None)
        if c:
            c.run = None
