# NewPipe Sync (Android)

NewPipe Sync is the official [NewPipe](https://github.com/TeamNewPipe/NewPipe) with two things added:

- it keeps its **subscriptions, playlists and saved playlists** the same as NewPipe Desktop's on
  your Mac, both ways, over your home Wi-Fi, and shares the **music player's memory** with it
  (what played, the genres you chose), so the mixes follow your listening on every device;
- **Home Media**: your own movies, courses, shows and music from the family's Jellyfin server, as
  a service of its own beside YouTube and SoundCloud. Films play in **Auto**: they start within
  about five seconds, in a picture that follows the connection instead of stopping to load; a size you
  pick yourself plays with **Smart Play** (waits first, then no pauses).
- **Smart shuffle** on every playlist, and in the player's shuffle button (below).
- **A song starts with its first seconds**, also on a slow connection: pictures and everything else
  come after them (below). The next three songs of a queue load ahead, so they play on when the
  connection drops.
- **Music player** (☰ → Music player): a music player in the style of Spotify, with mixes made for you
  for right now and for the season, your songs sorted into genres, and Now Playing (below).
- Long-press menus that fit what you hold (no "Show channel details" on a movie; below).
- **One file moves the phone**: Export database also takes NewPipe Sync's own data, Import
  database brings it back, and settings keep their decimals (below).

It installs beside the official NewPipe (app id `org.schabi.newpipe.sync`, name "NewPipe Sync").

This folder doesn't hold a copy of NewPipe. It holds the sync code and a script that adds it to
a checkout of an official NewPipe release, so moving to a new NewPipe is a small merge.

## Using it

1. On the Mac: NewPipe → Settings → **Sync with your phone** → turn it on → **Pair a phone**.
2. Scan the code with the phone's camera and open the link. The page that opens has **Download
   NewPipe Sync** (first time) and **Open in NewPipe Sync**.
3. Tap Open, then Pair. The first sync brings everything from the Mac and sends the phone's
   additions to the Mac; it removes nothing.

After that the phone syncs by itself: when NewPipe Sync opens, when you leave it, and about every
hour, while it's on the same network as the Mac and NewPipe is open there. Phone: Settings →
**Sync with your Mac** shows the last sync, Sync now and Unpair. The music player's plays and
genre choices go along with every sync ([below](#the-music-players-log-goes-along)).

### Moving to a new phone

One file moves everything that can move (from 0.29.3-sync.22).

1. Old phone: Settings → Backup and restore → **Export database**. It asks what of NewPipe
   Sync's own data goes into the file too (leave it ticked), then where to save it.
2. Get the file onto the new phone (USB, Quick Share, a cloud drive).
3. New phone: install NewPipe Sync, then Settings → Backup and restore → **Import database**,
   pick the file, and say OK three times: to replacing your setup, to bringing NewPipe Sync's
   own data, and to importing the settings.
4. NewPipe Sync starts again and lists what is left to do there, which no file can carry: sign
   in to Home Media again (a code), pair the phone with your Mac, choose your download folders.

If the new phone has been used in the meantime, don't import the database over it: **Import
NewPipe Sync's data only**, in the same screen, brings just Home Media's settings, Find torrents
and the music player, and leaves the phone's library and settings as they are. What travels and
what never does: [Export and Import database](#export-and-import-database-one-file-moves-a-phone).

The music player's plays and genre choices need no file when both phones are paired with the
same Mac (both on 0.29.3-sync.23 or later, the Mac on NewPipe 1.6.0 or later): the old phone
gives them to the Mac at its next sync, and the new phone gets them from the Mac at its own.

### Another phone, kept apart

To put NewPipe Sync on another phone without it touching yours, install it from the
[download link](https://github.com/cotsubo/newpipe-desktop/releases/download/android-update/NewPipeSync.apk)
and **don't pair it**.

- A phone that isn't paired sends nothing to the Mac and gets nothing from it: its subscriptions,
  playlists, history, and what its music player played and was told are its own. (Every paired
  phone shares the Mac's one library and one music player's log: what one adds or removes, plays
  or chooses reaches the others at their next sync.)
- Home Media: sign in with a Jellyfin user of its own, or not at all. Signed in as you, it shares
  your Continue watching, resume points and Save to Home requests.
- Install it fresh rather than copying your phone onto it. The pairing is never copied, but
  Android's phone-to-phone copy can carry the Home Media sign-in.
- It gets NewPipe Sync's updates like any phone. It doesn't watch for new NewPipe releases or
  show the "ask Claude to merge" notice: only a paired phone does (from 0.29.3-sync.13).
- To give it your subscriptions and playlists once: NewPipe's Export database on yours, Import
  database on it. That is a copy (your watch history included), not a link. Untick NewPipe
  Sync's own data when you export for someone else (or choose *Leave it out* when importing):
  your torrent sources and play log are yours. Either way nothing in a file pairs that phone or
  signs it in.

## How syncing works

- The Mac is the hub; phones connect to it (port 47321, or the next free one). The Mac announces
  itself with Bonjour (`_npdsync._tcp`, TXT `id=<mac id>`), so a phone finds it after its address
  changes.
- Pairing hands the phone a 32-byte key in the QR code (in the part of the link after `#`, which
  browsers never send anywhere). Every request and answer is sealed with AES-256-GCM; requests
  carry a time and a growing number, so old ones can't be replayed. A pairing code works once,
  for 15 minutes, and binds to the first phone that uses it. The Mac only answers devices on
  private network addresses.
- Each sync is a **three-way merge** against what both sides had after the last sync with that
  phone (kept on the Mac):
  - added on one side → added on the other; removed on one side → removed on the other
  - a playlist removed on one side but changed on the other since is kept
  - playlist items: both sides' additions are kept; the order comes from the side that
    rearranged the playlist
  - with no earlier sync (first pairing, or after "Import database" on the phone or "Replace"
    on the Mac) it only adds: what either side has, both get
- If the phone's library changes while the Mac is merging, the phone saves nothing and syncs
  again, so an edit made in those seconds is never overwritten.
- Before a sync takes anything away on the Mac, the Mac saves a copy of its library in
  `backups/` (at most one every ten minutes; the ten newest are kept).
- The phone keeps its pairing in a private file (`no_backup/npd-sync.json`) that neither
  Android's backup nor NewPipe's "Export database" includes.

The QR code opens a small static page on GitHub Pages (`docs/pair/` in this repository), which
hands the code to NewPipe Sync and offers the download. The code is in the part of the address
after `#`, so it never leaves the phone, and the page's security policy lets it load or send
nothing. The browser needs only the internet: on Android 17 a browser may not reach devices on
the home network unless allowed, and with the page on GitHub it doesn't need to.

One limit: the QR code on the Mac's screen is the key. Someone who scans it before your phone,
within its 15 minutes, pairs instead; the Mac's list would then show their device. Unpair it if
you ever see that.

The protocol: one endpoint, `POST /npd-sync/1`, body `{"v":1,"k":keyId,"n":nonce,"c":sealed}`.
Requests: `hello`, `sync {reset, applied, state}` → `{token, state, ids, macChanges, music}`,
`ack {token, phoneChanges}`, `music {music: {v, feed, since, all, plays, choices, learned}}` →
`{music: {feed, rev, again, plays, choices, learned, took, n, whole}}` (or `{music: {off}}`),
`bye`. The shared code is in [`../sync/java/npd/sync`](../sync/java/npd/sync) and runs on both
the Mac (JDBC) and the phone (Room's connection).

### The music player's log goes along

From 0.29.3-sync.23 with NewPipe Desktop 1.6.0 (`../sync/java/npd/sync/MusicLog.java`, the same
code in both apps). The [music player](#music) learns from what you play. Each device kept its
own memory of that: what played and when, what was skipped, what YouTube said about a song, and
the genres you chose by hand. Now a sync carries all of it, both ways, so a song played on the
phone counts on the computer and the other way round.

- **Plays.** A play is the moment it started and what it was. Each device adds the other's plays
  to its own. The same play arriving again changes nothing, so a play is never counted twice,
  however often and in whichever order devices sync; "skipped" only ever goes from no to yes.
  A device knows which plays were made elsewhere: they count for the mixes and for *Most
  played*, and a song that starts here never marks a play made elsewhere as skipped. The log
  holds the newest 4,000 plays, of all devices together.
- **Genre choices.** A choice carries the time it was made, and **the newer one wins**. Taking a
  choice back (*Let NewPipe Sync decide*) is a choice too, so it reaches the other devices; an
  older choice from a third device doesn't undo it. Choosing a genre again, even the same one,
  makes it the newest.
- **Choices from before they had times** (made before this version): one counts as older than
  any choice that has a time. Two such choices that disagree: the computer keeps the one it has
  (its own, or the one that reached it first), and the phone takes it; the sync's summary says
  that a genre choice came from the Mac. Choose again on either device to settle it your way:
  that choice is the newest everywhere. A device never ends up without a choice for a song it
  had one for, unless a newer taking back says so.
- **What was learned about a song** (YouTube's tags and category, which decide whether it is
  music and of which genre) travels with the plays, the newer wins.
- **Every paired device.** The Mac hands on what it gets: what one phone played and chose
  reaches a second phone at its next sync.
- **Only what is new travels.** Each device counts its changes; the phone asks for what changed
  on the Mac since the count it last heard, and sends what changed on the phone since the Mac
  last confirmed. The whole log goes once: at the first sync of a pairing, after an import on
  the phone, or when the Mac has lost its own. An answer that gets lost loses nothing: the same
  things are sent again and fall into place. With every answer the Mac says how much it holds,
  and a side that turns out to hold less than the other (a file was lost) is sent everything
  once more, at most once a day.
- **Nothing is removed from another device.** On the Mac, a video taken out of the watch history
  (or the whole history cleared) is forgotten by the Mac's music player, as before, and the Mac
  doesn't take those plays again from a phone: it keeps a mark of what was forgotten and when
  (not the video's address). The phone keeps its own log. Songs played after that count again.
- **"Keep watch history" off on the Mac**: the Mac keeps no listening then, its own or a
  phone's. Nothing of the music is exchanged; the phone keeps it and sends it once history is
  on again.
- **Clocks.** A play or a choice dated more than a day ahead comes from a clock gone wrong: such
  a play isn't taken, and such a choice counts as having no time.
- **Older versions.** The exchange is a request of its own (`music`), made only after the Mac's
  answer to a sync says it knows it. An older Mac app says nothing, so the phone doesn't ask,
  syncs subscriptions and playlists as before and keeps its music until the Mac is updated; an
  older NewPipe Sync never asks, and the Mac leaves its music alone. Nothing fails either way.
- **A phone that isn't paired** takes no part: it sends nothing and gets nothing.

Where the phone keeps what sync has to remember: the preference `sync` beside `choices` in
`npsync_music` (when each choice was made, the Mac's count it last heard, its own count the Mac
confirmed, which pairing that was). The Mac: `music/sync.json`.

## Home Media

Settings → **Home media** → **Sign in with a code** (the phone shows a code; type it into the
Jellyfin app's Settings → Quick Connect on any signed-in device) or with user name and password.
Then open the menu (☰), tap the service name at the top and choose **Home Media**. It is sorted
the NewPipe way:

| Category | What is in it |
|---|---|
| Movies | "Recently added" first, then A–Z: each series as one entry (two or more movies of one collection), one-off movies alone; Category and Sort buttons, see below |
| Continue watching | what you stopped part-way, on any device (the TV too) |
| Courses | each home-video library (or folder in one) is a course: a playlist of its lessons in order |
| Shows | each show is a playlist of its episodes (season, episode) |
| Music | albums, as playlists (artist, year) |
| Playlists | the server's playlists (A–Z), such as YouTube playlists saved whole, in their own order |
| Saved videos | YouTube videos you saved (newest first), see below |
| Recently added | newest first |

**Movies** (from 0.29.3-sync.17, `HomeMovies.java`, `MovieShelf.java`): the default category.
At the top, *Recently added* (the newest 50 movies, its own list); then A–Z, where a series is
one entry: two or more movies of one of the server's collections (Jellyfin BoxSets, made from
TMDB's "belongs to collection" with the Movies library's automatic collections on) open as a
playlist in release order, and a movie that is the only one of its collection here stays a movie
of its own. The toolbar has **Category** (All movies, *Kids & family*, then each genre the movies
have, the biggest first, with counts) and **Sort** (A–Z with series together, Recently added, Year,
Rating; the last three list the movies themselves). *Kids & family*: Family, Animation or
Children's genres, or a G / TV-Y / TV-G rating, but never R, NC-17 or TV-MA. The choice is kept on
the phone, and the title says the category ("Movies · Action"). Every list is asked for with
`CollapseBoxSetItems=false` (from 0.29.3-sync.18): with the server's "Group movies into
collections" on, for Jellyfin's own apps, a list that doesn't say so comes back with collections
in place of their movies. The layout is tested on a
computer: `android/movies-test/run.sh` (also in CI). A family of films can be split by kind, each
kind a series of its own (VeggieTales, VeggieTales: LarryBoy, VeggieTales: Silly Songs,
VeggieTales: The Movies). A film is shown under one series only: when it is in two, a series
made by hand wins over one the server made by itself (a collection that carries the movie
database's id, like its "LarryBoy: The Cartoon Adventures"), and a bigger one over a smaller.

Only categories with something in them are shown. NewPipe Sync tells the server where you are
(start, every 15 s, stop), so the TV's Jellyfin app and "Continue watching" pick up where you
stopped, and the server stops converting as soon as you stop. Starting a video from the beginning
that you stopped part-way on another device jumps to that point (NewPipe's own resume point wins
when it has one). Search finds movies, lessons, shows, albums, playlists,
songs and course names. Background and popup play, the play queue, history and resume work as
for any video. "Next" is the next lesson (or episode, or song). Download saves the original file.

**Internet Archive** (service id 6, `extractor/archive/`): archive.org's public-domain films, TV,
cartoons, LibriVox audiobooks and old-time radio, played straight from archive.org. Categories:
Feature films (the best-liked classics, ten or more reviews), Audiobooks, Old-time radio, Classic TV,
Cartoons, Silent films, Educational films (Prelinger), Recently added. Search looks in those
collections by default (filters: Films, Audiobooks, Old-time radio, or *All of archive.org*), titles
and creators first, most popular first. The public-domain lists leave out archive.org's catch-alls
for anyone's uploads (`feature_films_unsorted`, `animation_unsorted`, where copyrighted films land),
empty entries, films dated 1978 or later, and items tagged exploitation or nudity; archive.org's
collections are still not perfectly curated. An audiobook or radio series opens as a playlist of its
chapters or episodes (`https://archive.org/download/<item>`); a chapter's page offers "All N parts"
and the next chapter. Books and collections say so instead of playing.

**Save to Home Media**: on a YouTube or Internet Archive video's page, tap the title → *Save to
Home* (beside Share; shown when signed in to Home Media), or Share → *Save to Home Media* (NewPipe's
share button in the player and on the video page, or any other app's share), or long-press the video
in a list → *Save to Home Media*; then Video, Song or Audiobook. Torrents too: tap a magnet link in
the browser (NewPipe Sync handles `magnet:` links), or share one or a link to a `.torrent` file, then
Movie (Home Media → Movies, one folder per movie, so the server finds its title, genres and series),
TV show (Shows), Video (Saved videos), Music, Audiobook, Ebook or Just the files. An Internet Archive
film can be saved as a Movie or TV show too (from 0.29.3-sync.17). The request goes into your Jellyfin preferences
(`npsync-inbox`, client `newpipe-sync`), so it works wherever the phone reaches the server; one made
while it can't is kept on the phone and sent later. The laptop (`~/HomeMedia/youtube_inbox.py`, user
service `home-media-inbox`) fetches it (YouTube: NewPipe Desktop's engine run headless; archive.org:
straight from archive.org; torrents: aria2), adds title, description and picture where it has them,
and files it: videos in the Jellyfin library "Saved Videos" (category *Saved videos*), songs in
Music, audiobooks in Audiobookshelf, ebooks in Audiobookshelf's Ebooks.

**Saving to Home Media** (`SavesActivity`, from 0.29.3-sync.14) shows each save with a bar, so you
can see it is on its way: still on this phone (sent when the server can be reached), sent but not
picked up by the laptop yet, in the laptop's queue (its place in line), downloading (the bar fills:
percent, size, speed, time left, seeders), then saved or failed with the laptop's reason. It opens
by itself after you save a torrent (Find torrents, a magnet link, a shared link), and from the
main menu (☰ → Saving to Home Media, under Find torrents, from 0.29.3-sync.16), Find torrents'
menu, the "… saved to Home Media" line of an automatic search, and Settings → Home media →
Saving to Home Media. (NewPipe's own Downloads is what this phone downloaded, not the laptop.) While open it looks again every 4 s and sends what waits on the phone. The
laptop writes how each request is doing into `npsync-inbox-status` (`{id: {state, title, kind,
message, at}}`, its newest 30); newer laptops add state `queued` with `position`, and `progress`,
`done`, `size`, `speed`, `eta`, `peers`, `seeders` and `updated` (a 10 s heartbeat; quiet for 2 min
is said). Without those the bar reads the message ("33% of 16.9 GB", "3 of 12"). The logic
(`SaveProgress.java`) is tested on a computer: `android/saves-test/run.sh` (also in CI).

Each row has a button (from 0.29.3-sync.16): **Stop** while it is on its way, **Delete** once it
is saved or failed, **Don't send** while it is still on the phone, **Ask again** when the laptop
hasn't answered for 2 min. Tap a save (from 0.29.3-sync.15) to **stop** it (on its way: the laptop stops downloading
it and deletes what it got; a whole playlist keeps the videos already saved), **delete** it (saved:
the laptop deletes its files, or the playlist and its folder, from Home Media on every device;
failed: what it had downloaded), **not send** it (still on the phone), or **take it off the list**
(finished ones, on this phone only). Stop and delete ask first. The phone writes them beside the
requests, under `commands` in `npsync-inbox` (`[{id, action: "stop"|"delete", target: <request
id>, at}]`, its last 50, kept on the phone until sent); the laptop answers on the target's status
entry: state `stopped` or `deleted`, and `command: {id, ok, message}` (`ok: false` says why it
couldn't). Until then the row says "Stopping it on the laptop…" (after 2 min without an answer it
says so, and a tap asks again). A stop or delete goes at once, on its own thread, even if you leave
the screen, and is read back from the server after it is written (written again if it isn't
there; still missing, it waits on the phone and is tried again). If the laptop answers `ok: true` but the entry is still queued or downloading (or still
saved, for a delete), the row says so ("The laptop said it stopped this, but it is still going")
and can be stopped again.

**Putting something where it belongs by hand** (from 0.29.3-sync.19, `LibraryMenu.java`,
`HomeLibrary.java`), for when it didn't get there by itself. A film saved as a plain *Video*
sits in Saved videos, which the server treats as home videos: no year, poster or genres, and not
in Movies. Three ways to put that right:

- **One video:** long-press it in any Home Media list (or *Move or add* on its page, beside
  Share) → *Move to Movies, Shows or Saved videos*. For Movies you see the name it will be filed
  under, "Name (Year)", and can put it right (the server looks the film up by it); for Shows you
  give the show's name and, if you know them, season and episode. The laptop renames the file
  into that library, and the server lists it there under a new id (so its watched mark and resume
  point start over). Songs stay in Music.
- **A whole save** (a torrent of many films saved as Video): ☰ → Saving to Home Media → tap the
  save → *Move it to Movies, Shows or Saved videos…*. Every video of that save goes; as movies,
  each file becomes a film of its own, whatever its length.
- **Into a playlist or a movie series:** long-press → *Add to a Home Media playlist or series*:
  one of the server's playlists, for a movie also a movie series (the row that holds a series'
  films in Movies, in release order; it shows from two films), or a new one of either. Inside a
  playlist or series, long-press → *Remove from this playlist or series* (the video stays in
  Home Media). These go straight to the server (`POST /Playlists/{id}/Items`, `POST
  /Collections/{id}/Items`, `POST /Playlists`, `POST /Collections`, and `DELETE` for removing);
  a playlist can only be changed by its owner.

A move is a command like stop and delete, in `commands` of `npsync-inbox`. One video: `{id,
action: "move", item: <the server's item id>, to: "movie"|"show"|"video", title?, year?, season?,
episode?, at}`; the laptop answers in `moves` of `npsync-inbox-status` (`[{id, item, ok, message,
to, new_item, at}]`, its newest 50, kept a day), and the move has a row of its own in Saving to
Home Media ("The laptop is moving it to Home Media → Movies…", then the laptop's sentence). A
whole save: `{id, action: "move", target: <request id>, to, at}`, answered on that save's status
entry like a stop (`command: {id, ok, message}`, and its `kind` becomes the new one). The laptop
only moves what it saved itself, between Saved Videos, Movies and Shows, and says why when it
won't (films that came from Proton Drive would be downloaded again; the course libraries stay as
they are).

**Whole YouTube playlists**: on a YouTube playlist's page, *Save to Home Media* (under Play all;
shown when signed in), or long-press a playlist in a list (search, a channel's playlists, or a
bookmarked one in Library) → *Save to Home Media*, or Share a `youtube.com/playlist?list=` link;
then Songs (Music) or Videos (Saved videos). Mixes aren't offered (they never end). One request
for the whole playlist, today's plus `"playlist": true`, with the canonical link
`https://www.youtube.com/playlist?list=<id>` and the playlist's name (looked up when a share
doesn't carry it). The laptop downloads every video in YouTube's order into a folder of its own
(`Music/<name>/` or `Saved Videos/<name>/`, files numbered in order) and makes a Jellyfin
playlist of that name and order; an album's playlist (`OLAK5uy_…`) drops YouTube's "Album – "
prefix, so *Album – Piano EP* becomes *Piano EP*. Saving it again, or after it grew on YouTube,
adds only the new videos. It shows up in Home Media → **Playlists**
(`/Items?IncludeItemTypes=Playlist&Recursive=true`), which plays it in that order
(`/Playlists/<id>/Items`).

Qualities: the **original** file, sent as it is, when the phone can play it (H.264/HEVC/AV1/VP9
with AAC/MP3/Opus/FLAC), and smaller H.264 copies the server makes on the fly (HLS with MPEG-TS
segments: this NewPipe's ExoPlayer 2.19 can't read Jellyfin's fragmented-MP4 segments) at 720p,
480p and 360p (1080p too when the original is bigger or can't be played as it is). A film that is
started in the background uses a sound-only AAC stream the server makes (one that plays already goes
on as it is, see below). A song plays as it is; of one that
is AAC (all that are saved from YouTube) a converted copy is offered only when that is clearly
smaller, since NewPipe plays the one with more bits and would take "128" over the song's own 127.

**Auto** (from 0.29.3-sync.26; the same rules and code in NewPipe Desktop) is what a film plays in
until you pick a size, on top of the list of sizes; the button says which size it is at the moment
("Auto 480p").

- *The film in pieces.* The server converts a film while it plays, cut every three seconds at the
  same pictures in every size, and converts any piece it is asked for. Its own list of them is a
  megabyte for a two-hour film and covers one size, so the lists are made on the device
  (`HomeFilm`): seven qualities at most, 1080p to 144p, none with more than the original has, named
  by the size the server really makes of them. Everything a piece needs is in its address.
- *How fast the connection is* (`HomeSpeed`) is measured on all that comes from the server; only
  the time spent waiting for bytes counts, not the server's thinking. Opening Home Media tests it
  for 2.5 seconds at most (the server's own `/Playback/BitrateTest`), after the page's pictures (or
  beside them: then all that comes counts); on mobile data only when nothing is known. It is kept
  for three hours, for the next start. When clearly more comes for some six seconds than did
  before, only that counts from then on: so it is known soon that a slow spell is over.
- *Which quality comes next* (`HomeQuality`): it starts in the best one that takes 60% of the
  connection, and goes to a better one with a dozen seconds loaded ahead, to a smaller one when
  less than fifteen are left and the connection can't carry it. A piece that won't come in time is
  left for a smaller one while it loads. It plays once two pieces are there, or one when the next
  will be in time even at half the speed, or after four seconds, counted from when you opened it.
  When it is the server that can't keep up (it converts something else as well, say), the film goes
  to a smaller size too, and stays there for two minutes.
- *After a slow spell* a minute or two of a small picture may be loaded. Nobody has to look at all
  of that: only the next 40 seconds of it stay, and the rest is loaded again in a better size. Where
  the connection is clearly fast again only the next 12 do, and a size of 480p or more that takes a
  third of the connection comes first. (With less in store the film stops when the connection is
  gone altogether a moment later: with 40 seconds only when that takes more than half a minute.)
- *No gaps* (`HomeFilms`, `HomeNext`): the next piece is asked for while the end of the last one is
  still coming. Each quality is a conversion of its own on the server; what isn't needed any more is
  stopped, and all of them when the film is. Going back to before where one began takes a new one,
  under a new name: the server deletes what it has under the old name, a moment later. So does a
  jump while the last one still begins: under one name the server finishes one beginning after the
  other. And of many jumps in a row (you drag the slider, say) it is asked for the first and the last
  place only, once half a second has passed without another one.
- *The connection is the film's* (`HomeFilms.goesFirst`): while it begins, the pictures on the app's
  pages wait, and those on their way are given up and asked for again after that. What the server
  has sent of them by then still comes first, and with four big ones at once that took up to six
  seconds. So no more are asked for than come within 0.6 seconds (`HomePictures`: over a very slow
  connection one after the other, from 2.4 Mbit/s on four at once), and below 3 Mbit/s they are
  smaller ones, 480 pixels wide instead of 720, as WebP: a page of them weighs a third. Below
  4 Mbit/s they go on waiting until some 15 to 50 seconds of the film are in store. Captions come
  after it has begun: the server may have to read through the whole file for them.
- *On the phone* (`FilmPlay`, `FilmTrack`, `FilmLoad`): the first piece is asked for as soon as the
  film's page is looked up, before there is a player, where you had stopped (here, or on another
  device); a film that still plays then loads nothing more. A jump goes to the start of a piece. Up
  to three minutes are loaded ahead, within 64 MB. When the server is gone the film plays what it
  has, waits for up to ten minutes, and goes on by itself; when the server is there but won't convert
  the film, its own file plays.
- *The sound* of each conversion begins 45 ms before its picture, which the piece before has
  already. A web engine goes by the times, but ExoPlayer would play both: later sound with every
  change of the size. So the phone leaves that out (`HomeSound`).
- Where the connection is 2.5 times as fast as the film's own file (at home), Auto plays that; when
  it doesn't keep up after all, the film goes on in pieces. On mobile data Auto stays at or below the
  size NewPipe would choose there.

**Full screen, and the app left and opened again** (from 0.29.3-sync.30): a film goes on as it is.
NewPipe looks up anew what plays each time you turn the phone, leave the app or come back, to go over
from a video to its sound alone, or back. A film stood still for 2 to 16 seconds then, and when you
were back within a few seconds it began at its beginning.

- *Nobody looks:* only its picture is switched off (`FilmPlay.reloads`). What is loaded plays first.
  Once that is less than a minute, small pieces come: 360p at most, and the smallest on mobile data;
  the sound is the same in all of them.
- *You are back:* the picture is there at once, as the player keeps what it needs for that. Better
  pieces take the place of the small ones, from eight seconds after where you are (`FilmTrack`).
- *Its own file, or a size you picked,* goes on the same way at home. On mobile data only its sound
  is loaded from the moment you leave, or from when the phone goes over to that later. Not before
  there is a network again (`LanRoute.isOnline`): until then what is loaded plays on. Nor while it is
  paused: it may be you who comes back.
- *Paused when you left,* it goes on without its picture, too, if it is the button of your headphones
  that lets it. NewPipe only sees to that at its own button in the notification
  (`FilmPlay.goesOnUnseen`).
- *Before it plays* the player doesn't know its tracks yet: then its sound alone is looked up, as
  before, but it starts as soon as eight seconds of that are here (thirty until now), and the place
  isn't lost any more. (NewPipe makes "at the beginning" of any place while it doesn't know a video's
  length. That is mended for all videos.)
- *What comes next in the queue* is looked up with its picture when you look, and as its sound alone
  when you don't, and once more when that changes. If you press "next" at that very moment, the
  player goes there once it has the new one. (NewPipe sent it there at once: it lost what it was at,
  and stopped. That is mended for all videos.)

`home-test/away.py` does all of that with the APK on an emulator, and measures how long the film
stands still (GitHub runs it, in two halves: `away` and `mobile`).

To see the rules at work without a server: `bash backend/test/run.sh` (`FilmTest`: films over
made-up connections; with `table` it prints them all). `home-test/films.sh` plays a film with the APK
on an emulator, over a connection that gets slower and faster and is gone for a while
(`home-test/server.py` is the server and the connection; GitHub runs it).

**Songs** (from 0.29.3-sync.27, `SongPlay`) are heard as soon as their first seconds are here. What a
song brings along that isn't sound comes after them:

- *A tap* in the music player asks for the song's page and its file at once, side by side, while the
  player is still being made. (A song that the queue comes to, or whose page you open, is asked for
  as soon as it is looked up. And what the phone has kept of songs is looked through when the music
  player opens, not at the tap.)
- *Looking it up* asks for the song alone. NewPipe looks up a song together with all others of its
  album (for "Up next", and for its auto-queue at the end of a queue) and with the songs before and
  after it: now the album comes when the song plays, and its neighbours once it is looked up itself.
- *Its file* comes in the order the player needs it (`HomeSongFile`). A song saved from YouTube has
  the list of its sounds at the end of the file, and inside that its cover, often bigger than the
  list. Three things are asked for: the first three seconds; the list, as soon as the first bytes say
  where it is; the rest, when those two are here. The cover stays on the server: the player gets
  empty bytes in its place, so everything else is where it was. MP3 and FLAC files have their cover
  before the sound: there the rest is asked for from behind it.
- *The player gets every byte when it arrives* and the phone keeps it, for the next time. (Smart Play,
  below, hands it nothing before it has two megabytes, which is most of a song; songs still play that
  way on a connection slower than the song itself.)
- *The connection is the song's* until ten seconds of it are loaded, fifteen seconds at most: the
  song before stops loading, the next ones wait, and so do the pictures. Pictures that are on their
  way when you tap a song are given up, and asked for again after that. (So are YouTube's, also with
  a song from YouTube. Its neighbours in the queue are looked up after it, too.)
- *NewPipe's page of the song*, which it makes for the bar at the bottom of its main screen when a
  player starts, is made once the song is heard, when the music player is in front of that screen.
  It kept the main thread busy just when the song was to begin.
- *Where the server is* the app looks up again every two minutes. A tap no longer waits for that: it
  goes where the server was, as long as the phone is on the same network, and that is checked on the
  side (`HomeMediaConfig.address`).
- *Skipping* on through songs drops what the one before was still asking for. Until sync.26 the app
  took such a dropped question for a lost connection, and looked for the server again each time.

`home-test/songs.py` times all of that with the APK on an emulator, over connections of 2.5 and 0.8
Mbit/s and one like the Wi-Fi at home (GitHub runs it; `--measure` prints what was loaded when).

**Smart Play** (Settings → Home media, on by default) is for a size you pick yourself (and the sound
alone of a film in the background): it downloads ahead of the player into a cache
on the phone (up to 30% of free space, 1–8 GB); the player reads only what is downloaded (its reads
wait for the download, so nothing is fetched twice). Like the web app, it **pauses** the player
until the download will stay ahead to the end, says how long, and presses play itself: with r =
bitrate / (85% of the measured speed), keep 30 s downloaded ahead, and when r > 1 wait until the
rest will finish before playback gets there (the web app's planner, ported; its tests pass against
the Java code). If the connection slows during a video it pauses once, early, rather than stutter.
Pressing play during a wait plays at once. For a video that can't be cut into pieces (the server
doesn't know how long it is) and no size picked, it takes the best one that starts within a minute at
the speed measured last (never above NewPipe's choice on mobile data). (Holding ExoPlayer in
"buffering" instead doesn't work: it starts anyway once its memory buffer is full, and fails after 4 s
if told not to load with nothing buffered.)

**The home network comes first** (`HomeMediaConfig.address`), as it needs no internet: a fixed
address if you set one (Settings → Home media → Server addresses; `home_media_lan` in
`upstream.properties`, empty by default: the router changes the laptop's address), or where the
app last found the server. Only when nothing answers there within 0.4 s is Tailscale asked too
(`home_media_server`), which is for when you are away. When neither answers, the app looks for the
server on the Wi-Fi: Jellyfin's own discovery (UDP 7359), then every address of the home network on
port 8096; what it finds it remembers (`found_lan`), also when it got there by Tailscale at home.
A server on the Wi-Fi is accepted only with the family server's id (`home_media_server_id`;
neighbours on a shared Wi-Fi may run Jellyfin too). Plain http is allowed for that
(`res/xml/home_media_network.xml`); signing in goes over Tailscale's encrypted address when it
answers, as a password may be typed there. Links in history and playlists keep the built-in address,
so they work whichever way the server is reached, and a film goes on over the new way when it
changes while it plays (`HomeHttpDataSource`).

**When the internet goes out at home** (from 0.29.3-sync.21, `OfflineSwitch`): once Android's own check says that no
network of the phone's has internet, and the server answers on the Wi-Fi, the app goes over to Home
Media by itself, from the main page or a page that couldn't load; anywhere else it offers to. When
the internet is back it offers the service you had, and opens with that one the next time.
With mobile data on, the internet isn't out for the phone: YouTube goes over mobile data, and Home
Media still over the Wi-Fi, though Android has moved the app off it (`LanRoute` ties connections to
addresses on the Wi-Fi to the Wi-Fi). Android refuses that to apps inside a VPN that doesn't allow
it, and Tailscale is one: with Tailscale *and* mobile data on during an outage, turn one of them
off (the app says so).

Tests: `home-test/run.sh` (which way is taken, with made-up servers on a computer),
`home-test/films.sh`, `home-test/away.py` and `home-test/songs.py` (above) and
`home-test/phone.sh` (the APK on an emulator whose internet is cut by its firewall, with a film and
a queue of songs; GitHub runs them all).

Testing on this laptop's emulator (no phone needed): an Android SDK with an emulator image in
`~/.local/opt/android-sdk` (AVD `npsync`), started with `-dns-server 100.100.100.100` so it
resolves the tailnet name; sign the GitHub build with a throwaway key; approve the app's Quick
Connect code from the laptop. The emulator's `network speed` only slows its cellular link, so to
test Smart Play on a slow connection point the app at
`SMARTPLAY_THROTTLE_BPS=3000000 python3 ~/HomeMedia/smartplay/server.py --port 8098`
(`http://10.0.2.2:8098/jf`). Tested on Dec 19: sign-in by code, Movies/Courses/playlists, original
and 720p playback, background play, the not-signed-in message, and at 3 Mbit/s Smart Play picking
720p, pausing about 25 s with its message, then playing without a stall.

Code: `extractor/home/` is the NewPipe Extractor service (id 5; links are the Jellyfin web app's
own: `/web/#/details?id=`, `/web/#/list?parentId=`); `app/src/main/java/org/schabi/newpipe/homemedia/`
is the settings screen (`HomeMediaSettingsFragment`), sign-in storage (`HomeMedia`),
`FilmPlay`, `FilmTrack` and `FilmLoad` (Auto), `SmartPlay` (cache, download ahead, the gate), and
`LanRoute`, `HomeHttpDataSource` and `OfflineSwitch` (above). `apply.py` wires them in: ServiceList
(+ an .mkv format, kiosks kept in order), the service icon and colour, category icons,
`PlaybackResolver`, `VideoPlaybackResolver` (quality), and for Auto (`play_films_in_auto`) the
player's track selector, where it starts and jumps to, the quality button, and `LoadController` (how
far to load, and when there is enough to play).

NewPipe Desktop (1.2.0 on) shows Home Media and the Internet Archive too, with this very code:
its engine compiles `extractor/home`, `extractor/archive` and `homemedia/SaveProgress.java` as
they are (backend/build.gradle.kts), with service ids 5 and 6 as here, so a Home Media or
Internet Archive video in a synced playlist plays on both. A change to these services reaches the
Mac with its next release; keep them plain Java that builds against NewPipe Extractor as
published (the `.mkv` format apply.py adds is looked up by its suffix, and is missing on the
Mac, whose player doesn't open .mkv files). The Mac's own part (sign-in, finding the server,
what its player can play) is `backend/src/main/java/npd/HomeMedia.java`.

## Files

| | |
|---|---|
| `upstream.properties` | the NewPipe release it's built on, a newer NewPipe Extractor if any, our build number, the signing certificate's hash |
| `apply.py` | adds the sync to a NewPipe checkout (anchored edits; stops if NewPipe changed a spot) |
| `app/src/main/…/sync/` | the Android part: settings screen, pairing screen, background sync, Mac discovery, release check |
| `extractor/*.patch` | our fixes to NewPipe Extractor (applied to a copy of the version NewPipe uses) |
| `extractor/home/` | Home Media: the extractor service (copied into that same copy) |
| `extractor/archive/` | Internet Archive: the extractor service (copied in the same way) |
| `app/src/main/…/homemedia/` | Home Media's settings screen, sign-in, films in Auto, songs, Smart Play, saving (and its bars) and the move/add menus |
| `home-test/films.sh` | plays films in Auto with the APK on an emulator, over a connection that is slow, slower, fast and gone, one film after the other (CI runs it) |
| `home-test/away.py` | a film goes on in full screen, in the background and when you are back, and when the phone goes over to mobile data, with the APK on an emulator (CI runs it) |
| `home-test/songs.py` | how soon a song is heard, with the APK on an emulator over slow connections (CI runs it) |
| `app/src/main/…/shuffle/` | Smart shuffle on the phone: buttons, player, history (the order: `../sync/java/npd/shuffle/SmartOrder.java`, shared with the Mac) |
| `shuffle-test/run.sh` | checks Smart shuffle's order on a computer (CI runs it too) |
| `app/src/main/…/music/` | the music player: the sorting, holidays, patterns and mixes (plain Java), its screens, the play log |
| `app/src/main/…/music/QueueAhead.java` | loads a queue's next three songs ahead |
| `music-test/run.sh` | checks the music player's sorting and mixes on a computer (CI runs it too) |
| `../sync/java/npd/sync/MusicLog.java` | the music player's log: how it is kept, and how a phone and the Mac come to hold the same (both apps run it) |
| `../sync/test/run.sh` | checks that with made-up devices, then phone sync end to end: made-up phones running the phone's sync code against the Mac engine (CI runs it too) |
| `../sync/test/old-peers.sh` | old and new together: the last released NewPipe Sync with this engine, this NewPipe Sync with the last released engine (CI runs it too) |
| `app/src/main/…/vpn/` | what a page says and does when YouTube refuses the VPN's address |
| `vpn-test/run.sh` | checks when such a page loads again by itself, how often, and when not (CI runs it too) |
| `vpn-test/answers.sh` | checks what the phone's extractor makes of YouTube's answers to an address it refuses (CI runs it too) |
| `vpn-test/phone.sh` | checks that with the APK on an emulator and a stand-in VPN (`vpn-test/vpn/`; CI runs it) |
| `app/src/main/…/menus/` | long-press menus that fit what is held |
| `app/src/main/…/backup/` | NewPipe Sync's own data in Export and Import database, and the settings import's kinds of number |
| `backup-test/run.sh`, `backup-test/phone.sh` | check that on a computer, and with the APK on an emulator: exported, wiped, imported (CI runs both) |
| `make-key.sh` | makes the signing key, once (kept in `~/.newpipe-sync/` on the Mac) |
| `upload-key.sh` | puts that key into the repository's GitHub secrets, once, so GitHub publishes by itself |
| `release.sh` | signs a GitHub-built APK and publishes it (GitHub runs it after builds on main; or by hand on the Mac) |
| `e2e.sh` | the APK on an emulator against the Mac engine: pairs, then syncs both ways by itself, the library and the music player's log (a play and a genre choice in each direction) |
| `../.github/workflows/android.yml` | builds the (unsigned) APK on GitHub, then runs `e2e.sh`; for pull requests that change `android/` or `sync/`, or by hand |
| `../docs/pair/index.html` | the page the pairing code opens (GitHub Pages, from `docs/` on `main`) |

What `apply.py` changes in NewPipe: starts sync in `App.onCreate`; marks the library replaced in
`BackupRestoreSettingsFragment.finishImport`; adds "Sync with your Mac" to `main_settings.xml`
and the pairing activity to the manifest; names the app "NewPipe Sync"; points NewPipe's own
update check (`NewVersionWorker`) at our `android-update/data.json` and trusts our certificate
(`ReleaseVersionUtil`), and has it hand what it finds to `sync/SelfUpdate.java` (below) instead
of the browser, with the two install permissions and `SelfUpdateReceiver` in the manifest; keeps
our classes in `proguard-rules.pro`; adds "Move to Movies, Shows or Saved videos", "Add to a Home Media playlist or series"
and "Remove from this playlist or series" to the long-press menu of a Home Media video
(`StreamDialogDefaultEntry`, `InfoItemDialog`, `PlaylistFragment`) and "Move or add" to its page;
adds Find torrents to the menu and its four screens to the
manifest; adds Smart shuffle (below) to `playlist_control.xml` (a second row of buttons),
`PlayButtonHelper`, `PlayQueue` (`shuffle()`, `append()`, `startShuffled()`), `Player` and
`video_audio_settings.xml`, and has `PlaylistFragment` and `ChannelTabFragment` hand the player
the page after the ones on screen (NewPipe hands it the first page's next page, so Play all after
scrolling played those pages twice); adds Music to the menu and its three screens to the
manifest, has `Player.updateMetadataWith` tell the music player what started (`PlayLog`),
has `MediaSourceManager` look up the next three songs and `LoadController` load them (`QueueAhead`),
has it look up the song to play before the ones next to it, and `RelatedItemsFragment` and `Player`
get a Home Media song's album once it plays (`SongPlay`),
has `ErrorInfo` and `ErrorPanelHelper` explain a refused VPN (`VpnRefusal`; Proton VPN's package is
named under `<queries>` in the manifest, so Android says whether it is there); fits the long-press
menus (`InfoItemDialog.Builder.create()`, `QueueItemMenuUtil`, the
mini player's long-press in `VideoDetailFragment`); has `ImportExportManager` add NewPipe Sync's
entry to the export and give each imported setting its own kind of number, and
`BackupRestoreSettingsFragment` open the database before an export (nothing else may have yet),
ask what to export and what to bring, bring it on the way out of an import, and show the row "Import NewPipe Sync's data only" (below). It also clones the NewPipe
Extractor version NewPipe uses (from `gradle/libs.versions.toml`; or `extractor_tag` in
`upstream.properties`, a newer one NewPipe hasn't shipped yet) next to the checkout, applies
`extractor/*.patch` to it, adds Home Media and the Internet Archive to its list of services
(`ServiceList.kt`), and switches on NewPipe's own `includeBuild` for a local extractor.

## Find torrents

The menu's **Find torrents** is Torrent Finder (a front end for qBittorrent, made for the user
separately) inside NewPipe Sync, with Home Media in qBittorrent's place: what you pick is saved to
Home Media like a tapped magnet link, and the laptop downloads it. Code: `app/src/main/java/org/
schabi/newpipe/torrents/`; the search engine (`Sources`, `Matching`, `Web`, `Finder`) is a
line-by-line port of Torrent Finder's `sources.py`, `matching.py`, `fetch.py` and `engine.py`,
and the screens follow its pages:

- **Find** (`TorrentsActivity`): one item, or a list (one per line, or a .txt / .csv file, first
  column). Every source that is on is searched; results are ranked by how many of your words are
  in the name, preferred words and seeders, best first. Tap a result to save it; on a list the
  best matches are ticked and *Save ticked* saves them all; *Save the best match by itself* works
  through the whole list, skipping what was saved before. Hold a result to open its page or copy
  its link. Links that aren't magnets or plain .torrent addresses (a site's `/download/123`) are
  read on the phone and become magnet links, so the laptop can always fetch them.
- **Sources** (`TorrentSourcesActivity`): your sites (paste the address: the search address is
  found by itself: a Pirate Bay–style search service first, then OpenSearch, then the search
  box), Jackett, Prowlarr, RSS/Torznab feeds,
  the Internet Archive (the only source to begin with) and typed search addresses (`{query}`,
  `{page}`); each can be tested, changed and turned off. Nothing else comes built in.
- **Picking the best match** (`TorrentRulesActivity`): all/most/half of the words, fewest
  seeders, prefer and leave-out words, largest size, skip what was saved before; seconds between
  requests to one site, most result pages to open.
- **Saved torrents** (`TorrentHistoryActivity`): what was saved.

NewPipe Desktop (1.3.0 on) has Find torrents too, built from this very search engine:
`TorrentResult`, `Matching`, `FinderSettings`, `Web`, `PirateBay`, `Sources` and `Finder` are
compiled into the Mac app as they are, so they stay plain Java (no Android classes); the screens
(`Torrents*Activity`, `TorrentStore`, `TorrentUi`) are the phone's own. `torrents-test/run.sh`
runs against the Mac app's jar, and the Mac build runs it too.

Not carried over: qBittorrent itself (connection, its search plugins, Transfers): Home Media
downloads instead (Find torrents → menu → Saving to Home Media shows each download's bar). Sites that draw their results with
JavaScript, check for bots or need a login can't be read directly; Jackett or Prowlarr (with
FlareSolverr) can. The exception is **sites built like The Pirate Bay** (`PirateBay.java`): their
pages fill in the results with JavaScript from a search service that answers in JSON
(`SERVER/q.php?q=…&cat=`, apibay.org for The Pirate Bay itself). Like qBittorrent's Pirate Bay
plugin, the app reads that service directly and makes each magnet from the info hash, but it
takes the server, the trackers (`print_trackers`, commented-out ones left out) and the result
page (`description.php?id=`) from the site's own script, so a copy of the site with a server of
its own works too. Setting one up checks the service with a test search; the source's kind shows
as "Pirate Bay–style site".

Tests: `torrents-test/run.sh` runs the engine against fake sites (`server.py`, `fixtures/`) and
compares every result with Torrent Finder's own answers (`expected.json`, made by
`reference.py` from Torrent Finder's code), then checks the Pirate Bay–style sites with
`PirateBayTest.java` (Torrent Finder reads those through a qBittorrent plugin, so it has no
answers of its own for them); CI runs it before the emulator test.

## Smart shuffle

Under **Play all** on every playlist (your own, YouTube's and other services', Home Media's
albums and shows; also a channel's videos and History) there is a second row: **Smart shuffle**
plays the whole list smart-shuffled in the background (sound only), **Smart shuffle with video**
in the main player. Holding one adds the smart-shuffled list to the queue instead. The
player's own shuffle button (also the one in the play queue screen and the notification's) is
Smart shuffle too, and keeps the song that is playing; Settings → Video and audio →
**Smart shuffle** off makes that button plain random again (the playlist buttons stay smart).
The Mac app's Shuffle button on a playlist (1.1.3 on) is the same Smart shuffle: the order code is
shared by both apps (`sync/java/npd/shuffle/SmartOrder.java`, like the sync code), the Mac's engine
works it out from the Mac's own watch history (`/api/smart-shuffle`), and its Settings → Smart
shuffle off makes it plain random.

The order (`sync/java/npd/shuffle/SmartOrder.java`):

1. **Every song once.** The same songs, none added or left out; a song that is in the list twice
   plays its second time after all the others.
2. **Not played lately first, just played last.** Each song's time since it was last played
   (NewPipe's own history, `stream_history`; "mark as watched" doesn't count) counts on a log
   scale plus a random nudge, so plays an hour, a day and a week ago keep that order, while plays
   about as old as each other (within about 3 times) mix at random, and so do songs never played
   or not for 30 days.
3. **No artist twice in a row** whenever the list allows it (as few as can be when most of it is
   one artist). The artist is the uploader ("Adele", "Adele - Topic", "AdeleVEVO", Home Media's
   "Adele · 25") and the artists a title names: "Adele feat. X - Song", or "Song - Adele" in a
   list that writes them that way (the side of the dash whose names other songs share, decided
   for each uploader; "- Live", "- Remastered 2011" are versions, not artists). An uploader whose
   titles name different artists (a label, a lyrics channel, a compilation channel) counts for
   nothing, so its songs go by their titles. Songs sharing any of these names count as one
   artist. Songs are taken in the order above, passing one over only when taking it now would
   leave more same-artist neighbours than the list needs; the repeats don't start with the artist
   the first time round ended with.

A remote playlist is read to its end first (up to 1,500 songs or 40 pages; a YouTube Mix never
ends), with "getting the whole playlist…" while it does. History is read on Room's threads; when
the player's button waits for it on the main thread it gives up after 0.8 s (and shuffles
without it). `shuffle-test/run.sh` checks the order, including against every possible order of
small lists that no artist comes twice in a row more often than it must.

## Music

☰ → **Music player** (from 0.29.3-sync.20, `app/src/main/…/music/`) is a music player for your songs:
the music in your playlists and history on this phone, and Home Media's music libraries when
signed in, sorted into genres the way Movies sorts films.

- **The page**: a greeting and *Play your evening mix* (sound only; *With video* beside it), then
  *Made for you* (your mix for now, each holiday's mix in its season, a mix for each genre you
  play most, *Rediscover*: songs you played often and not for six weeks, *Recently added*),
  *Played lately* (tap: that song, then its genre's mix), *Genres* (a tile per genre with its
  songs; holidays in season first, out of season last and dimmed), *Your playlists* (the ones
  that are mostly music) and *Your artists*. A bar at the bottom shows what plays (play/pause,
  next; tap it for Now Playing). The toolbar: *Find a song*, *All songs*, *Read the library
  again*, *New songs on the radio* (below), *How the mixes are made*.
- **A list** (a mix, genre, artist, playlist, all songs or a search): *Play* plays it in its
  order, *Shuffle* in genre runs (below); *Sort* (A–Z, Artist, Recently added, Most played, Not
  played lately, or its own order; kept per kind of list). Tap a song to play the list from it;
  ⋮ or long-press: Play from here, Play next, Add to queue, Song radio, Go to the artist, **Change
  genre** (or *Not music*, or *Let NewPipe Sync decide*), Add to playlist, its page, Share.
- **Now Playing**: the song's picture, name, artist and genre, the time bar, shuffle, previous,
  play/pause, next, repeat, *Up next* (tap one to play it), the queue, *Play with video*. It
  follows NewPipe's own player (polling it, so NewPipe's play-queue screen keeps its listener).

**Genres** (`MusicGenres.java`): Christmas, Easter, Thanksgiving, Halloween, New Year's,
Patriotic, Worship, Hymns, Gospel, Country, Folk & bluegrass, Oldies, Rock, Pop, Hip-hop, R&B &
soul, Jazz & blues, Classical, Instrumental & piano, Soundtracks, Kids, Latin, Electronic, Other
music. A song's genre comes from, strongest first: your choice; a holiday title (*O Holy Night*,
*Jingle Bell Rock*: Christmas, whoever sings it; a Christmas song also keeps its other genre, so
carols sit next to hymns and worship and Christmas classics next to oldies, pop and jazz); the
genres in a Home Media file's tags; who sings it (a list of about 2,000 artists, matched against
the channel and the title's sides: *Artist - Song*, *Song | Artist*, *Song by Artist*, *Artist
"Song"*); hymn and gospel titles (a hymn sung by Johnny Cash or Alan Jackson is gospel); genre
words in the title, album, channel or YouTube's tags (learned when a song plays); the names of
your playlists ("country", "hymns", "oldies mix"). Songs with little to go on take after the
artist's other songs and after a playlist that is mostly one genre. **What is music**: a Home
Media song, SoundCloud/Bandcamp, an "- Topic" or VEVO channel, "(Official Video)", "Lyrics", a
known artist, YouTube's category Music; against it: over 20 minutes, sermon, lecture, debate,
podcast, episode, review…, and playlists that are mostly talks. The same song uploaded several
times (Topic, official video, a lyrics channel) is one song; the version in your playlists, or
played most, stands for all, with their plays added up.

**Holidays** (`MusicSeasons.java`, US dates): Christmas from the day after Thanksgiving, growing
to Christmas Eve and Day (a mix is then about 80% Christmas, about 60% a week before), half on
the 26th, a little until New Year's Day; New Year's (Dec 30 – Jan 1); Thanksgiving (the four
days to the fourth Thursday of November); Easter (Palm Sunday to Easter Monday); Halloween (Oct
24–31); patriotic days (Memorial Day weekend, July 1–4, Veterans Day). Outside its season a
holiday's songs stay out of every mix (they can still be played from their genre).

**Mixes** (`MusicMix.java`): a mix plays runs of one genre (at most three runs of a genre, each
in Smart shuffle's order: no artist twice in a row, not played lately first), each followed by a
genre that sounds like it (worship → hymns → gospel → country → oldies…; a table of how alike
genres are), never a jump such as classical → rock → Christmas; the order of the runs is
improved as a whole until the jumps are fewest and smallest. *Your mix for now* keeps to one mood:
the holidays in season, a genre you play at this hour (or what is playing these minutes), and up
to three genres like it. Which genres and how many songs follow your **listening patterns**
(`MusicPatterns.java`): what you played at this time of day, and on Sundays, Saturdays or
weekdays, recent plays counting more (half after three weeks), skips (left in the first half,
within two minutes) counting against a genre, and which genre you usually play after which; with
little known it follows what your library holds (a big genre less than in proportion) and gives
worship and hymns a little more on Sunday mornings. Songs played in the last hours or days are
picked less, songs you play often more. Mixes stay the same through a day (*now* through an
hour). Smart shuffle (above) uses the same runs for a list of songs of several genres
(`MusicShuffle.java`); a list that is mostly one genre is shuffled as before.

**New songs on the radio** (`MusicRadio.java`, `SongsLike.java`, `RadioQueue.java`): a song's
radio (Song radio, Played lately) and the mixes the app makes up (*now*, a holiday's, a genre's)
also play songs like yours that you haven't saved, downloaded or heard, about one after every two
of your own; with few songs of your own it goes on with new ones up to 30. Your songs start at
once; a few seconds later the new ones join the queue, marked *New* under Up next. How: up to five
songs of the queue (the one playing, one of every other genre) are looked up in YouTube's own mix
of that song, without an account; a Home Media song is searched for by name and artist first. Of
the answers it keeps songs of a genre like that song's (a holiday's only with that holiday's),
between one and twelve minutes (classical to twenty), not another upload or version of one you
have, at most two by an artist when there are enough others; each goes where the songs around it
sound like it. The first one has to load: where YouTube refuses the connection (a VPN's shared
address), or there is no internet, the radio stays your own songs. A new song you hear is in your
history like any other and can come in later mixes; one that you skipped every time and never saved
doesn't come back. *Recently added* only takes one that you saved or played again. Off: Settings →
Video and audio → Player behavior → *New songs on the radio*, or the music player's ⋮. Rediscover,
Recently added, playlists, albums and artists play your own songs only.

**What it keeps** (`PlayLog.java`, the app's own storage): every stream that starts in the
player and is at most 20 minutes long (time, title, channel, length; skips),
`music/plays.jsonl`, the newest 4,000; what YouTube says about a song when it plays (tags,
category), `music/learned.json`; your genre choices. On a phone paired with your Mac all three
are shared with the Mac's music player at every sync, and come from it
([The music player's log goes along](#the-music-players-log-goes-along)); a phone that isn't
paired sends nothing anywhere. Before the log has much, NewPipe's history (each song's last
play) stands in for it. Home Media's songs come from
`extractor/home/…/HomeMusic.java` (with the server's play counts); while the server can't be
reached they are left out (they couldn't play), and the page says why.

Tests: `android/music-test/run.sh` (also in CI) checks the sorting (artists, titles, holidays,
what isn't music, playlists, your choices, one entry per song), the holiday dates, and that mixes
have no song twice, no jump between unlike genres, no lone song of a genre, no Christmas out of
season, the season's share, and follow Sunday-morning and weekday-night listening; and for the
radio which songs are asked about, which answers are new and fit, and where each goes.

## The next three songs, loaded ahead

Whatever queue plays as sound (the music player, a playlist in the background, an album from Home
Media), the song playing and the next three are loaded whole, so each starts at once and plays to
its end when the connection drops. NewPipe itself loads 50 seconds, and looks up one song ahead.

ExoPlayer already loads a queue in order, the song playing first, as far as its `LoadControl`
lets it. So there is no downloader here, only two edits (`music/QueueAhead.java`, wired in by
`apply.py`): `LoadController` lets sound load on until the player holds 48 MB (or a fifth of the
memory Android gives the app, if that is less), and `MediaSourceManager` looks up three songs
instead of one, once the song to play now has been looked up; a queue that comes in pages gets its
next page in time. The songs are in memory: closing the player lets go of them. Of an hour-long
talk the next part is loaded, and more as it goes on. With a picture nothing changes: three
videos would be hundreds of megabytes. On mobile data, songs loaded and then skipped have used
their few megabytes.

The desktop app does the same in its engine (`backend/src/main/java/npd/Ahead.java`), with files.

Test: `home-test/phone.sh` plays six songs from a stand-in server, sees four of them loaded and no
fifth, takes the server away and skips through the three, each there to its end.

## When YouTube refuses your VPN's address

YouTube turns away the addresses that many people share, as a VPN's are ("Sign in to confirm
you're not a bot"), whoever asks. On a computer NewPipe Desktop then uses the normal connection for
YouTube (`backend/src/main/java/npd/Route.java`). Android keeps an app in a VPN unless the VPN's own
app lets it out, and Proton VPN, for one, lets out only the apps you exclude there yourself. So a
page that YouTube refused while a VPN carries the phone's traffic (`vpn/VpnRefusal.java`) says that
it is the VPN's address and how to leave NewPipe Sync out of the VPN, once and for good (in Proton
VPN: Settings → Split Tunneling → on, Mode → Exclude, + next to NewPipe Sync, Save); has a button to
the VPN's app or Android's VPN settings; and loads again by itself when the phone's connection has
changed (folded away at the bottom, it waits until it is opened). YouTube then sees the phone's own
address. With Android's "Block connections without VPN" on, an app that is left out has no internet
at all.

Without a VPN it says what NewPipe says, and loads again too when the connection changes (from
Wi-Fi to mobile data, say).

YouTube has more than one way to turn an address away. Of 64 of GitHub's machines (2026-12-25) 60
got the robot check. Two got Google's page instead of data ("We're sorry... your computer or network
may be sending automated queries", HTTP 403), and two were told "This content isn't available" of
nearly every video. `extractor/refused-addresses.patch` makes the robot check's error of both; on a
computer that is `Route.java`'s part. Since a video may really not be available, one that is there
for everybody is asked for as well then: if it plays, YouTube's own words stay.

Tests: `vpn-test/run.sh` runs `VpnRefusal.java` on a computer, with a small stand-in for Android and
its own clock: once for each other connection, never on and on (Android calls some connections
unchecked for ever), not in the background or folded away, also when the VPN goes on or off while a
page loads. `vpn-test/answers.sh` gives the phone's extractor all of those answers, from a made-up
YouTube. `vpn-test/phone.sh` is the APK on an emulator with a small stand-in for a VPN's app
(`vpn-test/vpn/`, also under Proton VPN's package name). The refusal there is YouTube's own: it
takes GitHub's machines for robots too.

## Long-press menus

From 0.29.3-sync.20 every stream's long-press menu (lists, playlists, history, the feed, related
videos; `InfoItemDialog.Builder.create()`) and the play queue's item menu show only what fits
the item held (`app/src/main/…/menus/MenuFit.java`):

- **Show channel details** only where there are channels: not on Home Media's movies, episodes,
  lessons and songs or the Internet Archive's films (it opened an empty, broken channel page).
  A Home Media song has **Go to album** instead, an episode **Go to show**
  (`HomeMusic.parentOf`). Where a channel can't be found it says so instead of opening an empty
  page. Holding the mini player opened the channel too; now only where there is one.
- **Open in browser** on Home Media reads **Open in Jellyfin** (it opens the server's web page).
- A Home Media song or episode: **Add to a Home Media playlist** (only movies go in a movie
  series, so "or series" is left out).
- A premiere or live stream still to come ("2 days from now"): nothing that plays, downloads or
  marks it; Add to playlist, Share, Open in browser and the channel stay.
- A live stream has no **Download** or **Save to Home Media** (neither works on something still
  going).
- A song (sound only) is **Mark as played**, not watched.
- Home Media's own entries stay: Move to Movies, Shows or Saved videos (not for songs), Add to a
  Home Media playlist or series, Remove from this playlist or series (inside one).

## Export and Import database: one file moves a phone

From 0.29.3-sync.22 (`app/src/main/…/backup/`). NewPipe's own export holds its database
(subscriptions, playlists, history, feed groups) and its settings. NewPipe Sync keeps more, in
places that export never looked, and all of it stayed behind when a phone was replaced. Now
Settings → Backup and restore → **Export database** puts it into the same file, and **Import
database** brings it back.

| What | Where the phone keeps it | In the file |
|---|---|---|
| Home Media: server addresses and id, Smart Play, Movies' category and order, rows taken off the Saving list | preferences `home_media` | yes |
| Home Media: the sign-in (token, user id) | `home_media` | **never** (the file names who was signed in) |
| Home Media: the phone's device id; where it found the server on the Wi-Fi, which categories the server has, the measured speed; saves, stops, deletes and moves still waiting to be sent, and the list of recent ones | `home_media` | no |
| Smart Play's saved video | cache | no |
| Find torrents: sources, rules, saved list | preferences `torrent_finder` | yes |
| Music player: the play log, what it learned about songs | `files/music/` | yes |
| Music player: genre choices (with when each was made), how each kind of list is sorted | preferences `npsync_music` | yes |
| Music player: what sync remembers of the Mac (how far each has heard the other) | `npsync_music` (`sync`) | no |
| The pairing with the Mac, the phone's sync id, which playlist is which | `no_backup/npd-sync.json` | **never** (the file says whether the phone was paired) |
| Smart shuffle's switch, the updates switch | NewPipe's own settings | yes, with NewPipe's settings |
| An update that was downloaded or offered | NewPipe's own settings, cache | no (taken out again after a settings import) |

**The pairing never travels.** Each phone has a key of its own, and the Mac keeps what each
phone last had, to merge against. Two phones with one pairing would be one device to the Mac,
each undoing what the other did. The new phone pairs anew: a QR code and two taps.

**The Home Media sign-in never travels; the server and settings do, and the new phone asks you
to sign in again.** The token lets whoever holds it use the family's server as you, and it
doesn't run out. An export is a plain zip in shared storage: it gets kept, copied to a computer
or a cloud drive, and handed to other phones (it is how this README says to give another phone
your subscriptions). The server lists each device by its token, and taking one off there signs
out that device: two phones on one token would be one device, signed out together. And signing
in again takes seconds: a code typed into any Jellyfin app that is signed in, or user name and
password. So there is no tick that puts a token into a file. The file names who was signed in;
after the import the new phone says "sign in again, as …", and Settings → Home media says it
too until you have.

**Nothing of NewPipe Sync's own goes in or comes out unseen.** Export first shows what there is,
each group ticked (Home Media, Find torrents with "the addresses, and any keys in them", the
music player), before it asks where to save; what was ticked is remembered for the next time.
Import shows what the file holds ("from a Pixel 9 Pro, exported on …", how many sources, saved
torrents, plays and genre choices) and asks which of it to bring, before anything on the phone
is replaced: the file may be someone else's. *Leave it out* imports the rest as NewPipe always
did; Back leaves the import undone. An import pairs nothing, signs in nowhere and shares no
library: a phone that takes someone's file gets a copy of their lists and settings, and nothing
that ties the two together afterwards. If the file names another Home Media server than the
phone uses, the phone's own sign-in is dropped: a token is never sent to a server it wasn't made
for. Only what the table says travels is read from a file; anything else in it (a token put in
by hand) is ignored.

**Older and official files, both ways.** The data is one more entry in the zip,
`newpipe-sync.json`, after NewPipe's own three (`newpipe.db`, `newpipe.settings`,
`preferences.json`), which are written exactly as before. NewPipe takes entries by name, so
official NewPipe, and NewPipe Sync before sync.22, import a new file as they always did and
never look at the fourth. A file without it (official NewPipe's, an older NewPipe Sync's)
imports as before, with no extra question. A file from a later NewPipe Sync that this one can't
read says so (`reader`), and nothing of it is brought until NewPipe Sync is updated.

**Bringing it.** A group's settings take the file's values. Its lists are added to, and nothing
on the phone is removed: sources (the same one isn't added twice: same id, or same kind and
address), saved torrents, plays (both phones', in the order they happened), what was learned,
genre choices, rows taken off the list. Where both have the same item, the phone's stays (a
genre the phone took back stays taken back, unless the file's choice was made after that). The
lists keep their usual lengths (2,000 saved torrents, 4,000 plays). So importing into a phone
that has been used since loses nothing, and importing a file twice changes nothing more. The
music player's part is read and merged by the code that also syncs it (`MusicLog`), and on a
paired phone what an import brought is offered to the Mac at the next sync.

**Import NewPipe Sync's data only** (a row under Export database) brings the same groups from a
file and touches nothing else: not the database, not NewPipe's settings, and the app doesn't
restart. It is for a phone whose library came over earlier and has been used since.

**Left to do on this phone.** After an import NewPipe Sync starts again and says once what no
file can carry, as far as it applies: sign in to Home Media again (*Sign in* opens Settings →
Home media), pair the phone with the Mac (when the old phone was paired and its data was
brought: a phone that only got someone's library isn't told to pair), choose the download
folders again (when the imported settings name folders this phone may not write to: Android
gives that permission on each phone anew). Also not in any file: Android's own permissions for
the app (notifications, installing its updates), which it asks for when they are needed.

The entry: `{format, reader, app, made, phone, paired, kinds, home_media: {settings, hidden,
signed_in_as}, torrents: {settings, sources, saved}, music: {choices, choice_times, sorts,
plays, learned}}` (`choice_times` from sync.23; a file without it brings choices without times).
`BackupData.java` decides what goes in and what an import changes, `PrefTypes.java` the kinds of
number (both plain Java); `Backup.java` reads and writes the phone; `BackupUi.java` asks.

### NewPipe's settings import lost every decimal

NewPipe's export writes the settings as JSON, where a number is just a number: `2.0`,
`1798012345`. Android keeps each setting as a Float, an Int or a Long, and reading one as
another kind fails. NewPipe's import (`ImportExportManager.loadJsonPrefs`) takes the kind from
what its JSON reader hands back, and that goes wrong twice, in NewPipe 0.29.3 and in its dev
branch on 2026-12-22:

- A decimal comes back as a Double, never a Float, and the import has a case for Float only.
  Every decimal setting was dropped: **playback speed**, **pitch**, the speed step, brightness,
  the popup player's width. (The player then writes speed 1× back the first time it plays.)
- A whole number that fits comes back as an Int, also where the setting is a Long. The time of
  the next update check is one (in seconds, so it fits until 2038). Reading it as a Long then
  fails, every time: after an import with settings, NewPipe stopped checking for updates, and
  NewPipe Sync stopped updating itself, until *Check for updates* was tapped by hand.

`PrefTypes.typed` gives each number its own kind back. NewPipe Sync's export says which settings
are Floats and Longs (`kinds` in its entry), so its own files come back exactly. For a file that
doesn't say (official NewPipe's, an older one's) a decimal is a Float, and a whole number is a
Long where NewPipe is known to keep one (`KNOWN_LONGS`; `apply.py` stops if NewPipe renames one
or starts keeping another) or where this phone already does. A phone that imported before
sync.22 is put right when the app starts (`Backup.putRight`): its update check works again. The
decimals it lost can't be found again by the app; set the speed in the player once, or read the
old values out of the export (`preferences.json` in the zip).

Not reported to TeamNewPipe (the user decides when fixes are shared). What they would need is
small: a `Double` case and a way to tell a Long from an Int in `loadJsonPrefs`.

### NewPipe's export needs an open database

`exportDatabase` first has the database's log written into the database file
(`NewPipeDatabase.checkpoint`). That fails with "database is not initialized" when nothing in the
app has opened the database yet. NewPipe's own pages open it. But when Android has stopped the app
in the background, it later starts it anew right in the screen it was left in, the settings too.
Export database then showed an error and left an empty file, unless a sync had already run (there
is none without Wi-Fi). From sync.24 the export opened the database itself; NewPipe 0.29.4 does it
in its own way (its #14048), so our fix is gone.

Tests: `backup-test/run.sh` on a computer, with NewPipe's own JSON library: NewPipe's way of
importing loses the decimals and the fix keeps every setting's kind; what goes into the file
and what never does; onto a new phone, onto one in use, twice; another server; a file made by
hand to get a token onto a phone; files it can't read; the zip as official NewPipe reads it.
`backup-test/phone.sh` with the APK on an emulator: a phone in use is exported through the
screens (right after a start, without Wi-Fi), wiped, and imported again, and the settings files are checked for their kinds
(`<float name="playback_speed_key" …>`, `<long name="update_expiry_key" …>`), for what came and
for what didn't; then a phone that imported before the fix, and Import NewPipe Sync's data
only. GitHub runs both.

## Fixes to NewPipe Extractor

`extractor/one-minute-sessions.patch`: videos that play for a minute, then stop (TeamNewPipe/NewPipe#13824,
open since September 2026). YouTube gives some sessions of the VISIONOS client NewPipe uses a rule
that refuses (HTTP 403) every request for media more than 60 seconds into a video. Such sessions
carry experiment id 52227522 in their stream addresses, and refuse one byte 90 seconds into the
audio; the patch checks for either after each lookup and looks the video up again (up to 6 times).
Measured on 2026-12-17: about 1 in 4 sessions restricted; 10 of 10 patched lookups played past the
first minute. When TeamNewPipe ships its own fix, delete the patch.

## Building and publishing

Publishing is automatic: every push to `main` that changes `android/`, `sync/` or the workflow
builds the APK (**Build NewPipe Sync (Android)**), tests it on an emulator (`e2e.sh`), then signs
it with NewPipe Sync's key and publishes `android-v<version>` plus the `android-update`
downloads (never marked "latest": the Mac app's updater reads the latest release). NewPipe Sync
on the phone then installs it by itself (below). A version that is out already is skipped: raise
`sync_revision` in `upstream.properties` to publish a change. Pull requests only build and test.

This needs the key in the repository's secrets (`NEWPIPE_SYNC_KEYSTORE_B64`,
`NEWPIPE_SYNC_KEY_PASSWORD`): run `android/upload-key.sh` once on the Mac that holds the key.
`release.sh` refuses to publish an APK signed with any other key (`cert_sha256` above).
Without the secrets, the build says so, and on the Mac `android/release.sh <run id>` signs and
publishes that run's APK. Run a build by hand: GitHub → Actions → Build NewPipe Sync (Android) →
Run workflow.

### Updates on the phone

From 0.29.3-sync.5 on, NewPipe Sync updates itself (`sync/SelfUpdate.java`). NewPipe's update
check runs when the app opens and from the hourly background sync (at most hourly from sync.7 on:
`apply.py` lowers NewPipe's 6-hour minimum, which is what applies since GitHub sends no Expires
header), finds a newer `data.json`, and NewPipe Sync downloads the APK, checks that it is NewPipe
Sync with the expected versionCode and our signing certificate, and gives it to Android's
installer:

- Not in use (no screen open for 10 minutes, nothing playing or downloading, no sync running), on
  Android 12 or later, and allowed to install apps ("Install unknown apps"): installed without
  asking. It opens as the new version next time; a quiet notification says "NewPipe Sync
  updated".
- Otherwise a notification "NewPipe Sync … is ready": one tap shows Android's "Update this app?".
  The first time, Android may ask to allow NewPipe Sync to install apps; after that, updates are
  unasked. Offered again every 12 hours until installed.
- Settings → Updates → Check for updates: downloads and asks right away.
- If anything fails, NewPipe's own notification (download in the browser) is still there.

The first install of sync.5 turns on NewPipe's "Updates" switch once (NewPipe's default is off,
after asking); turning it off in Settings → Updates stops all of this. Over USB or wireless
debugging, `adb shell appops set org.schabi.newpipe.sync REQUEST_INSTALL_PACKAGES allow` grants
the install permission up front.

To try a build locally instead (needs the Android SDK with licenses accepted, and some disk):

```bash
git clone --depth 1 --branch v0.29.3 https://github.com/TeamNewPipe/NewPipe.git android/build/NewPipe
python3 android/apply.py android/build/NewPipe
cd android/build/NewPipe && ./gradlew assembleRelease -DpackageSuffix=.sync -DversionCodeOverride=101701 -DversionNameSuffix=-sync.1
```

## Merging a new NewPipe release

Both apps watch TeamNewPipe's releases and say when one is out ("ask Claude to merge it"; the
phone only while it is paired with a Mac). Then:

1. **NewPipe (the phone app)**: set `newpipe_tag` in `upstream.properties` to the new tag and
   `sync_revision` back to 1. Clone the new tag and run `apply.py` on it. If a patch in
   `extractor/` no longer applies, the new extractor may already fix that problem: check, then
   update or delete the patch. If an anchor moved,
   `apply.py` says which one; adjust it to the new code. Read the new release's database changes
   (`app/src/main/java/org/schabi/newpipe/database/Migrations*`, `AppDatabase` version): the sync
   reads and writes `subscriptions`, `playlists`, `playlist_stream_join`, `streams` and
   `remote_playlists` directly. If those changed, update `sync/java/npd/sync/LibraryDb.java` (and
   the Mac's schema in `backend/src/main/resources/npd/schema.sql`).
2. **NewPipe Extractor (inside the Mac app)**: if the new NewPipe uses a newer extractor, update
   it in `backend/build.gradle.kts` and `Upstream.EXTRACTOR`. If `upstream.properties` sets
   `extractor_tag` and the new NewPipe uses that extractor or a newer one, empty it.
3. Set `Upstream.NEWPIPE` (Mac engine, `backend/src/main/java/npd/Upstream.java`) to the new tag,
   so the Mac's notice goes away.
4. Run the sync tests, build the APK (above), install it over the old one, check a sync, and
   release both apps.

Our own fixes without a new NewPipe: raise `sync_revision` (2, 3, …).

A new NewPipe Extractor before NewPipe ships it (0.27.2 on NewPipe 0.29.3, December 2026): set
`extractor_tag` in `upstream.properties` to its tag and raise `sync_revision`; update the Mac app
as in step 2. `apply.py` then builds that extractor instead of the one NewPipe names. Check
that the patches in `extractor/` still apply and that NewPipe still builds against it (its
classes are turning into Kotlin: a name or address that is missing now stops a page instead of
being passed along, so our services must give `""` rather than nothing).
