# NewPipe Desktop

An unofficial desktop app for Windows, macOS and Debian, built on **NewPipe Extractor**, the engine
inside the NewPipe Android app. It opens in its own window (not in a web browser) and keeps
your library in NewPipe's own database format, so a backup from the phone opens here and a
backup made here opens on the phone.

What it does:

- **What's New**: your subscriptions' latest videos, with your NewPipe feed groups,
  "hide Shorts" and "hide watched" switches and automatic refresh (about 650 channels in
  under a minute).
- **Player**: picks the quality you set (default 1080p) or adapts to your connection.
  It has captions, chapters, playback speed, audio only and full screen, and resumes
  where you left off. The mini player button (or the `i` key) shrinks the video into the
  corner and takes you back to the page you were on, so you can browse while it plays.
  Videos that YouTube dubbed into other languages play in English (or the language you
  choose in Settings), else in their original language.
- **With a VPN on**: YouTube refuses to play videos to the addresses of many VPNs, because so many
  people share them ("Sign in to confirm you're not a bot"). NewPipe then offers to use your
  normal internet connection for YouTube, and for nothing else. Once you have said yes it changes
  over by itself whenever YouTube refuses, and tries the VPN again every few hours and whenever
  your connection changes. YouTube and your internet provider then see what NewPipe loads from
  YouTube; everything else stays in the VPN. Settings → *Go around a VPN that YouTube refuses*
  shows which way YouTube goes now, and turns it off. It needs Java 19 or newer (the Mac and
  Windows apps bring theirs; Debian 13 has it), and a VPN whose kill switch is on lets nothing
  past it: then leave NewPipe out of the VPN in the VPN's own app (split tunneling).
- **Downloads**, as in NewPipe on Android: a video at any quality up to 4K (picture and sound
  are fetched apart and joined into one MP4 or WebM file), the sound alone (M4A or Opus), or
  captions (SRT or WebVTT). Downloads run three connections at a time, can be paused, and
  carry on where they stopped, also after NewPipe was closed. They go to your Downloads
  folder unless you choose another one in Settings.
- **Queue**: play a whole playlist, shuffle it, or add videos to play next. Move queued
  videos up and down (arrows or drag) to change what comes next, on the video page or from
  the mini player. While a queue plays as sound (the music player, background play), its **next
  three songs are downloaded ahead**, so each starts at once and plays to its end through a
  connection that drops, from YouTube, Home Media or the Internet Archive. They are kept in the
  app's own folder while it runs (at most about 300 MB, the songs played last too, for going
  back) and removed when it closes. Of anything over 60 MB only the first 16 MB; with the
  picture on nothing is loaded ahead.
