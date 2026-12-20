#!/bin/bash
# Saving to Home Media's bars (android/app/.../homemedia/SaveProgress.java) on a computer: what
# the laptop writes (real entries from 2026-12-20, and the fuller ones newer laptops add) and what
# the phone sent become the right rows, in the right order, with the right bars.
#
#   android/saves-test/run.sh
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
JAVAC=$(command -v javac || true)
[ -x /opt/homebrew/opt/openjdk@21/bin/javac ] && JAVAC=/opt/homebrew/opt/openjdk@21/bin/javac
JAVA=${JAVAC%javac}java
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
"$JAVAC" -encoding UTF-8 -d "$WORK" \
  "$ROOT/android/app/src/main/java/org/schabi/newpipe/homemedia/SaveProgress.java" \
  "$HERE/SaveProgressTest.java"
"$JAVA" -cp "$WORK" org.schabi.newpipe.homemedia.SaveProgressTest
