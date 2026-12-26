#!/bin/bash
# Moving a phone with one file, with the real NewPipe Sync APK on an Android emulator: a phone in
# use is exported (Settings → Backup and restore → Export database), wiped ("the new phone"), and
# the file imported there.
#
#   android/backup-test/phone.sh <signed NewPipe Sync apk>
#
# Checks: the file holds NewPipe's three entries and NewPipe Sync's own, without the Home Media
# sign-in, the device id or the pairing; after the import the new phone has its decimal settings
# (playback speed: NewPipe's own import drops them) and the update check's time as a Long, Home
# Media's settings but no sign-in and its own device id, Find torrents and the music player, and
# says what is left to do; a phone that imported before the fix is put right when the app
# starts; and "Import NewPipe Sync's data only" brings the data and leaves the library alone.
# Everything in it is made up. Needs adb with one emulator running whose image allows adb root,
# python3 and unzip.
set -euo pipefail
APK=$1
WORK=$(mktemp -d)
OUT=${OUT:-$WORK}
PKG=org.schabi.newpipe.sync
DATA=/data/data/$PKG
PREFS=$DATA/shared_prefs
SETTINGS=$PREFS/${PKG}_preferences.xml
TOKEN=TOKEN-0f2c4d6e8a
OLD_DEVICE=newpipe-sync-old-phone
# where the file pickers start: the phone's Download folder
DOWNLOADS='content://com.android.externalstorage.documents/document/primary%3ADownload'

