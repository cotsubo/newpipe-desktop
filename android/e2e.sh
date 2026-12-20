#!/bin/bash
# End to end on an Android emulator: the real NewPipe Sync APK pairs with the real Mac engine
# (running on this machine with a test library) and syncs both ways, by itself.
#   android/e2e.sh <signed NewPipe Sync apk> <engine jar>
# Needs adb with one emulator running (android.yml starts one), java, curl and python3.
set -euo pipefail
APK=$1
JAR=$2
ROOT=$(cd "$(dirname "$0")/.." && pwd)
WORK=$(mktemp -d)
PKG=org.schabi.newpipe.sync
DB=/data/data/$PKG/databases/newpipe.db
YT=https://www.youtube.com

log() { echo "== $*"; }
fail() {
  echo "FAIL: $*"
  adb logcat -d -t 600 | grep -iE "NpdSync|AndroidRuntime|FATAL|WM-|newpipe" | tail -120 || true
  tail -40 "$WORK/engine.err" || true
  exit 1
}

# ---------------------------------------------------------------- the Mac
javac -encoding UTF-8 -cp "$JAR" -d "$WORK/classes" "$ROOT/sync/test/SyncTest.java"
java -cp "$JAR:$WORK/classes" SyncTest seed "$WORK/mac" "$ROOT/backend/src/main/resources/npd/schema.sql"
java -jar "$JAR" --no-stdin-watch --data-dir "$WORK/mac" > "$WORK/engine.out" 2> "$WORK/engine.err" &
ENGINE=$!
trap 'kill $ENGINE 2>/dev/null || true' EXIT
for _ in $(seq 60); do grep -q NPD_READY "$WORK/engine.out" && break; sleep 1; done
BASE=$(sed -n 's/^NPD_READY //p' "$WORK/engine.out" | head -1)
[ -n "$BASE" ] || fail "the engine did not start"
post() { curl -fsS -X POST -H 'Content-Type: application/json' -d "$2" "${BASE}api/$1"; }
json() { python3 -c 'import json,sys; d=json.load(sys.stdin); print(eval(sys.argv[1], {"d": d}))' "$1"; }
macsql() { python3 -c 'import sqlite3,sys; c=sqlite3.connect(sys.argv[1]); print(c.execute(sys.argv[2]).fetchone()[0])' "$WORK/mac/newpipe.db" "$1"; }
device() { curl -fsS "${BASE}api/sync" | json "$1"; }

post sync/enable '{"on":true}' > /dev/null
LINK=$(post sync/pair '{}' | json 'd["link"]')
# the emulator reaches this machine at 10.0.2.2
LINK=$(echo "$LINK" | sed -E 's/([?&])h=[^&]*/\1h=10.0.2.2/')

