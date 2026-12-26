#!/bin/bash
# YouTube refuses a VPN's address: the real NewPipe Sync APK on an Android emulator, with a small
# stand-in for a VPN's app (vpn/).
#
#   android/vpn-test/phone.sh <signed NewPipe Sync apk>
#
# The refusal is YouTube's own: it takes GitHub's machines for robots too. (Should it let this one
# in, there is nothing to test, and this says so and ends well.) Checks: a video that YouTube
# refuses says what NewPipe says of it; with a VPN on it loads again by itself and says that it is
# the VPN's address, with a button to the VPN's settings, or to Proton VPN if that is the VPN; back
# from there nothing is loaded again for no reason; with the VPN off again it does load again, also
# when that was done in another app; and a page that was folded away waits until it is opened. Needs
# adb with one emulator running, the Android SDK (ANDROID_HOME), java and python3.
set -euo pipefail
APK=$1
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=$(mktemp -d)
OUT=${OUT:-$WORK}
PKG=org.schabi.newpipe.sync
VIDEO='https://www.youtube.com/watch?v=aqz-KE-bpKQ'
# Which words a refusal has is settled when YouTube refuses, so other words are a page that was
# loaded anew. (By VpnRefusal, which logs it, or by NewPipe itself, when Android had stopped it.)
OWN="asking for a login"                       # NewPipe's words
OURS="YouTube refuses your VPN"

