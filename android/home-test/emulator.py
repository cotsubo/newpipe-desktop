"""
The emulator with NewPipe Sync on it, signed in to the stand-in for the family's server (server.py) on
this machine: what the tests share that time what plays (songs.py, away.py).
"""
import atexit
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
OUT = pathlib.Path(os.environ.get("OUT") or tempfile.mkdtemp())      # for pictures and the log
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
    """Tells the stand-in for the family's server something, or asks it (server.py, /test/…)."""
    with urllib.request.urlopen(f"http://127.0.0.1:{PORT}/test/{what}", timeout=20) as r:
        said = r.read().decode()
        return json.loads(said) if "json" in r.headers["Content-Type"] else said


def picture(name):
    with open(OUT / f"{name}.png", "wb") as f:
        subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=f, check=False)


def screen():
    shell("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml", check=False)
    return shell("cat /sdcard/ui.xml", check=False)


def find(text=None, view=""):
    """The middle of what shows this text (or any), in a view of that name, if it is there now."""
    for node in re.findall(r"<node [^>]*>", screen()):
        shown = re.search(r' text="([^"]*)"', node).group(1)
        if text in (None, shown) and view in re.search(r' resource-id="([^"]*)"', node).group(1):
            a, b, c, d = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())
            return (a + c) // 2, (b + d) // 2
    return None


def place(text, seconds=60, view=""):
    """The same, once it is there."""
    until = time.time() + seconds
    while time.time() < until:
        at = find(text, view)
        if at:
            return at
        time.sleep(0.5)
    picture("lost")
    raise RuntimeError(f"nothing on the screen says {text!r}")


def reminder():
    """NewPipe's "Keep Android Open", every 30 days, covers the page: tapped away until it is gone (a tap
    that comes before Android has put it on the screen is lost)."""
    try:
        ok = place("OK", 15)
    except RuntimeError:
        return
    for _ in range(20):
        now = screen()
        if "Keep Android Open" in now:
            shell(f"input tap {ok[0]} {ok[1]}")
        elif "<node" in now:     # (it can't always be read)
            return
        time.sleep(1)
    raise RuntimeError("NewPipe's reminder doesn't go away")


def put(name, text):
    """Into a file that the app made: a new one wouldn't have the app's SELinux label."""
    shell(f"[ -f {DATA}/shared_prefs/{name} ]")
    shell(f"cat > {DATA}/shared_prefs/{name}", said=text)


def session():
    """What Android's media controls know: playing or not, where in it (s), loaded to where, and
    since when it plays without a stop, on the phone's clock (ms since it was started)."""
    said = shell("dumpsys media_session", check=False)
    m = re.search(r"state=PlaybackState \{state=(\w+)(?:\(\d+\))?, position=(-?\d+), buffered position=(-?\d+),"
                  r" speed=([\d.]+), updated=(\d+)", said)
    title = re.search(r"description=([^,\n]*)", said)
    if not m:
        return None
    plays, position, updated = m[1] in ("PLAYING", "3"), int(m[2]), int(m[5])
    return {"plays": plays, "title": title and title[1], "loaded": int(m[3]) / 1000,
            "at": (position + (clock() - updated if plays else 0)) / 1000, "since": updated - position}


def clock():
    """The phone's, in milliseconds since it was started."""
    return int(float(shell("cat /proc/uptime").split()[0]) * 1000)


def stop_app():
    """Closes the app, and waits until Android has told everybody. Its status bar clears away what
    plays in an app that was stopped: hearing of that late, it would close the song that plays by then."""
    shell(f"am force-stop {PKG}")
    shell("timeout 120 am wait-for-broadcast-barrier", check=False)


def wifi(seconds):
    """Whether the emulator's Wi-Fi has internet within that time."""
    until = time.time() + seconds
    while time.time() < until:
        for line in shell("dumpsys connectivity", check=False).splitlines():
            if "NetworkAgentInfo{" in line and "WIFI" in line and "&VALIDATED" in line:
                return True
        time.sleep(1)
    return False


def prefer(**settings):
    """These settings of the app, which isn't running: words, or yes and no."""
    name = f"{PKG}_preferences.xml"
    xml = shell(f"cat {DATA}/shared_prefs/{name}")
    for key, value in settings.items():
        xml = re.sub(rf'\s*<(string|boolean) name="{key}"([^>]*/>|>.*?</string>)', "", xml)
        setting = (f'<boolean name="{key}" value="{str(value).lower()}" />' if isinstance(value, bool)
                   else f'<string name="{key}">{value}</string>')
        xml = xml.replace("</map>", f"    {setting}\n</map>")
    put(name, xml)


def install(apk, **settings):
    """The app on the emulator, signed in, with Home Media chosen and these settings; not running."""
    log("install", apk)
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
    run("adb", "install", "-r", apk)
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
    reminder()
    stop_app()
    put("home_media.xml", SIGNED_IN)
    prefer(service="Home Media", **settings)


def crashed():
    """What Android says about it when the app crashed, or None."""
    crashes = run("adb", "logcat", "-d", "-b", "crash")
    return crashes[-6000:] if f"Process: {PKG}" in crashes else None


def test(main):
    """Runs that with the stand-in for the family's server."""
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
