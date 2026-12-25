#!/bin/bash
# What the phone's extractor makes of the answers that YouTube gives an address it refuses, on a
# computer: the real extractor with our patches (android/extractor/*.patch) and a made-up YouTube.
# (On the desktop the same is Route.java's part: backend/test/npd/RouteTest.java.)
#
#   android/vpn-test/answers.sh [engine jar]     (default: built by ./gradlew :backend:fatJar)
#
# The jar has the extractor as released; the files that the patches change are compiled anew.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
JAR=${1:-$ROOT/backend/build/dist/newpipe-desktop.jar}
JAVAC=$(command -v javac || true)
[ -x /opt/homebrew/opt/openjdk@21/bin/javac ] && JAVAC=/opt/homebrew/opt/openjdk@21/bin/javac
JAVA=${JAVAC%javac}java
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
VERSION=$(sed -n 's/^extractor_tag=//p' "$ROOT/android/upstream.properties")
[ -n "$VERSION" ] || VERSION=$(sed -n 's/.*NewPipeExtractor:\([^"]*\)".*/\1/p' "$ROOT/backend/build.gradle.kts")
git -c advice.detachedHead=false clone -q --depth 1 --branch "$VERSION" \
  https://github.com/TeamNewPipe/NewPipeExtractor.git "$WORK/extractor"
for P in "$ROOT"/android/extractor/*.patch; do git -C "$WORK/extractor" apply "$P"; done
mkdir "$WORK/out"
"$JAVAC" -encoding UTF-8 -nowarn -proc:none -cp "$JAR" -d "$WORK/out" \
  $(git -C "$WORK/extractor" diff --name-only | sed "s|^|$WORK/extractor/|") "$HERE/AnswersTest.java"
"$JAVA" -cp "$WORK/out:$JAR" AnswersTest
