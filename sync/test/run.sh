#!/bin/bash
# Phone sync tests. First the music player's log on made-up devices (what it keeps, and how
# phones and a computer come to hold the same plays and genre choices); then end to end: a test
# library for the Mac, the Mac's engine on it, and fake phones running the real phone-side sync
# code. Nothing touches your own library.
#   sync/test/run.sh                 (builds the engine first)
#   sync/test/run.sh path/to/newpipe-desktop.jar
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
if [ $# -ge 1 ]; then
  JAR=$1
else
  (cd "$ROOT" && ./gradlew -q :backend:fatJar)
  JAR=$ROOT/backend/build/dist/newpipe-desktop.jar
fi
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
javac -encoding UTF-8 -cp "$JAR" -d "$WORK/classes" "$ROOT/sync/test/SyncTest.java" \
  "$ROOT/sync/test/MusicLogTest.java"
java -cp "$JAR:$WORK/classes" MusicLogTest
java -cp "$JAR:$WORK/classes" SyncTest "$JAR" "$WORK" "$ROOT/backend/src/main/resources/npd/schema.sql"
