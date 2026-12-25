#!/usr/bin/env python3
"""
How soon a song from Home Media is to be heard when the connection is slow: the real NewPipe Sync
APK on an Android emulator, with a stand-in for the family's server (server.py) on this machine,
whose songs are like those saved from YouTube, 400 of them on one album.

    python3 android/home-test/songs.py <signed NewPipe Sync apk> [--measure]

When a song is heard comes from Android's media controls (dumpsys media_session), next to its list
of what puts out sound (dumpsys audio). For each case it prints what was loaded until then.
--measure: also what the app's log says, and no verdict.
Needs adb with one emulator running whose image allows adb root.
"""
import atexit
import datetime
import json
import os
import pathlib
import re
import subprocess
import sys
import tempfile
import time
import urllib.request

HERE = pathlib.Path(__file__).resolve().parent
APK = sys.argv[1]
MEASURE = "--measure" in sys.argv
OUT = pathlib.Path(os.environ.get("OUT") or tempfile.mkdtemp())
PKG = "org.schabi.newpipe.sync"
DATA = f"/data/data/{PKG}"
PORT = 8096
SERVER_ID = "0123456789abcdef0123456789abcdef"
SIGNED_IN = f"""<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="server">http://10.0.2.2:{PORT}</string>
    <string name="server_id">{SERVER_ID}</string>
    <string name="token">test</string>
    <string name="user_id">bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb</string>
    <string name="user_name">Test</string>
</map>
"""
MOST = 5        # seconds until a song is heard. (Here it is 0.2 to 3; until 0.29.3-sync.26 it was
                # 8 to 14 at 2.5 Mbit/s, and 27 at 0.8.)
FAILED = []


def log(*what):
    print("==", time.strftime("%T"), *what, flush=True)


def run(*command, said=None, check=True):
    done = subprocess.run(command, input=said, capture_output=True, text=True, errors="replace")
    if check and done.returncode:
        raise RuntimeError(f"{' '.join(command)[:200]}: {done.stdout[-500:]} {done.stderr[-500:]}")
    return done.stdout.replace("\r", "")


def shell(command, **kw):
    return run("adb", "shell", command, **kw)


def server(what):
    with urllib.request.urlopen(f"http://127.0.0.1:{PORT}/test/{what}", timeout=20) as r:
        return json.load(r)


def picture(name):
    with open(OUT / f"{name}.png", "wb") as f:
        subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=f, check=False)


def screen():
    shell("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml", check=False)
    return shell("cat /sdcard/ui.xml", check=False)


def place(text, seconds=60, view=""):
    """The middle of what shows this text (a view of that name), once it is there."""
    until = time.time() + seconds
    while time.time() < until:
        for node in re.findall(r"<node [^>]*>", screen()):
            shown = re.search(r' text="([^"]*)"', node).group(1)
            if shown == text and view in re.search(r' resource-id="([^"]*)"', node).group(1):
                a, b, c, d = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())
                return (a + c) // 2, (b + d) // 2
        time.sleep(0.5)
    picture("lost")
    raise RuntimeError(f"nothing on the screen says {text!r}")


def put(name, text):
    """Into a file that the app made: a new one wouldn't have the app's SELinux label."""
    shell(f"[ -f {DATA}/shared_prefs/{name} ]")
    shell(f"cat > {DATA}/shared_prefs/{name}", said=text)


def session():
    """What Android's media controls know: playing or not, where in the song (s), loaded to where,
    and since when it plays without a stop, on the phone's clock (ms since it was started)."""
    said = shell("dumpsys media_session", check=False)
    m = re.search(r"state=PlaybackState \{state=(\w+)(?:\(\d+\))?, position=(-?\d+), buffered position=(-?\d+),"
                  r" speed=([\d.]+), updated=(\d+)", said)
    title = re.search(r"description=(Test Song \d+)", said)
    if not m:
        return None
    plays, position, updated = m[1] in ("PLAYING", "3"), int(m[2]), int(m[5])
    return {"plays": plays, "title": title and title[1], "loaded": int(m[3]) / 1000,
            "at": (position + (clock() - updated if plays else 0)) / 1000, "since": updated - position}


