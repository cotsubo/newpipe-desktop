#!/bin/bash
# End to end on an Android emulator: the real NewPipe Sync APK pairs with the real Mac engine
# (running on this machine with a test library) and syncs both ways, by itself: subscriptions and
# playlists, and the music player's log (a play and a genre choice made on each side reach the
# other).
#   android/e2e.sh <signed NewPipe Sync apk> <engine jar>
# Needs adb with one emulator running (android.yml starts one), java, curl and python3.
set -euo pipefail
APK=$1
JAR=$2
ROOT=$(cd "$(dirname "$0")/.." && pwd)
WORK=$(mktemp -d)
PKG=org.schabi.newpipe.sync
DB=/data/data/$PKG/databases/newpipe.db
MUSIC=/data/data/$PKG/files/music
MUSIC_PREFS=/data/data/$PKG/shared_prefs/npsync_music.xml
YT=https://www.youtube.com

log() { echo "== $*"; }
fail() {
  echo "FAIL: $*"
  echo "--- its network"; networks | cut -c1-700 || true
  echo "--- on screen"; screen | grep -o ' text="[^"]\+"' | head -40 || true
  echo "--- the phone's music"; adb shell "ls -la $MUSIC; tail -c 1500 $MUSIC/plays.jsonl; cat $MUSIC_PREFS" 2> /dev/null | cut -c1-600 || true
  echo "--- the Mac's music"; ls -la "$WORK/mac/music" 2> /dev/null; tail -c 1500 "$WORK/mac/music/plays.jsonl" 2> /dev/null || true
  adb logcat -d -t 600 | grep -iE "NpdSync|Music|AndroidRuntime|FATAL|WM-|newpipe" | tail -120 || true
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
screen() { # empty when it can't be read just now
  adb shell "rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml" > /dev/null 2>&1 || true
  adb shell cat /sdcard/ui.xml 2> /dev/null || true
}
where() { # where <text> [tries]: the middle of what shows text that holds this, once it is there
  for _ in $(seq "${2:-30}"); do
    local at
    at=$(screen | python3 -c '
import re, sys
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    t = re.search(r" text=\"([^\"]*)\"", n)
    if t and sys.argv[1].lower() in t.group(1).lower():
        b = [int(v) for v in re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", n).groups()]
        print((b[0] + b[2]) // 2, (b[1] + b[3]) // 2)
        break' "$1")
    if [ -n "$at" ]; then echo "$at"; return 0; fi
    sleep 2
  done
  return 1
}
phonefile() { adb shell "cat $1 2> /dev/null" | tr -d '\r'; }
await() { # await <seconds> <command…>
  local until=$((SECONDS + $1)); shift
  while ! "$@" > /dev/null 2>&1; do [ $SECONDS -lt $until ] || return 1; sleep 2; done
}
networks() { adb shell dumpsys connectivity | tr -d '\r' | grep -E "Active default network:|NetworkAgentInfo\{"; }
on_wifi() { # whether the phone goes out over Wi-Fi (or Ethernet), as NpdSync.onLocalNetwork asks
  networks | python3 -c '
import re, sys
s = sys.stdin.read()
n = re.search(r"Active default network: (\d+)", s)
for line in s.split("\n") if n else []:
    if "network{%s}" % n.group(1) in line and re.search(r"Transports: [A-Z_|]*(WIFI|ETHERNET)", line):
        sys.exit(0)
sys.exit(1)'
}
# Off Wi-Fi the phone doesn't sync by itself, and says nothing: that is meant so, and would look
# here like a broken sync. The emulator comes up without its Wi-Fi now and then: join it anew.
wifi() {
  await 60 on_wifi && return
  echo "(the emulator isn't on its Wi-Fi: joining it anew)"
  adb shell svc wifi disable; sleep 3; adb shell svc wifi enable
  await 90 on_wifi || fail "the emulator's Wi-Fi doesn't come up (the phone syncs by itself only there)"
}
macsong() { # what the Mac's music player says of a song: macsong <video id> <expression on d>
  curl -fsS "${BASE}api/music/song?url=$YT/watch%3Fv%3D$1" | json "$2"
}

log "install NewPipe Sync"
adb install -r "$APK"
# (Android asks when NewPipe opens, and now and then that question covered the music player below)
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS || true
wifi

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

  # the Mac's music player had played two songs and has a genre chosen for one (SyncTest seed)
  log "what played on the Mac, and the genre chosen there, are on the phone"
  played_here() { case "$(phonefile $MUSIC/plays.jsonl)" in *"$1"*) return 0 ;; esac; return 1; }
  await 60 played_here MACSONG0002 || fail "the Mac's plays didn't reach the phone"
  played_here MACSONG0001 || fail "one of the Mac's plays didn't reach the phone"
  chosen_here() { # (the preference holds {"<song>":"<genre>"}, its quotes written as &quot;)
    case "$(phonefile $MUSIC_PREFS)" in *"$1&quot;:&quot;$2&quot;"*) return 0 ;; esac; return 1
  }
  await 30 chosen_here MACSONG0001 folk || fail "the genre chosen on the Mac didn't reach the phone"

  log "a channel added on the phone, and a song played on it, reach the Mac when NewPipe Sync opens"
  adb shell am force-stop $PKG
  phonesql "INSERT INTO subscriptions (service_id,url,name,notification_mode) VALUES (0,'$YT/channel/FROMPHONE1','From the phone',0)"
  # A play, as the phone's player notes one (music/PlayLog, a line of plays.jsonl; "r" counts
  # the changes made on this phone, so it is past what the Mac has heard). Nothing can really
  # play here: the test library's videos don't exist.
  adb shell "cat >> $MUSIC/plays.jsonl" <<LINE
{"p":1,"at":$(( $(date +%s) * 1000 - 120000 )),"s":0,"u":"$YT/watch?v=PHONESONG01","t":"The Example Band - A Song From The Phone (Official Audio)","a":"The Example Band - Topic","d":200,"r":1000000}
LINE
  sleep 65 # NewPipe Sync syncs on opening if it hasn't tried in the last minute
  wifi
  adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 > /dev/null
  for _ in $(seq 60); do
    [ "$(macsql "SELECT COUNT(*) FROM subscriptions WHERE url LIKE '%FROMPHONE1'")" = 1 ] && break
    sleep 2
  done
  [ "$(macsql "SELECT COUNT(*) FROM subscriptions WHERE url LIKE '%FROMPHONE1'")" = 1 ] || fail "the phone's new channel didn't reach the Mac"
  played_on_mac() { grep -q "$1" "$WORK/mac/music/plays.jsonl"; }
  await 60 played_on_mac PHONESONG01 || fail "the song played on the phone didn't reach the Mac"
  [ "$(curl -fsS "${BASE}api/music?again=1" | json 'd["recent"][0]["url"]')" = "$YT/watch?v=PHONESONG01" ] \
    || fail "the Mac's music player doesn't list the phone's song as the one played last"
  [ "$(grep -c PHONESONG01 "$WORK/mac/music/plays.jsonl")" = 1 ] || fail "the phone's play is on the Mac more than once"

  log "a genre chosen on the phone (Music player → hold a song → Change genre) reaches the Mac"
  adb shell "am start -W -n $PKG/org.schabi.newpipe.music.MusicActivity" > /dev/null
  # (the song played last comes first under Played lately, which may be further down the page)
  SIZE=$(adb shell wm size | tr -d '\r' | sed -n 's/.*: *\([0-9]*\)x\([0-9]*\).*/\1 \2/p' | tail -1)
  ACROSS=$(( ${SIZE% *} / 2 )); DOWN=${SIZE#* }
  AT=$(where "A Song From The Phone" 15) || AT=
  for _ in 1 2 3; do
    [ -n "$AT" ] && break
    adb shell input swipe $ACROSS $(( DOWN * 7 / 10 )) $ACROSS $(( DOWN * 4 / 10 )) 400
    sleep 2
    AT=$(where "A Song From The Phone" 5) || AT=
  done
  [ -n "$AT" ] || fail "the music player doesn't show the song played on the phone"
  adb shell input swipe $AT $AT 900            # hold it
  AT=$(where "Change genre") || fail "no Change genre in the song's menu"
  adb shell input tap $AT
  # (the list opens at the song's genre now, Other music, near its end: Classical is in view)
  tap Classical || fail "no list of genres"
  await 30 chosen_here PHONESONG01 classical || fail "the phone didn't keep the genre chosen on it"
  # … and one chosen on the Mac meanwhile, for another song
  post music/genre "{\"url\":\"$YT/watch?v=MACSONG0002\",\"genre\":\"hymns\"}" > /dev/null

  log "a channel removed on the Mac goes from the phone when NewPipe Sync is left"
  GONE=$(macsql "SELECT url FROM subscriptions ORDER BY uid LIMIT 1")
  post unsubscribe "{\"url\":\"$GONE\"}" > /dev/null
  sleep 2
  wifi
  adb shell input keyevent KEYCODE_HOME
  for _ in $(seq 60); do
    [ "$(phonesql "SELECT COUNT(*) FROM subscriptions WHERE url='$GONE'")" = 0 ] && break
    sleep 2
  done
  [ "$(phonesql "SELECT COUNT(*) FROM subscriptions WHERE url='$GONE'")" = 0 ] || fail "the Mac's unsubscribe didn't reach the phone"
  chosen_on_mac() { [ "$(macsong "$1" 'd["song"]["chosen"]')" = "$2" ]; }
  await 60 chosen_on_mac PHONESONG01 classical || fail "the genre chosen on the phone didn't reach the Mac"
  await 30 chosen_here MACSONG0002 hymns || fail "the genre chosen on the Mac meanwhile didn't reach the phone"
  chosen_here MACSONG0001 folk && chosen_on_mac MACSONG0001 folk || fail "an older genre choice was lost"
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
CRASH=$(adb logcat -d -s AndroidRuntime:E | grep -F -A 12 "Process: $PKG," || true)       # (Google's own programs do, now and then)
if [ -n "$CRASH" ]; then echo "$CRASH"; fail "NewPipe Sync crashed"; fi
echo "E2E PASSED"
