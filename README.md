# NewPipe Desktop

An unofficial desktop app for Debian and macOS, built on **NewPipe Extractor**, the engine
inside the NewPipe Android app. It opens in its own window (not in a web browser) and keeps
your library in NewPipe's own database format, so a backup from the phone opens here and a
backup made here opens on the phone.

What it does:

- **What's New**: your subscriptions' latest videos, with your NewPipe feed groups, a
  "hide watched" switch and automatic refresh (about 650 channels in under a minute).
- **Player**: picks the quality you set (default 1080p) or adapts to your connection.
  It has captions, chapters, playback speed, audio only and full screen, and resumes
  where you left off. A small player keeps playing in the corner while you browse.
- **Queue**: play a whole playlist, shuffle it, or add videos to play next.
- **Search, channels, playlists, comments, Trending** (the topic lists YouTube still has).
- **Library**: subscriptions, feed groups, local playlists, saved playlists, watch and
  search history, all in NewPipe's layout.
- **Import and export of NewPipe backups**: replace everything, or merge into what's here.

## Install on Debian

```sh
sudo apt install ./newpipe-desktop_1.0.2_all.deb
```

apt also installs what the app needs from Debian (a Java runtime, WebKitGTK and GStreamer).
NewPipe then shows up in the app grid. Your library lives in `~/.local/share/newpipe-desktop/`.

## Install on a Mac

1. Open `NewPipe-1.0.2-mac.dmg` and drag **NewPipe** onto **Applications**.
2. The app is not signed with an Apple developer account, so macOS blocks it the first time.
   Open it once, then go to **System Settings → Privacy & Security** and click
   **Open Anyway**. (On macOS 14 and older you can instead right-click the app and choose
   **Open**.)

It runs on Apple Silicon and Intel Macs, macOS 11 or newer. Your library lives in
`~/Library/Application Support/NewPipe Desktop/`.

From version 1.0.2 on, the Mac app updates itself. A few seconds after it opens, and every
6 hours while it runs, it looks for a newer release on this repository's Releases page. It
downloads the new `.dmg` in the background and checks it against the SHA-256 digest GitHub
publishes. The new version installs when you quit NewPipe, or right away from
**Restart now**. Turn this off, or check by hand, in Settings → **Updates** or with
**NewPipe → Check for Updates…**. Details of each update are in `update.log` next to your
library. The app has to be in a folder it can write to, such as Applications, to update itself.

## Bring over your phone's NewPipe

On the phone: NewPipe → Settings → Backup and restore → **Export database**. Copy the
`NewPipeData-….zip` to the computer. In the app, open Settings → **Choose backup…**.

To go the other way, use **Export** in Settings. It saves a `NewPipeData-….zip` in your
Downloads folder, which NewPipe on the phone can import.

## How it is built

```
backend/   Java engine: NewPipe Extractor, the library (SQLite, NewPipe schema v9),
           a local server on 127.0.0.1 behind a random secret path, a video proxy
           and DASH manifests built from NewPipe's stream list
web/       the interface (plain HTML/CSS/JS) and the Shaka video player
linux/     the Linux window: GTK 3 + WebKitGTK (Python)
mac/       the macOS window: AppKit + WKWebView (Swift)
packaging/ Debian package and macOS app/dmg build scripts, icons
```

Build the Debian package (needs JDK 17+):

```sh
sh packaging/linux/build-deb.sh          # -> dist/newpipe-desktop_<version>_all.deb
```

Build the Mac app on a Mac with the Xcode command line tools:

```sh
bash packaging/mac/build-mac.sh          # -> dist/NewPipe-<version>-mac.dmg
```

Or push a tag like `v1.0.0` to GitHub: `.github/workflows/build.yml` builds both installers
(the Mac one on GitHub's Mac machines), runs a start-up check, and attaches them to a release.
It builds on an Intel Mac machine by default, because GitHub's Apple Silicon machines were often
unavailable in December 2026. If GitHub retires its Intel machines, change `macos-15-intel` to
`macos-latest` in the workflow.

## When YouTube changes something

YouTube changes often, and NewPipe Extractor follows. When videos stop loading:

1. Find the latest tag at https://github.com/TeamNewPipe/NewPipeExtractor/releases
2. Put it in `backend/build.gradle.kts` (`NewPipeExtractor:vX.Y.Z`).
3. Rebuild and run `scripts/smoke-test.sh`, then rebuild the installers.

## License

GNU GPL v3 or later, the same as NewPipe. Shaka Player and mux.js are Apache 2.0.
This project is not affiliated with the NewPipe team.