# ---------------------------------------------------------------- the phone
tap() { # taps what shows this text (a button, or a settings row's title)
  for _ in $(seq 30); do
    adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1 || true
    local at
    at=$(adb shell cat /sdcard/ui.xml 2>/dev/null | python3 -c '
import re, sys
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    t = re.search(r" text=\"([^\"]*)\"", n)
    if t and t.group(1).strip().lower() == sys.argv[1].lower():
        b = [int(v) for v in re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", n).groups()]
        print((b[0] + b[2]) // 2, (b[1] + b[3]) // 2)
        break' "$1")
    if [ -n "$at" ]; then adb shell input tap $at; return 0; fi
    sleep 2
  done
  return 1
}
phonesql() { adb shell "sqlite3 $DB \"$1\"" | tr -d '\r'; }

log "install NewPipe Sync"
adb install -r "$APK"

log "it can install its own updates (SelfUpdate: the permissions and the installer's receiver)"
PKGINFO=$(adb shell dumpsys package "$PKG" | tr -d '\r')
# (Android shortens the receiver to org.schabi.newpipe.sync/.SelfUpdateReceiver)
for want in android.permission.REQUEST_INSTALL_PACKAGES \
            android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION \
            SelfUpdateReceiver; do
  grep -q "$want" <<< "$PKGINFO" || fail "the installed app lacks $want"
done

log "open the pairing link (as the Mac's pairing page does) and tap Pair"
adb shell "am start -W -a android.intent.action.VIEW -d '$LINK' -p $PKG"
tap Pair || fail "no Pair button"

log "first sync"
for _ in $(seq 90); do
  [ -n "$(device 'd["devices"] and d["devices"][0].get("phoneChanges") or ""')" ] && break
  sleep 2
done
device 'd["devices"][0]'
device 'd["devices"][0].get("phoneChanges") or ""' | grep -q "40 subscriptions added" \
  || fail "the phone didn't get the Mac's 40 channels"
tap OK || true

ROOT_OK=
if adb root > /dev/null 2>&1; then
  sleep 2
  adb wait-for-device
  adb shell 'command -v sqlite3' > /dev/null 2>&1 && ROOT_OK=1
fi
if [ -n "$ROOT_OK" ]; then
  log "the phone has the Mac's library"
  [ "$(phonesql 'SELECT COUNT(*) FROM subscriptions')" = 40 ] || fail "phone: wrong number of channels"
  [ "$(phonesql "SELECT COUNT(*) FROM playlist_stream_join j JOIN playlists p ON p.uid=j.playlist_id WHERE p.name='watch later'")" = 300 ] \
    || fail "phone: 'watch later' incomplete"

  log "a channel added on the phone reaches the Mac when NewPipe Sync opens"
  adb shell am force-stop $PKG
  phonesql "INSERT INTO subscriptions (service_id,url,name,notification_mode) VALUES (0,'$YT/channel/FROMPHONE1','From the phone',0)"
  sleep 65 # NewPipe Sync syncs on opening if it hasn't tried in the last minute
  adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 > /dev/null
  for _ in $(seq 60); do
    [ "$(macsql "SELECT COUNT(*) FROM subscriptions WHERE url LIKE '%FROMPHONE1'")" = 1 ] && break
    sleep 2
  done
  [ "$(macsql "SELECT COUNT(*) FROM subscriptions WHERE url LIKE '%FROMPHONE1'")" = 1 ] || fail "the phone's new channel didn't reach the Mac"

  log "a channel removed on the Mac goes from the phone when NewPipe Sync is left"
  GONE=$(macsql "SELECT url FROM subscriptions ORDER BY uid LIMIT 1")
  post unsubscribe "{\"url\":\"$GONE\"}" > /dev/null
  sleep 2
  adb shell input keyevent KEYCODE_HOME
  for _ in $(seq 60); do
    [ "$(phonesql "SELECT COUNT(*) FROM subscriptions WHERE url='$GONE'")" = 0 ] && break
    sleep 2
  done
  [ "$(phonesql "SELECT COUNT(*) FROM subscriptions WHERE url='$GONE'")" = 0 ] || fail "the Mac's unsubscribe didn't reach the phone"
  [ "$(phonesql 'SELECT COUNT(*) FROM subscriptions')" = "$(macsql 'SELECT COUNT(*) FROM subscriptions')" ] \
    || fail "different numbers of channels"
else
  echo "(no root or sqlite3 on this emulator image: skipped the checks inside the phone)"
fi

if [ -n "$ROOT_OK" ]; then
  log "Settings → Sync with your Mac shows the pairing"
  adb shell "am start -W -n $PKG/org.schabi.newpipe.settings.SettingsActivity" > /dev/null
  tap "Sync with your Mac" || fail "no Sync with your Mac in Settings"
  sleep 2
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  adb shell cat /sdcard/ui.xml | grep -q "Paired with" || fail "the sync screen doesn't show the pairing"
fi
if adb logcat -d | grep -q "FATAL EXCEPTION"; then fail "NewPipe Sync crashed"; fi
echo "E2E PASSED"
