"""Fake torrent sites for testing Find torrents (and Torrent Finder, the app it comes from).

    python3 server.py PORT      serves android/torrents-test/fixtures on 127.0.0.1:PORT
"""
import hashlib
import os
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

HERE = os.path.dirname(os.path.abspath(__file__))
FIX = os.path.join(HERE, "fixtures")


def bencode(v):
    if isinstance(v, int):
        return b"i%de" % v
    if isinstance(v, str):
        v = v.encode()
    if isinstance(v, bytes):
        return b"%d:%s" % (len(v), v)
    if isinstance(v, list):
        return b"l" + b"".join(bencode(x) for x in v) + b"e"
    if isinstance(v, dict):
        return b"d" + b"".join(bencode(k) + bencode(v[k]) for k in sorted(v)) + b"e"
    raise TypeError(v)


def torrent(name, size):
    info = {"name": name, "length": size, "piece length": 262144, "pieces": b"\x00" * 20}
    return bencode({"announce": "udp://tracker.example:1337/announce",
                    "announce-list": [["udp://tracker.example:1337/announce"], ["udp://two.example:80"]],
                    "info": info})


# what a Pirate Bay-style search service (q.php) answers when nothing matches
NO_RESULTS = ('[{"id":"0","name":"No results returned","info_hash":"0000000000000000000000000000000000000000",'
              '"leechers":"0","seeders":"0","num_files":"0","size":"0","username":"","added":"0",'
              '"status":"member","category":"0","imdb":"","total_found":"1"}]')

TORRENTS = {
    "/download/103/file.torrent": torrent("Living Dead Documentary", 367001600),
    "/files/metropolis.torrent": torrent("Metropolis (1927)", 123456789),
    "/files/else.torrent": torrent("Something Else", 1000),
}


class H(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def send(self, code, body, ctype="text/html; charset=utf-8", headers=()):
        if isinstance(body, str):
            body = body.encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        for k, v in headers:
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(body)

    def page(self, name, ctype="text/html; charset=utf-8"):
        with open(os.path.join(FIX, name), "r", encoding="utf-8") as f:
            text = f.read().replace("HOST", self.headers.get("Host"))
        self.send(200, text, ctype)

    def do_GET(self):
        p = urlparse(self.path)
        path = p.path
        if path == "/tablesite/search":
            return self.page("table.html")
        if path == "/divsite/search":
            return self.page("divs.html")
        if path == "/listing/search":
            return self.page("listing.html")
        if path == "/listing/t/1":
            return self.page("detail1.html")
        if path == "/listing/t/2":
            return self.page("detail2.html")
        if path == "/listing/t/3":
            return self.send(200, "<html><body><p>Nothing here</p></body></html>")
        if path == "/dl/2":
            return self.send(302, "", headers=[("Location", "magnet:?xt=urn:btih:"
                                                + "2" * 40 + "&dn=Caligari.Remaster")])
        if path == "/dl/9":
            return self.send(302, "", headers=[("Location", "magnet:?xt=urn:btih:" + "9" * 40)])
        if path in TORRENTS:
            return self.send(200, TORRENTS[path], "application/x-bittorrent")
        if path == "/torznab/api":
            return self.page("torznab.xml", "application/rss+xml; charset=utf-8")
        if path == "/rss":
            return self.page("rss.xml", "application/xml")
        if path == "/blocked/search":
            return self.send(403, "<html>Checking your browser</html>")
        if path == "/json/search":
            return self.send(200, "{}", "application/json")
        if path == "/osd/":
            return self.page("osd.html")
        if path == "/osd/opensearch.xml":
            return self.page("opensearch.xml", "application/opensearchdescription+xml")
        if path == "/form/":
            return self.page("form.html")
        # sites built like The Pirate Bay: the page's script reads a search service (q.php)
        if path == "/tpbclone/":
            return self.page("tpbclone.html")
        if path == "/tpbclone/static/main.js":
            return self.page("tpbclone.js", "application/javascript")
        if path == "/tpbinline/":
            return self.page("tpbinline.html")
        if path in ("/tpbapi/q.php", "/tpbinline/q.php"):
            if "night" in parse_qs(p.query).get("q", [""])[0].lower():
                return self.page("tpb-results.json", "application/json")
            return self.send(200, NO_RESULTS, "application/json")
        return self.send(404, "not found")


if __name__ == "__main__":
    ThreadingHTTPServer(("127.0.0.1", int(sys.argv[1])), H).serve_forever()
