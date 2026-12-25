#!/bin/bash
# The music player's sorting and mixes (android/app/.../music: MusicGenres, MusicSeasons,
# MusicPatterns, MusicMix, MusicRadio) on a computer: genres and what is music, holidays in their season,
# mixes that keep to one mood and move between genres that sound alike, and which songs you don't
# have the radio takes and where in the queue they go.
#
#   android/music-test/run.sh
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
JAVAC=$(command -v javac || true)
[ -x /opt/homebrew/opt/openjdk@21/bin/javac ] && JAVAC=/opt/homebrew/opt/openjdk@21/bin/javac
JAVA=${JAVAC%javac}java
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
MUSIC="$ROOT/android/app/src/main/java/org/schabi/newpipe/music"
"$JAVAC" -encoding UTF-8 -d "$WORK" \
  "$ROOT/sync/java/npd/shuffle/SmartOrder.java" \
  "$MUSIC/MusicSong.java" "$MUSIC/MusicGenres.java" "$MUSIC/MusicSeasons.java" \
  "$MUSIC/MusicPatterns.java" "$MUSIC/MusicMix.java" "$MUSIC/MusicRadio.java" \
  "$HERE/MusicTest.java"
"$JAVA" -cp "$WORK" org.schabi.newpipe.music.MusicTest
