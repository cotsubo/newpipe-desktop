#!/usr/bin/env python3
"""
Two films in a queue, and something happens just when the app is opened again, over and over:

    python3 android/try/race.py <signed apk> next     "next" 0.25 to 0.6 s after the app is there
    python3 android/try/race.py <signed apk> busy     the same on a phone that has a lot to do: the player
                                                      is busy with its decoder for longer then
    python3 android/try/race.py <signed apk> held     the same while the player's own thread is stopped
                                                      (hold.c), from before what comes next is put there
    python3 android/try/race.py <signed apk> end      the first film ends in the first 0.4 s after that

NewPipe looks up anew what comes next 0.4 s after you are back. Says for each round how it went.
"""
import pathlib
import re
import subprocess
import sys
import threading
import time

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent.parent / "home-test"))
HOW = sys.argv[2]
MINUTES = 5 if HOW in ("held", "end") else 8.5
del sys.argv[2:]
from away import *           # noqa
from away import OPEN, APK, LONG, SHORT, HOME, STOPPED
from emulator import PKG, find

BACK = OPEN.replace("start -W", "start")
ROUNDS = []
# for three seconds
LOAD = "for i in 1 2 3 4 5 6 7 8; do timeout 3 sh -c 'while :; do :; done' & done; wait"


def wall():
    """The phone's two clocks: ms since it was started, and the time of day in s."""
    up, day = shell("cat /proc/uptime; date +%s.%N").split("\n")[:2]
    return float(up.split()[0]) * 1000, float(day)


def said(tag, what, after):
    """When the phone's log last said that, after that time."""
    lines = run("adb", "logcat", "-d", "-v", "epoch", "-s", tag, check=False).splitlines()
    times = [float(l.split()[0]) for l in lines if what in l and re.match(r"\s*\d+\.\d+", l)]
    return max([t for t in times if t > after] or [0])


def back_and(press, wait):
    """Opens the app, and so long after it says that it is there, "next" is pressed."""
    log_of = subprocess.Popen(["adb", "logcat", "-T", "1", "-v", "epoch", "-s", "MainActivity:D"],
                              stdout=subprocess.PIPE, text=True)
    threading.Timer(12, log_of.kill).start()
    time.sleep(0.3)
    try:
        if HOW == "busy":
            subprocess.Popen(["adb", "shell", LOAD], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            time.sleep(0.4)
        subprocess.run(["adb", "shell", BACK], check=True)
        for line in log_of.stdout:
            if "moved to foreground" in line:
                break
        if press:
            time.sleep(wait)
            shell("cmd media_session dispatch next")
    finally:
        log_of.kill()


def held(day, part):
    """Opens the app; from 0.1 to 0.35 s after it is there the player's thread is stopped for 1.2 s, and
    "next" comes while it is. Says when all of that was."""
    log_of = subprocess.Popen(["adb", "logcat", "-T", "1", "-v", "epoch", "-s", "MainActivity:D"],
                              stdout=subprocess.PIPE, text=True)
    threading.Timer(12, log_of.kill).start()
    time.sleep(0.3)
    try:
        subprocess.run(["adb", "shell", BACK], check=True)
        for line in log_of.stdout:
            if "moved to foreground" in line:
                break
    finally:
        log_of.kill()
    time.sleep(0.05 + 0.25 * part)
    stopped = subprocess.Popen(["adb", "shell", f"/data/local/tmp/hold $(pidof {PKG}) ExoPlayer:Playb 1200"],
                               stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    time.sleep(0.5)
    shell("cmd media_session dispatch next")
    what = stopped.communicate(timeout=20)[0].strip()
    there = said("MainActivity:D", "moved to foreground", day)
    pressed = said("MediaSessionService:D", "KEYCODE_MEDIA_NEXT", day)
    try:
        a, b, call = what.split()
        what = f"stopped from {1000 * (float(a) - there):.0f} to {1000 * (float(b) - there):.0f} ms (in {call})"
    except ValueError:
        pass
    return f"next {1000 * (pressed - there):.0f} ms after the app is there; the player's thread: {what}"


def near_the_end():
    """Jumps to about 0:31 of the 40 seconds. (Paused: then the player's buttons stay on the screen.)"""
    for _ in range(4):
        if not plays(SHORT):
            shell("cmd media_session dispatch play")
            until(10, lambda: plays(SHORT))
        shell("cmd media_session dispatch pause")
        time.sleep(1.5)
        at = find(view="playbackSeekBar")
        if at:
            shell(f"input tap 650 {at[1]}; sleep 1; cmd media_session dispatch play")
            if until(10, lambda: plays(SHORT) and session()["at"] > 25):
                return True
    return False


def rounds():
    install(APK, caption_user_set_key="English")
    shell("settings put secure immersive_mode_confirmations confirmed")
    server(f"stopped?at={STOPPED}")
    server("sound?on=1")
    server("next?on=1")
    prefer(auto_queue_key=True)
    if HOW == "held":
        run("gcc", "-O2", "-static", "-o", "/tmp/hold", str(pathlib.Path(__file__).with_name("hold.c")))
        run("adb", "push", "/tmp/hold", "/data/local/tmp/hold")
        shell("chmod 755 /data/local/tmp/hold")
    over = time.time() + MINUTES * 60
    n = 0
    while time.time() < over:
        n += 1
        part = n * 0.618034 % 1
        opened(50_000_000, 0.02)
        begin(SHORT)
        time.sleep(3)            # (the one after it is looked up)
        if HOW == "end" and not near_the_end():
            log("   (no seek bar)")
            continue
        shell(HOME)
        time.sleep(2.5)          # (… once more: only its sound is needed now)
        up, day = wall()
        asked_at = time.time()
        if HOW == "held":
            when = held(day, part)
        elif HOW in ("next", "busy"):
            back_and(True, 0.13 + 0.37 * part)
            pressed = said("MediaSessionService:D", "KEYCODE_MEDIA_NEXT", day)
            there = said("MainActivity:D", "moved to foreground", day)
            when = f"next {1000 * (pressed - there):.0f} ms after the app is there"
        else:
            now = session()
            if not now or not now["plays"]:
                log("   (it doesn't play)", now)
                continue
            ends = day + (now["since"] + 40_000 - up) / 1000
            wait = ends - day - (time.time() - asked_at) - 0.3 - 0.45 * part      # (it takes 0.3 s to open)
            time.sleep(max(0, wait))
            back_and(False, 0)
            there = said("MainActivity:D", "moved to foreground", day)
            when = f"the film ends {1000 * (ends - there):.0f} ms after the app is there"
        now = until(30, lambda: shown() and plays(LONG))
        ok = bool(now) and now["at"] >= (0 if HOW == "end" else STOPPED - 10)
        ROUNDS.append(ok)
        log(f"round {n}: {'ok' if ok else 'WRONG'}: {when}; {now or session()}")
        if not ok:
            picture(f"wrong-{n}")
        told()
    stop_app()
    print(f"DONE: {len(ROUNDS)} rounds, {ROUNDS.count(False)} WRONG")
    if crashed():
        print(crashed())
        print("FAIL: it crashed")


if __name__ == "__main__":
    test(rounds)
