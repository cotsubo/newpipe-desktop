#!/bin/bash
# Find torrents' search engine (android/app/.../torrents) against fake torrent sites (server.py,
# fixtures/), checked against the answers Torrent Finder itself gives (expected.json).
#
#   android/torrents-test/run.sh [JAR]
#
# JAR: any jar with Jsoup and nanojson in it: the Mac app's (backend/build/dist/newpipe-desktop.jar,
# or /Applications/NewPipe.app/Contents/Resources/newpipe-desktop.jar). To make expected.json
# again from Torrent Finder's own code: python3 -I reference.py PATH/TO/torrent-finder BASE_URL
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
JAR=${1:-}
for j in "$JAR" "$ROOT/backend/build/dist/newpipe-desktop.jar" \
         /Applications/NewPipe.app/Contents/Resources/newpipe-desktop.jar; do
  if [ -n "$j" ] && [ -f "$j" ]; then JAR=$j; break; fi
done
[ -f "$JAR" ] || { echo "No jar with Jsoup and nanojson (build the Mac app: ./gradlew :backend:fatJar)" >&2; exit 1; }
JAVAC=$(command -v javac || true)
[ -x /opt/homebrew/opt/openjdk@21/bin/javac ] && JAVAC=/opt/homebrew/opt/openjdk@21/bin/javac
JAVA=${JAVAC%javac}java
WORK=$(mktemp -d)
trap 'kill $SERVER 2>/dev/null || true; wait $SERVER 2>/dev/null || true; rm -rf "$WORK"' EXIT
SRC="$ROOT/android/app/src/main/java/org/schabi/newpipe/torrents"
"$JAVAC" -encoding UTF-8 -nowarn -d "$WORK/classes" -cp "$JAR" "$SRC/TorrentResult.java" \
  "$SRC/Matching.java" "$SRC/FinderSettings.java" "$SRC/Web.java" "$SRC/PirateBay.java" \
  "$SRC/Sources.java" "$SRC/Finder.java" "$HERE/FinderTest.java" "$HERE/PirateBayTest.java" 2>&1 \
  | grep -v "^Note:" || true
PORT=$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1])')
python3 -I "$HERE/server.py" "$PORT" &
SERVER=$!
for _ in $(seq 50); do curl -s "http://127.0.0.1:$PORT/form/" > /dev/null && break; sleep 0.1; done
"$JAVA" -cp "$WORK/classes:$JAR" org.schabi.newpipe.torrents.FinderTest "$HERE/cases.json" \
  "http://127.0.0.1:$PORT" > "$WORK/actual.json"
python3 -I "$HERE/compare.py" "$HERE/expected.json" "$WORK/actual.json"
# sites built like The Pirate Bay (Torrent Finder reads them with a qBittorrent plugin instead)
"$JAVA" -cp "$WORK/classes:$JAR" org.schabi.newpipe.torrents.PirateBayTest "http://127.0.0.1:$PORT"