log() { echo "== $(date +%T) $*"; }
screen() { # empty when it can't be read now (it keeps moving)
  adb shell "rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml" > /dev/null 2>&1 || true
  adb shell cat /sdcard/ui.xml 2> /dev/null | sed "s/&apos;/'/g" || true
}
life() { # what Android did with NewPipe Sync and the stand-in
  adb logcat -b events -d | grep -E "am_proc_(start|died)|am_kill|wm_(on_(create|restart|start|resume|paused|stop|destroy)_called|relaunch)" \
    | grep -E "newpipe|vpntest|protonvpn" | cut -c1-200 || true
}
fail() {
  echo "FAIL: $*"
  adb exec-out screencap -p > "$OUT/failed.png" || true
  echo "--- on screen"; screen | grep -o ' text="[^"]\+"' | head -60 || true
  echo "--- networks"; adb shell dumpsys connectivity | grep -E "NetworkAgentInfo|Active default" | cut -c1-420 | head -12 || true
  echo "--- log"; adb logcat -d | grep -E "VpnRefusal|TestVpn|E AndroidRuntime|FATAL|SignInConfirm" | cut -c1-300 | tail -60 || true
  echo "--- the app's life"; life | tail -60
  exit 1
}
shows() { # shows <text> <seconds>: until the screen shows it
  local until=$((SECONDS + $2))
  while [ $SECONDS -lt $until ]; do
    if grep -qiF "$1" <<< "$(screen)"; then return 0; fi
    sleep 1
  done
  return 1
}
tap() { # what shows this text, once it is there
  local at
  for _ in $(seq "${2:-20}"); do
    at=$(screen | python3 -c '
import re, sys
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    t = re.search(r" text=\"([^\"]*)\"", n)
    if t and t.group(1).strip().lower() == sys.argv[1].lower():
        b = [int(v) for v in re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", n).groups()]
        print((b[0] + b[2]) // 2, (b[1] + b[3]) // 2)
        break' "$1")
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
await() { # await <seconds> <command…>
  local until=$((SECONDS + $1)); shift
  while ! "$@"; do [ $SECONDS -lt $until ] || return 1; sleep 1; done
}
front() { adb shell dumpsys activity activities | grep -m1 -E "topResumedActivity|mResumedActivity" | tr -d '\r'; }
in_front() { grep -q "$1" <<< "$(front)"; }
again() { adb logcat -d -s VpnRefusal:I | grep -c "loading again" || true; }
vpn_is() { # vpn_is on|off, as Android sees it
  local n; n=$(adb shell dumpsys connectivity | grep "NetworkAgentInfo{" | grep -c "VPN CONNECTED" || true)
  if [ "$1" = on ]; then [ "$n" -gt 0 ]; else [ "$n" = 0 ]; fi
}
vpn_on() {
  adb shell am start -n "$1/npd.vpntest.Main" --ez on true > /dev/null
  await 20 vpn_is on || fail "the stand-in VPN didn't start"
}
vpn_off() {
  adb shell am force-stop "$1"
  await 20 vpn_is off || fail "the stand-in VPN didn't stop"
}

icon() { # NewPipe Sync, as its icon on the home screen opens it: the page stays as it was left
  adb shell am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER \
    -n $PKG/org.schabi.newpipe.MainActivity > /dev/null 2>&1
}
bar() { # "x y" on the bar that a folded page leaves at the bottom; nothing: it isn't folded
  screen | python3 -c '
import re, sys
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    if ":id/overlay_close_button\"" in n:
        b = [int(v) for v in re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", n).groups()]
        print(b[0] // 3, (b[1] + b[3]) // 2)
        break'
}
folded() { [ -n "$(bar)" ]; }

online() { adb shell dumpsys connectivity | grep "NetworkAgentInfo{" | grep -v " VPN " | grep -q "VALIDATED"; }
if ! await 60 online; then               # the emulator comes up without internet, now and then
  adb shell svc wifi disable; sleep 3; adb shell svc wifi enable
  await 90 online || fail "the emulator has no internet"
fi

log "install NewPipe Sync and the stand-in VPN"
"$HERE/build-vpn.sh" npd.vpntest "$WORK/vpn.apk"
"$HERE/build-vpn.sh" ch.protonvpn.android "$WORK/proton.apk"
adb install -r "$APK" > /dev/null
adb install -r "$WORK/vpn.apk" > /dev/null
adb shell appops set npd.vpntest ACTIVATE_VPN allow
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS || true
adb shell am start -W -n $PKG/org.schabi.newpipe.MainActivity > /dev/null
reminder

log "a video, without a VPN"
adb logcat -c
adb shell "am start -W -a android.intent.action.VIEW -d '$VIDEO' -p $PKG" > /dev/null
tap "Show info" 10 && { tap "Just once" 5 || true; }
if ! shows "$OWN" 45; then
  adb exec-out screencap -p > "$OUT/no-refusal.png"
  echo "--- on screen"; screen | grep -o ' text="[^"]\+"' | head -40 || true
  if grep -qF "Big Buck Bunny" <<< "$(screen)"; then
    echo "::notice::YouTube doesn't refuse this machine now: what NewPipe Sync says of a refused VPN wasn't tested"
    echo "VPN TEST PASSED (nothing to test)"
    exit 0
  fi
  fail "neither the video nor YouTube's refusal"
fi
adb exec-out screencap -p > "$OUT/refused.png"
grep -qF "$OURS" <<< "$(screen)" && fail "it blames a VPN, and there is none"
[ "$(again)" = 0 ] || fail "it loaded again although nothing changed"

log "a VPN is turned on: it loads again by itself, and says that it is the VPN's address"
vpn_on npd.vpntest
shows "$OURS" 60 || fail "it doesn't say that it is the VPN's address"
adb exec-out screencap -p > "$OUT/vpn.png"
grep -qF "in your VPN's app" <<< "$(screen)" || fail "not the words for any VPN"
N=$(again)
log "   … its button opens the VPN settings, and coming back loads nothing"
tap "VPN settings" || fail "no button to the VPN settings"
await 15 in_front com.android.settings || fail "the button opened $(front)"
adb exec-out screencap -p > "$OUT/vpn-settings.png"
adb shell input keyevent KEYCODE_BACK
await 15 in_front $PKG || fail "Back from the settings led to $(front)"
sleep 6
[ "$(again)" = "$N" ] || fail "it loaded again although the VPN is the same"
shows "$OURS" 10 || fail "the words are gone"

log "the VPN is turned off in another app: back on the page, it loads again"
adb shell input keyevent KEYCODE_HOME
sleep 2
vpn_off npd.vpntest
sleep 4
[ "$(again)" = "$N" ] || fail "it loaded again in the background"
icon
shows "$OWN" 60 || fail "it didn't load again once the VPN was off"
N=$(again)

log "folded away at the bottom it waits, and loads again once it is opened"
adb shell am start -n $PKG/org.schabi.newpipe.MainActivity > /dev/null 2>&1   # (its main page)
await 20 folded || fail "the page didn't fold"
vpn_on npd.vpntest
await 15 in_front $PKG || fail "the stand-in VPN's app stayed in front: $(front)"
sleep 6
[ "$(again)" = "$N" ] || fail "it loaded again although it was folded away"
adb exec-out screencap -p > "$OUT/folded.png"
await 10 folded || fail "its bar is gone"
adb shell input tap $(bar)
shows "$OURS" 60 || fail "opened again, it didn't load again"
vpn_off npd.vpntest
shows "$OWN" 60 || fail "it didn't load again once the VPN was off, the page in front"

log "Proton VPN: its own words, and its app"
adb install -r "$WORK/proton.apk" > /dev/null
adb shell appops set ch.protonvpn.android ACTIVATE_VPN allow
vpn_on ch.protonvpn.android
shows "In Proton VPN: Settings" 60 || fail "no words for Proton VPN"
adb exec-out screencap -p > "$OUT/proton.png"
tap "Open Proton VPN" || fail "no button to Proton VPN"
await 15 in_front ch.protonvpn.android || fail "the button opened $(front)"
vpn_off ch.protonvpn.android
icon
shows "$OWN" 60 || fail "it didn't load again once Proton VPN was off"

CRASH=$(adb logcat -d -s AndroidRuntime:E | grep -F -A 12 "Process: $PKG," || true)       # (Google's own programs do, now and then)
if [ -n "$CRASH" ]; then echo "$CRASH"; fail "NewPipe Sync crashed"; fi
adb logcat -d -s VpnRefusal:I | tail -8
echo "VPN TEST PASSED"
