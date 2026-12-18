#!/bin/bash
# Once, on the Mac that holds NewPipe Sync's signing key (make-key.sh): puts the key into this
# repository's GitHub secrets, so GitHub signs and publishes NewPipe Sync by itself after each
# change on main that passes its test (.github/workflows/android.yml). Then starts a build, which
# publishes the version that is waiting.
#
#   android/upload-key.sh
#
# Anyone who can change this repository's workflows can then sign apps with the key: keep the
# repository private and your GitHub account safe.
set -euo pipefail
REPO=cotsubo/newpipe-desktop
DIR="${NPS_KEY_DIR:-$HOME/.newpipe-sync}"
if [ ! -f "$DIR/newpipe-sync.jks" ] || [ ! -f "$DIR/password" ]; then
  echo "No key in $DIR (android/make-key.sh makes it, on the Mac that publishes NewPipe Sync)" >&2
  exit 1
fi
export GH_TOKEN=${GH_TOKEN:-$(gh auth token --user cotsubo 2>/dev/null || gh auth token)}
base64 < "$DIR/newpipe-sync.jks" | tr -d '\n' | gh secret set NEWPIPE_SYNC_KEYSTORE_B64 -R "$REPO"
gh secret set NEWPIPE_SYNC_KEY_PASSWORD -R "$REPO" < "$DIR/password"
echo "Saved NewPipe Sync's key in $REPO's secrets."
gh workflow run android.yml -R "$REPO" --ref main
echo "Started a NewPipe Sync build. When it passes (about 20 minutes) it publishes by itself,"
echo "and NewPipe Sync on the phone offers the update."
