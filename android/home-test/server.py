#!/usr/bin/env python3
"""
A stand-in for the family's Jellyfin server, with one film, to see Home Media work through an
internet outage without the real server: for the emulator test (phone.sh) and for the Mac's
window. It also plays "the internet" for the devices' own checks (GET /generate_204), which
/test/internet?on=0 takes away.

    python3 android/home-test/server.py PORT [--discovery]

/test/log lists the requests so far (one per line; with "+token" when signed in).
"""
import json
import pathlib
import re
import socket
import sys
import threading
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

HERE = pathlib.Path(__file__).resolve().parent
FILM = (HERE / "film.mp4").read_bytes()
SERVER_ID = "0123456789abcdef0123456789abcdef"
FILM_ID = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
TITLE = "Snowed In"
SECONDS = 40
STATE = {"internet": True}
LOG = []


def png(rgb=(40, 90, 160), w=32, h=18):
    def part(kind, data):
        return (len(data).to_bytes(4, "big") + kind + data
                + zlib.crc32(kind + data).to_bytes(4, "big"))
    row = b"\0" + bytes(rgb) * w
    return (b"\x89PNG\r\n\x1a\n" + part(b"IHDR", w.to_bytes(4, "big") + h.to_bytes(4, "big")
            + b"\x08\x02\0\0\0") + part(b"IDAT", zlib.compress(row * h)) + part(b"IEND", b""))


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
            "MediaStreams": [{"Type": "Video", "Index": 0, "Codec": "h264", "Width": 640,
                              "Height": 360, "BitRate": 100_000}]}],
    }


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *_):
        pass

    def send(self, code, body=b"", kind="application/json", extra=()):
        if not isinstance(body, bytes):
            body = json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        for k, v in extra:
            self.send_header(k, v)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def answer(self):
        self.rfile.read(int(self.headers.get("Content-Length") or 0))
        u = urlparse(self.path)
        q = {k.lower(): v[0] for k, v in parse_qs(u.query).items()}
        p = u.path
        if p == "/generate_204":
            if not STATE["internet"]:
                self.close_connection = True      # hangs up without an answer
                return
            return self.send(204)
        if p == "/test/internet":
            STATE["internet"] = q.get("on") == "1"
            return self.send(200, STATE)
        if p == "/test/log":
            return self.send(200, "\n".join(LOG).encode(), "text/plain")
        signed = "Token=" in (self.headers.get("Authorization") or "") or "apikey" in q
        LOG.append(f"{self.command} {p}" + (" +token" if signed else ""))
        if p == "/System/Info/Public":
            # as the real one, it names an address that needs the internet
            return self.send(200, {"Id": SERVER_ID, "ServerName": "stand-in",
                                   "LocalAddress": "https://media.example.invalid"})
        if re.fullmatch(r"/Items/\w+/Images/.*", p):       # pictures need no sign-in on Jellyfin
            return self.send(200, png(), "image/png")
        if not signed:
            return self.send(401, {})
        if re.fullmatch(r"/(Videos|Audio)/\w+/stream", p):
            return self.film()
        if p == f"/Items/{FILM_ID}":
            return self.send(200, film())
        if p == "/Playback/BitrateTest":
            return self.send(200, bytes(int(q.get("size", 1000))), "application/octet-stream")
        if p == "/Items":
            types = q.get("includeitemtypes", "Movie")
            term = q.get("searchterm", "").lower()
            items = [film()] if "Movie" in types and term in TITLE.lower() else []
            return self.send(200, {"Items": items if q.get("limit") != "0" else [],
                                   "TotalRecordCount": len(items)})
        if p.startswith("/Sessions/"):
            return self.send(204)
        return self.send(200, {"Items": [], "TotalRecordCount": 0, "CustomPrefs": {}})

    def film(self):
        m = re.fullmatch(r"bytes=(\d+)-(\d*)", self.headers.get("Range") or "")
        if not m:
            return self.send(200, FILM, "video/mp4", [("Accept-Ranges", "bytes")])
        a = int(m[1])
        b = min(int(m[2] or len(FILM) - 1), len(FILM) - 1)
        if a >= len(FILM):
            return self.send(416, b"", "video/mp4", [("Content-Range", f"bytes */{len(FILM)}")])
        return self.send(206, FILM[a:b + 1], "video/mp4", [
            ("Accept-Ranges", "bytes"), ("Content-Range", f"bytes {a}-{b}/{len(FILM)}")])

    do_GET = do_HEAD = do_POST = answer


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
