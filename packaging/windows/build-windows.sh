#!/bin/bash
# Build dist/NewPipe-<version>-windows-setup.exe on Windows, in Git Bash (GitHub's Windows machines
# have all it needs). Needs JDK 17+, the .NET SDK (6 or newer) and Inno Setup 6.
# The installer carries its own small Java runtime. x64; Windows 11 on ARM runs it too.
set -euo pipefail
cd "$(dirname "$0")/../.."
VERSION=$(sed -n 's/.*VERSION = "\(.*\)";/\1/p' backend/src/main/java/npd/Server.java)
JDK=21
MODULES=java.base,java.desktop,java.logging,java.net.http,java.scripting,java.sql,jdk.dynalink,jdk.httpserver,jdk.unsupported,jdk.crypto.ec
WORK=build/windows
APP=$WORK/app

make_installer() {  # version, folder
  local iscc
  iscc=$(command -v iscc || ls "/c/Program Files (x86)/Inno Setup 6/ISCC.exe" "/c/Program Files/Inno Setup 6/ISCC.exe" 2>/dev/null | head -1)
  # (MSYS_NO_PATHCONV: Git Bash would turn these options into paths)
  MSYS_NO_PATHCONV=1 "$iscc" /Qp "/DVersion=$1" "/O$(cygpath -w "$PWD/$2")" packaging/windows/newpipe.iss
  echo "built $2/NewPipe-$1-windows-setup.exe"
}
if [ "${1:-}" = --installer-only ]; then   # for test-windows.cjs: the same files as another version
  make_installer "$TEST_VERSION" "$WORK/next"
  exit
fi

rm -rf "$WORK"
mkdir -p "$APP" "$WORK/jdk" dist

# three downloads and builds that don't wait for each other
( curl -fsSL --retry 4 -o "$WORK/jdk.zip" \
    "https://api.adoptium.net/v3/binary/latest/$JDK/ga/windows/x64/jdk/hotspot/normal/eclipse"
  # (Windows' own tar opens zip files; Git Bash has no unzip, and its own tar can't)
  /c/Windows/System32/tar.exe -xf "$WORK/jdk.zip" -C "$WORK/jdk"
  "$(echo "$WORK"/jdk/*/bin/jlink.exe)" --module-path "$(echo "$WORK"/jdk/*/jmods)" --add-modules "$MODULES" \
    --strip-debug --no-header-files --no-man-pages --compress=zip-6 --output "$APP/runtime" ) &
RUNTIME=$!
( dotnet build windows/NewPipe.csproj -c Release -nologo -v quiet -p:Version="$VERSION" -o "$WORK/window" ) &
WINDOW=$!
( # Microsoft's small WebView2 installer, for the few Windows 10 PCs without it
  curl -fsSL --retry 4 -o "$WORK/MicrosoftEdgeWebview2Setup.exe" "https://go.microsoft.com/fwlink/p/?LinkId=2124703" ) &
WEBVIEW=$!
bash ./gradlew --console=plain -q :backend:fatJar
wait $RUNTIME
wait $WINDOW
wait $WEBVIEW

cp backend/build/dist/newpipe-desktop.jar LICENSE "$APP/"
cp "$WORK/window/NewPipe.exe" "$WORK/window/NewPipe.exe.config" \
  "$WORK/window/Microsoft.Web.WebView2.Core.dll" "$WORK/window/Microsoft.Web.WebView2.WinForms.dll" "$APP/"
LOADER=$(find "$WORK/window" -path '*win-x64*' -name WebView2Loader.dll | head -1)
cp "${LOADER:-$WORK/window/WebView2Loader.dll}" "$APP/"

make_installer "$VERSION" dist
