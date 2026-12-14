#!/bin/sh
# Build dist/newpipe-desktop_<version>_all.deb
# Uses $GRADLE if set (a local Gradle), otherwise the Gradle wrapper.
set -eu
cd "$(dirname "$0")/../.."
VERSION=$(sed -n 's/.*VERSION = "\(.*\)";/\1/p' backend/src/main/java/npd/Server.java)
${GRADLE:-./gradlew} --console=plain -q :backend:fatJar

ROOT=$(mktemp -d)
trap 'rm -rf "$ROOT"' EXIT
install -Dm755 packaging/linux/newpipe-desktop "$ROOT/usr/bin/newpipe-desktop"
install -Dm644 backend/build/dist/newpipe-desktop.jar "$ROOT/usr/share/newpipe-desktop/newpipe-desktop.jar"
install -Dm755 linux/newpipe-desktop.py "$ROOT/usr/share/newpipe-desktop/newpipe-desktop.py"
install -Dm644 packaging/linux/io.github.npdesktop.NewPipe.desktop "$ROOT/usr/share/applications/io.github.npdesktop.NewPipe.desktop"
install -Dm644 packaging/linux/io.github.npdesktop.NewPipe.metainfo.xml "$ROOT/usr/share/metainfo/io.github.npdesktop.NewPipe.metainfo.xml"
for s in 16 24 32 48 64 128 256 512; do
  install -Dm644 "packaging/icons/icon-$s.png" "$ROOT/usr/share/icons/hicolor/${s}x${s}/apps/io.github.npdesktop.NewPipe.png"
done
install -Dm644 packaging/icons/icon.svg "$ROOT/usr/share/icons/hicolor/scalable/apps/io.github.npdesktop.NewPipe.svg"
install -Dm644 packaging/linux/copyright "$ROOT/usr/share/doc/newpipe-desktop/copyright"

SIZE=$(du -sk "$ROOT/usr" | cut -f1)
mkdir -p "$ROOT/DEBIAN"
cat > "$ROOT/DEBIAN/control" <<CONTROL
Package: newpipe-desktop
Version: $VERSION
Architecture: all
Maintainer: NewPipe Desktop build <newpipe-desktop@localhost>
Installed-Size: $SIZE
Depends: default-jre-headless (>= 2:1.17) | java17-runtime-headless, python3, python3-gi, gir1.2-gtk-3.0, gir1.2-webkit2-4.1, gstreamer1.0-plugins-base, gstreamer1.0-plugins-good, gstreamer1.0-plugins-bad, gstreamer1.0-libav
Recommends: xdg-utils, xdg-user-dirs
Section: video
Priority: optional
Homepage: https://github.com/TeamNewPipe/NewPipeExtractor
Description: YouTube app built on NewPipe's engine
 An unofficial desktop app built on NewPipe Extractor, the engine inside the
 NewPipe Android app. No ads, no account, no tracking. It opens in its own
 window and reads and writes NewPipe backup files, so subscriptions, feed
 groups, playlists, watch history and resume points move between the phone
 and the computer.
CONTROL
cat > "$ROOT/DEBIAN/postinst" <<'POST'
#!/bin/sh
set -e
if [ "$1" = configure ]; then
  command -v update-desktop-database >/dev/null 2>&1 && update-desktop-database -q /usr/share/applications || true
  command -v gtk-update-icon-cache >/dev/null 2>&1 && gtk-update-icon-cache -q -t -f /usr/share/icons/hicolor || true
fi
exit 0
POST
chmod 755 "$ROOT/DEBIAN/postinst"
mkdir -p dist
dpkg-deb --root-owner-group -Zxz --build "$ROOT" "dist/newpipe-desktop_${VERSION}_all.deb"
echo "built dist/newpipe-desktop_${VERSION}_all.deb"
