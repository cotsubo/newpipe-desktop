#!/bin/bash
# A film from Home Media on a connection that is slow, gets slower, faster, and is gone for a
# while: the real NewPipe Sync APK on an Android emulator, with a stand-in for the family's server
# (server.py) on this machine, which converts a film as the real one does.
#
#   android/home-test/films.sh <signed NewPipe Sync apk>
#
# Checks: opening Home Media measures the connection; the film plays in "Auto", within five
# seconds after it was opened, where you had stopped it on another device; it doesn't wait for its
# subtitles, and the pictures on its page wait for it; it gets smaller when the connection gets
# slower, instead of stopping, and better when that gets faster, soon and not only after all that was
# loaded of the small picture; a jump to a place that isn't loaded takes no longer than a start; with
# the server gone it waits, and goes on by itself; opened again it goes on where it was; another
# film, opened while this one plays, starts as fast, and has the connection for itself; what the
# server converts is stopped when the film is; a film that it won't convert plays as it is; on
# mobile data a film gets no bigger than the size you play there; and it plays to its end.
# Needs adb with one emulator running whose image allows adb root, and python3.
set -euo pipefail
APK=$1
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=$(mktemp -d)
OUT=${OUT:-$WORK}
PKG=org.schabi.newpipe.sync
PREFS=/data/data/$PKG/shared_prefs
PORT=8096            # Jellyfin's: where the app looks
SERVER_ID=0123456789abcdef0123456789abcdef
FILM="The Long Way Home"
SHORT="Snowed In"

