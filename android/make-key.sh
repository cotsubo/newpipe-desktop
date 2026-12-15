#!/bin/bash
# Makes NewPipe Sync's signing key, once, on this Mac, and prints its certificate's SHA-256 for
# upstream.properties (cert_sha256). Android installs an update only if it is signed with the same
# key, so keep a copy of the folder (in a password manager, say): without it, a newer NewPipe Sync
# can't be installed over the old one (only after uninstalling it, which loses its library).
set -euo pipefail
DIR="${NPS_KEY_DIR:-$HOME/.newpipe-sync}"
KS="$DIR/newpipe-sync.jks"
KEYTOOL=$(command -v keytool || echo /opt/homebrew/opt/openjdk@21/bin/keytool)
if [ -e "$KS" ]; then
  echo "The key exists already: $KS" >&2
else
  mkdir -p "$DIR"
  chmod 700 "$DIR"
  (umask 077; head -c 32 /dev/urandom | base64 | tr -d '/+=\n' > "$DIR/password")
  "$KEYTOOL" -genkeypair -keystore "$KS" -storetype PKCS12 -storepass:file "$DIR/password" \
    -alias newpipe-sync -keyalg RSA -keysize 4096 -validity 36500 -dname "CN=NewPipe Sync" >&2
  chmod 600 "$KS"
  echo "Made $KS (password in $DIR/password). Back up that folder." >&2
fi
SHA=$("$KEYTOOL" -exportcert -keystore "$KS" -storepass:file "$DIR/password" -alias newpipe-sync \
  | shasum -a 256 | cut -d' ' -f1)
echo "cert_sha256=$SHA"
