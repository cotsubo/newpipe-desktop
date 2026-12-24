#!/bin/bash
# The stand-in VPN app (vpn/) as an APK, with the Android SDK's own tools:
#   android/vpn-test/build-vpn.sh <package name> <out.apk>
set -euo pipefail
PACKAGE=$1
APK=$2
HERE=$(cd "$(dirname "$0")" && pwd)
SDK=${ANDROID_HOME:?where the Android SDK is}
BT=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)
JAR=$(ls -d "$SDK"/platforms/android-*/android.jar | sort -V | tail -1)
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
mkdir "$TMP/classes" "$TMP/dex"
javac -nowarn -source 11 -target 11 -cp "$JAR" -d "$TMP/classes" "$HERE"/vpn/*.java 2> "$TMP/javac" \
  || { cat "$TMP/javac"; exit 1; }
"$BT/d8" --release --lib "$JAR" --min-api 26 --output "$TMP/dex" "$TMP"/classes/npd/vpntest/*.class
"$BT/aapt2" link -I "$JAR" --manifest "$HERE/vpn/AndroidManifest.xml" \
  --rename-manifest-package "$PACKAGE" -o "$TMP/app.apk"
(cd "$TMP/dex" && zip -q "$TMP/app.apk" classes.dex)
"$BT/zipalign" -f 4 "$TMP/app.apk" "$TMP/aligned.apk"
keytool -genkeypair -keystore "$TMP/key.jks" -storepass testtest -alias test -keyalg RSA \
  -keysize 2048 -validity 2 -dname CN=test 2> /dev/null
"$BT/apksigner" sign --ks "$TMP/key.jks" --ks-pass pass:testtest --out "$APK" "$TMP/aligned.apk"