def clock():
    """The phone's, in milliseconds since it was started."""
    return int(float(shell("cat /proc/uptime").split()[0]) * 1000)


def heard(title, after, seconds):
    """When this song began to be heard, on the phone's clock, once it plays on; or None."""
    until = time.time() + seconds
    while time.time() < until:
        first = session()
        if first and first["plays"] and first["title"] == title and first["since"] > after - 500:
            time.sleep(1)
            now = session()
            if now and now["plays"] and now["title"] == title and abs(now["since"] - first["since"]) < 300:
                return now["since"]
        time.sleep(0.1)
    return None


def sound(before):
    """When NewPipe Sync last began to put out sound before that moment (the phone's clock), or
    None: Android's own list of what plays (dumpsys audio), to check what the app says."""
    up, wall, zone = shell("echo $(cut -d' ' -f1 /proc/uptime) $(date +%s%N) $(date +%z)").split()
    offset = int(wall[:13]) - int(float(up) * 1000)
    uid = re.search(r"uid:(\d+)", shell(f"pm list packages -U {PKG}"))[1]
    said = shell("dumpsys audio", check=False)
    ours = set(re.findall(rf"piid:(\d+)\b[^\n]*?\bu(?:id)?/pid:{uid}/", said))
    last = None
    for line in said.splitlines():
        m = re.match(r"\s*(\d\d)-(\d\d) (\d\d):(\d\d):(\d\d):(\d{3}) player piid:(\d+) event:started", line)
        if m and m[7] in ours:
            year = datetime.datetime.now().year
            month, day, hour, minute, second, ms = map(int, m.groups()[:6])
            at = datetime.datetime.strptime(f"{year}-{month}-{day} {hour}:{minute}:{second} {zone}",
                                            "%Y-%m-%d %H:%M:%S %z").timestamp() * 1000 + ms - offset
            if at <= before:
                last = at
    return last


def table(times, tap, heard):
    """What was loaded, and when, in seconds after the tap. tap, heard: this machine's clock."""
    before = 0
    for t in sorted(times, key=lambda t: t["at"]):
        if t["at"] < tap - 60:
            continue
        size = t["sent"]
        until = t["until"] - tap if t["until"] else None
        early = heard is None or t["at"] < heard
        if early:
            before += size
        asked = " ".join(f"{k}={v[:6]}" for k, v in t["asked"].items())
        print(f"   {'·' if early else ' '} {t['at'] - tap:7.2f} –{until if until is not None else -1:7.2f} s "
              f"{size / 1000:8.1f} KB  {t['what'][:70]} {t['of']} {asked}".rstrip())
    print(f"   → {before / 1000:.0f} KB asked for before the sound", flush=True)


def stop_app():
    """Closes the app, and waits until Android has told everybody. Its status bar clears away what
    plays in an app that was stopped: hearing of that late, it would close the song that plays by then."""
    shell(f"am force-stop {PKG}")
    shell("timeout 120 am wait-for-broadcast-barrier", check=False)


def closed():
    """The app closed, with nothing of a song kept on the phone."""
    stop_app()
    shell(f"rm -rf {DATA}/cache/home-media {DATA}/cache/image_cache {DATA}/databases/exoplayer_internal.db*")


def listed(line):
    """The list of all songs in the music player, over a connection like that."""
    server("line?bps=0&trip=0")
    shell(f"am start -W -n {PKG}/org.schabi.newpipe.MainActivity")
    time.sleep(3)
    server(f"line?bps={line[0]}&trip={line[1]}")
    shell(f"am start -W -n {PKG}/org.schabi.newpipe.music.MusicListActivity"
          " --es kind all --es key all --es title Songs")


def does(command):
    """Runs that on the phone. Returns the phone's clock right before it, and this machine's."""
    said = shell(f"cat /proc/uptime; {command}; echo; cat /proc/uptime").split()
    before, after = float(said[0]), float(said[-2])
    log(f"   ({command.split()[0]}: {after - before:.2f} s)")
    return int(before * 1000), time.time() - (after - before)


def tap(x, y):
    return does(f"input tap {x} {y}")


