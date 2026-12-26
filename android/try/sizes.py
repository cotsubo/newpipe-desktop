#!/usr/bin/env python3
"""Only a trial: does the picture follow when a film's pieces change their size? It starts in 480p, the
connection gets slow with the first piece loaded, and fast again later."""
import pathlib
import sys
import time

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent.parent / "home-test"))
from away import LONG, STOPPED, asked, line, opened, plays, shown, tap, told, until  # noqa: E402
from emulator import install, log, picture, server, session, shell, test  # noqa: E402

APK = sys.argv[1]


def watch(seconds, name):
    """How long the picture stood still at the longest, while the film went on."""
    last, moved, worst, looks, gone, told_at = None, time.time(), 0.0, 0, 0, session()
    end = time.time() + seconds
    pictured = False
    while time.time() < end:
        now, t = shown(), time.time()
        looks += 1
        if now is None:
            gone += 1
        elif last is None or abs(now["bar"] - last) > 0.5:
            last, moved = now["bar"], t
        worst = max(worst, t - moved)
        if worst > 5 and not pictured:
            pictured = True
            picture(f"{name}-stands-still")
    after = session()
    picture(f"{name}-end")
    widths = {p["piece"]: p["width"] for p in asked()}           # (the last one that was asked for counts)
    first, last = int((told_at["at"] if told_at else 0) / 3.003), int((after["at"] if after else 0) / 3.003)
    log(f"{name}: played", " ".join(f"{n}:{widths.get(n)}" for n in range(first, last + 1)))
    log(f"{name}: {'FROZEN, ' if worst > 5 else ''}the picture stood still for {worst:.1f} s at most; {looks} looks,"
        f" {gone} times it wasn't there as a whole; the film went from {told_at and told_at['at']}"
        f" to {after and after['at']}, plays: {after and after['plays']}")
    told()


def main():
    install(APK, caption_user_set_key="English")
    shell("settings put secure immersive_mode_confirmations confirmed")
    server(f"stopped?at={STOPPED}")
    for n in range(1, 4):
        log(f"— round {n}")
        opened()
        count = len(asked())
        tap(LONG)
        until(30, lambda: len(asked()) > count and asked()[count]["took"] is not None)
        line(400_000, 0.3)
        if not until(40, plays):
            log("it doesn't play", session())
            continue
        watch(22, f"slow-{n}")
        line(12_000_000, 0.1)
        watch(60, f"fast-{n}")
    print("SIZES DONE")


if __name__ == "__main__":
    test(main)
