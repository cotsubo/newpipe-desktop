#!/usr/bin/env python3
"""
A stand-in for the family's Jellyfin server, with two films and six songs, to see Home Media work
through an internet outage or on a slow connection without the real server: for the emulator tests
(phone.sh, songs.sh, films.sh) and for the desktop's window. It also plays "the internet" for the
devices' own checks (GET /generate_204), which /test/internet?on=0 takes away; /test/songs?on=0
takes away the songs' files (it hangs up), as when the connection drops while a queue plays, and
/test/films?on=0 the films'. /test/refuse?on=1 has the server refuse to convert a film, with
/test/convert?on=1 the short film has to be converted as well, with /test/own?bps=6000000 its
file is said to be that big, with /test/stopped?at=1800 the long one was watched up to there on
another device, and with /test/short?seconds=4 there is that much less of it than the server
says. The long one has subtitles; with /test/captions?wait=20 it takes the server that long to
find them, and with &fail=1 it can't. With /test/page?kb=90 pictures are as big as real ones, and
there are ten films like each one; with /test/next?on=1 the other film is what each one is like, so
that it comes next in a queue. With /test/sound?on=1 the short film has a sound, too: the server
sends the sound of its films alone, for the background, in pieces of its own. With /test/saved?on=1
the songs are as those saved from YouTube (saved()), and with /test/album?songs=400 there are that
many of them, on one album.

One of the films is long, and its original is nothing to play as it is: the server converts it
while it plays (pieces.py). /test/line?bps=2500000&trip=0.2 makes the connection that slow (bps=0:
as fast as it goes, -1: nothing gets through), /test/pace?1920=0.7&1280=1.5 the server: as many
seconds of film a second it makes in these sizes; /test/film lists the pieces asked for so far.

    python3 android/home-test/server.py PORT [--discovery]

/test/log lists the requests so far (one per line; with "+token" when signed in), /test/times
those since it was asked last: when each began and ended, which part of a file it was for, and how
much of the answer went out.
"""
import gzip
import hashlib
import json
import os
import pathlib
import random
import re
import socket
import struct
import sys
import threading
import time
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

import pieces

HERE = pathlib.Path(__file__).resolve().parent
FILM = (HERE / "film.mp4").read_bytes()     # 40 seconds, with the beginning of the tune
SONG = (HERE / "song.m4a").read_bytes()     # 150 seconds of a made-up tune


def boxes(b, at, end):
    """The boxes of an MP4 file (or of a box): type, start, end."""
    while at + 8 <= end:
        size = struct.unpack(">I", b[at:at + 4])[0]
        yield b[at + 4:at + 8].decode("latin1"), at, at + size
        at += size


def box(kind, *inside):
    data = b"".join(inside)
    return struct.pack(">I", len(data) + 8) + kind + data


