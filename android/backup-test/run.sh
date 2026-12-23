#!/bin/bash
# Moving a phone with one file (android/app/.../backup: PrefTypes, BackupData) on a computer:
# NewPipe's settings come back from an export as the kinds of number they were (NewPipe's own
# import loses the decimals: playback speed, pitch), and NewPipe Sync's own data goes into the
# export and onto another phone as it should (never the Home Media sign-in or the pairing).
#
#   android/backup-test/run.sh [JAR]
#
# JAR: any jar with nanojson in it, the JSON library NewPipe reads and writes its export with:
# the Mac app's (backend/build/dist/newpipe-desktop.jar, or
# /Applications/NewPipe.app/Contents/Resources/newpipe-desktop.jar).
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
JAR=${1:-}
for j in "$JAR" "$ROOT/backend/build/dist/newpipe-desktop.jar" \
         /Applications/NewPipe.app/Contents/Resources/newpipe-desktop.jar; do
  if [ -n "$j" ] && [ -f "$j" ]; then JAR=$j; break; fi
done
[ -f "$JAR" ] || { echo "No jar with nanojson (build the Mac app: ./gradlew :backend:fatJar)" >&2; exit 1; }
JAVAC=$(command -v javac || true)
[ -x /opt/homebrew/opt/openjdk@21/bin/javac ] && JAVAC=/opt/homebrew/opt/openjdk@21/bin/javac
JAVA=${JAVAC%javac}java
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
SRC="$ROOT/android/app/src/main/java/org/schabi/newpipe/backup"
# (the music player's log is read and written by the code it shares with the computer: sync/)
"$JAVAC" -encoding UTF-8 -Xlint:all -Werror -d "$WORK" -cp "$JAR" \
  "$ROOT/sync/java/npd/sync/MusicLog.java" "$ROOT/sync/java/npd/sync/Crypto.java" \
  "$SRC/PrefTypes.java" "$SRC/BackupData.java" "$HERE/BackupTest.java"
"$JAVA" -cp "$WORK:$JAR" org.schabi.newpipe.backup.BackupTest
