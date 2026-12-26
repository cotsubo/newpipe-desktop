#!/bin/bash
# The internet goes out while the phone is on the home Wi-Fi: the real NewPipe Sync APK on an
# Android emulator, with a stand-in for the family's server (server.py) on this machine.
#
#   android/home-test/phone.sh <signed NewPipe Sync apk>
#
# The outage is real as far as the phone can tell: its firewall lets nothing past the "home
# network" (10.0.2.0/24, where this machine is 10.0.2.2), so Android's own check finds no internet.
# Checks: opened in an outage it goes over to Home Media by itself, finds the server on the Wi-Fi
# (it is told no home address), and plays a film; of a queue of songs it loads the next three
# (music/QueueAhead), which then play whole with the server gone; it offers the way back when the
# internet returns; and with mobile data on beside a Wi-Fi without internet, Home Media still goes
# over the Wi-Fi. Needs adb with one emulator running whose image allows adb root, and python3.
set -euo pipefail
APK=$1
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=$(mktemp -d)
OUT=${OUT:-$WORK}
PKG=org.schabi.newpipe.sync
PREFS=/data/data/$PKG/shared_prefs
PORT=8096            # Jellyfin's: where the app looks
SERVER_ID=0123456789abcdef0123456789abcdef

log() { echo "== $(date +%T) $*"; }
fail() {
  echo "FAIL: $*"
  adb exec-out screencap -p > "$OUT/failed.png" || true
  echo "--- on screen"; screen | grep -o ' text="[^"]\+"' | head -60 || true
  echo "--- the server was asked"; served | tail -30 || true
  echo "--- networks"; adb shell dumpsys connectivity | grep -E "NetworkAgentInfo|Active default" | cut -c1-420 | head -12 || true
  echo "--- settings"; adb shell "ls -la $PREFS; grep -E 'service' $PREFS/home_media.xml $PREFS/${PKG}_preferences.xml*" | cut -c1-200 || true
  echo "--- the app was started"; starts || true
  echo "--- log"; adb logcat -d | grep -E "OfflineSwitch|LanRoute|SmartPlay|FilmPlay|QueueAhead|E AndroidRuntime|FATAL|ExoPlayer" | cut -c1-300 | tail -80 || true
  exit 1
}
screen() { # empty when it can't be read now (it keeps moving)
  adb shell "rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml" > /dev/null 2>&1 || true
  adb shell cat /sdcard/ui.xml 2> /dev/null || true
}
shows() { # shows <text> <seconds>: until the screen shows it
  local until=$((SECONDS + $2))
  while [ $SECONDS -lt $until ]; do
    if grep -qF "$1" <<< "$(screen)"; then return 0; fi
    sleep 1
  done
  return 1
}
tap() { # what shows this text (or is described by it; "Play *": begins so), once it is there
  local at
  for _ in $(seq 20); do
    at=$(screen | python3 -c '
import re, sys
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    for k in ("text", "content-desc"):
        t = re.search(r" " + k + r"=\"([^\"]*)\"", n)
        said, wanted = t.group(1).strip().lower() if t else "", sys.argv[1].lower()
        if said and (said.startswith(wanted[:-1]) if wanted.endswith("*") else said == wanted):
            b = [int(v) for v in re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", n).groups()]
            print((b[0] + b[2]) // 2, (b[1] + b[3]) // 2)
            sys.exit()' "$1")
    if [ -n "$at" ]; then adb shell input tap $at; return 0; fi
    sleep 1
  done
  return 1
}
reminder() { # NewPipe's "Keep Android Open", every 30 days, covers the page: tapped away until it is gone (a tap
             # that comes before Android has put it on the screen is lost)
  local now
  shows "Keep Android Open" 20 || return 0
  for _ in $(seq 20); do
    now=$(screen)
    if grep -qF "Keep Android Open" <<< "$now"; then tap OK || true
    elif [ -n "$now" ]; then return 0; fi
    sleep 1
  done
  fail "NewPipe's reminder doesn't go away"
}
served() { curl -fsS "http://127.0.0.1:$PORT/test/log"; }
service() { adb shell cat "$PREFS/${PKG}_preferences.xml" | sed -n 's/.*name="service">\(.*\)<.*/\1/p' | tr -d '\r'; }
starts() { adb logcat -b events -d | grep am_proc_start | grep "$PKG" | cut -c1-200; }
open_app() { adb shell am start -W -n $PKG/org.schabi.newpipe.MainActivity > /dev/null; }
put() { # put <file in shared_prefs>, from stdin. Into the file the app made: a new one wouldn't
        # have the app's SELinux label, and the app couldn't read it
  adb shell "[ -f $PREFS/$1 ]" < /dev/null || fail "the app made no $1"
  adb shell "cat > $PREFS/$1"
  [ "$(adb shell "wc -c < $PREFS/$1" < /dev/null | tr -d '\r ')" -gt 100 ] || fail "$1 is empty"
}
rule() { adb shell "iptables -w $*" || fail "the firewall refused: $*"; }
validated() { # whether Android says a network of this kind has internet
  adb shell dumpsys connectivity | grep "NetworkAgentInfo{" | grep "$1" | grep -q "VALIDATED"
}
await() { # await <seconds> <command…>
  local until=$((SECONDS + $1)); shift
  while ! "$@"; do [ $SECONDS -lt $until ] || return 1; sleep 1; done
}

python3 "$HERE/server.py" $PORT > "$WORK/server.out" 2>&1 &
SERVER=$!
restore() {
  kill $SERVER 2> /dev/null || true
  adb shell 'iptables -w -F npd_outage; iptables -w -D OUTPUT -j npd_outage; iptables -w -X npd_outage;
             ip6tables -w -D OUTPUT -o wlan0 -j REJECT' > /dev/null 2>&1 || true
}
trap restore EXIT

log "install NewPipe Sync, on Wi-Fi only"
for _ in 1 2 3 4 5; do adb root > /dev/null 2>&1 && break; sleep 2; done       # (just started, it may not listen yet)
sleep 2; adb wait-for-device
[ "$(adb shell id -u | tr -d '\r')" = 0 ] || fail "this emulator image doesn't allow adb root"
adb install -r "$APK" > /dev/null
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS || true
adb shell svc wifi enable
adb shell svc data disable
if ! await 60 validated WIFI; then       # it comes up without, now and then: join it anew
  adb shell svc wifi disable; sleep 3; adb shell svc wifi enable
  await 90 validated WIFI || fail "the emulator's Wi-Fi has no internet to begin with"
fi
adb shell ip -4 addr show wlan0 | grep -q "inet 10.0.2" || fail "the emulator's Wi-Fi isn't 10.0.2.x"

log "sign in (no home address given: only one for when you are away)"
open_app
await 60 adb shell "ls $PREFS/home_media.xml" > /dev/null 2>&1 || fail "the app didn't start"
reminder
sleep 3
adb shell am force-stop $PKG     # Android's status bar has to hear of it now: later it would close the film
adb shell "timeout 120 am wait-for-broadcast-barrier" > /dev/null 2>&1 || true
put home_media.xml <<XML
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="server">https://media.example.invalid</string>
    <string name="server_id">$SERVER_ID</string>
    <string name="token">test</string>
    <string name="user_id">bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb</string>
    <string name="user_name">Test</string>
</map>
XML
adb logcat -c

log "the internet goes out"
adb shell iptables -w -N npd_outage
rule -A npd_outage -d 10.0.2.0/24 -j RETURN
rule -A npd_outage -o wlan0 -j REJECT
rule -I OUTPUT 1 -j npd_outage
adb shell ip6tables -w -I OUTPUT 1 -o wlan0 -j REJECT || true

log "opened now, the app goes over to Home Media by itself"
BEFORE=$SECONDS
open_app
shows "The internet is out. This is Home Media" 120 || fail "it didn't go over, or didn't say so"
log "   … after $((SECONDS - BEFORE)) s"
adb exec-out screencap -p > "$OUT/over.png"
shows "Snowed In" 60 || fail "Home Media opened, but not its films"
[ "$(service)" = "Home Media" ] || fail "the chosen service is '$(service)'"
adb exec-out screencap -p > "$OUT/outage.png"
adb shell cat "$PREFS/home_media.xml" | grep -q "http://10.0.2.2:$PORT" \
  || fail "the app didn't remember where it found the server"

log "a film plays"
tap "Snowed In" || fail "can't open the film"
playing() { adb shell dumpsys media_session | grep -q "state=PLAYING\|state=3"; }
if ! await 20 playing; then                     # it waits for a tap on the picture
  SIZE=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1)
  adb shell input tap $((${SIZE%x*} / 2)) $((${SIZE#*x} / 7))
fi
await 40 playing || fail "the film doesn't play"
served | grep -qE "GET /Videos/.*(stream|/[0-9]+\.ts) \+token" || fail "the film didn't come from the server"
sleep 3
adb exec-out screencap -p > "$OUT/film.png"

log "of a queue of songs, the next three load"
adb shell input keyevent KEYCODE_MEDIA_PAUSE
adb shell am start -W -n $PKG/org.schabi.newpipe.music.MusicActivity > /dev/null
tap "Play *" || fail "the music player offers nothing to play"
songs() { served | grep -oE "GET /Audio/[0-9a-f]+/stream" | sort -u | wc -l | tr -d ' '; }
four() { [ "$(songs)" -ge 4 ]; }
await 60 four || fail "$(songs) songs were loaded, not the one playing and the next three"
sleep 8                                         # the last one to its end, and time for a fifth
[ "$(songs)" = 4 ] || fail "$(songs) songs were loaded: more than the next three"
if served | grep -q "GET /Audio/.*m3u8"; then fail "the server was asked to convert a song the phone plays as it is"; fi
adb exec-out screencap -p > "$OUT/songs.png"
log "… and play whole with the server gone"
curl -fsS "http://127.0.0.1:$PORT/test/songs?on=0" > /dev/null
session() { adb shell dumpsys media_session; }
title() { session | grep -oE "description=Test Song [0-9]" | head -1; }
whole() { # the song plays, is not the one before, and is here to its end (150 s)
  local s; s=$(session)
  [ "$(grep -oE "description=Test Song [0-9]" <<< "$s" | head -1)" != "$1" ] || return 1
  grep -qE "state=(PLAYING\(3\)|3), position=[0-9]+, buffered position=1[45][0-9]{4}," <<< "$s"
}
for n in 1 2 3; do
  WAS=$(title)
  [ -n "$WAS" ] || fail "no song is playing"
  adb shell cmd media_session dispatch next
  await 15 whole "$WAS" || { session | grep -E "state=|description=" || true; fail "song $n after the first doesn't play without the server"; }
  log "   … ${WAS#description=}, then $(title | cut -d= -f2)"
done
curl -fsS "http://127.0.0.1:$PORT/test/songs?on=1" > /dev/null

log "the internet comes back"
adb shell input keyevent KEYCODE_MEDIA_PAUSE
adb shell input keyevent KEYCODE_HOME
rule -D npd_outage -o wlan0 -j REJECT
adb shell ip6tables -w -D OUTPUT -o wlan0 -j REJECT || true
sleep 1
open_app
shows "The internet is back" 120 || fail "the app didn't notice that the internet is back"
adb exec-out screencap -p > "$OUT/back.png"
tap "YouTube" || fail "no way back to YouTube"
on_youtube() { [ "$(service)" = "YouTube" ]; }
await 20 on_youtube || fail "the service is still '$(service)'"
adb shell input keyevent KEYCODE_HOME
sleep 2
if adb shell "grep -q service_before_outage $PREFS/home_media.xml"; then fail "it still thinks there is an outage"; fi

log "with mobile data beside a Wi-Fi without internet, Home Media goes over the Wi-Fi"
adb shell am force-stop $PKG
adb shell svc data enable
await 60 validated CELLULAR || fail "the emulator's mobile data has no internet"
rule -A npd_outage -o wlan0 -j REJECT
adb shell ip6tables -w -I OUTPUT 1 -o wlan0 -j REJECT || true
# in the emulator this machine can be reached over mobile data too; a real server at home can't
rule -I npd_outage 1 ! -o wlan0 -p tcp --dport $PORT -j REJECT
WIFI=$(adb shell dumpsys connectivity | grep "NetworkAgentInfo{" | grep WIFI | grep -oE "network\{[0-9]+\}" | grep -oE "[0-9]+" | head -1)
adb shell cmd connectivity reevaluate "$WIFI" > /dev/null 2>&1 || true
on_mobile() { adb shell dumpsys connectivity | grep "Active default network" | grep -qv ": $WIFI\b"; }
if ! await 40 on_mobile; then       # join the Wi-Fi anew: Android checks it then
  adb shell svc wifi disable; sleep 3; adb shell svc wifi enable
  joined() { adb shell ip -4 addr show wlan0 | grep -q "inet 10.0.2"; }
  await 60 joined || fail "the Wi-Fi didn't come back"
  sleep 10
fi
DEFAULT=$(adb shell dumpsys connectivity | sed -n 's/.*Active default network: \([0-9]*\).*/\1/p' | tr -d '\r')
adb shell dumpsys connectivity | grep "NetworkAgentInfo{" | grep "network{$DEFAULT}" | grep -q CELLULAR \
  || fail "Android didn't go over to mobile data (default network: $DEFAULT)"
# Closed, with Home Media chosen. Android's media controls may start an app that has just played
# something again (to offer to resume it), and that one has read the old settings: close it again.
choose_home_media() {
  adb shell am force-stop $PKG
  sleep 1
  adb shell cat "$PREFS/${PKG}_preferences.xml" > "$WORK/prefs.xml"
  sed -i.bak 's#<string name="service">.*</string>#<string name="service">Home Media</string>#' "$WORK/prefs.xml"
  put "${PKG}_preferences.xml" < "$WORK/prefs.xml"
  sleep 1
  local pid
  pid=$(adb shell pidof $PKG | tr -d '\r') || true
  [ -z "$pid" ] || { echo "   (Android had started the app again by itself: $pid)"; return 1; }
  [ "$(service)" = "Home Media" ]
}
await 40 choose_home_media || fail "can't choose Home Media while the app is closed"
COUNT=$(served | wc -l)
open_app
shows "Snowed In" 60 || fail "Home Media isn't reached over the Wi-Fi beside mobile data"
[ "$(served | wc -l)" -gt "$COUNT" ] || fail "the server wasn't asked"
if grep -qF "The internet is out" <<< "$(screen)"; then fail "it says the internet is out"; fi

CRASH=$(adb logcat -d -s AndroidRuntime:E | grep -F -A 12 "Process: $PKG," || true)       # (Google's own programs do, now and then)
if [ -n "$CRASH" ]; then echo "$CRASH"; fail "NewPipe Sync crashed"; fi
echo "the app was started:"; starts || true
echo "OUTAGE TEST PASSED"
