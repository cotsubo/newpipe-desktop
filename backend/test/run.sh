#!/bin/bash
# Checks the Mac engine's own Home Media logic (what its player is offered of an item) without a
# server. Needs the engine jar: ./gradlew :backend:fatJar
set -euo pipefail
cd "$(dirname "$0")/../.."
JAR=backend/build/dist/newpipe-desktop.jar
[ -f "$JAR" ] || ./gradlew --console=plain -q :backend:fatJar
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
javac -nowarn -d "$OUT" -cp "$JAR" backend/test/npd/HomeMediaTest.java
java -cp "$OUT:$JAR" npd.HomeMediaTest
