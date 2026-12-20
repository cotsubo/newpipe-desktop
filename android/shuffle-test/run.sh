#!/bin/bash
# Smart shuffle's order (android/app/.../shuffle/SmartOrder.java) on a computer: every song once,
# no artist twice in a row when the list allows it, songs just played last.
#
#   android/shuffle-test/run.sh
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
JAVAC=$(command -v javac || true)
[ -x /opt/homebrew/opt/openjdk@21/bin/javac ] && JAVAC=/opt/homebrew/opt/openjdk@21/bin/javac
JAVA=${JAVAC%javac}java
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
"$JAVAC" -encoding UTF-8 -d "$WORK" \
  "$ROOT/android/app/src/main/java/org/schabi/newpipe/shuffle/SmartOrder.java" \
  "$HERE/SmartOrderTest.java"
"$JAVA" -cp "$WORK" org.schabi.newpipe.shuffle.SmartOrderTest