def result(name, tapped, title, seconds=60):
    """Waits until this song is heard after a tap (tap()), and says how long it took."""
    phone, here = tapped
    at = heard(title, phone, seconds)
    took = None if at is None else (at - phone) / 1000
    out = None if at is None else sound(at + 700)
    log(f"{name}: " + ("not heard" if took is None else f"{took:.1f} s until it is heard")
        + ("" if out is None else f" (sound since {(out - phone) / 1000:.1f} s)"))
    table(server("times"), here, None if took is None else here + took)
    if MEASURE and took:
        story(phone, took + 0.5)
    if took is None:
        FAILED.append(f"{name}: not heard; {session()}")
        picture("silent")
        print(run("adb", "logcat", "-d", "-t", "400", check=False)[-6000:])
    elif took > MOST:
        FAILED.append(f"{name}: {took:.1f} s, more than {MOST}")
    return took


def story(phone, seconds):
    """What the app's log says in the first seconds after a tap (the phone's clock)."""
    up, wall = shell("echo $(cut -d' ' -f1 /proc/uptime) $(date +%s%N)").split()
    zero = int(wall[:13]) / 1000 - float(up) + phone / 1000
    pid = shell(f"pidof {PKG}", check=False).strip()
    for line in run("adb", "logcat", "-d", "-v", "epoch", "-T", f"{zero:.3f}", f"--pid={pid}",
                    check=False).splitlines():
        m = re.match(r"\s*(\d+\.\d+)\s+\d+\s+(\d+) \w (.*)", line)
        if m and 0 <= float(m[1]) - zero < seconds:
            print(f"   | {float(m[1]) - zero:6.2f} s  [{m[2]}] {m[3][:170]}")


def goes_on(name, seconds):
    """How many of so many seconds the song that plays stands still, or None when it doesn't play after
    them. (On the phone's clock: an emulator that stands still as a whole doesn't count.)"""
    before = session()
    time.sleep(seconds)
    after = session()
    lost = (after["since"] - before["since"]) / 1000 if before and after and after["plays"] else None
    log(f"{name}: after {seconds} s more, {'?' if lost is None else f'{lost:.1f}'} s of them stood still ({after})")
    return lost


def wifi(seconds):
    """Whether the emulator's Wi-Fi has internet within that time."""
    until = time.time() + seconds
    while time.time() < until:
        for line in shell("dumpsys connectivity", check=False).splitlines():
            if "NetworkAgentInfo{" in line and "WIFI" in line and "&VALIDATED" in line:
                return True
        time.sleep(1)
    return False