def saved(song, bps=127_000, cover=95_000):
    """The song as those that were saved from YouTube are: its index ("moov") comes after the
    sound ("mdat"), with the cover at its end, and it has that many bits per second (between its
    pieces of sound lies what nobody plays)."""
    top = {kind: song[a:b] for kind, a, b in boxes(song, 0, len(song))}
    end = next(b for kind, a, b in boxes(song, 0, len(song)) if kind == "mdat")
    index = b"".join(top["moov"][a:b] for kind, a, b in boxes(top["moov"], 8, len(top["moov"]))
                     if kind != "udta")
    table = index.index(b"stco") + 8             # where each piece of the sound begins
    count = struct.unpack(">I", index[table:table + 4])[0]
    were = struct.unpack(f">{count}I", index[table + 4:table + 4 + 4 * count])
    room = max(0, SONG_SECONDS * bps // 8 - (end - were[0])) // count
    at, sound, are = len(top["ftyp"]) + 8, [], []
    for a, b in zip(were, were[1:] + (end,)):
        are.append(at)
        sound.append(song[a:b] + bytes(room))
        at += len(sound[-1])
    index = index[:table + 4] + struct.pack(f">{count}I", *are) + index[table + 4 + 4 * count:]
    picture = box(b"data", struct.pack(">II", 13, 0), random.Random(7).randbytes(cover))
    tags = box(b"udta", box(b"meta", bytes(4), box(b"ilst", box(b"covr", picture))))
    return top["ftyp"] + box(b"mdat", *sound) + box(b"moov", index, tags)


SONG_SECONDS = 150
SAVED = saved(SONG)
SERVER_ID = "0123456789abcdef0123456789abcdef"
FILM_ID = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
TITLE = "Snowed In"
SECONDS = 40
LONG_ID = "cccccccccccccccccccccccccccccccc"
LONG_TITLE = "The Long Way Home"
LONG_SECONDS = 99 * 60 + 7.5
LINE = pieces.Line()
CONVERSIONS = pieces.Conversions()
ALBUM = "ab" * 16
SONGS = {f"{n:x}" * 32: f"Test Song {n}" for n in range(1, 7)}
STATE = {"internet": True, "songs": True, "films": True, "refuse": False, "convert": False,
         "own": 100_000, "stopped": 0, "short": 0, "wait": 0, "fail": False, "page": 0,
         "saved": False, "next": False, "sound": False}
LOG = []
TIMES = []
CAPTIONS = b"WEBVTT\n\n" + b"\n".join(
    b"%02d:%02d:%02d.000 --> %02d:%02d:%02d.900\nAt %d:%02d:%02d\n" % ((s // 3600, s // 60 % 60, s % 60) * 3)
    for s in range(0, 99 * 60))


def png(rgb=(40, 90, 160), w=32, h=18):
    def part(kind, data):
        return (len(data).to_bytes(4, "big") + kind + data
                + zlib.crc32(kind + data).to_bytes(4, "big"))
    rows = (b"\0" + bytes(rgb) * w) * h
    if STATE["page"]:                             # noise: that doesn't get any smaller
        w, h = 160, STATE["page"] * 1000 // 480
        rows = b"".join(b"\0" + os.urandom(w * 3) for _ in range(h))
    return (b"\x89PNG\r\n\x1a\n" + part(b"IHDR", w.to_bytes(4, "big") + h.to_bytes(4, "big")
            + b"\x08\x02\0\0\0") + part(b"IDAT", zlib.compress(rows)) + part(b"IEND", b""))


def film():
    return {
        "Id": FILM_ID, "Name": TITLE, "SortName": TITLE.lower(), "Type": "Movie",
        "MediaType": "Video", "IsFolder": False, "ProductionYear": 2026, "Genres": ["Family"],
        "RunTimeTicks": SECONDS * 10_000_000, "Overview": "A film that needs no internet.",
        "DateCreated": "2026-12-01T00:00:00.0000000Z", "ImageTags": {"Primary": "p"},
        "UserData": {"PlaybackPositionTicks": 0},
        "MediaSources": [{
            "Id": FILM_ID, "Container": "mp4", "Size": len(FILM),
            "Path": "/srv/media/movies/Snowed In.mp4", "RunTimeTicks": SECONDS * 10_000_000,
            "MediaStreams": [{"Type": "Video", "Index": 0,
                              "Codec": "mpeg2video" if STATE["convert"] else "h264", "Width": 640,
                              "Height": 360, "BitRate": STATE["own"], "RealFrameRate": 23.976025},
                             *([{"Type": "Audio", "Index": 1, "Codec": "aac", "BitRate": 128_000,
                                 "Channels": 2}] if STATE["sound"] else [])]}],
    }


def long_film():
    ticks = int(LONG_SECONDS * 10_000_000)
    return {**film(), "Id": LONG_ID, "Name": LONG_TITLE, "SortName": LONG_TITLE.lower(),
            "RunTimeTicks": ticks, "Overview": "A film for a slow connection.",
            "UserData": {"PlaybackPositionTicks": STATE["stopped"] * 10_000_000},
            "MediaSources": [{
                "Id": LONG_ID, "Container": "mpegts", "Size": int(LONG_SECONDS * 9_000_000 / 8),
                "Path": "/srv/media/movies/The Long Way Home.ts", "RunTimeTicks": ticks,
                "MediaStreams": [
                    {"Type": "Video", "Index": 0, "Codec": "mpeg2video", "Width": 1920, "Height": 1080,
                     "BitRate": 8_600_000, "RealFrameRate": 23.976025, "AverageFrameRate": 23.976025},
                    {"Type": "Audio", "Index": 1, "Codec": "ac3", "BitRate": 384_000, "Channels": 6},
                    {"Type": "Subtitle", "Index": 2, "Codec": "subrip", "Language": "eng",
                     "DisplayTitle": "English", "IsTextSubtitleStream": True,
                     "SupportsExternalStream": True}]}]}


FILMS = {FILM_ID: film, LONG_ID: long_film}
LENGTHS = {FILM_ID: SECONDS, LONG_ID: LONG_SECONDS}


def song(item):
    return {
        "Id": item, "Name": SONGS[item], "SortName": SONGS[item].lower(), "Type": "Audio",
        "MediaType": "Audio", "IsFolder": False, "ProductionYear": 2026, "Genres": ["Folk"],
        "Artists": ["The Stand-ins"], "AlbumArtist": "The Stand-ins", "Album": "Made Up",
        "AlbumId": ALBUM, "IndexNumber": int(SONGS[item].split()[-1]),
        "RunTimeTicks": SONG_SECONDS * 10_000_000, "DateCreated": "2026-12-01T00:00:00.0000000Z",
        "ImageTags": {"Primary": "p"}, "UserData": {"PlaybackPositionTicks": 0, "PlayCount": 0},
        "MediaSources": [{
            "Id": item, "Container": "m4a", "Size": len(SAVED if STATE["saved"] else SONG),
            "Path": f"/srv/media/music/{SONGS[item]}.m4a",
            "RunTimeTicks": SONG_SECONDS * 10_000_000,
            "MediaStreams": [{"Type": "Audio", "Index": 0, "Codec": "aac", "BitRate": 127_000,
                              "Channels": 1, "SampleRate": 22_050}]}],
    }


def listed(item):
    """A song as it is in a list: without what is known of its file, but with all the names the
    server has for things, which make a long list a big one."""
    names = [hashlib.md5(f"{item} {n}".encode()).hexdigest() for n in range(3)]
    return {**{k: v for k, v in song(item).items() if k != "MediaSources"},
            "ServerId": SERVER_ID, "ImageTags": {"Primary": names[0]},
            "ImageBlurHashes": {"Primary": {names[0]: names[1][:28]}},
            "ArtistItems": [{"Name": "The Stand-ins", "Id": names[2]}]}


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *_):
        pass

    def send(self, code, body=b"", kind="application/json", extra=()):
        if not isinstance(body, bytes):
            body = json.dumps(body).encode()
            if len(body) > 1000 and "gzip" in (self.headers.get("Accept-Encoding") or ""):
                body, extra = gzip.compress(body), [("Content-Encoding", "gzip")]
        self.send_response(code)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        for k, v in extra:
            self.send_header(k, v)
        self.end_headers()
        if self.command != "HEAD":
            LINE.send(self.goes, body)

    def goes(self, data):
        self.wfile.write(data)
        self.time["sent"] += len(data)

    def answer(self):
        said = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        u = urlparse(self.path)
        q = {k.lower(): v[0] for k, v in parse_qs(u.query).items()}
        p = u.path
        if p.startswith("/test/"):
            return self.test(p, q)
        self.time = {"at": round(time.time(), 3), "until": None, "sent": 0,
                     "what": f"{self.command} {p}", "of": (self.headers.get("Range") or "")[6:],
                     "asked": {k: q[k] for k in ("limit", "parentid", "searchterm") if k in q}}
        TIMES.append(self.time)
        try:
            self.serve(p, q, said)
        finally:
            self.time["until"] = round(time.time(), 3)

    def serve(self, p, q, said):
        LINE.wait(500)
        time.sleep(LINE.trip)
        if p == "/generate_204":
            if not STATE["internet"]:
                self.close_connection = True      # hangs up without an answer
                return
            return self.send(204)
        signed = "Token=" in (self.headers.get("Authorization") or "") or "apikey" in q
        LOG.append(f"{self.command} {p}" + (" +token" if signed else ""))
        if p == "/System/Info/Public":
            # as the real one, it names an address that needs the internet
            return self.send(200, {"Id": SERVER_ID, "ServerName": "stand-in",
                                   "LocalAddress": "https://media.example.invalid"})
        if p == "/Users/AuthenticateByName":
            return self.send(200, {"AccessToken": "test", "ServerId": SERVER_ID,
                                   "User": {"Id": "b" * 32, "Name": "Test"}})
        if re.fullmatch(r"/Items/\w+/Images/.*", p):       # pictures need no sign-in on Jellyfin
            return self.send(200, png(), "image/png")
        if not signed:
            return self.send(401, {})
        m = re.fullmatch(r"/Audio/(\w+)/stream", p)
        if m and m[1] in SONGS:
            if not STATE["songs"]:
                self.close_connection = True      # hangs up without an answer
                return
            return self.file(SAVED if STATE["saved"] else SONG, "audio/mp4")
        if p.startswith("/Videos/") and self.command != "DELETE" and not STATE["films"]:
            self.close_connection = True
            return
        if re.fullmatch(r"/(Videos|Audio)/\w+/stream", p):
            return self.file(FILM, "video/mp4")
        m = re.fullmatch(r"/Videos/(\w+)/hls1/main/(\d+)\.ts", p)
        if m and m[1] in FILMS:
            if STATE["refuse"]:
                return self.send(500, b"Error processing request.", "text/plain")
            return self.piece(int(m[2]), LENGTHS[m[1]], q)
        m = re.fullmatch(r"/Audio/(\w+)/(master\.m3u8|main\.m3u8|hls1/main/(\d+)\.ts)", p)
        if m and m[1] in FILMS:
            return self.sound(m[2], m[3], LENGTHS[m[1]], q)
        if re.fullmatch(r"/Videos/\w+/\w+/Subtitles/.*", p):
            time.sleep(STATE["wait"])
            if STATE["fail"]:
                return self.send(500, b"Error processing request.", "text/plain")
            return self.send(200, CAPTIONS, "text/vtt")
        if p == "/Videos/ActiveEncodings" and self.command == "DELETE":
            CONVERSIONS.stop(q.get("playsessionid", ""))
            return self.send(204)
        if p.startswith("/Items/") and p[7:] in FILMS:
            return self.send(200, FILMS[p[7:]]())
        m = re.fullmatch(r"/Items/(\w+)/Similar", p)
        if m and STATE["next"]:
            other = [f() for of, f in FILMS.items() if of != m[1]]
            return self.send(200, {"Items": other, "TotalRecordCount": len(other)})
        if m and STATE["page"]:
            like = [{**film(), "Id": f"{n:032x}", "Name": f"Like It {n}"} for n in range(1, 11)]
            return self.send(200, {"Items": like, "TotalRecordCount": len(like)})
        if p.startswith("/Items/") and p[7:] in SONGS:
            return self.send(200, song(p[7:]))
        if p == "/Playback/BitrateTest":
            return self.send(200, bytes(int(q.get("size", 1000))), "application/octet-stream")
        if p == "/Items" and q.get("parentid") == ALBUM:
            items = [listed(s) for s in SONGS][:int(q.get("limit", len(SONGS)))]
            return self.send(200, {"Items": items, "TotalRecordCount": len(SONGS)})
        if p == "/Items":
            types = q.get("includeitemtypes", "Movie")
            term = q.get("searchterm", "").lower()
            films = [f() for f in FILMS.values()] if "Movie" in types else []
            items = [f for f in films if term in f["Name"].lower()]
            if "Audio" in types.split(","):
                items += [listed(s) for s in SONGS if term in SONGS[s].lower()]
            return self.send(200, {"Items": items if q.get("limit") != "0" else [],
                                   "TotalRecordCount": len(items)})
        if p.startswith("/Sessions/"):
            m = re.search(rb'"PlaySessionId":\s*"([^"]+)"', said)
            if m:
                CONVERSIONS.playing(m[1].decode())
            return self.send(204)
        return self.send(200, {"Items": [], "TotalRecordCount": 0, "CustomPrefs": {}})

    def test(self, p, q):
        if p == "/test/internet":
            STATE["internet"] = q.get("on") == "1"
        if p in ("/test/songs", "/test/films", "/test/refuse", "/test/convert", "/test/saved",
                 "/test/next", "/test/sound"):
            STATE[p[6:]] = q.get("on") == "1"
        if p == "/test/own":
            STATE["own"] = int(q.get("bps", 100_000))
        if p == "/test/page":
            STATE["page"] = int(q.get("kb", 0))
        if p == "/test/stopped":
            STATE["stopped"] = int(q.get("at", 0))
        if p == "/test/short":
            STATE["short"] = float(q.get("seconds", 0))
        if p == "/test/captions":
            STATE["wait"], STATE["fail"] = float(q.get("wait", 0)), q.get("fail") == "1"
        if p == "/test/pace":
            CONVERSIONS.pace = {int(k): float(v) for k, v in q.items()}
        if p == "/test/line":
            LINE.bps, LINE.trip = int(q.get("bps", LINE.bps)), float(q.get("trip", LINE.trip))
            CONVERSIONS.begin = float(q.get("begin", CONVERSIONS.begin))
            CONVERSIONS.idle = float(q.get("idle", CONVERSIONS.idle))
            return self.plain({"bps": LINE.bps, "trip": LINE.trip})
        if p == "/test/film":
            return self.plain({"pieces": CONVERSIONS.log, "converting": list(CONVERSIONS.all),
                               "stopped": CONVERSIONS.stopped, "runs": CONVERSIONS.runs,
                               "again": CONVERSIONS.again})
        if p == "/test/album":
            for n in range(7, int(q["songs"]) + 1):
                SONGS[hashlib.md5(f"song {n}".encode()).hexdigest()] = f"Test Song {n}"
        if p == "/test/times":
            now, TIMES[:] = TIMES[:], []
            return self.plain(now)
        if p == "/test/log":
            return self.plain("\n".join(LOG).encode(), "text/plain")
        return self.plain(STATE)

    def plain(self, body, kind="application/json"):
        """(to the test itself: not over the slow connection)"""
        body = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(200)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def piece(self, n, seconds, q):
        """A piece of a film, converted as Jellyfin does: it needs the piece's time and length, and
        a name (play session) for each quality."""
        ticks, length = int(q["runtimeticks"]), int(q["actualsegmentlengthticks"])
        if abs(ticks / 1e7 - n * pieces.SECONDS) > 0.02 or abs(length / 1e7 - pieces.SECONDS) > 0.01:
            return self.send(400, b"no piece starts there", "text/plain")
        width, bits = int(q["maxwidth"]), int(q["videobitrate"]) + int(q["audiobitrate"])
        asked = time.time()
        note = {"at": round(asked, 2), "piece": n, "width": width, "bits": bits,
                "session": q["playsessionid"], "took": None}
        CONVERSIONS.log.append(note)
        of = CONVERSIONS.wait(q["playsessionid"], n, width, seconds, STATE["short"])
        body = of and pieces.piece(n, width, bits * 1.05, seconds - STATE["short"], *of)
        if not body:
            return self.send(500, b"Error processing request.", "text/plain")
        self.send(200, body, "video/mp2t")
        note["took"] = round(time.time() - asked, 2)

    def sound(self, what, n, seconds, q):
        """A film's sound alone, as Jellyfin sends it: a list of one list, which names every piece
        with all that was asked for (half a megabyte for the long film), and the pieces."""
        asked = urlparse(self.path).query
        if what == "master.m3u8":
            return self.send(200, (f"#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH={q['audiobitrate']},"
                                   f'CODECS="mp4a.40.2"\nmain.m3u8?{asked}\n').encode(),
                             "application/vnd.apple.mpegurl")
        if what == "main.m3u8":
            length, lines, at = pieces.SOUND_SECONDS, [], 0
            while at < seconds:
                lines.append(f"#EXTINF:{min(length, seconds - at):.6f}, nodesc\n"
                             f"hls1/main/{len(lines)}.ts?{asked}&runtimeTicks={at * 10_000_000}"
                             f"&actualSegmentLengthTicks={length * 10_000_000}\n")
                at += length
            return self.send(200, ("#EXTM3U\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-VERSION:3\n"
                                   f"#EXT-X-TARGETDURATION:{length}\n#EXT-X-MEDIA-SEQUENCE:0\n"
                                   + "".join(lines) + "#EXT-X-ENDLIST\n").encode(),
                             "application/vnd.apple.mpegurl")
        made = CONVERSIONS.wait(q["playsessionid"], int(n), 0, seconds)
        body = made and pieces.sound(int(n), seconds, int(q["audiobitrate"]))
        if not body:
            return self.send(500, b"Error processing request.", "text/plain")
        return self.send(200, body, "video/mp2t")

    def file(self, data, kind):
        m = re.fullmatch(r"bytes=(\d+)-(\d*)", self.headers.get("Range") or "")
        if not m:
            return self.send(200, data, kind, [("Accept-Ranges", "bytes")])
        a = int(m[1])
        b = min(int(m[2] or len(data) - 1), len(data) - 1)
        if a >= len(data):
            return self.send(416, b"", kind, [("Content-Range", f"bytes */{len(data)}")])
        return self.send(206, data[a:b + 1], kind, [
            ("Accept-Ranges", "bytes"), ("Content-Range", f"bytes {a}-{b}/{len(data)}")])

    do_GET = do_HEAD = do_POST = do_DELETE = answer


def discovery(port):
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(("", 7359))
    while True:
        data, who = s.recvfrom(1024)
        LOG.append(f"UDP {data.decode(errors='replace')}")
        s.sendto(json.dumps({"Address": f"http://{who[0]}:{port}", "Id": SERVER_ID,
                             "Name": "stand-in"}).encode(), who)


if __name__ == "__main__":
    PORT = int(sys.argv[1])
    if "--discovery" in sys.argv:
        threading.Thread(target=discovery, args=(PORT,), daemon=True).start()
    print(f"READY {PORT}", flush=True)
    ThreadingHTTPServer(("", PORT), Handler).serve_forever()
