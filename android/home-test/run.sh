#!/bin/bash
# Which way Home Media reaches the family's server (android/extractor/home/.../HomeNetwork.java and
# HomeMediaConfig.java, shared by the phone and the Mac), on a computer with made-up servers: the
# home network first, no difference when the internet goes out, Tailscale when away. And what the
# phone is offered of a song there (HomeStreamExtractor.java): the file itself, not a converted copy.
# And lists longer than one page, read to their end (HomePlaylistExtractor.java). And a song's file
# in the order that starts soonest, without its cover, for the phone's player (HomeSongFile.java).
#
#   android/home-test/run.sh [engine jar]     (default: built by ./gradlew :backend:fatJar)
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
JAR=${1:-$ROOT/backend/build/dist/newpipe-desktop.jar}
JAVAC=$(command -v javac || true)
[ -x /opt/homebrew/opt/openjdk@21/bin/javac ] && JAVAC=/opt/homebrew/opt/openjdk@21/bin/javac
JAVA=${JAVAC%javac}java
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
"$JAVAC" -encoding UTF-8 -nowarn -cp "$JAR" -d "$WORK" "$HERE/HomeNetworkTest.java" \
  "$HERE/HomeSongTest.java" "$HERE/HomeSongFileTest.java" "$HERE/HomeListTest.java"
"$JAVA" -cp "$WORK:$JAR" org.schabi.newpipe.extractor.services.home.HomeSongTest
"$JAVA" -cp "$WORK:$JAR" org.schabi.newpipe.extractor.services.home.HomeSongFileTest
"$JAVA" -cp "$WORK:$JAR" org.schabi.newpipe.extractor.services.home.HomeListTest
"$JAVA" -cp "$WORK:$JAR" org.schabi.newpipe.extractor.services.home.HomeNetworkTest
