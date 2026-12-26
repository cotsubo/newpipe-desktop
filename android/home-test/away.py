#!/usr/bin/env python3
"""
A film from Home Media goes on when you turn the phone to full screen and back, leave the app, and
open it again: the real NewPipe Sync APK on an Android emulator, with a stand-in for the family's
server (server.py) on this machine, over a connection that is slow.

    python3 android/home-test/away.py <signed NewPipe Sync apk>
    python3 android/home-test/away.py <signed NewPipe Sync apk> mobile        (the second half of it)

Checks: to full screen and back a film doesn't stop, and nothing of it is loaded once more. Nor when
you leave the app: its sound goes on, and once what is loaded runs low it loads small pieces; in the
notification it can be paused and goes on at once. Opened again its picture is there, and better pieces
take the place of the small ones; after a few seconds away nothing is loaded once more. The "Background"
button does the same. Left before it played, a film begins where you had stopped, not at its
beginning, and so does its sound when you stay away. The next film in the queue has its picture when
you look, and is only its sound when you don't.

And when the phone goes over to mobile data in the background: without any network a film plays on, with
what is loaded. Then the smallest pieces are loaded, and of a film's own file only its sound; but while it
is paused it stays as it is. Nor does it need its picture when it was paused first, and then left.

How long a film stands still comes from Android's media controls (dumpsys media_session). When something
is wrong the test says so and goes on; it lists all of that at its end.
Needs adb with one emulator running whose image allows adb root.
"""
import struct
import subprocess
import sys
import time

from emulator import (PKG, clock, crashed, find, install, log, picture, place, prefer, run, server, session,
                      shell, stop_app, test, wifi)

APK, MOBILE = sys.argv[1], sys.argv[2:] == ["mobile"]
LONG, SHORT = "The Long Way Home", "Snowed In"
LONG_ID, SHORT_ID = "c" * 32, "a" * 32
STOPPED = 1800           # seconds: there it was stopped on the TV
PIECE = 3.003            # seconds
FILM = "540 300"         # a place on the film, with the phone upright and in full screen
HOME = "input keyevent KEYCODE_HOME"
# the button in the player's notification (NewPipe's name for that is a bit long)
PRESS = f"am broadcast -a {PKG}.player.MainPlayer..player.MainPlayer.PLAY_PAUSE > /dev/null"
# like a tap on its icon: what was on the screen is there again (anything else opens the first page)
OPEN = (f"am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000"
        f" -n {PKG}/org.schabi.newpipe.MainActivity > /dev/null")
MOST = 1.0               # seconds that a film may stand still
WRONG = []
TOLD = set()


def wrong(what):
    WRONG.append(what)
    log("WRONG:", what)
    picture(f"wrong-{len(WRONG)}")


def check(ok, what):
    if not ok:
        wrong(what)
    return ok


def until(seconds, ask):
    """Asks again and again until the answer is yes, or the time is over: the last answer."""
    end = time.time() + seconds
    while True:
        answer = ask()
        if answer or time.time() > end:
            return answer
        time.sleep(0.5)


def told():
    """What the app's log says about films since this was asked last."""
    for line in run("adb", "logcat", "-d", "-v", "time", "-s", "FilmPlay:V", "SmartPlay:V", check=False).splitlines():
        what = line.split(": ", 1)[-1]
        if line not in TOLD and "beginning of" not in line and not what.startswith(("\t", "Caused by")):
            TOLD.add(line)
            print(f"   | {line[6:18]} {what[:130]}", flush=True)


def asked():
    """The pieces of films that the server was asked for so far."""
    return server("film")["pieces"]


def sound_alone(film=LONG_ID):
    """How often it was asked for a film's sound alone."""
    return sum(f"/Audio/{film}/" in line for line in server("log").splitlines())


def line(bps, trip):
    server(f"line?bps={bps}&trip={trip}")
    log(f"   (the connection: {bps / 1e6} Mbit/s, {trip} s there and back)")


def plays(title=LONG):
    now = session()
    return now if now and now["plays"] and now["title"] == title else None


