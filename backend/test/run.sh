#!/bin/bash
# Checks the desktop engine's own Home Media logic (what its player is offered of an item), how films
# follow the connection (played over made-up ones; the phone uses the same rules), its own
# part of Find torrents (sources, rules, what it refuses) and of the music player (your songs from
# the library, what it keeps, what its pages show), that the queue's next songs load ahead, that a
# song that is started goes before all else, what Home Media says when macOS keeps it off the home
# network, and that YouTube is reached past a VPN whose address it refuses, without the internet.
# Needs the engine jar: ./gradlew :backend:fatJar
set -euo pipefail
cd "$(dirname "$0")/../.."
JAR=backend/build/dist/newpipe-desktop.jar
[ -f "$JAR" ] || ./gradlew --console=plain -q :backend:fatJar
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
javac -nowarn -d "$OUT" -cp "$JAR" backend/test/npd/HomeMediaTest.java backend/test/npd/TorrentsTest.java \
  backend/test/npd/MusicLibraryTest.java backend/test/npd/AheadTest.java backend/test/npd/RouteTest.java \
  backend/test/npd/PlayFirstTest.java backend/test/npd/LocalNetworkTest.java backend/test/org/schabi/newpipe/extractor/services/home/FilmTest.java
# (at the same time: they share nothing)
PIDS=()
for T in npd.HomeMediaTest npd.TorrentsTest npd.MusicLibraryTest npd.AheadTest npd.RouteTest npd.PlayFirstTest npd.LocalNetworkTest \
  org.schabi.newpipe.extractor.services.home.FilmTest; do
  java -cp "$OUT:$JAR" "$T" > "$OUT/${T##*.}.log" 2>&1 &
  PIDS+=($!)
done
FAILED=0
for P in "${PIDS[@]}"; do wait "$P" || FAILED=1; done
cat "$OUT"/*Test.log
exit "$FAILED"
