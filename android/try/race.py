#!/usr/bin/env python3
"""
Two films in a queue, and something happens just when the app is opened again, over and over:

    python3 android/try/race.py <signed apk> next     "next" 0.25 to 0.6 s after the app is there
    python3 android/try/race.py <signed apk> busy     the same on a phone that has a lot to do: the player
                                                      is busy with its decoder for longer then
    python3 android/try/race.py <signed apk> end      the first film ends 0.5 s after to 0.1 s before that

    python3 android/try/race.py <signed apk> held     "next" while what comes next has been looked up and
                                                      is on its way to the player: its thread is stopped
                                                      for 1.7 s then (hold.c)
    python3 android/try/race.py <signed apk> during   "next" while it is being looked up
    python3 android/try/race.py <signed apk> late     the first film ends while it is being looked up

In the last three the server takes 0.8 s for an answer, from just before you are back.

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
TRIP = 0.8 if HOW in ("held", "during", "late") else 0
MINUTES = 5 if TRIP else 8.5
del sys.argv[2:]
from away import *           # noqa
from away import OPEN, APK, LONG, LONG_ID, SHORT, HOME, STOPPED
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


def held():
    """Opens the app, and "next" comes while the server is asked for what comes next, or right after that,
    while the player's own thread is stopped. Says when that was."""
    begun = time.time()
    shell(BACK)
    asked = None
    while not asked and time.time() < begun + 8:
        asked = next((t["at"] for t in server("times")
                      if t["what"] == f"GET /Items/{LONG_ID}" and t["at"] >= begun), None)
        time.sleep(0.01)
    if not asked:
        return None
    stopped = None
    if HOW == "held":
        stopped = subprocess.Popen(["adb", "shell", f"/data/local/tmp/hold $(pidof {PKG}) ExoPlayer:Playb 1700"],
                                   stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        time.sleep(max(0, asked + TRIP + 0.25 - time.time()))
    else:
        time.sleep(TRIP * 0.8 * (len(ROUNDS) * 0.618034 % 1))
    shell("cmd media_session dispatch next")
    before = time.time()
    there = float(shell("date +%s.%N"))
    ahead = there - (before + time.time()) / 2                # how far the phone's clock is ahead of this one
    answered = asked + TRIP + ahead
    said_when = f"next {1000 * (said('MediaSessionService:D', 'KEYCODE_MEDIA_NEXT', begun + ahead) - answered):.0f} ms"
    if stopped:
        what = stopped.communicate(timeout=20)[0].strip()
        try:
            a, b = (1000 * (float(x) - answered) for x in what.split())
            what = f"the player's thread stopped from {a:.0f} to {b:.0f} ms"
        except ValueError:
            pass
        return f"{said_when} after the answer; {what}"
    return f"{said_when} after the answer"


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
        if HOW in ("end", "late") and not near_the_end():
            log("   (no seek bar)")
            continue
        shell(HOME)
        time.sleep(2.5)          # (… once more: only its sound is needed now)
        if TRIP:
            server(f"line?bps=50000000&trip={TRIP}")
            server("times")
        up, day = wall()
        asked_at = time.time()
        if HOW in ("held", "during"):
            when = held()
            if not when:
                log("   (it wasn't looked up)")
                continue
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
            wait = ends - day - (time.time() - asked_at) - 0.75 - 0.75 * part      # (it takes 0.3 s to open)
            time.sleep(max(0, wait))
            back_and(False, 0)
            there = said("MainActivity:D", "moved to foreground", day)
            when = f"the film ends {1000 * (ends - there):.0f} ms after the app is there"
        now = until(30, lambda: shown() and plays(LONG))
        ok = bool(now) and now["at"] >= (0 if HOW in ("end", "late") else STOPPED - 10)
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
