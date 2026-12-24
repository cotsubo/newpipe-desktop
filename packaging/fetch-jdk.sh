#!/bin/bash
# packaging/fetch-jdk.sh <mac|windows> <aarch64|x64> <file>
# Gets Temurin's newest Java 21 for an installer from its releases on GitHub, and checks it against
# the SHA-256 published next to it. Adoptium's own download service comes second: on 2026-12-24 it
# answered everybody with error 403, and no installer could be built.
set -euo pipefail
OS=$1 ARCH=$2 FILE=$3
JDK=21
case $OS in windows) END=zip ;; *) END=tar.gz ;; esac
RELEASES=https://github.com/adoptium/temurin$JDK-binaries/releases

sum() { if command -v sha256sum > /dev/null; then sha256sum "$1"; else shasum -a 256 "$1"; fi | cut -d' ' -f1; }

from_github() {
  local tag name
  # "latest" leads to the newest release's page: …/releases/tag/jdk-21.0.13.1%2B2
  tag=$(curl -fsSL --retry 4 -o /dev/null -w '%{url_effective}' "$RELEASES/latest") || return 1
  tag=${tag##*/tag/}
  name=OpenJDK${JDK}U-jdk_${ARCH}_${OS}_hotspot_$(sed 's/^jdk-//; s/%2B/_/; s/+/_/' <<< "$tag").$END
  curl -fsSL --retry 4 -o "$FILE" "$RELEASES/download/$tag/$name" || return 1
  curl -fsSL --retry 4 -o "$FILE.sha256" "$RELEASES/download/$tag/$name.sha256.txt" || return 1
  [ "$(sum "$FILE")" = "$(cut -d' ' -f1 "$FILE.sha256")" ] || { echo "$name isn't what its SHA-256 says" >&2; return 1; }
  echo "Java: $name"
}

from_adoptium() {
  curl -fsSL --retry 4 -o "$FILE" "https://api.adoptium.net/v3/binary/latest/$JDK/ga/$OS/$ARCH/jdk/hotspot/normal/eclipse"
  echo "Java: Temurin $JDK for $OS $ARCH, from Adoptium's own service"
}

from_github || from_adoptium
