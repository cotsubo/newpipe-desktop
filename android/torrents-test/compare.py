"""Compares Find torrents' answers (FinderTest.java) with Torrent Finder's (expected.json).

    python3 -I compare.py expected.json actual.json      exit 0 when they agree
"""
import json
import sys

FIELDS = ("title", "magnet", "torrent_url", "page_url", "size", "seeders", "leechers",
          "infohash", "match", "eligible", "prefer")
# Messages that say the same thing differently on the phone (no qBittorrent plugins there)
SAME_ERRORS = {"The site refused the request (HTTP 403)": "The site refused the request (HTTP 403)"}

exp = json.load(open(sys.argv[1], encoding="utf-8"))
act = json.load(open(sys.argv[2], encoding="utf-8"))
problems = []


def same_error(a, b):
    return a.split(".")[0] == b.split(".")[0]


for e, a in zip(exp["searches"], act["searches"]):
    name = e["name"]
    if "error" in e or "error" in a:
        if not ("error" in e and "error" in a and same_error(e["error"], a["error"])):
            problems.append(f"{name}: error {e.get('error')!r} vs {a.get('error')!r}")
        continue
    if e["hidden"] != a["hidden"]:
        problems.append(f"{name}: hidden {e['hidden']} vs {a['hidden']}")
    if len(e["results"]) != len(a["results"]):
        problems.append(f"{name}: {len(e['results'])} results vs {len(a['results'])}")
    for i, (er, ar) in enumerate(zip(e["results"], a["results"])):
        for f in FIELDS:
            ev, av = er.get(f), ar.get(f)
            if isinstance(ev, float) or isinstance(av, float):
                if ev is None or av is None or abs(float(ev) - float(av)) > 1e-6:
                    problems.append(f"{name} #{i} {f}: {ev!r} vs {av!r}")
            elif ev != av:
                problems.append(f"{name} #{i} {f}: {ev!r} vs {av!r}")
for e, a in zip(exp["detect"], act["detect"]):
    for f in ("url", "name", "error"):
        if (e.get(f) or "") != (a.get(f) or ""):
            problems.append(f"detect {e['path']} {f}: {e.get(f)!r} vs {a.get(f)!r}")
for e, a in zip(exp.get("torrents", []), act.get("torrents", [])):
    for f in ("infohash", "name", "magnet"):
        if (e.get(f) or "") != (a.get(f) or ""):
            problems.append(f"torrent {e['path']} {f}: {e.get(f)!r} vs {a.get(f)!r}")
    if ("error" in e) != ("error" in a):
        problems.append(f"torrent {e['path']} error: {e.get('error')!r} vs {a.get('error')!r}")

total = sum(len(s.get("results", [])) for s in exp["searches"])
if problems:
    print(f"{len(problems)} differences:")
    print("\n".join("  " + p for p in problems))
    sys.exit(1)
print(f"Same answers: {len(exp['searches'])} searches ({total} results), "
      f"{len(exp['detect'])} search-address detections, {len(exp.get('torrents', []))} torrent links.")