def turned():
    cur = shell("dumpsys window displays | grep -o 'cur=[0-9]*x[0-9]*' | head -1").strip()[4:].split("x")
    return int(cur[0]) > int(cur[1])


def shown():
    """What is on the screen, if the film's picture is, as a whole: the size that is written on it begins 30%
    from the left and 32% from the top of it, in every size. "bar": where the bar is that goes across it
    every three seconds, in %, or -1; "text": whether it has a subtitle now."""
    b = subprocess.run(["adb", "exec-out", "screencap"], capture_output=True, check=False).stdout
    if len(b) < 16:
        return None
    w, h = struct.unpack("<II", b[:8])
    start = len(b) - w * h * 4

    def at(x, y):
        o = start + (y * w + x) * 4
        return b[o:o + 3]

    def back(x, y):
        return all(abs(a - c) < 16 for a, c in zip(at(x, y), (47, 61, 89)))

    across = [x for x in range(w) if back(x, h * 19 // 20)] if w > h else [0, w - 1]
    down = [y for y in range(h) if back(across[0] + 4, y)] if across else []
    if not down:
        return None
    left, wide, top, high = across[0], across[-1] - across[0] + 1, down[0], down[-1] - down[0] + 1
    white = [(x, y) for y in range(top, top + high, 2) for x in range(left, left + wide, 2) if min(at(x, y)) > 225]
    words = [(x, y) for x, y in white if y < top + high * 0.6]
    if not words:
        return None
    x, y = (min(x for x, y in words) - left) / wide, (min(y for x, y in words) - top) / high
    if abs(x - 0.30) > 0.03 or abs(y - 0.32) > 0.03:
        return None
    bar = [x for x in range(left, left + wide, 2)
           for red, _, blue in [at(x, top + high * 3 // 4)] if red > 150 and red - blue > 60]
    below = [y for x, y in white if y > top + high * 0.8 and 0.35 < (x - left) / wide < 0.65]
    return {"bar": 100 * (sum(bar) / len(bar) - left) / wide if bar else -1, "text": len(below) > 40}


def whole(name, seconds=6):
    """The film's picture is there within so many seconds, moves, and has its subtitles."""
    began = time.time()
    first = until(seconds, shown)
    took = time.time() - began
    picture(name)
    if check(first, f"{name}: the picture isn't there as a whole"):
        log(f"   … its picture was there {took:.1f} s later")
        check(until(6, lambda: abs((shown() or first)["bar"] - first["bar"]) > 0.5), f"{name}: the picture stands still")
        check(until(10, lambda: (shown() or first)["text"]), f"{name}: its subtitles aren't there")


def steady(what, does, seconds=12):
    """Does that on the phone while a film plays, and sees how long the film stands still within so many
    seconds. Gives back where it was before, and how many pieces the server had been asked for."""
    before, count = session(), len(asked())
    shell(does)
    time.sleep(seconds)
    after = session()
    if not before or not after or not before["plays"] or not after["plays"]:
        wrong(f"{what}: it doesn't play any more: {before} … {after}")
    else:
        lost = (after["since"] - before["since"]) / 1000
        log(f"{what}: it stood still for {lost:.1f} s (at {before['at']:.1f} … {after['at']:.1f} s)")
        check(abs(lost) < MOST, f"{what}: it stood still for {lost:.1f} s")
    told()
    return (before["at"] if before else 0), count


def once(what, at, count):
    """The film goes on as it is: nothing that was there is loaded again, only what comes later in it."""
    pieces = asked()
    were = {p["session"][:32] for p in pieces[:count]}
    new = [p for p in pieces[count:] if p["session"][:32] not in were]
    again = [p["piece"] for p in pieces[count:] if p["piece"] * PIECE < at + 6]
    check(not new, f"{what}: the film was begun once more")
    check(not again, f"{what}: loaded again: pieces {again[:8]} at {at:.0f} s (piece {int(at / PIECE)})")


def upright():
    """The screen doesn't turn by itself: else the player has no button for full screen."""
    now = shell("dumpsys settings | grep -m1 'name:accelerometer_rotation '").strip()
    if " value:0" not in now:
        log("   (the screen would turn by itself:", now + ")")
        shell("settings put system accelerometer_rotation 0")
        time.sleep(1)


def button(view):
    """The middle of a button of the player's. The film is paused for that: then they stay on the screen, but
    only if it was playing before."""
    for _ in range(5):
        upright()
        if not plays():
            shell("cmd media_session dispatch play")
            until(20, plays)
        shell("cmd media_session dispatch pause")
        time.sleep(1.5)
        at = find(view=view)
        if at:
            return f"{at[0]} {at[1]}"
    raise RuntimeError(f"the player shows no {view}")


def tap(title):
    x, y = place(title)
    shell(f"input tap {x} {y}")


def opened(bps=2_500_000, trip=0.2):
    """The app, closed and opened again, over a connection like that, with its films on the screen."""
    stop_app()
    line(bps, trip)
    shell(OPEN)
    place(LONG)
    time.sleep(3)                # (it measures the connection)


def begin(title=LONG):
    tap(title)
    if not until(40, lambda: plays(title)):
        raise RuntimeError(f"{title} doesn't play: {session()}")


def full_screen():
    """In and out, paused and while it plays. Gives back where the page has its "Background" button."""
    log("— full screen, and back")
    to_full = button("screenRotationButton")
    background = find(view="detail_controls_background")
    shell(f"input tap {to_full}")
    if not check(until(10, turned), "the player's button doesn't turn the screen"):
        return background
    time.sleep(2)                # (there NewPipe plays a video that was paused)
    back = button("screenRotationButton")
    was = session()
    shell(f"input tap {back}")
    check(until(10, lambda: not turned()), "the player's button doesn't turn the screen back")
    time.sleep(2)
    now = session()
    check(now and not now["plays"] and abs(now["at"] - was["at"]) < 0.5, f"paused, it was at {was}, and is at {now}")
    shell("cmd media_session dispatch play")
    time.sleep(4)
    for name, at, full in ("to full screen", to_full, True), ("back from full screen", back, False):
        upright()
        press = f"input tap {FILM}; sleep 0.7; input tap {at}"
        began = steady(name, press)
        if turned() != full:     # (the player's buttons were there already: the first tap took them away)
            began = steady(name, press)
        if check(turned() == full, f"{name}: the screen didn't turn"):
            whole(name.replace(" ", "-"))
        once(name, *began)
    return background


def left():
    """The app in the background for half a minute, and for a few seconds."""
    log("— the app is left, and opened again")
    at, count = steady("left with the home button", HOME)
    check(not sound_alone(), "in the background its sound was looked up alone")
    small = until(60, lambda: [p for p in asked()[count:] if p["width"] <= 640])
    check(small, f"in the background it loads big pieces: {[p['width'] for p in asked()[count:]]}")

    shell(PRESS)
    time.sleep(2)
    was, pressed = session(), clock()
    check(was and not was["plays"], "the notification's button doesn't pause it")
    shell(PRESS)
    time.sleep(8)
    now = plays()
    if check(now, "the notification's button doesn't let it go on"):
        took = (now["since"] + was["at"] * 1000 - pressed) / 1000
        log(f"paused in the background, it goes on {took:.1f} s after you press play")
        check(took < MOST, f"paused in the background, it goes on only after {took:.1f} s")
    told()
    time.sleep(12)
    line(12_000_000, 0.1)
    loaded = asked()[-1]["piece"]
    at, count = steady("opened again", OPEN)
    whole("opened-again")
    better = until(20, lambda: [p["piece"] for p in asked()[count:] if p["width"] > 640])
    if check(better, "opened again, it goes on in small pieces"):
        first = min([p["piece"] for p in small or []] or [0])
        log(f"   … loaded up to piece {loaded}, small ones from {first} on; better ones from {min(better)} on,"
            f" at {int(at / PIECE)}")
        check(min(better) <= max(first, (at + 25) / PIECE), "you have to look at the small pieces that were loaded")
    once("opened again", at, count)

    at, count = steady("left for four seconds", f"{HOME}; sleep 4; {OPEN}", 10)
    whole("left-for-four-seconds")
    once("left for four seconds", at, count)


def background(button_at):
    """The page's "Background" button, and back to the film by a tap on its page."""
    log('— the "Background" button')
    if not check(button_at, 'the page shows no "Background" button'):
        return
    alone = sound_alone()
    at, count = steady('the "Background" button', "input tap {} {}".format(*button_at))
    check(sound_alone() == alone, 'with the "Background" button its sound was looked up alone')
    once('the "Background" button', at, count)
    was = session()
    shell(f"input tap {FILM}")
    time.sleep(3)
    if check(until(20, plays), "it doesn't play on its page again"):
        whole("on-its-page-again", 15)
        now = session()
        lost = (now["since"] - was["since"]) / 1000 if now and was else 999
        log(f"   … on its page again: it stood still for {lost:.1f} s")
        check(abs(lost) < 10, f"on its page again it is at {now}, and was at {was}")
    told()


def early():
    """The app is left before the film plays: for two seconds, and until its sound is heard."""
    for stays in False, True:
        log(f"— left before it plays, {'until its sound is heard' if stays else 'for two seconds'}")
        opened(800_000, 0.5)
        count, alone = len(asked()), sound_alone()
        tap(LONG)
        check(until(30, lambda: len(asked()) > count), "nothing of the film is loaded")
        time.sleep(1.5)
        already = session()
        shell(HOME)
        gone = time.time()
        if stays:
            now = until(60, plays)
            log(f"   … left with {already}; heard after {time.time() - gone:.0f} s, at {now and now['at']} s"
                f"{' (its sound alone)' if sound_alone() > alone else ''}")
            check(now and now["at"] >= STOPPED - 5, f"left before it played, in the background it is at {now}")
        else:
            time.sleep(2)
        told()
        shell(OPEN)
        now = until(60, lambda: shown() and plays())
        log(f"   … opened again, it plays {time.time() - gone:.0f} s after you left, at {now and now['at']} s")
        check(now and now["at"] >= STOPPED - 5, f"left before it played, and opened again, it is at {now}")
        told()
        first = min([p["piece"] for p in asked()[count:]] or [0])
        check(first * PIECE >= STOPPED - 10, f"it loaded piece {first}, far before the place where it was stopped")


def queue():
    """Two films in a queue, the second one chosen with "next": in the background, and right after that."""
    prefer(auto_queue_key=True)
    server("next?on=1")
    for looks in False, True:
        log(f"— the next film in the queue, {'right after you are back' if looks else 'in the background'}")
        opened(12_000_000, 0.1)
        begin(SHORT)
        time.sleep(6)            # (the one after it is looked up)
        count, alone = len(asked()), sound_alone()
        shell(HOME)
        time.sleep(4)            # (… once more: only its sound is needed now)
        check(plays(SHORT), f"in the background the first film doesn't play on: {session()}")
        if looks:
            shell(f"{OPEN}; cmd media_session dispatch next")
        else:
            shell("cmd media_session dispatch next")
            now = until(40, plays)
            check(now, f"the next film isn't heard: {session()}")
            check(sound_alone() > alone, "nobody looks, and the next film is loaded with its picture")
            told()
            time.sleep(3)
            shell(OPEN)
        now = until(40, lambda: shown() and plays())
        told()
        if check(now, f"the next film has no picture: {session()}"):
            whole(f"next-{'back' if looks else 'background'}")
            log(f"   … at {now['at']:.0f} s")
        check([p for p in asked()[count:] if p["piece"] > 100], "the next film isn't loaded in pieces")
    server("next?on=0")
    stop_app()
    prefer(auto_queue_key=False)


def metered():
    """Whether the phone's connection costs money."""
    return "NOT_METERED" not in "".join(
        n for n in shell("dumpsys connectivity").splitlines() if "NetworkAgentInfo{" in n)


def leave():
    """The app, by the home button, until its page has told the player that nobody looks."""
    now = shell("date '+%m-%d %H:%M:%S.000'").strip()
    shell(HOME)
    until(20, lambda: "moved to background" in shell(f"logcat -t '{now}' -s MainActivity:D", check=False))
    shell("timeout 120 am wait-for-broadcast-barrier", check=False)


def own_file(name, how):
    """A film's own file, which has its picture in it, when the phone goes over from this Wi-Fi to mobile data."""
    log(f"— a film's own file, and then mobile data: {how}")
    # (it says that it failed when it didn't)
    shell(f"cmd netpolicy set metered-network {name} false", check=False)
    if not until(60, lambda: wifi(1) and not metered()):
        raise RuntimeError(f"the emulator's Wi-Fi {name} costs money")
    opened(50_000_000, 0.02)
    count, alone = len(asked()), sound_alone(SHORT_ID)
    begin(SHORT)
    check(len(asked()) == count, "the short film doesn't play as it is")
    if how == "paused, and then left":
        shell("cmd media_session dispatch pause")
        time.sleep(2)
    leave()
    if how == "paused in the background":
        shell("cmd media_session dispatch pause")
        time.sleep(1)
    was = session()
    check(sound_alone(SHORT_ID) == alone, f"{how}: at home its sound was looked up alone")
    gone = f"cmd netpolicy set metered-network {name} true; svc wifi disable; sleep {{}}; svc wifi enable"
    if how == "it plays on":
        steady("without a network for eight seconds", gone.format(8), 1)
    else:
        shell(gone.format(3))
    if not until(90, lambda: wifi(1) and metered()):
        raise RuntimeError(f"the emulator's Wi-Fi {name} doesn't pass for mobile data")
    if how != "it plays on":
        time.sleep(5)            # (three seconds after that the app sees to it)
        check(sound_alone(SHORT_ID) == alone, f"{how}: it was looked up anew, though it is paused")
        shell("cmd media_session dispatch play")
    if check(until(30, lambda: sound_alone(SHORT_ID) > alone), f"{how}: on mobile data its picture is loaded, too"):
        now = until(20, lambda: plays(SHORT))
        if check(now and now["at"] >= was["at"] - 1, f"{how}: its sound alone doesn't go on from {was}: {session()}"):
            log(f"   … goes on with its sound alone, at {now['at']:.1f} s")
    told()


def in_pieces():
    """A film in pieces, in the background on mobile data, and without a network for a while."""
    log("— a film in pieces, on mobile data")
    opened(50_000_000, 0.02)
    tap(LONG)
    place("Add To")              # (nothing plays by itself there, unless you tell NewPipe to)
    time.sleep(2)
    shell(f"input tap {FILM}")
    if not until(30, plays):
        raise RuntimeError(f"{LONG} doesn't play on mobile data")
    time.sleep(2)
    at, count = steady("left on mobile data", HOME, 8)
    check(until(60, lambda: [p for p in asked()[count:] if p["width"] <= 256]),
          f"in the background it loads more than it has to: {[p['width'] for p in asked()[count:]]}")
    steady("without a network for eight seconds", "svc wifi disable; sleep 8; svc wifi enable", 5)


def mobile():
    name = shell("cmd netpolicy list wifi-networks").splitlines()[0].split(";")[0]
    try:
        for how in "it plays on", "paused in the background", "paused, and then left":
            own_file(name, how)
        in_pieces()
    finally:
        shell(f"cmd netpolicy set metered-network {name} false", check=False)


def main():
    install(APK, caption_user_set_key="English")
    shell("settings put secure immersive_mode_confirmations confirmed")      # (Android's word about full screen)
    server(f"stopped?at={STOPPED}")
    server("sound?on=1")
    if MOBILE:
        mobile()
    else:
        opened()
        begin()
        time.sleep(5)
        steady("it plays", ":", 5)
        whole("film")
        button_at = full_screen()
        left()
        background(button_at)
        early()
        queue()
    if crashed():
        print(crashed())
        WRONG.append("NewPipe Sync crashed")
    if "Audio sink error" in run("adb", "logcat", "-d", check=False):
        WRONG.append("the sound isn't in time with the picture")         # (the player says so when it is 0.2 s off)
    for what in WRONG:
        print("FAIL:", what)
    if WRONG:
        sys.exit(1)
    print("AWAY TEST PASSED")


if __name__ == "__main__":
    test(main)
