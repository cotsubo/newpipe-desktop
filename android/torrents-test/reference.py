"""Runs the test cases through Torrent Finder itself (the Python app Find torrents is ported
from) and prints the results as JSON: the expected answers for FinderTest.java.

    python3 -I reference.py PATH/TO/torrent-finder BASE_URL > expected.json
"""
import json
import os
import sys

sys.path.insert(0, sys.argv[1])
from torrent_finder import fetch, matching, sources  # noqa: E402

BASE = sys.argv[2].rstrip("/")
fetch.set_delay(0)
HERE = os.path.dirname(os.path.abspath(__file__))
with open(os.path.join(HERE, "cases.json"), encoding="utf-8") as f:
    CASES = json.load(f)


def settings(case):
    s = {"min_match": 1.0, "max_follow": 8, "min_seeders": 0, "max_size_gb": 0,
         "prefer_words": "", "exclude_words": ""}
    for k in ("min_match", "prefer_words", "exclude_words", "min_seeders"):
        if k in case:
            s[k] = case[k]
    return s


def row(r):
    return {"title": r["title"], "magnet": r["magnet"], "torrent_url": r["torrent_url"].replace(BASE, "BASE"),
            "page_url": r["page_url"].replace(BASE, "BASE"), "size": r["size"], "seeders": r["seeders"],
            "leechers": r["leechers"], "infohash": r["infohash"], "match": r.get("match"),
            "eligible": r.get("eligible"), "prefer": r.get("prefer")}


out = {"searches": [], "detect": []}
for case in CASES["searches"]:
    src = {"name": case["name"], "type": "web", "url": BASE + case["url"], "enabled": True}
    s = settings(case)
    try:
        found = sources.search_source(src, case["query"], s)
        ranked, hidden = matching.rank(found, case["query"], s)
        out["searches"].append({"name": case["name"], "hidden": hidden,
                                "results": [row(r) for r in ranked]})
    except sources.SourceError as e:
        out["searches"].append({"name": case["name"], "error": str(e)})
for path in CASES["detect"]:
    try:
        d = sources.detect_search(BASE + path)
        out["detect"].append({"path": path, "url": d["url"].replace(BASE, "BASE"),
                              "name": d.get("name", ""), "note": d.get("note", "")})
    except sources.SourceError as e:
        out["detect"].append({"path": path, "error": str(e)})
out["torrents"] = []
for path in CASES["torrents"]:
    try:
        kind, data = fetch.fetch_torrent(BASE + path)
        if kind == "magnet":
            out["torrents"].append({"path": path, "magnet": data})
        else:
            ih, name = fetch.torrent_meta(data)
            out["torrents"].append({"path": path, "infohash": ih, "name": name})
    except fetch.FetchError as e:
        out["torrents"].append({"path": path, "error": str(e)})
print(json.dumps(out, indent=1, sort_keys=True))