def main():
    log("install", APK)
    for _ in range(5):
        if subprocess.run(["adb", "root"], capture_output=True, check=False).returncode == 0:
            break
        time.sleep(2)            # just started, it may not listen yet
    time.sleep(2)
    run("adb", "wait-for-device")
    if shell("id -u").strip() != "0":
        raise RuntimeError("this emulator image doesn't allow adb root")
    everything = subprocess.Popen(["adb", "logcat", "-b", "all", "-v", "threadtime"],      # for when it goes wrong
                                  stdout=open(OUT / "log.txt", "w"), stderr=subprocess.DEVNULL)
    atexit.register(everything.terminate)
    run("adb", "install", "-r", APK)
    shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS", check=False)
    shell("svc wifi enable; svc data disable")
    if not wifi(60):             # it comes up without internet, now and then: join it anew
        shell("svc wifi disable; sleep 3; svc wifi enable")
        if not wifi(90):
            raise RuntimeError("the emulator's Wi-Fi has no internet")
    shell(f"am start -W -n {PKG}/org.schabi.newpipe.MainActivity")
    until = time.time() + 60
    while not shell(f"ls {DATA}/shared_prefs/home_media.xml", check=False) and time.time() < until:
        time.sleep(1)
    try:
        x, y = place("OK", 15)       # NewPipe's "Keep Android Open", every 30 days
        shell(f"input tap {x} {y}")
        time.sleep(2)
    except RuntimeError:
        pass
    stop_app()
    put("home_media.xml", SIGNED_IN)
    settings = shell(f"cat {DATA}/shared_prefs/{PKG}_preferences.xml")
    settings = re.sub(r'\s*<string name="service">.*?</string>', "", settings)
    put(f"{PKG}_preferences.xml", settings.replace(
        "</map>", '    <string name="service">Home Media</string>\n'
                  '    <boolean name="auto_queue_key" value="true" />\n</map>'))
    server("saved?on=1")
    server("album?songs=400")
    server("page?kb=20")

    for name, line in (("2.5 Mbit/s, 0.2 s there and back", (2_500_000, 0.2)),
                       ("0.8 Mbit/s, 0.5 s there and back", (800_000, 0.5)),
                       ("at home, 50 Mbit/s", (50_000_000, 0.01))):
        log("—", name)
        closed()
        listed(line)
        at = place("Test Song 10")              # the second one: they are in the order of the alphabet
        server("times")
        result("the first song", tap(*at), "Test Song 10")
        lost = goes_on("it", 12)
        if lost is None or lost > 1:
            FAILED.append(f"{name}: the song stood still for {lost} s")
        picture(f"first-{line[0]}")
        table(server("times"), time.time() - 12, None)
        # three songs on, one after the other
        shell("for i in 1 2; do cmd media_session dispatch next; sleep 0.7; done")
        result("three songs on", does("cmd media_session dispatch next"), "Test Song 102")
        # another one of the list while that one plays, and then the first one again
        for title, what in (("Test Song 1", "another song"), ("Test Song 10", "one that was played")):
            shell("cmd media_session dispatch pause; input keyevent BACK")
            at = place(title)                   # (while a song plays, the screen never rests)
            shell("cmd media_session dispatch play")
            time.sleep(1.5)
            server("times")
            result(what, tap(*at), title)
        shell("cmd media_session dispatch pause")

    log("— 2.5 Mbit/s, 0.2 s there and back, after three minutes with the list")
    closed()
    listed((2_500_000, 0.2))
    at = place("Test Song 10")
    shell("settings put global auto_time 0; date @$(($(date +%s) + 180))")
    server("times")
    result("the first song", tap(*at), "Test Song 10")
    shell("cmd media_session dispatch pause")

    log("— from a search, 2.5 Mbit/s: a tap on a song opens its page, which plays it")
    closed()
    server("line?bps=0&trip=0")
    shell(f"am start -W -n {PKG}/org.schabi.newpipe.MainActivity")
    time.sleep(4)                               # (it only searches when it is open already)
    server("line?bps=2500000&trip=0.2")
    shell(f"am start -W -n {PKG}/org.schabi.newpipe.MainActivity --ez key_open_search true"
          " --es key_search_string 'Test Song 3' --ei key_service_id 5")
    at = place("Test Song 3", view="itemVideoTitleView")        # (not what is in the search box)
    server("times")
    result("the song", tap(*at), "Test Song 3")
    # its queue is over after it: NewPipe adds one from its album, which is looked up by now
    lost = goes_on("it", 8)
    if lost is None or lost > 1:
        FAILED.append(f"from a search: the song stood still for {lost} s")
    picture("page")
    server("times")
    result("the next one on its album", does("cmd media_session dispatch next"), "Test Song 4")

    crashes = run("adb", "logcat", "-d", "-b", "crash")
    if f"Process: {PKG}" in crashes:
        print(crashes[-6000:])
        FAILED.append("NewPipe Sync crashed")
    for f in FAILED:
        print("FAIL:", f)
    if FAILED and not MEASURE:
        sys.exit(1)
    print("MEASURED" if MEASURE else "SONG TEST PASSED")


if __name__ == "__main__":
    answers = subprocess.Popen([sys.executable, str(HERE / "server.py"), str(PORT)],
                               stdout=open(OUT / "server.txt", "w"), stderr=subprocess.STDOUT)
    try:
        time.sleep(2)
        main()
    except (RuntimeError, OSError) as e:
        print("FAIL:", e, flush=True)
        picture("failed")
        print(run("adb", "logcat", "-d", "-t", "300", check=False)[-8000:])
        sys.exit(1)
    finally:
        answers.terminate()
