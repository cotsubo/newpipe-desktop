#!/bin/bash
# Start the engine on a throwaway library and check the main calls against live YouTube.
# usage: scripts/smoke-test.sh [path/to/newpipe-desktop.jar]
set -uo pipefail
JAR=${1:-backend/build/dist/newpipe-desktop.jar}
JAVA=${JAVA:-java}
TMP=$(mktemp -d)
trap 'kill $PID 2>/dev/null; rm -rf "$TMP"' EXIT
"$JAVA" -jar "$JAR" --data-dir "$TMP/data" --port 0 --no-stdin-watch > "$TMP/out" 2> "$TMP/err" &
PID=$!
for i in $(seq 1 60); do grep -q NPD_READY "$TMP/out" && break; sleep 0.5; done
B=$(awk '/NPD_READY/{print $2}' "$TMP/out")
[ -n "$B" ] || { echo "engine did not start"; cat "$TMP/err"; exit 1; }
fail=0
check() {  # name, path, python expression on d that must be true
  if curl -fsS "$B$2" | python3 -c "import json,sys; d=json.load(sys.stdin); sys.exit(0 if ($3) else 1)" 2>/dev/null; then
    echo "ok    $1"
  else
    echo "FAIL  $1"; fail=1
  fi
}
V=https%3A%2F%2Fwww.youtube.com%2Fwatch%3Fv%3DjNQXAC9IVRw
check "search"        "api/search?q=me%20at%20the%20zoo"    "len(d['items']) > 3"
check "video details" "api/stream?url=$V"                    "d['title'] and d['player'].get('dash')"
check "comments"      "api/comments?url=$V"                  "len(d['items']) > 0"
check "channel"       "api/channel?url=https%3A%2F%2Fwww.youtube.com%2F%40jawed" "d['name'] and 'videos' in d['tabs']"
check "suggestions"   "api/suggest?q=blender"                "len(d['remote']) > 0"
M=$(curl -fsS "${B}api/stream?url=$V" | python3 -c "import json,sys; print(json.load(sys.stdin)['player']['dash'])")
U=$(curl -fsS "$B$M" | grep -o '<BaseURL>[^<]*' | head -1 | sed 's/<BaseURL>//; s/&amp;/\&/g')
ORIGIN=$(echo "$B" | cut -d/ -f1-3)
code=$(curl -s -o /dev/null -w '%{http_code}' -H 'Range: bytes=0-1000' "$ORIGIN$U")
if [ "$code" = 206 ]; then echo "ok    video bytes"; else echo "FAIL  video bytes (HTTP $code)"; fail=1; fi
# the Internet Archive (as in NewPipe Sync), and Home Media answering while not signed in
IA=https%3A%2F%2Farchive.org%2Fdetails%2FTheGoat
check "archive films"  "api/kiosk?service=archive&id=Feature%20films" "len(d['items']) > 5"
check "archive film"   "api/stream?url=$IA"                   "d['title'] and d['player']['sources']"
check "archive search" "api/search?service=archive&q=chaplin" "len(d['items']) > 3 and d['filters']"
check "home media"     "api/home"                             "d['signedIn'] in (True, False) and d['kiosks']"
F=$(curl -fsS "${B}api/stream?url=$IA" | python3 -c "import json,sys; print(json.load(sys.stdin)['player']['sources'][0]['url'])")
code=$(curl -s -o /dev/null -w '%{http_code}' -H 'Range: bytes=0-1000' "$B$F")
if [ "$code" = 206 ]; then echo "ok    archive film bytes"; else echo "FAIL  archive film bytes (HTTP $code)"; fail=1; fi
# YouTube lets some sessions play only the first minute of a video (NewPipe issue 13824): every
# fresh lookup of a long video must still be served two minutes in.
LONG=https%3A%2F%2Fwww.youtube.com%2Fwatch%3Fv%3DPg3o2jN8bnw
past=0
for i in 1 2 3 4 5 6; do
  M=$(curl -fsS "${B}api/stream?fresh=1&url=$LONG" | python3 -c "import json,sys; print(json.load(sys.stdin)['player']['dash'])")
  A=$(curl -fsS "$B$M" | grep -o '<BaseURL>[^<]*s=140[^<]*' | head -1 | sed 's/<BaseURL>//; s/&amp;/\&/g')
  c=$(curl -s -o /dev/null -w '%{http_code}' -H 'Range: bytes=2000000-2016383' "$ORIGIN$A")
  [ "$c" = 206 ] && past=$((past + 1))
done
if [ "$past" = 6 ]; then echo "ok    past the first minute (6 of 6 lookups)"; else echo "FAIL  past the first minute ($past of 6 lookups)"; fail=1; fi
exit $fail
