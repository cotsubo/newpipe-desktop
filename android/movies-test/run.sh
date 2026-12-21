#!/bin/bash
# The Movies category's layout (android/extractor/home/.../MovieShelf.java) on a computer: series
# grouped (two or more of a collection), one-offs left alone, categories (Kids & family, genres)
# and orders (A–Z, recently added, year, rating); and the name a film is filed under when it
# is moved to Movies by hand (MovieNames.java).
#
#   android/movies-test/run.sh
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
JAVAC=$(command -v javac || true)
[ -x /opt/homebrew/opt/openjdk@21/bin/javac ] && JAVAC=/opt/homebrew/opt/openjdk@21/bin/javac
JAVA=${JAVAC%javac}java
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
"$JAVAC" -encoding UTF-8 -d "$WORK" \
  "$ROOT/android/extractor/home/org/schabi/newpipe/extractor/services/home/MovieShelf.java" \
  "$ROOT/android/extractor/home/org/schabi/newpipe/extractor/services/home/MovieNames.java" \
  "$HERE/MovieShelfTest.java"
"$JAVA" -cp "$WORK" org.schabi.newpipe.extractor.services.home.MovieShelfTest
