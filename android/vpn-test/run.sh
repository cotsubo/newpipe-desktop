#!/bin/bash
# What a page does that YouTube refused (android/app/.../vpn/VpnRefusal.java), on a computer: when it
# loads again by itself, how often, and when not. Android itself is a small stand-in (stand-ins.txt),
# with the test's own clock. The real thing on an emulator: phone.sh.
#
#   android/vpn-test/run.sh
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
JAVAC=$(command -v javac || true)
[ -x /opt/homebrew/opt/openjdk@21/bin/javac ] && JAVAC=/opt/homebrew/opt/openjdk@21/bin/javac
JAVA=${JAVAC%javac}java
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
# each "// file: <path>" starts a file
awk -v to="$WORK/src/" '/^\/\/ file: / {if (f) close(f); f = to $3; d = f; sub(/\/[^\/]*$/, "", d); system("mkdir -p " d); next} f {print > f}' \
  "$HERE/stand-ins.txt"
"$JAVAC" -encoding UTF-8 -nowarn -d "$WORK/out" $(find "$WORK/src" -name '*.java') \
  "${VPN_REFUSAL:-$ROOT/android/app/src/main/java/org/schabi/newpipe/vpn/VpnRefusal.java}" \
  "$HERE/VpnRefusalTest.java"
"$JAVA" -cp "$WORK/out" org.schabi.newpipe.vpn.VpnRefusalTest