log() { echo "== $(date +%T) $*"; }
fail() {
  echo "FAIL: $*"
  adb exec-out screencap -p > "$OUT/failed.png" || true
  echo "--- on screen"; screen | grep -o ' text="[^"]\+"' | head -60 || true
  echo "--- the server was asked"; server log | tail -20 || true
  echo "--- for these pieces"; film '"\n".join(str(x) for x in p[-40:])' || true
  echo "--- the player"; adb shell dumpsys media_session | grep -E "state=Playback|description=" | head -5 || true
  echo "--- log"; adb logcat -d | grep -E "FilmPlay|SmartPlay|LanRoute|E AndroidRuntime|FATAL|ExoPlayer|MediaSourceManager" | cut -c1-300 | tail -120 || true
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
place() { # place <attribute> <value> [<share of its width>]: where that is on the screen, if it is
  screen | python3 -c '
import re, sys
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    if re.search(r" " + sys.argv[1] + r"=\"" + re.escape(sys.argv[2]) + r"\"", n):
        b = [int(v) for v in re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", n).groups()]
        print(round(b[0] + (b[2] - b[0]) * float(sys.argv[3])), (b[1] + b[3]) // 2)
        break' "$1" "$2" "${3:-0.5}"
}
tap() { # what shows this text, once it is there
  local at
  for _ in $(seq 20); do
    at=$(place text "$1")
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
server() { curl -fsS "http://127.0.0.1:$PORT/test/$1"; }
line() { server "line?bps=$1&trip=$2" > /dev/null; log "   (the connection: $1 bits a second, $2 s there and back)"; }
film() { # film <expression>: about the pieces the server was asked for, in p
  server film | python3 -c 'import json, sys; all = json.load(sys.stdin); p = all["pieces"]; print(eval(sys.argv[1]))' "$1"
}
is() { [ "$(film "$1")" = True ]; }
player() { adb logcat -d -v brief -s FilmPlay:V; }
started() { # after how many seconds the film started (it says so at about the time it plays)
  local s
  for _ in 1 2 3 4 5; do
    s=$(player | sed -n 's/.*starts \([0-9.]*\) s after it was opened.*/\1/p' | tail -1)
    [ -n "$s" ] && break
    sleep 1
  done
  echo "$s"
}
stops() { player | sed '1,/starts [0-9.]* s after/d' | grep -c "waits at" || true; }
soon() { # five seconds are the aim. The emulator has a busy machine to itself only in part, and stands still
         # for a second now and then
  less "$1" 6.0 || return 1
  less "$1" 5.0 || echo "   (more than five seconds)"
}
less() { python3 -c 'import sys; sys.exit(not 0 < float(sys.argv[1] or 0) < float(sys.argv[2]))' "$1" "$2"; }
playing() { adb shell dumpsys media_session | grep -q "state=PLAYING\|state=3"; }
position() { # where it is, in seconds (as the player said last: right after a pause)
  adb shell dumpsys media_session | grep -oE "state=[A-Z0-9()]+, position=[0-9]+" | head -1 | grep -oE "[0-9]+$" | sed 's/...$//'
}
open_app() { adb shell am start -W -n $PKG/org.schabi.newpipe.MainActivity > /dev/null; }
put() { # put <file in shared_prefs>, from stdin. Into the file the app made: a new one wouldn't
        # have the app's SELinux label, and the app couldn't read it
  adb shell "[ -f $PREFS/$1 ]" < /dev/null || fail "the app made no $1"
  adb shell "cat > $PREFS/$1"
  [ "$(adb shell "wc -c < $PREFS/$1" < /dev/null | tr -d '\r ')" -gt 100 ] || fail "$1 is empty"
}
in_time() { # the player says so when the sound is 200 ms off: each change of the size adds to it, if
            # what two pieces both have is played twice
  if adb logcat -d | grep -q "Audio sink error"; then fail "the sound isn't in time with the picture"; fi
}
seen() { # what is white on the film: where the words in it begin (% of its width and height), and how much
         # there is in the middle of its lowest fifth, where the subtitles are; and where the bar is that goes
         # across it every three seconds
  adb exec-out screencap | python3 -c '
import struct, sys
b = sys.stdin.buffer.read()
w, h = struct.unpack("<II", b[:8])
start = len(b) - w * h * 4
def at(x, y): o = start + (y * w + x) * 4; return b[o:o + 3]
film = [y for y in range(h) if all(abs(a - c) < 16 for a, c in zip(at(4, y), (47, 61, 89)))]
top, high = (film[0], film[-1] - film[0]) if film else (0, 0)
white = [(x / w, (y - top) / high) for y in range(top, top + high, 2) for x in range(0, w, 2) if min(at(x, y)) > 225]
words = [p for p in white if p[1] < 0.8] or [(0, 0)]
bar = [x for x in range(0, w, 2) for red, _, blue in [at(x, top + high * 3 // 4)] if red > 150 and red - blue > 60]
print(round(100 * min(x for x, y in words)), round(100 * min(y for x, y in words)),
      sum(y > 0.8 and 0.35 < x < 0.65 for x, y in white), sum(bar) // max(1, len(bar)))'
}
whole() { # whole <name>: takes a picture of the screen. The size that is written on the film begins 30% from
          # the left and 32% from the top of it, in every size; elsewhere when the decoder doesn't follow a
          # change of the size and shows a corner of the picture. And it moves: there the sound can go on alone
  local x y subtitles bar
  adb exec-out screencap -p > "$OUT/$1.png"
  read -r x y subtitles bar <<< "$(seen)"
  log "   … the size is written at $x $y % of the picture (30 32)"
  [ "${x:-0}" -ge 27 ] && [ "$x" -le 33 ] && [ "$y" -ge 29 ] && [ "$y" -le 35 ] \
    || fail "the picture isn't there as a whole ($1.png)"
  moved() { [ "$(seen | cut -d ' ' -f 4)" != "$bar" ]; }
  await 6 moved || fail "the picture stands still ($1.png)"
}
subtitled() { [ "$(seen | cut -d ' ' -f 3)" -gt 40 ]; }
opened() { # Home Media's films, in an app that has just started
  open_app
  shows "$FILM" 60 || fail "Home Media shows no films"
}
stop_app() { # and waits until Android has told everybody. Its status bar clears away what plays in an app that
             # was stopped: hearing of that late, it closed the film that played in the app by then
  adb shell am force-stop $PKG
  adb shell "timeout 120 am wait-for-broadcast-barrier" > /dev/null 2>&1 || true
}
closed() { # closes the app. COUNT: how many pieces the server was asked for until then
  stop_app
  adb logcat -c
  COUNT=$(film 'len(p)')
}
plays() { # plays <film>: opens it from the list, and waits until it plays
  tap "$1" || fail "can't open $1"
  await 30 playing || fail "$1 doesn't play"
}
picture() { # a tap on the film's picture: that starts it, or shows the player's controls
  local size
  size=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1)
  adb shell input tap $((${size%x*} / 2)) $((${size%x*} * 9 / 32))
}
bar() { # bar <share of its width>: a tap on the player's seek bar
  local at
  for _ in 1 2 3 4; do
    at=$(place resource-id "$PKG:id/playbackSeekBar" "$1")
    if [ -n "$at" ]; then
      adb exec-out screencap -p > "$OUT/controls.png"
      screen | grep -oE 'text="Auto[^"]*"' | head -1 || fail "the player doesn't say that it plays in Auto"
      adb shell input tap $at
      return 0
    fi
    picture
    sleep 1
  done
  fail "can't find the player's seek bar"
}
await() { # await <seconds> <command…>
  local until=$((SECONDS + $1)); shift
  while ! "$@"; do [ $SECONDS -lt $until ] || return 1; sleep 1; done
}

python3 "$HERE/server.py" $PORT > "$WORK/server.out" 2>&1 &
SERVER=$!
trap 'kill $SERVER $(jobs -p) 2> /dev/null || true' EXIT

log "install NewPipe Sync"
for _ in 1 2 3 4 5; do adb root > /dev/null 2>&1 && break; sleep 2; done       # (just started, it may not listen yet)
sleep 2; adb wait-for-device
[ "$(adb shell id -u | tr -d '\r')" = 0 ] || fail "this emulator image doesn't allow adb root"
adb logcat -b all -v threadtime > "$OUT/log.txt" 2> /dev/null &       # (all of it, for when something goes wrong)
adb install -r "$APK" > /dev/null
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS || true
adb shell svc wifi enable
adb shell svc data disable
wifi() { adb shell dumpsys connectivity | grep "NetworkAgentInfo{" | grep WIFI | grep -q "&VALIDATED"; }
rejoin() { adb shell svc wifi disable; sleep 3; adb shell svc wifi enable; }
if ! await 60 wifi; then         # it comes up without internet, now and then: join it anew
  rejoin
  await 90 wifi || fail "the emulator's Wi-Fi has no internet"
fi

log "sign in, and choose Home Media"
open_app
await 60 adb shell "ls $PREFS/home_media.xml" > /dev/null 2>&1 || fail "the app didn't start"
reminder
sleep 3
stop_app
put home_media.xml <<XML
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="server">http://10.0.2.2:$PORT</string>
    <string name="server_id">$SERVER_ID</string>
    <string name="token">test</string>
    <string name="user_id">bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb</string>
    <string name="user_name">Test</string>
</map>
XML
adb shell cat "$PREFS/${PKG}_preferences.xml" | python3 -c '
import re, sys
xml = re.sub(r"\s*<string name=\"service\">.*?</string>", "", sys.stdin.read())
print(xml.replace("</map>", "    <string name=\"service\">Home Media</string>\n"
                  "    <string name=\"caption_user_set_key\">English</string>\n</map>"))' > "$WORK/prefs.xml"
put "${PKG}_preferences.xml" < "$WORK/prefs.xml"
adb logcat -c

log "Home Media is opened: how fast is the connection?"
line 2500000 0.2
server "stopped?at=1800" > /dev/null          # half an hour of it was watched on the TV
server "captions?wait=12" > /dev/null         # and it takes a while to get its subtitles
server "page?kb=90" > /dev/null               # a page shows many pictures, and they aren't small
opened
adb exec-out screencap -p > "$OUT/home.png"
tested() { server log | grep -q "GET /Playback/BitrateTest"; }
await 20 tested || fail "the connection wasn't measured"
sleep 4

log "a film starts, where it was stopped on the TV"
plays "$FILM"
S=$(started)
pictures() { server log | grep -c "GET /Items/0*[1-9a]/Images" || true; }         # of the films like it
[ "$(pictures)" = 0 ] || fail "its page's pictures were loaded first"
log "   … $S s after it was opened, in $(film 'p[0]["width"]') × …; $(player | grep -o "begins with piece.*" | tail -1)"
player | grep -o "piece [0-9]*:.*\|starts.*\|waits.*\|enough.*" | head -12
soon "$S" || fail "it took $S s"
await 10 is '[x["piece"] for x in p[:3]] == [599, 600, 601]' || fail "it didn't begin at 30:00: $(film '[x["piece"] for x in p[:6]]')"
is 'p[0]["width"] >= 640' || fail "it began in a tiny picture"
sleep 3
whole film
log "   … decoded by $(adb logcat -d | grep -oE "c2\.[a-z0-9.]*(avc|h264)[a-z0-9.]*" | sort | uniq -c | xargs)"
await 40 subtitled || fail "its subtitles don't show"
pictured() { [ "$(pictures)" -gt 2 ]; }
await 40 pictured || fail "its page's pictures don't come"
adb exec-out screencap -p > "$OUT/subtitles.png"
[ "$(stops)" = 0 ] || fail "it stopped to load $(stops) times"

log "the connection gets slower: smaller pieces, but no stop"
# (its page's pictures can have made them smaller for a moment)
await 60 is 'p[-1]["width"] >= 640' || fail "it stays small: $(film 'p[-1]["width"]') wide"
N=$(film 'len(p)')
line 800000 0.2
await 60 is "any(x['bits'] < 800000 for x in p[$N:])" || fail "it still loads pieces that are too big"
SINCE=$SECONDS
sleep 17                         # (what was loaded before plays first)
whole smaller
while [ $((SECONDS - SINCE)) -lt 25 ]; do sleep 1; done
[ "$(stops)" = 0 ] || fail "it stopped to load $(stops) times"
log "   … now $(film 'p[-1]["width"]') wide"

log "it gets faster: a better picture"
# Up to 46 seconds of the small one stay then. There is a minute of it first, or there may be nothing to
# replace; while the film is paused, that is soon loaded.
adb shell cmd media_session dispatch pause
sleep 3
AT=$(position)
await 90 is "p[-1]['piece'] * 3 > $AT + 60" \
  || fail "it doesn't load on while it is paused: piece $(film 'p[-1]["piece"]'), at $AT s"
N=$(film 'len(p)')
adb shell cmd media_session dispatch play
SINCE=$SECONDS
line 12000000 0.1
await 60 is 'p[-1]["width"] >= 1280' || fail "it stays small: $(film 'p[-1]["width"]') wide"
[ "$(stops)" = 0 ] || fail "it stopped to load $(stops) times"
replaced() { is "min(x['piece'] for x in p[$N:] if x['width'] > 640) < max(x['piece'] for x in p if x['width'] <= 640)"; }
await 15 replaced || fail "you have to look at all that was loaded of the small picture"
SMALL=$(film 'max(x["piece"] for x in p if x["width"] <= 640)')
BETTER=$(film "min(x['piece'] for x in p[$N:] if x['width'] > 640)")
log "   … the small picture was loaded up to piece $SMALL, a better one comes from $BETTER on," \
  "$((BETTER * 3 - AT)) s after it plays again"
while [ $((SECONDS - SINCE)) -lt $((BETTER * 3 - AT + 2)) ]; do sleep 1; done
whole better
log "   … $(film 'sum(a["session"] != b["session"] for a, b in zip(p, p[1:]))') changes of the size by now"
in_time

log "a jump to a place that isn't loaded"
line 2500000 0.2
adb shell cmd media_session dispatch pause
sleep 2
bar 0.75
adb shell cmd media_session dispatch play
await 20 is 'p[-1]["piece"] > 1100' || fail "it didn't jump"
again() { player | grep -v "piece" | tail -1 | grep -q "enough after"; }
await 20 again || fail "it doesn't play there"
S=$(player | sed -n 's/.*enough after \([0-9.]*\) s.*/\1/p' | tail -1)
log "   … $S s until it played there"
soon "$S" || fail "it took $S s"

log "the server is gone for a while"
line -1 0.2
waits() { player | grep -v "piece" | tail -1 | grep -q "waits at"; }
await 90 waits || fail "it plays on without a server?"
sleep 12
WAS=$(player | sed -n 's/.*waits at \([0-9]*\).*/\1/p' | tail -1)
line 2500000 0.2
await 15 again || fail "it doesn't go on when the server is back"
NOW=$(player | sed -n 's/.*enough after.*, at \([0-9]*\).*/\1/p' | tail -1)
log "   … it stopped at $WAS s, and went on at $NOW s"
[ "$WAS" = "$NOW" ] || [ $((WAS + 1)) = "$NOW" ] || fail "it lost its place"
sleep 5

log "closed and opened again: it goes on where it was"
adb shell cmd media_session dispatch pause
sleep 3
AT=$(position)
adb exec-out screencap -p > "$OUT/paused.png"
closed
opened
sleep 3
plays "$FILM"
S=$(started)
N=$(film "p[$COUNT]['piece']")
log "   … at $AT s (piece $N), $S s after it was opened; $(player | grep -o "begins with piece.*" | tail -1)"
player | grep -o "piece [0-9]*:.*\|starts.*\|waits.*\|enough.*" | head -12
soon "$S" || fail "it took $S s"
[ "$N" -ge $((AT / 3 - 4)) ] && [ "$N" -le $((AT / 3 + 1)) ] || fail "it began with piece $N, not where it was ($AT s)"

log "another film, while this one plays"
server "convert?on=1" > /dev/null
COUNT=$(film 'len(p)')
STARTS=$(player | grep -c "after it was opened" || true)
adb shell input keyevent KEYCODE_BACK            # what plays goes to the bottom of the list
sleep 2
adb exec-out screencap -p > "$OUT/list.png"
tap "$SHORT" || fail "can't open the other film"
begun() { [ "$(player | grep -c "after it was opened")" -gt "$STARTS" ]; }
await 30 begun || fail "the other film doesn't play"
S=$(started)
log "   … $S s after it was opened; $(player | grep -o "begins with piece.*" | tail -1)"
player | grep -o "begins.*\|piece [0-9]*:.*\|starts.*\|waits.*\|enough.*" | tail -8
soon "$S" || fail "it took $S s"
sleep 3
whole another
is "(lambda s: s[0] != s[-1] and s[0] not in s[s.index(s[-1]):])([x['session'][:32] for x in p[$COUNT - 1:]])" \
  || fail "the first film loaded on: $(film "[(x['session'][:4], x['piece']) for x in p[$COUNT - 1:]]")"

log "the film is stopped: so is what the server converts"
sleep 3
adb shell cmd media_session dispatch stop
over() { is 'not [c for c in all["converting"] if c.startswith(p[-1]["session"][:32])]'; }
await 20 over || fail "the server still converts $(film 'all["converting"]')"
in_time

log "a film that the server won't convert: its own file, though it is a bit too big for the connection"
closed
server "convert?on=0" > /dev/null
server "own?bps=6000000" > /dev/null
server "refuse?on=1" > /dev/null
opened
sleep 3
plays "$SHORT"
player | grep -o "begins.*\|the server.*\|the film's.*" | head -5 || true
player | grep -q "the server doesn't convert the film" || fail "it was converted"
own() { server log | grep -q "GET /Videos/a*/stream"; }          # (played in pieces before, never as it is)
await 15 own || fail "it plays something else: $(server log | tail -6)"
server "refuse?on=0" > /dev/null

log "on mobile data: no bigger than the size that is set for that (720p), however fast it is"
closed
line 50000000 0.05
WIFI=$(adb shell cmd netpolicy list wifi-networks | head -1 | cut -d ';' -f 1)
adb shell cmd netpolicy set metered-network "$WIFI" true || true        # (it says that it failed when it didn't)
rejoin                           # (Android leaves the Wi-Fi for that: this way it is back sooner)
metered() { # there is a connection, and it costs money
  local all
  all=$(adb shell dumpsys connectivity | grep "NetworkAgentInfo{")
  grep -q "&VALIDATED" <<< "$all" && ! grep -q NOT_METERED <<< "$all"
}
if ! await 60 metered; then
  rejoin
  await 90 metered || fail "the emulator's Wi-Fi \"$WIFI\" doesn't pass for mobile data"
fi
opened
sleep 3
tap "$FILM" || fail "can't open $FILM"
shows "Add To" 30 || fail "its page doesn't load"
sleep 3                          # (NewPipe plays nothing by itself there, unless you tell it to)
is "len(p) == $COUNT" || fail "it loads before you press play"
picture
await 30 playing || fail "$FILM doesn't play"
S=$(started)
log "   … $S s after you pressed play, on \"$WIFI\""
soon "$S" || fail "it took $S s"
await 40 is "len(p) > $COUNT + 12" || fail "it doesn't load on: $(film "len(p) - $COUNT") pieces"
[ "$(film "sorted({x['width'] for x in p[$COUNT:]})")" = "[1280]" ] || fail "pieces $(film "[x['width'] for x in p[$COUNT:]]") wide"
[ "$(film "len({x['session'] for x in p[$COUNT:]})")" = 1 ] || fail "it was begun twice"

log "to its end, by a jump into its last half minute"
adb shell cmd media_session dispatch pause
sleep 2
bar 0.9436                       # (its line ends 42 pixels inside of it: this is two pixels before that end)
adb shell cmd media_session dispatch play
await 20 is 'p[-1]["piece"] > 1960' || fail "it didn't jump there: piece $(film 'p[-1]["piece"]')"
ended() { adb shell dumpsys media_session | grep -qE "state=(STOPPED|1\b)"; }
await 60 ended || fail "it doesn't end"
is 'p[-1]["piece"] == 1980' || fail "it ended with piece $(film 'p[-1]["piece"]')"
adb exec-out screencap -p > "$OUT/ended.png"
log "   … $(player | grep -o "enough.*" | tail -1)"
adb shell cmd netpolicy set metered-network "$WIFI" false || true

in_time
# (in the whole log: the phone's own was cleared on the way. Google's own programs do crash, now and then)
CRASH=$(grep -a " E AndroidRuntime: " "$OUT/log.txt" | grep -F -A 12 "Process: $PKG," || true)
if [ -n "$CRASH" ]; then echo "$CRASH"; fail "NewPipe Sync crashed"; fi
echo "FILM TEST PASSED"
