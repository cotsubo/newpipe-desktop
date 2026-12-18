#!/bin/bash
# Signs the NewPipe Sync APK a "Build NewPipe Sync (Android)" run made, and publishes it:
#   - a release android-v<version> with NewPipeSync-<version>.apk (never marked "latest", so the
#     Mac app's own updater keeps seeing the Mac releases)
#   - the fixed release android-update: NewPipeSync.apk (the Mac's pairing page links to it) and
#     data.json (NewPipe Sync's built-in update check reads it)
#
#   android/release.sh <run id>
#
# Needs gh (signed in), the key from make-key.sh, and Android's build-tools (apksigner).
# GitHub runs it too, after a build on main passes its test (.github/workflows/android.yml): with
# the key from the repository's secrets (android/upload-key.sh puts it there), NPS_KEY_DIR, and
# the APK already downloaded (NPS_APK_DIR, NPS_SHA = the commit it was built from).
set -euo pipefail
REPO=cotsubo/newpipe-desktop
DIR="${NPS_KEY_DIR:-$HOME/.newpipe-sync}"
export GH_TOKEN=${GH_TOKEN:-$(gh auth token --user cotsubo 2>/dev/null || gh auth token)}
BT=$(ls -d "${ANDROID_HOME:-$HOME/Library/Android/sdk}"/build-tools/* | sort -V | tail -1)
[ -x "$BT/apksigner" ] || { echo "No apksigner in $BT" >&2; exit 1; }
[ -f "$DIR/newpipe-sync.jks" ] || { echo "No signing key: run android/make-key.sh first" >&2; exit 1; }

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
if [ -n "${NPS_APK_DIR:-}" ]; then
  SRC="$NPS_APK_DIR"
  SHA="${NPS_SHA:?NPS_SHA (the commit the APK was built from) must be set with NPS_APK_DIR}"
else
  RUN=${1:?usage: android/release.sh <run id of the Build NewPipe Sync workflow>}
  gh run download "$RUN" -R "$REPO" -D "$WORK/run"
  SRC="$WORK/run"
  SHA=$(gh run view "$RUN" -R "$REPO" --json headSha -q .headSha)
fi
UNSIGNED=$(find "$SRC" -name 'NewPipeSync-*-unsigned.apk' | head -1)
[ -n "$UNSIGNED" ] || { echo "That run has no NewPipe Sync APK" >&2; exit 1; }
VER=$(basename "$UNSIGNED" | sed 's/^NewPipeSync-//; s/-unsigned\.apk$//')
CODE=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["elements"][0]["versionCode"])' \
  "$(dirname "$UNSIGNED")/output-metadata.json")
TAG="android-v$VER"
OUT="$WORK/NewPipeSync-$VER.apk"
if gh release view "$TAG" -R "$REPO" >/dev/null 2>&1; then
  echo "NewPipe Sync $VER is published already ($TAG). To publish a change, raise sync_revision in android/upstream.properties."
  exit 0
fi

if ! "$BT/zipalign" -c -p 4 "$UNSIGNED" >/dev/null; then
  "$BT/zipalign" -p -f 4 "$UNSIGNED" "$WORK/aligned.apk"
  UNSIGNED="$WORK/aligned.apk"
fi
"$BT/apksigner" sign --ks "$DIR/newpipe-sync.jks" --ks-key-alias newpipe-sync \
  --ks-pass "file:$DIR/password" --out "$OUT" "$UNSIGNED"
# Phones take an update only if it is signed with the same key: never publish another one.
GOT=$("$BT/apksigner" verify --print-certs "$OUT" | sed -n 's/.*certificate SHA-256 digest: *//p' | head -1 | tr 'A-F' 'a-f')
WANT=$(sed -n 's/^cert_sha256=//p' "$(dirname "$0")/upstream.properties" | tr 'A-F' 'a-f')
echo "signing certificate SHA-256: $GOT"
if [ -n "$WANT" ] && [ "$GOT" != "$WANT" ]; then
  echo "That is not NewPipe Sync's key (expected $WANT): not publishing" >&2
  exit 1
fi

NOTES="NewPipe Sync $VER: NewPipe $(echo "$VER" | cut -d- -f1) with sync to NewPipe on your Mac (Settings → Sync with your phone on the Mac). Install the APK on Android; it installs beside the official NewPipe."
gh release create "$TAG" -R "$REPO" --target "$SHA" --latest=false --title "NewPipe Sync $VER" \
  --notes "$NOTES" "$OUT"

cp "$OUT" "$WORK/NewPipeSync.apk"
URL="https://github.com/$REPO/releases/download/$TAG/NewPipeSync-$VER.apk"
printf '{"flavors":{"newpipe":{"version":"%s","version_code":%s,"apk":"%s"}}}\n' \
  "$VER" "$CODE" "$URL" > "$WORK/data.json"
gh release view android-update -R "$REPO" >/dev/null 2>&1 || \
  gh release create android-update -R "$REPO" --target "$SHA" --latest=false \
    --title "NewPipe Sync (newest)" \
    --notes "Always the newest NewPipe Sync: NewPipeSync.apk. data.json is for the app's update check."
gh release upload android-update -R "$REPO" --clobber "$WORK/NewPipeSync.apk" "$WORK/data.json"
echo "Published NewPipe Sync $VER (versionCode $CODE)"
