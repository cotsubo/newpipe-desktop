#!/bin/bash
# Old and new together. The phone app and the computer app are never updated at the same moment,
# so each has to go on syncing with the last version of the other:
#
#  1. an older NewPipe Sync (its sync code as it was released) with this computer app: its own
#     test of that day passes, whole, and the computer's music player's log is never touched;
#  2. this NewPipe Sync with an older computer app (a released engine): subscriptions and
#     playlists sync as they always did, nothing of the music goes either way, nothing fails;
#     and once the computer is updated (this engine on the same data), the music goes along.
#
#   sync/test/old-peers.sh NEW_JAR [OLD_JAR]
#
# NEW_JAR: this version's engine (./gradlew :backend:fatJar → backend/build/dist/newpipe-desktop.jar).
# OLD_JAR: an older engine; without it, NewPipe Desktop $OLD_DESKTOP's is taken from its release.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
JAR=$(cd "$(dirname "$1")" && pwd)/$(basename "$1")
OLD_PHONE=${OLD_PHONE:-android-v0.29.3-sync.22}     # (the sync code of sync.20 is the same)
OLD_DESKTOP=${OLD_DESKTOP:-1.5.0}                   # (1.3.0's sync code differs in names only)
SCHEMA=$ROOT/backend/src/main/resources/npd/schema.sql
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

echo "=== 1. NewPipe Sync as of $OLD_PHONE with this computer app"
git -C "$ROOT" rev-parse -q --verify "refs/tags/$OLD_PHONE" > /dev/null \
  || git -C "$ROOT" fetch -q --depth 1 origin "refs/tags/$OLD_PHONE:refs/tags/$OLD_PHONE"
mkdir -p "$WORK/old" "$WORK/old-classes" "$WORK/run1"
git -C "$ROOT" archive "$OLD_PHONE" sync/java sync/test/SyncTest.java | tar -x -C "$WORK/old"
# (its sources come first, so the phone side is its own code; nanojson and SQLite are the jar's)
javac -nowarn -encoding UTF-8 -cp "$JAR" -d "$WORK/old-classes" \
  $(find "$WORK/old/sync/java" -name '*.java') "$WORK/old/sync/test/SyncTest.java"
java -cp "$WORK/old-classes:$JAR" SyncTest "$JAR" "$WORK/run1" "$SCHEMA" | tee "$WORK/run1.log" | grep -v "^  ok" || true
grep -q "^ALL PASSED" "$WORK/run1.log" || { echo "FAILED: the older NewPipe Sync does not sync with this computer app"; exit 1; }
if [ -e "$WORK/run1/mac/music" ]; then
  echo "FAILED: the computer's music player's log was touched by a phone that knows nothing of it"; exit 1
fi
echo "  ok    the computer kept no music for it"

if [ $# -ge 2 ]; then
  echo "=== 2. this NewPipe Sync with an older computer app ($(basename "$2"))"
  OLD=$2
else
  echo "=== 2. this NewPipe Sync with NewPipe Desktop $OLD_DESKTOP"
  mkdir -p "$WORK/deb"
  curl -fsSL --retry 3 -o "$WORK/deb/old.deb" \
    "https://github.com/cotsubo/newpipe-desktop/releases/download/v$OLD_DESKTOP/newpipe-desktop_${OLD_DESKTOP}_all.deb"
  (cd "$WORK/deb" && ar x old.deb && tar -xf data.tar.* ./usr/share/newpipe-desktop/newpipe-desktop.jar)
  OLD=$WORK/deb/usr/share/newpipe-desktop/newpipe-desktop.jar
fi
mkdir -p "$WORK/classes" "$WORK/run2"
javac -nowarn -encoding UTF-8 -cp "$JAR" -d "$WORK/classes" "$ROOT/sync/test/SyncTest.java" \
  "$ROOT/sync/test/OldComputerTest.java"
java -cp "$JAR:$WORK/classes" OldComputerTest "$OLD" "$JAR" "$WORK/run2" "$SCHEMA"
