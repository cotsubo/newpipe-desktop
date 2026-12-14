#!/bin/bash
# Build dist/NewPipe-<version>-mac.dmg on a Mac (needs the Xcode command line tools).
# The app works on Apple Silicon and Intel Macs: it carries a small Java runtime for each.
set -euo pipefail
cd "$(dirname "$0")/../.."
VERSION=$(sed -n 's/.*VERSION = "\(.*\)";/\1/p' backend/src/main/java/npd/Server.java)
JDK=21
MODULES=java.base,java.desktop,java.logging,java.net.http,java.scripting,java.sql,jdk.dynalink,jdk.httpserver,jdk.unsupported,jdk.crypto.ec
WORK=build/mac
rm -rf "$WORK"
mkdir -p "$WORK/jdks" dist

fetch_jdk() {  # $1 = aarch64 | x64
  curl -fsSL --retry 4 -o "$WORK/jdks/$1.tar.gz" \
    "https://api.adoptium.net/v3/binary/latest/$JDK/ga/mac/$1/jdk/hotspot/normal/eclipse"
  mkdir -p "$WORK/jdks/$1"
  tar -xzf "$WORK/jdks/$1.tar.gz" -C "$WORK/jdks/$1" --strip-components 1
}
fetch_jdk aarch64
fetch_jdk x64
v1=$(grep JAVA_VERSION= "$WORK/jdks/aarch64/Contents/Home/release")
v2=$(grep JAVA_VERSION= "$WORK/jdks/x64/Contents/Home/release")
[ "$v1" = "$v2" ] || { echo "Java versions differ: $v1 / $v2"; exit 1; }
if [ "$(uname -m)" = arm64 ]; then HOST="$WORK/jdks/aarch64/Contents/Home"; else HOST="$WORK/jdks/x64/Contents/Home"; fi
export JAVA_HOME="$HOST"

./gradlew --console=plain -q :backend:fatJar

APP="$WORK/NewPipe.app"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
for pair in aarch64:arm64 x64:x64; do
  "$HOST/bin/jlink" --module-path "$WORK/jdks/${pair%%:*}/Contents/Home/jmods" --add-modules "$MODULES" \
    --strip-debug --no-header-files --no-man-pages --compress=zip-6 \
    --output "$APP/Contents/Resources/runtime-${pair##*:}"
done
cp backend/build/dist/newpipe-desktop.jar "$APP/Contents/Resources/"

swiftc -O -target arm64-apple-macos11 -o "$WORK/NewPipe-arm64" mac/NewPipe/*.swift
swiftc -O -target x86_64-apple-macos11 -o "$WORK/NewPipe-x64" mac/NewPipe/*.swift
lipo -create -output "$APP/Contents/MacOS/NewPipe" "$WORK/NewPipe-arm64" "$WORK/NewPipe-x64"
sed "s/@VERSION@/$VERSION/g" mac/Info.plist > "$APP/Contents/Info.plist"

ICONSET="$WORK/NewPipe.iconset"
mkdir -p "$ICONSET"
for s in 16 32 128 256 512; do
  cp "packaging/icons/icon-$s.png" "$ICONSET/icon_${s}x${s}.png"
  cp "packaging/icons/icon-$((s * 2)).png" "$ICONSET/icon_${s}x${s}@2x.png"
done
iconutil -c icns "$ICONSET" -o "$APP/Contents/Resources/NewPipe.icns"

# No Apple developer account: sign "ad hoc" so macOS will run it after you allow it once.
codesign --force --deep --sign - "$APP"
codesign --verify --deep --strict "$APP"

STAGE="$WORK/dmg"
mkdir -p "$STAGE"
cp -R "$APP" "$STAGE/"
ln -s /Applications "$STAGE/Applications"
hdiutil create -volname "NewPipe" -srcfolder "$STAGE" -ov -format UDZO "dist/NewPipe-$VERSION-mac.dmg"
echo "built dist/NewPipe-$VERSION-mac.dmg"