log() { echo "== $(date +%T) $*"; }
fail() {
  echo "FAIL: $*"
  adb exec-out screencap -p > "$OUT/failed.png" || true
  echo "--- on screen"; texts | head -60 || true
  echo "--- settings files"; adb shell "ls -la $PREFS $DATA/files/music $DATA/no_backup" 2>&1 | cut -c1-160 || true
  echo "--- log"; adb logcat -d | grep -E "NpsBackup|E AndroidRuntime|FATAL|ImportExport|BackupRestore" | cut -c1-300 | tail -80 || true
  exit 1
}
screen() { # empty when it can't be read now (it keeps moving)
  adb shell "rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml" > /dev/null 2>&1 || true
  adb shell cat /sdcard/ui.xml 2> /dev/null || true
}
texts() { # what the screen says, a line each
  screen | python3 -c '
import html, re, sys
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    for k in ("text", "content-desc"):
        t = re.search(r" " + k + r"=\"([^\"]*)\"", n)
        if t and t.group(1).strip():
            print(html.unescape(t.group(1)).replace("\n", " "))'
}
shows() { # shows <text> <seconds>: until the screen says it (anywhere in a line)
  local until=$((SECONDS + $2))
  while [ $SECONDS -lt $until ]; do
    if grep -qF -- "$1" <<< "$(texts)"; then return 0; fi
    sleep 1
  done
  return 1
}
tap() { # tap <text> [tries]: what shows this text (or is described by it), once it is there
  local at
  for _ in $(seq "${2:-20}"); do
    at=$(screen | python3 -c '
import html, re, sys
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    for k in ("text", "content-desc"):
        t = re.search(r" " + k + r"=\"([^\"]*)\"", n)
        if t and html.unescape(t.group(1)).strip().lower() == sys.argv[1].lower():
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
row() { # a row of a settings screen, which may be further down
  local size w h
  for _ in 1 2 3 4; do
    if tap "$1" 4; then return 0; fi
    size=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1); w=${size%x*}; h=${size#*x}
    adb shell input swipe $((w / 2)) $((h * 3 / 4)) $((w / 2)) $((h / 4)) 300
    sleep 1
  done
  return 1
}
picking() { grep -q 'package="[a-z.]*documentsui"' <<< "$(screen)"; }
await() { # await <seconds> <command…>
  local until=$((SECONDS + $1)); shift
  while ! "$@"; do [ $SECONDS -lt $until ] || return 1; sleep 1; done
}
not() { ! "$@"; }
downloads() { # in Android's file picker: go to the Download folder
  tap "Show roots" 5 || true
  sleep 1
  tap "Downloads" 5 || tap "Download" 5 || true
  sleep 2
}
open_app() { adb shell am start -W -n $PKG/org.schabi.newpipe.MainActivity > /dev/null; }
close_app() { adb shell am force-stop $PKG; sleep 1; }
backup_screen() { # Settings → Backup and restore
  adb shell "am start -W -n $PKG/org.schabi.newpipe.settings.SettingsActivity" > /dev/null
  row "Backup and restore" || fail "no Backup and restore in Settings"
  shows "Export database" 20 || fail "Backup and restore didn't open"
}
has() { adb shell "cat $1" 2> /dev/null | grep -qF -- "$2"; }      # has <file> <text>
put() { # put <file the app made>, from stdin (its owner and SELinux label stay the app's)
  adb shell "[ -f $1 ]" < /dev/null || fail "the app made no $1"
  adb shell "cat > $1"
}
make() { # make <new file>, from stdin: owned and labelled as the app's own files are
  local top
  top=$DATA/$(cut -d/ -f1 <<< "${1#"$DATA"/}")        # shared_prefs, files or no_backup
  adb shell "mkdir -p $(dirname "$1")" < /dev/null
  adb shell "cat > $1"
  adb shell "chown -R $OWNER $top && chcon -R $LABEL $top && find $top -type d -exec chmod 771 {} + \
             && find $top -type f -exec chmod 660 {} +" < /dev/null || fail "can't hand $1 to the app"
}
setting() { # setting <kind> <name> <value>: into NewPipe's own settings, in place of what is there
  adb shell cat "$SETTINGS" > "$WORK/settings.xml"
  python3 - "$WORK/settings.xml" "$@" <<'PY'
import sys
from xml.sax.saxutils import escape
path, kind, name, value = sys.argv[1:5]
lines = ["<map>" if l.strip() == "<map />" else l
         for l in open(path, encoding="utf-8").read().splitlines()
         if f'name="{name}"' not in l and l.strip() != "</map>"]
if kind == "string":
    lines.append(f'    <string name="{name}">{escape(value)}</string>')
else:
    lines.append(f'    <{kind} name="{name}" value="{value}" />')
open(path, "w", encoding="utf-8").write("\n".join(lines + ["</map>", ""]))
PY
  put "$SETTINGS" < "$WORK/settings.xml"
}
first_start() { # the app opened once and closed: its settings files are there
  open_app
  await 60 adb shell "ls $PREFS/home_media.xml" > /dev/null 2>&1 || fail "the app didn't start"
  reminder
  sleep 3
  close_app
  OWNER=$(adb shell "stat -c %u:%g $PREFS/home_media.xml" | tr -d '\r')
  LABEL=$(adb shell "ls -Z $PREFS/home_media.xml" | awk '{print $1}' | tr -d '\r')
  [ -n "$OWNER" ] && [ -n "$LABEL" ] || fail "can't tell whose the app's files are"
}

log "install NewPipe Sync"
for _ in 1 2 3 4 5; do adb root > /dev/null 2>&1 && break; sleep 2; done       # (just started, it may not listen yet)
sleep 2; adb wait-for-device
[ "$(adb shell id -u | tr -d '\r')" = 0 ] || fail "this emulator image doesn't allow adb root"
adb shell "rm -f /sdcard/Download/NewPipeData-*.zip"
adb install -r "$APK" > /dev/null
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS || true
adb logcat -c

# ------------------------------------------------------------------ the old phone
log "the old phone: settings with decimals, Home Media signed in, torrent sources, a play log, paired"
first_start
setting float playback_speed_key 2.0
setting float playback_pitch_key 1.05
setting float adjustment_step_key 0.05
setting long update_expiry_key 1798012345
setting string import_export_data_path "$DOWNLOADS"
put "$PREFS/home_media.xml" <<XML
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="server">https://media.example.invalid</string>
    <string name="server_id">0123456789abcdef0123456789abcdef</string>
    <string name="token">$TOKEN</string>
    <string name="user_id">bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb</string>
    <string name="user_name">Pat</string>
    <string name="device_id">$OLD_DEVICE</string>
    <boolean name="smart_play" value="false" />
    <string name="movies_category">Family</string>
    <string name="save_pending">[{&quot;id&quot;:&quot;PENDING-1&quot;,&quot;url&quot;:&quot;https://example.invalid/v&quot;,&quot;kind&quot;:&quot;video&quot;,&quot;title&quot;:&quot;Waiting&quot;,&quot;at&quot;:1798000100}]</string>
    <string name="save_hidden">[&quot;hidden-1&quot;]</string>
</map>
XML
make "$PREFS/torrent_finder.xml" <<XML
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="sources">[{&quot;id&quot;:&quot;archive&quot;,&quot;name&quot;:&quot;Internet Archive&quot;,&quot;type&quot;:&quot;archive&quot;,&quot;enabled&quot;:true,&quot;mediatype&quot;:&quot;&quot;},{&quot;id&quot;:&quot;ab12cd34&quot;,&quot;name&quot;:&quot;My indexer&quot;,&quot;type&quot;:&quot;torznab&quot;,&quot;enabled&quot;:true,&quot;url&quot;:&quot;http://indexer.example.invalid:9117/api?apikey=K1&amp;q={query}&quot;,&quot;pages&quot;:1,&quot;follow&quot;:&quot;&quot;}]</string>
    <string name="history">[{&quot;item&quot;:&quot;a made-up film&quot;,&quot;title&quot;:&quot;A.Made.Up.Film&quot;,&quot;infohash&quot;:&quot;aaaa&quot;,&quot;source&quot;:&quot;My indexer&quot;,&quot;page_url&quot;:&quot;&quot;,&quot;kind&quot;:&quot;movie&quot;,&quot;time&quot;:1797000000}]</string>
    <string name="tf_min_seeders">5</string>
    <boolean name="tf_skip_downloaded" value="false" />
</map>
XML
make "$PREFS/npsync_music.xml" <<XML
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="choices">{&quot;0 https://example.invalid/watch?v=one&quot;:&quot;hymns&quot;}</string>
    <string name="sort_playlist">artist</string>
</map>
XML
make "$DATA/files/music/plays.jsonl" <<'JSON'
{"p":1,"at":1797000000000,"s":0,"u":"https://example.invalid/watch?v=one","t":"Song One","a":"An Artist","d":215}
{"p":1,"at":1797000060000,"s":0,"u":"https://example.invalid/watch?v=two","t":"Song Two","a":"Another Artist","d":180}
{"k":1,"at":1797000060000,"s":0,"u":"https://example.invalid/watch?v=one"}
JSON
make "$DATA/files/music/learned.json" <<'JSON'
{"0 https://example.invalid/watch?v=one":{"t":["hymn"],"c":"Music"}}
JSON
make "$DATA/no_backup/npd-sync.json" <<JSON
{"device":"old-phone-sync-id","seq":0,"ids":{},"pairing":{"k":"PAIRING-KEY-ID","s":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","m":"a-mac","n":"Test Mac","p":47321,"h":[]}}
JSON

log "Export database asks what of NewPipe Sync's own goes into the file (right after a start, without Wi-Fi)"
# so nothing but the export itself opens the database: no other screen of NewPipe, and no sync
adb shell "svc wifi disable; svc data disable"
backup_screen
tap "Export database" || fail "no Export database"
shows "one file moves your whole phone" 20 || fail "Export didn't ask what goes into the file"
for line in "Home Media: your server and settings. Not your sign-in." "Find torrents: your sources" \
            "Music player: what you played" "Never in the file: your Home Media sign-in"; do
  grep -qF "$line" <<< "$(texts)" || fail "the question doesn't say: $line"
done
adb exec-out screencap -p > "$OUT/export-question.png"
tap "Choose where to save" || fail "no button to go on"
await 30 picking || fail "Android's file picker didn't open"
tap Save 10 || true
if ! await 8 not picking; then downloads; tap Save 10 || fail "can't save in the file picker"; fi
await 20 not picking || fail "the file picker stays open"
SAID=$(texts)                   # (an error is only shown for a moment)
newest() { FILE=$(adb shell "ls -t /sdcard/Download/NewPipeData-*.zip 2> /dev/null | head -1" | tr -d '\r'); [ -n "$FILE" ]; }
await 10 newest || fail "no export file in the Download folder"
NAME=$(basename "$FILE")
whole() { adb pull "$FILE" "$WORK/export.zip" > /dev/null 2>&1 && unzip -tq "$WORK/export.zip" > /dev/null 2>&1; }
await 20 whole || { echo "$SAID"; fail "the export isn't a whole zip: $(wc -c < "$WORK/export.zip") bytes"; }
adb shell "svc wifi enable; svc data enable"
unzip -q -o "$WORK/export.zip" -d "$WORK/export"

log "the file: NewPipe's three entries, then NewPipe Sync's own, without what never travels"
[ "$(unzip -Z1 "$WORK/export.zip" | tr '\n' ' ')" = "newpipe.db newpipe.settings preferences.json newpipe-sync.json " ] \
  || fail "the file's entries are: $(unzip -Z1 "$WORK/export.zip" | tr '\n' ' ')"
grep -qF '"playback_speed_key":2.0' "$WORK/export/preferences.json" || fail "the playback speed isn't in NewPipe's settings entry"
python3 - "$WORK/export/newpipe-sync.json" "$TOKEN" "$OLD_DEVICE" <<'PY' || fail "NewPipe Sync's entry isn't as it should be"
import json, sys
text = open(sys.argv[1], encoding="utf-8").read()
doc = json.loads(text)
def check(ok, what):
    if not ok:
        sys.exit("NOT SO: " + what)
for secret in sys.argv[2:] + ["bbbbbbbbbbbbbbbb", "PENDING-1", "PAIRING-KEY-ID", "AAAAAAAAAAAAAAAA",
                              "old-phone-sync-id", "token", "user_id", "device_id", "save_pending"]:
    check(secret not in text, "it holds " + secret)
check(doc["format"] == 1 and doc["paired"] is True and doc["phone"], "format, paired, phone")
check(doc["kinds"].get("playback_speed_key") == "float", "the playback speed is a float")
check(doc["kinds"].get("playback_pitch_key") == "float", "the pitch is a float")
check(doc["kinds"].get("update_expiry_key") == "long", "the update check's time is a long")
home = doc["home_media"]
check(home["signed_in_as"] == "Pat", "who was signed in")
check(home["settings"] == {"server": "https://media.example.invalid",
                           "server_id": "0123456789abcdef0123456789abcdef",
                           "movies_category": "Family", "smart_play": False}, "Home Media's settings")
check(home["hidden"] == ["hidden-1"], "rows taken off the list")
torrents = doc["torrents"]
check([s["name"] for s in torrents["sources"]] == ["Internet Archive", "My indexer"], "sources")
check("apikey=K1&q={query}" in torrents["sources"][1]["url"], "a source's address, as typed")
check(torrents["settings"] == {"tf_min_seeders": "5", "tf_skip_downloaded": False}, "rules")
check(len(torrents["saved"]) == 1, "saved torrents")
music = doc["music"]
check(music["choices"] == {"0 https://example.invalid/watch?v=one": "hymns"}, "genre choices")
check(music["sorts"] == {"playlist": "artist"}, "list orders")
check([p.get("skipped", False) for p in music["plays"]] == [True, False], "plays and the skip")
check(list(music["learned"]) == ["0 https://example.invalid/watch?v=one"], "what was learned")
PY

# ------------------------------------------------------------------ the new phone
log "the new phone: NewPipe Sync installed and opened once"
adb shell pm clear $PKG > /dev/null
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS || true
first_start
NEW_DEVICE=$(adb shell cat "$PREFS/home_media.xml" | sed -n 's/.*name="device_id">\([^<]*\)<.*/\1/p' | tr -d '\r')
[ -n "$NEW_DEVICE" ] && [ "$NEW_DEVICE" != "$OLD_DEVICE" ] || fail "the new phone has no device id of its own"
if has "$SETTINGS" playback_speed_key; then fail "the new phone has a playback speed already"; fi
setting string import_export_data_path "$DOWNLOADS"

log "Import database asks which of NewPipe Sync's own data to bring, before it replaces anything"
backup_screen
tap "Import database" || fail "no Import database"
await 30 picking || fail "Android's file picker didn't open"
tap "$NAME" 8 || { downloads; tap "$NAME" 10 || fail "the export isn't in the file picker"; }
shows "This will override your current setup." 20 || fail "NewPipe didn't ask before importing"
tap OK || fail "no OK"
shows "Bring it to this phone too?" 20 || fail "the import didn't ask about NewPipe Sync's own data"
for line in "you sign in again here, as Pat" "Find torrents: 2 sources, rules, 1 saved" \
            "Music player: 2 plays, 1 genre choice" "The pairing with a Mac is never in a file"; do
  grep -qF "$line" <<< "$(texts)" || fail "the question doesn't say: $line"
done
adb exec-out screencap -p > "$OUT/import-question.png"
if has "$PREFS/torrent_finder.xml" "My indexer"; then fail "it was brought before the answer"; fi
tap "Bring what is ticked" || fail "no button to bring it"
shows "Do you want to also import settings?" 30 || fail "NewPipe didn't ask about its settings"
tap OK || fail "no OK"

log "after the restart it says what is left to do on this phone"
shows "Left to do on this phone" 90 || fail "it didn't say what is left to do"
for line in "Home Media: sign in again, as Pat" "Sync with your Mac: pair this phone"; do
  grep -qF "$line" <<< "$(texts)" || fail "it doesn't say: $line"
done
if grep -qF "download folders" <<< "$(texts)"; then fail "it asks for download folders, and none were set"; fi
adb exec-out screencap -p > "$OUT/left-to-do.png"
tap "Sign in" || fail "no Sign in button"
shows "Sign in again here, as Pat" 30 || fail "Settings → Home media didn't open, or doesn't say who to sign in as"
shows "Sign in with a code" 5 || fail "Home media's settings offer no sign-in"
adb exec-out screencap -p > "$OUT/home-media.png"
adb shell input keyevent KEYCODE_HOME
close_app

log "the new phone has it all, each setting of its own kind"
adb shell cat "$SETTINGS" > "$WORK/imported.xml"
for line in '<float name="playback_speed_key" value="2.0" />' '<float name="playback_pitch_key" value="1.05" />' \
            '<float name="adjustment_step_key" value="0.05" />' '<long name="update_expiry_key" value="1798012345" />'; do
  grep -qF "$line" "$WORK/imported.xml" || { grep -E "playback|adjustment|update_expiry" "$WORK/imported.xml" || true; fail "NewPipe's settings lack $line"; }
done
adb shell cat "$PREFS/home_media.xml" > "$WORK/home.xml"
for line in '<string name="server">https://media.example.invalid</string>' '<boolean name="smart_play" value="false" />' \
            '<string name="movies_category">Family</string>' '<string name="sign_in_again">Pat</string>' \
            "<string name=\"device_id\">$NEW_DEVICE</string>" 'hidden-1'; do
  grep -qF "$line" "$WORK/home.xml" || { cat "$WORK/home.xml"; fail "Home Media's settings lack $line"; }
done
for secret in "$TOKEN" 'name="token"' 'name="user_id"' "$OLD_DEVICE" save_pending PENDING-1; do
  if grep -qF "$secret" "$WORK/home.xml"; then fail "Home Media's settings hold $secret"; fi
done
has "$PREFS/torrent_finder.xml" "My indexer" || fail "Find torrents' sources didn't come"
has "$PREFS/torrent_finder.xml" '<string name="tf_min_seeders">5</string>' || fail "Find torrents' rules didn't come"
has "$PREFS/torrent_finder.xml" '<boolean name="tf_skip_downloaded" value="false" />' || fail "Find torrents' switch didn't come"
has "$PREFS/torrent_finder.xml" "A.Made.Up.Film" || fail "the saved torrents didn't come"
has "$PREFS/npsync_music.xml" "hymns" || fail "the genre choices didn't come"
has "$PREFS/npsync_music.xml" '<string name="sort_playlist">artist</string>' || fail "the list orders didn't come"
[ "$(adb shell "grep -c '\"p\":1' $DATA/files/music/plays.jsonl" | tr -d '\r')" = 2 ] || fail "the play log didn't come"
[ "$(adb shell "grep -c '\"k\":1' $DATA/files/music/plays.jsonl" | tr -d '\r')" = 1 ] || fail "the skip didn't come"
has "$DATA/files/music/learned.json" "hymn" || fail "what the music player learned didn't come"
if has "$DATA/no_backup/npd-sync.json" '"pairing"'; then fail "the new phone is paired"; fi
if has "$DATA/no_backup/npd-sync.json" "old-phone-sync-id"; then fail "the new phone has the old one's sync id"; fi

log "a phone that imported before the fix is put right when the app starts"
setting int update_expiry_key 1798012345
has "$SETTINGS" '<int name="update_expiry_key" value="1798012345" />' || fail "couldn't set the phone up"
open_app
sleep 5
adb shell input keyevent KEYCODE_HOME
close_app
has "$SETTINGS" '<long name="update_expiry_key" value="1798012345" />' \
  || { adb shell "grep update_expiry $SETTINGS" || true; fail "the update check's time is still not a Long"; }

log "Import NewPipe Sync's data only: onto a phone in use, without touching its library"
adb shell "rm -rf $PREFS/npsync_music.xml $PREFS/torrent_finder.xml $DATA/files/music"
SQL=
if adb shell 'command -v sqlite3' > /dev/null 2>&1; then
  SQL=1
  adb shell "sqlite3 $DATA/databases/newpipe.db \"INSERT INTO subscriptions (service_id,url,name,notification_mode) VALUES (0,'https://www.youtube.com/channel/KEPT','Kept',0)\"" \
    || fail "couldn't add a channel to the phone's library"
fi
setting float playback_speed_key 1.5       # the phone's own by now
backup_screen
row "Import NewPipe Sync's data only" || fail "no Import NewPipe Sync's data only"
await 30 picking || fail "Android's file picker didn't open"
tap "$NAME" 8 || { downloads; tap "$NAME" 10 || fail "the export isn't in the file picker"; }
shows "Bring it to this phone?" 20 || fail "it didn't ask what to bring"
adb exec-out screencap -p > "$OUT/own-data-question.png"
tap "Bring what is ticked" || fail "no button to bring it"
shows "Left to do on this phone" 30 || fail "it didn't say what is left to do"
tap Later || fail "no Later button"
sleep 2
adb shell input keyevent KEYCODE_HOME
close_app
has "$PREFS/torrent_finder.xml" "My indexer" || fail "Find torrents didn't come"
has "$PREFS/npsync_music.xml" "hymns" || fail "the genre choices didn't come"
[ "$(adb shell "grep -c '\"p\":1' $DATA/files/music/plays.jsonl" | tr -d '\r')" = 2 ] || fail "the play log didn't come"
has "$SETTINGS" '<float name="playback_speed_key" value="1.5" />' || fail "NewPipe's own settings were touched"
if [ -n "$SQL" ]; then
  [ "$(adb shell "sqlite3 $DATA/databases/newpipe.db \"SELECT COUNT(*) FROM subscriptions WHERE url LIKE '%KEPT'\"" | tr -d '\r')" = 1 ] \
    || fail "the phone's library was touched"
else
  echo "(no sqlite3 on this emulator image: didn't check that the library stays)"
fi

CRASH=$(adb logcat -d -s AndroidRuntime:E | grep -F -A 12 "Process: $PKG," || true)       # (Google's own programs do, now and then)
if [ -n "$CRASH" ]; then echo "$CRASH"; fail "NewPipe Sync crashed"; fi
echo "MOVE TEST PASSED"
