#!/bin/bash
# Checks the Mac engine's own Home Media logic (what its player is offered of an item) and its own
# part of Find torrents (sources, rules, what it refuses), without a server or the network.
# Needs the engine jar: ./gradlew :backend:fatJar
set -euo pipefail
cd "$(dirname "$0")/../.."
JAR=backend/build/dist/newpipe-desktop.jar
[ -f "$JAR" ] || ./gradlew --console=plain -q :backend:fatJar
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
javac -nowarn -d "$OUT" -cp "$JAR" backend/test/npd/HomeMediaTest.java backend/test/npd/TorrentsTest.java
java -cp "$OUT:$JAR" npd.HomeMediaTest
java -cp "$OUT:$JAR" npd.TorrentsTest