- **Smart shuffle** (a playlist's Shuffle button): every song once before any repeats, the ones
  you haven't heard lately first and those you just heard last (your watch history), and never
  one artist twice in a row when the playlist allows it. The same order as NewPipe Sync's on the
  phone. Settings → Smart shuffle off makes it plain random.
- **Music player** (sidebar), as in NewPipe Sync (the same sorting and mixes): the songs in your
  playlists and watch history, and Home Media's music when you are signed in, sorted by genre.
  *Play your morning/evening mix* follows what you play at this time of day and what plays now, a
  few songs of one genre and then one that sounds like it; *Made for you* has a mix of each genre
  you like, Rediscover and Recently added, and Christmas, Easter and the other holidays in their
  season (outside it their songs stay out of the mixes). A song's radio and the mixes also play
  songs like yours that you haven't saved, downloaded or heard, about one after every two of your
  own, marked *New* under Up next (YouTube says which songs are like one; Settings → New songs on
  the radio, or the page's ⋮ menu, turns it off). Below: Played lately (a click plays that
  song's radio), Genres, Your playlists, Your artists and Albums. A bar along the bottom plays on
  while you use the rest of the app: shuffle, previous, next, repeat, volume, *Up next* (a click
  on the song opens **Now playing**) and *Play with the picture*. A song's ⋮ menu changes its
  genre. What you play and the genres you choose are kept on this computer and shared with
  NewPipe Sync on a paired phone, so they count on both ([below](#sync-with-your-phone)).
- **Home Media** (sidebar): the family's own movies, shows, courses and music on the Jellyfin
  server, as NewPipe Sync shows them on the phone (the same code): Movies (Recently added first,
  each series as one entry, Category and Sort), Continue watching, Saved videos, Courses, Shows,
  Music (albums), Playlists and Recently added, and search. Films play as they are when the Mac
  can (MP4/MOV with H.264 or HEVC), else repackaged for the Mac without losing quality (an MKV,
  or sound the Mac doesn't play, such as DTS). Where the connection isn't clearly faster than
  that (away from home, say), the picture follows the connection: the server converts the film
  while it plays, in sizes from 1080p to 144p, and the app loads each three seconds of it in the
  best size that comes in time. So a film starts within about five seconds, at once in the best size
  that won't make it wait, and gets smaller for a while instead of stopping when the connection
  gets slow. How fast it is, is measured when you open Home Media, and on everything that loads.
  A film is looked up as soon as the pointer rests on it, so a click begins with the film itself;
  and over a slow connection the pictures on the pages are smaller ones.
  The video page's **Quality** button says what plays, and has the sizes to choose one that
  stays. NewPipe Sync does the same on the phone ("Auto"). Captions, chapters,
  "Next" (the next lesson, episode or song), background play and the queue work as for any video.
  The server is told where you are, so Continue watching, the TV and the phone pick up where you
  stopped, and a film you stopped part-way elsewhere picks up there. Download saves the original
  file. What you start comes first: a song's sound (or a film) is loaded before anything else,
  without the cover that is saved inside the song's file, and the pictures, the *Up next* list
  and the songs after it wait until it plays (half a minute at most), so it starts in a few
  seconds over a slow connection too. Sign in once in Settings →
  **Home Media** (a code you approve in a Jellyfin app, or user name and password); the Mac finds
  the server on the home Wi-Fi by itself (it has no Tailscale): the address that worked last, then
  Jellyfin's discovery, then a look round the home network for the family server's id.
- **When the internet goes out** (a storm, say) Home Media still plays, straight from the server
  over your home network. The app goes over to it by itself when a page can't load, says so in a
  bar at the top, and searches Home Media instead of YouTube; when the internet is back it offers
  the way back to where you were. NewPipe Sync does the same on the phone. On a Mac, macOS has to
  let NewPipe use the home network (it asks once; System Settings → Privacy & Security → Local
  Network): when it doesn't, NewPipe says so at the top, before the internet goes out.
- **Internet Archive** (sidebar): archive.org's public-domain films, TV, cartoons, LibriVox
  audiobooks and old-time radio, as in NewPipe Sync: the same categories and search filters; an
  audiobook or radio series opens as a playlist of its chapters.
- **Save to Home Media**, as on the phone: on a YouTube or Internet Archive video's page (or its
  ⋮ menu), *Save to Home*: the laptop downloads it into Home Media as a video, song or audiobook
  (archive.org films and torrents also as a movie or TV show). A YouTube playlist's page has
  *Save to Home Media* for the whole playlist (songs or videos), kept as a playlist. A magnet
  link or `.torrent` address pasted into the search box is saved the same way. **Saving to Home
  Media** (under Home Media in the sidebar) shows each save with a bar, saves made on the phone
  too, with Stop, Delete, Don't send and Ask again as on the phone.
- **Find torrents** (sidebar), as in NewPipe Sync (the same search code): one name, or a list
  (one per line, or a .txt / .csv file: its first column), searched across your sources and
  ranked by how many of your words are in the name, preferred words and seeders. What you pick is
  saved to Home Media and the laptop downloads it; on a list the best matches are ticked for
  *Save ticked*, and *Save the best match by itself* works through the whole list. Its pages:
  **Sources** (paste a site's address and its search is found; Jackett, Prowlarr, RSS/Torznab
  feeds, the Internet Archive, typed search addresses; each can be tested, changed, moved and
  turned off), **Picking the best match** and **Saved torrents**. The Mac keeps its own sources
  and rules (the phone keeps its own); to begin with it searches the Internet Archive alone.
- **Putting a Home Media video where it belongs**, as on the phone: a Home Media video's ⋮ menu
  (and *Move or add* on its page) has *Move to Movies, Shows or Saved videos* (a movie by its
  name and year, an episode by its show, season and episode; the laptop moves the file), *Add to
  a Home Media playlist or series* (or a new playlist or movie series), and, inside a playlist
  or series, *Remove from this playlist*. A finished save's ⋮ on Saving to Home Media moves all of
  it (a torrent of films saved as Video, say).
- **Search, channels, playlists, comments, Trending** (the topic lists YouTube still has).
  The search page has YouTube, Home Media and Internet Archive at the top; on Home Media's and
  the Archive's pages the search box searches there.
- **Library**: subscriptions, feed groups, local playlists, saved playlists, watch and
  search history, all in NewPipe's layout.
- **Import and export of NewPipe backups**: replace everything, or merge into what's here.

## Install on Debian

```sh
sudo apt install ./newpipe-desktop_1.9.4_all.deb
```

apt also installs what the app needs from Debian (a Java runtime, WebKitGTK and GStreamer).
NewPipe then shows up in the app grid. Your library lives in `~/.local/share/newpipe-desktop/`.

## Install on a Mac

1. Open `NewPipe-1.9.4-mac.dmg` and drag **NewPipe** onto **Applications**.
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

## Install on Windows

1. Run `NewPipe-<version>-windows-setup.exe`.
2. The installer is not signed with a paid certificate, so Windows may say "Windows protected your
   PC". Click **More info**, then **Run anyway**.

It installs for you alone, without administrator rights, on Windows 10 (version 1903 or newer) and
Windows 11. Java comes with it. The window uses Microsoft's WebView2, which is part of Windows 11
and of nearly every Windows 10; the installer adds it where it is missing. Your library lives in
`%LOCALAPPDATA%\NewPipe Desktop\` and stays there if you uninstall NewPipe.

The Windows app updates itself the way the Mac app does (Settings → **Updates**): it downloads the
new installer in the background, checks it against the SHA-256 digest GitHub publishes, and runs it
quietly when you close NewPipe, or right away from **Restart now**.

Phone sync: when you turn it on, Windows asks whether Java may use your network. Allow it on
private networks, or the phone can't reach the PC. Unlike the Mac, the PC doesn't announce itself
on the network, so give it a fixed address in your router if the phone stops finding it
([more](#sync-with-your-phone)).

## Bring over your phone's NewPipe

On the phone: NewPipe → Settings → Backup and restore → **Export database**. Copy the
`NewPipeData-….zip` to the computer. In the app, open Settings → **Choose backup…**.

To go the other way, use **Export** in Settings. It saves a `NewPipeData-….zip` in your
Downloads folder, which NewPipe on the phone can import.

## Sync with your phone

**NewPipe Sync** is NewPipe for Android with sync added. It keeps subscriptions, playlists and
saved playlists the same on the phone and the Mac, both ways, over your home Wi-Fi. In the app:
Settings → **Sync with your phone** → **Pair a phone**, and scan the code with the phone's camera
(the page it opens also has the download). Details: [android/README.md](android/README.md).

**The music player's memory goes along** (from 1.6.0, with NewPipe Sync 0.29.3-sync.23): what
played on the phone counts here and what played here counts on the phone, each play once however
often they sync; a genre you chose for a song on one shows on the other, and where they differ
the newer choice wins. A second phone paired with this computer gets it all through it. Only
what is new travels. Nothing is ever removed from another device: taking a video out of the
watch history here makes this computer's music player forget its plays (and not take them back),
and the phone keeps its own. While Settings → *Keep watch history* is off, this computer keeps
no listening, its own or a phone's. An older app on either side syncs subscriptions and
playlists as it always did and leaves the music alone, until both are updated. The rules in
full: [android/README.md](android/README.md#the-music-players-log-goes-along).

**On Windows and Debian** a phone pairs the same way: the pairing code holds the computer's
addresses, and everything above works there. Only the Mac app announces itself on the network
(Bonjour), which is how a phone finds a computer again after its address changed. A PC or a
Debian computer whose address changes has to be paired again, so give it a fixed address in your
router. (What is tried in every build: this engine on Linux with NewPipe Sync on an Android
emulator. Not tried: a Windows PC or a Debian desktop with a real phone on a home network.)

Both apps also watch the official NewPipe and NewPipe Extractor for new releases and say when
one is out, since those need merging into NewPipe Sync and this app by hand.

## How it is built

```
backend/   Java engine: NewPipe Extractor, the library (SQLite, NewPipe schema v9),
           a local server on 127.0.0.1 behind a random secret path, a video proxy,
           DASH manifests built from NewPipe's stream list, and downloads (joined with
           NewPipe's own MP4/WebM/Ogg writers, in org/schabi/newpipe/streams)
web/       the interface (plain HTML/CSS/JS) and the Shaka video player
linux/     the Linux window: GTK 3 + WebKitGTK (Python)
mac/       the macOS window: AppKit + WKWebView (Swift)
windows/   the Windows window: WinForms + WebView2 (C#, .NET Framework 4.8, part of Windows)
sync/      phone sync code shared by the engine and NewPipe Sync (subscriptions and
           playlists; the music player's log, which both apps also keep with it), and its
           tests (sync/test/run.sh, and sync/test/old-peers.sh: old and new versions together)
android/   NewPipe Sync: the sync's Android part, added to an official NewPipe release.
           The engine also compiles NewPipe Sync's Home Media and Internet Archive services
           (android/extractor/home, android/extractor/archive), its Saving to Home Media
           rows (SaveProgress.java), Find torrents' search engine (android/app/…/torrents:
           Finder, Sources, Matching, Web, PirateBay) and the music player's sorting and mixes
           (android/app/…/music: MusicSong, MusicGenres, MusicSeasons, MusicPatterns, MusicMix):
           one copy of that code for both apps
docs/      the page the phone pairing code opens (GitHub Pages)
packaging/ Debian package, macOS app/dmg and Windows installer build scripts, icons
```

Build the Debian package (needs JDK 17+):

```sh
sh packaging/linux/build-deb.sh          # -> dist/newpipe-desktop_<version>_all.deb
```

Build the Mac app on a Mac with the Xcode command line tools:

```sh
bash packaging/mac/build-mac.sh          # -> dist/NewPipe-<version>-mac.dmg
```

Build the Windows installer on Windows, in Git Bash, with JDK 17+, the .NET SDK and Inno Setup 6:

```sh
bash packaging/windows/build-windows.sh  # -> dist/NewPipe-<version>-windows-setup.exe
```

Or push a tag like `v1.0.0` to GitHub: `.github/workflows/build.yml` builds all three installers
(the Mac and Windows ones on GitHub's Mac and Windows machines), tries them out (the Windows one is
installed, opened, updated and uninstalled: `packaging/windows/test-windows.cjs`), and attaches
them to a release.
It builds on an Intel Mac machine by default, because GitHub's Apple Silicon machines were often
unavailable in December 2026. If GitHub retires its Intel machines, change `macos-15-intel` to
`macos-latest` in the workflow.

## Videos that stop after a minute

Since late 2026 YouTube gives some playback sessions a rule that stops serving a video one
minute in (NewPipe issue 13824: "plays for a minute, then buffers forever"). The app checks
each session when it looks a video up and asks again when it got such a session; if YouTube
still refuses part of a video while it plays, the app fetches fresh addresses and carries on.
NewPipe Sync gets the same check inside its copy of NewPipe Extractor
(`android/extractor/one-minute-sessions.patch`).

## When YouTube changes something

YouTube changes often, and NewPipe Extractor follows. When videos stop loading:

1. Find the latest tag at https://github.com/TeamNewPipe/NewPipeExtractor/releases
2. Put it in `backend/build.gradle.kts` (`NewPipeExtractor:vX.Y.Z`), and in
   `Upstream.EXTRACTOR` (`backend/src/main/java/npd/Upstream.java`).
3. Rebuild and run `scripts/smoke-test.sh`, then rebuild the installers.
4. NewPipe Sync: put the same tag in `extractor_tag` in `android/upstream.properties` and raise
   `sync_revision` (see android/README.md).

## License

GNU GPL v3 or later, the same as NewPipe. The MP4, WebM and Ogg writers in
`backend/src/main/java/org/schabi/newpipe/streams` come from the NewPipe app (GPL v3 or
later, the NewPipe team). Shaka Player and mux.js are Apache 2.0.
This project is not affiliated with the NewPipe team.
