'use strict';
/*
 * The music player, as on the phone (NewPipe Sync's ☰ → Music player): mixes for now and for the
 * season, the songs played lately, genres, playlists, artists and albums, song lists, Now Playing,
 * and a bar along the bottom that plays. The engine (npd.Music) sorts the songs and makes the
 * mixes with the phone's own code; the songs play in this window's one player (app.js), with its
 * queue. Loaded before app.js, whose helpers these functions use when they run.
 */

const M = {
  repeat: 'off',      // 'off', 'all' (the queue again) or 'one'
  shuffled: null,     // Shuffle is on: the songs still to come as they were before it
  radio: null,        // the radio whose new songs are being looked for
  message: null,      // what the bar says instead of the artist: { text, loading }
  prefetched: '',     // the next song, looked up already so that it starts at once
  genres: null,       // every genre a song can be put in
  skipped: 0,         // songs in a row that couldn't play
  seeking: false,
  timer: null,
};

// A colour for each genre: tiles, covers, Now Playing (the phone's)
const GENRE_COLORS = {
  christmas: '#b71c1c', 'christmas:popular': '#b71c1c', 'christmas:sacred': '#1b5e20', easter: '#8e7cc3',
  thanksgiving: '#bf6a1f', halloween: '#e65100', newyear: '#283593', patriotic: '#0d47a1', worship: '#5e35b1',
  hymns: '#00695c', gospel: '#ad8b00', country: '#8d5524', folk: '#558b2f', oldies: '#c2185b', rock: '#7f0000',
  pop: '#d81b60', hiphop: '#ef6c00', rnb: '#6a1b9a', jazz: '#1a237e', classical: '#455a64', instrumental: '#37474f',
  soundtrack: '#311b92', kids: '#f9a825', latin: '#e53935', electronic: '#00838f', other: '#616161',
};
const genreColor = (g) => GENRE_COLORS[g] || GENRE_COLORS.other;

const musicHref = (kind, key = '') => `#/music/list?kind=${kind}&key=${enc(key)}`;
const onMusicPage = () => /^#\/music(?=[/?]|$)/.test(location.hash);

// A song's name and artist: what the sorting made of its title, or the title and channel of
// something queued from another page.
const songName = (it) => (it && it.song && it.song.name) || (it && it.title) || '';
const songArtist = (it) => (it && it.song && it.song.artist) || (it && it.uploader) || '';

// Its genre in the queue: "Worship", or "New · Worship" for one the radio found.
const songGroup = (it) => (!it || !it.song ? '' : (it.song.fresh ? 'New · ' : '') + it.song.groupLabel);

const songCount = (n) => full.format(n) + (n === 1 ? ' song' : ' songs');

// ---------------------------------------------------------------- playing

// Plays these songs from one of them: as sound, with the bar at the bottom, or with the picture on
// the video page.
async function playSongs(songs, index, name, video = false) {
  if (!songs.length) { toast('Nothing to play here yet'); return; }
  Q.items = songs.slice();
  Q.index = index;
  Q.name = name;
  Q.music = video ? 'video' : 'sound';
  M.shuffled = null;
  M.radio = null;
  M.skipped = 0;
  if (!playableNow(Q.items[index])) {
    const i = Q.items.findIndex((x, n) => n > index && playableNow(x));
    if (i < 0) toast('The internet is out, and none of these songs are on Home Media.', 6000);
    else Q.index = i;
  }
  const it = Q.items[Q.index];
  if (video) { await playWithPicture(it); return; }
  autoNext = it;          // one that can't play gives way to the next
  await playInBackground(it, true, true);
}

async function playWithPicture(it) {
  Q.music = 'video';
  if (P.active && P.info && sameVideo(P.info.url, it.url)) {
    if (P.audioOnly) startPlayback(P.info, { startAt: P.video.currentTime, audioOnly: false });
  } else nextAudioOnly = false;
  go(watchHref(it.url));
}

// While the internet is out only Home Media's songs can play, and those loaded ahead.
const playableNow = (it) => !NET.home || serviceOf(it.url) === 'home' || A.ready.has(it.url);

// What a Play button on a cover plays: a playlist in runs of its genres, the others as they are.
async function playList(kind, key, name, how = 'own', video = false) {
  try {
    const r = await api('music/play', { kind, key, how });
    await playSongs(r.songs, 0, how === 'mix' ? r.title : name, video);
    if (r.radio) addNewSongs();
  } catch (e) { toast(e.message); }
}

// This song, then a mix of its genre and the ones like it, with new songs among yours.
async function playRadio(it) {
  try {
    const r = await api('music/radio', { url: it.url });
    await playSongs(r.songs, 0, r.title);
    addNewSongs();
  } catch (e) { toast(e.message); }
}

// What the engine sorts a queued song by.
const songFacts = (x) => ({ url: x.url, title: x.title, uploader: x.uploader, duration: x.duration });

// A song's radio, or a mix made for you, has just started: songs like these that you haven't saved,
// downloaded or heard join the queue when YouTube has named some, about one after every two of
// yours (the engine chooses and places them). Settings → New songs on the radio off: only yours.
async function addNewSongs() {
  if (S.radioNew === false || NET.out || !Q.music) return;
  const radio = M.radio = {};
  await untilItPlays();                  // the song itself goes first
  if (M.radio !== radio) return;
  for (let tries = 0; tries < 3; tries++) {
    const asked = Q.items.slice(Q.index + 1);
    let r;
    try {
      r = await post('music/new', { items: asked.map(songFacts), playing: songFacts(Q.items[Q.index]) });
    } catch { return; }                  // yours play on
    if (M.radio !== radio || !Q.music || !r.order) return;
    // the queue may have gone on by some songs meanwhile; changed otherwise, it is asked about anew
    const rest = Q.items.slice(Q.index + 1);
    const gone = asked.length - rest.length;
    if (gone < 0 || rest.some((x, i) => x !== asked[gone + i])) continue;
    const order = gone ? r.order.slice(r.order.indexOf(gone - 1) + 1) : r.order;
    Q.items = [...Q.items.slice(0, Q.index + 1), ...order.map((x) => (typeof x === 'number' ? asked[x] : x))];
    drawQueue(true);
    syncMusic();
    return;
  }
}

function addSong(it, next) {
  if (P.active && P.info) enqueue(it, next);
  else playSongs([it], 0, songName(it));
}

// Shuffle, in the bar: the songs still to come, in runs of genres that sound alike (as on the
// phone); off puts them back in the order they had.
async function toggleShuffle() {
  if (M.shuffled) {
    const left = Q.items.slice(Q.index + 1);
    const before = M.shuffled.filter((x) => left.includes(x));
    // (what was added since stays at the end)
    Q.items = [...Q.items.slice(0, Q.index + 1), ...before, ...left.filter((x) => !before.includes(x))];
    M.shuffled = null;
  } else {
    const rest = Q.items.slice(Q.index + 1);
    M.shuffled = rest;
    if (rest.length > 1) {
      try {
        const r = await post('music/flow', { items: rest.map(songFacts), playing: songFacts(Q.items[Q.index]) });
        // (unless the queue changed while the engine worked it out)
        if (M.shuffled === rest && rest.length === Q.items.length - Q.index - 1) {
          Q.items = [...Q.items.slice(0, Q.index + 1), ...r.order.map((i) => rest[i])];
        }
      } catch (e) { M.shuffled = null; toast(e.message); }
    }
  }
  drawQueue(true);
  syncMusic();
}

function cycleRepeat() {
  M.repeat = { off: 'all', all: 'one', one: 'off' }[M.repeat];
  syncMusic();
}

function togglePlay() {
  if (!P.video) return;
  if (musicBarOn() && M.message) { if (M.message.again) M.message.again(); return; }     // loading, or it failed
  if (P.video.paused) P.video.play().catch(() => {}); else P.video.pause();
}

// ---------------------------------------------------------------- the next songs, loaded ahead

// While something plays as sound, the engine (npd.Ahead) downloads the queue's next songs whole, so
// that each starts at once and plays through a connection that drops. Any queue played as sound,
// not only the music player's; with the picture on there is far more to load, and nothing is.
const AHEAD = 3;
const A = {
  said: '',            // what the engine was told last
  ready: new Set(),    // the songs that are here
  like: '',            // the sound format that plays (YouTube's itag): the next ones in the same
  timer: null,
};

const playsSound = () => !!P.active && !!P.info && (Q.music ? Q.music === 'sound' : P.audioOnly || P.info.streamType === 'AUDIO_STREAM');

function nextSongs() {
  if (!playsSound() || Q.index < 0) return [];
  const rest = Q.items.slice(Q.index + 1);
  if (Q.music && M.repeat === 'all') rest.push(...Q.items.slice(0, Q.index));
  return rest.filter((x) => !isLive(x) && playableNow(x)).slice(0, AHEAD);
}

// Called whenever the song or the queue may have changed; tells the engine once it has.
function loadAhead(wait = 1200) {
  clearTimeout(A.timer);
  A.timer = setTimeout(tellAhead, wait);
}

async function tellAhead() {
  const songs = nextSongs();
  const playing = P.active && P.info ? P.info.url : '';
  // the song that starts now goes first: the next ones wait until it plays
  if (songs.length && P.video && P.video.readyState < 3) { loadAhead(); return; }
  const v = P.player && playsSound() ? P.player.getVariantTracks().find((x) => x.active) : null;
  const itag = v && /^\d+(?=a)/.exec(v.originalAudioId || '');
  if (itag) A.like = itag[0];
  const said = [playing, ...songs.map((x) => x.url)].join('\n');
  let r;
  try {
    r = said !== A.said ? await post('ahead', { playing, next: songs.map((x) => x.url), like: A.like, caps: CAPS }) : await api('ahead');
  } catch { loadAhead(10000); return; }
  A.said = said;
  A.ready = new Set(r.here);
  if (r.songs.some((x) => !x.ready && !x.nothing)) loadAhead(4000);
}

// ---------------------------------------------------------------- the bar at the bottom

// The bar is there while songs play as sound, on every page but the video page (whose player shows
// the song itself). With the picture on, the small video player in the corner stays instead.
const musicBarOn = () => Q.music === 'sound' && P.active && !location.hash.startsWith('#/watch');

function buildMusicBar() {
  const b = $('#music-bar');
  const btn = (id, ic, title, run, cls = '') => h('button', { class: 'icon-btn ' + cls, id, title, type: 'button', onclick: run }, icon(ic));
  const seek = h('input', { type: 'range', id: 'mb-seek', class: 'slider', min: 0, max: 1000, step: 1, value: 0, 'aria-label': 'Position in the song' });
  seek.addEventListener('input', () => { M.seeking = true; drawMusicTime(seek.value / 1000); });
  seek.addEventListener('change', () => {
    M.seeking = false;
    const d = P.video && P.video.duration;
    if (d > 0 && isFinite(d)) P.video.currentTime = d * seek.value / 1000;
  });
  seek.addEventListener('pointerup', () => seek.blur());      // so that the keys work again
  const vol = h('input', { type: 'range', id: 'mb-vol', class: 'slider', min: 0, max: 100, step: 1, value: 100, 'aria-label': 'Volume' });
  vol.addEventListener('input', () => { if (P.video) { P.video.muted = false; P.video.volume = vol.value / 100; } });
  vol.addEventListener('pointerup', () => vol.blur());
  b.append(
    h('div', { class: 'mb-song' },
      h('a', { class: 'mb-cover', id: 'mb-cover', href: '#/music/playing', title: 'Now playing' }),
      h('div', { class: 'mb-text' }, h('a', { class: 'mb-name', id: 'mb-name', href: '#/music/playing' }), h('div', { class: 'mb-artist', id: 'mb-artist' })),
      btn('mb-more', 'more', 'More', (e) => { const it = Q.items[Q.index]; if (it) openMenu(e.currentTarget, songMenu(it, { playing: true })); })),
    h('div', { class: 'mb-mid' },
      h('div', { class: 'mb-buttons' },
        btn('mb-shuffle', 'shuffle', 'Shuffle', toggleShuffle, 'mb-small'),
        btn('mb-prev', 'previous', 'Previous (Shift+P)', () => playPrevious()),
        btn('mb-play', 'play', 'Play (k)', togglePlay, 'mb-play'),
        btn('mb-next', 'next', 'Next (Shift+N)', () => playNext(false)),
        btn('mb-repeat', 'repeat', 'Repeat', cycleRepeat, 'mb-small')),
      h('div', { class: 'mb-time' }, h('span', { id: 'mb-at' }), seek, h('span', { id: 'mb-length' }))),
    h('div', { class: 'mb-right' },
      btn('mb-queue', 'playlist', 'Up next', () => { if (location.hash === '#/music/playing') history.back(); else go('#/music/playing'); }),
      btn('mb-picture', 'video', 'Play with the picture', () => { const it = Q.items[Q.index]; if (it) playWithPicture(it); }),
      btn('mb-mute', 'volume', 'Mute (m)', () => { if (P.video) P.video.muted = !P.video.muted; }),
      vol,
      btn('mb-close', 'close', 'Stop', () => closePlayer())));
}

const setIcon = (button, name, title) => {
  if (button.dataset.icon !== name) { button.dataset.icon = name; button.replaceChildren(icon(name)); }
  if (title) button.title = title;
};

// Brings everything that shows the music in step with the player: the bar, the song marked in the
// lists, Now Playing. Called whenever the song, the queue or the page changes.
function syncMusic() {
  loadAhead();
  const on = musicBarOn();
  const bar = $('#music-bar');
  if (!bar) return;
  document.body.classList.toggle('with-music', on);
  if (P.box) P.box.classList.toggle('music', on);
  bar.hidden = !on;
  if (on) {
    const it = Q.items[Q.index] || (P.info && P.info.item) || {};
    const pic = it.thumbnail || (P.info && P.info.thumbnail);
    const cover = $('#mb-cover');
    if (cover.dataset.src !== (pic || '')) {
      cover.dataset.src = pic || '';
      cover.replaceChildren(pic ? h('img', { src: pic, alt: '' }) : icon('music'));
    }
    $('#mb-name').textContent = songName(it);
    $('#mb-name').title = songName(it);
    const who = $('#mb-artist');
    if (M.message) who.replaceChildren(M.message.text, M.message.again ? h('button', { class: 'linkish', type: 'button', onclick: M.message.again }, 'Try again') : '');
    else if (it.song && it.song.artistKey) who.replaceChildren(h('a', { href: musicHref('artist', it.song.artistKey) }, songArtist(it)));
    else who.textContent = songArtist(it);
    who.title = M.message ? M.message.text : '';
    who.classList.toggle('problem', !!(M.message && !M.message.loading));
    $('#mb-shuffle').classList.toggle('on', !!M.shuffled);
    $('#mb-shuffle').title = M.shuffled ? 'Shuffle is on' : 'Shuffle';
    $('#mb-repeat').classList.toggle('on', M.repeat !== 'off');
    setIcon($('#mb-repeat'), M.repeat === 'one' ? 'repeatOne' : 'repeat',
      { off: 'Repeat', all: 'Repeating the queue', one: 'Repeating this song' }[M.repeat]);
    $('#mb-queue').classList.toggle('on', location.hash === '#/music/playing');
    $('#mb-picture').hidden = it.streamType === 'AUDIO_STREAM';
    syncMusicPlaying();
    drawMusicTime();
  }
  markSongs();
  if (location.hash === '#/music/playing') drawNowPlaying();
}

function syncMusicPlaying() {
  const v = P.video;
  const playing = !!v && !v.paused && !v.ended;
  setIcon($('#mb-play'), playing ? 'pause' : 'play', playing ? 'Pause (k)' : 'Play (k)');
  $('#mb-play').classList.toggle('busy', !!(M.message && M.message.loading));
  if (v) {
    setIcon($('#mb-mute'), v.muted || !v.volume ? 'volumeOff' : 'volume', v.muted ? 'Unmute (m)' : 'Mute (m)');
    const vol = $('#mb-vol');
    vol.value = v.muted ? 0 : Math.round(v.volume * 100);
    vol.style.setProperty('--at', vol.value + '%');
  }
  document.body.classList.toggle('music-paused', !playing);
}

function drawMusicTime(at) {
  const v = P.video;
  const it = Q.items[Q.index];
  const loaded = v && P.info && it && sameVideo(P.info.url, it.url) && !(M.message && M.message.loading);
  const d = loaded && v.duration > 0 && isFinite(v.duration) ? v.duration : (it && it.duration) || 0;
  const share = at ?? (loaded && d ? v.currentTime / d : 0);
  $('#mb-at').textContent = fmtDuration(Math.floor(share * d)) || '0:00';
  $('#mb-length').textContent = d ? fmtDuration(Math.round(d)) : '';
  const seek = $('#mb-seek');
  if (at == null) seek.value = Math.round(share * 1000);
  seek.style.setProperty('--at', share * 100 + '%');
}

// The player's own events (app.js, ensurePlayer).
function wireMusic(v) {
  for (const e of ['play', 'pause', 'playing', 'ended', 'volumechange']) v.addEventListener(e, () => { if (musicBarOn()) syncMusicPlaying(); });
  for (const e of ['timeupdate', 'durationchange', 'seeked']) v.addEventListener(e, () => { if (musicBarOn() && !M.seeking) drawMusicTime(); });
  v.addEventListener('playing', () => { M.skipped = 0; loadAhead(); });
  // Look the next song up while this one ends, so that it starts without a pause. (With the picture
  // on, that is all; as sound it is here already: see loadAhead.)
  v.addEventListener('timeupdate', () => {
    if (!Q.music || M.repeat === 'one' || !(v.duration > 0) || v.duration - v.currentTime > 25) return;
    const n = nextItem();
    if (!n || M.prefetched === n.item.url) return;
    M.prefetched = n.item.url;
    streamInfo(n.item.url, false, 'next').catch(() => { /* said when it is its turn */ });
  });
}

// What the video player would say over the picture ("YouTube refused…", the spinner): the bar's to
// say while it stands in for the picture. (app.js, playerMsg)
function musicMessage(content) {
  const loading = content instanceof Node && content.classList.contains('spinner');
  const text = loading ? 'Loading…' : content ? [content].flat().map((x) => x.textContent)[0] : '';
  M.message = !content ? null : { loading, text, again: loading ? null : () => { const it = Q.items[Q.index]; if (it) playInBackground(it, true, true); } };
  if (musicBarOn()) syncMusic();
}

// ---------------------------------------------------------------- a song's menu

function songMenu(it, ctx = {}) {
  const s = it.song;
  const home = serviceOf(it.url) === 'home';
  return [
    ctx.fromHere ? { icon: 'play', label: 'Play from here', run: ctx.fromHere } : null,
    ...(ctx.queueIndex != null ? queueMenu(ctx.queueIndex) : ctx.playing ? [] : [
      { icon: 'queue', label: 'Play next', run: () => addSong(it, true) },
      { icon: 'playlist', label: 'Add to queue', run: () => addSong(it, false) }]),
    s ? { icon: 'radio', label: `Song radio (${s.groupLabel})`, run: () => playRadio(it) } : null,
    s && s.artistKey ? { icon: 'person', label: 'Go to ' + (s.artist.length > 32 ? s.artist.slice(0, 31) + '…' : s.artist), run: () => go(musicHref('artist', s.artistKey)) } : null,
    s && s.albumKey ? { icon: 'album', label: 'Go to the album', run: () => go(musicHref('album', s.albumKey)) } : null,
    s ? { icon: 'tune', label: `Change genre (now ${s.genreLabel})…`, run: () => genreDialog(it) } : null,
    'sep',
    { icon: 'playlistAdd', label: 'Add to playlist…', run: () => addToPlaylistDialog(it) },
    { icon: 'download', label: 'Download…', run: () => downloadDialog(it) },
    HM.signedIn && !home ? { icon: 'saveHome', label: 'Save to Home Media…', run: () => saveToHomeDialog(it.url, it.title, false, true) } : null,
    'sep',
    { icon: 'video', label: home ? 'Song page' : 'Video page', run: () => { if (P.info && sameVideo(P.info.url, it.url)) go(watchHref(it.url)); else playWithPicture(it); } },
    { icon: 'link', label: 'Copy link', run: () => copyText(it.url) },
    { icon: 'openNew', label: home ? 'Open in Jellyfin' : 'Open in web browser', run: () => openExternal(it.url) },
  ].filter(Boolean);
}

// Put a song in another genre, or say it isn't music; kept on this computer, and shared with
// paired phones (the newer choice wins).
async function genreDialog(it) {
  try { M.genres = M.genres || await api('music/genres'); } catch (e) { toast(e.message); return; }
  const now = it.song.chosen || it.song.genre;
  const m = modal({
    title: 'Genre of ' + songName(it),
    body: h('div', {}, M.genres.map((g) => h('button', { class: 'pick genre-pick', type: 'button', onclick: async () => {
      m.close();
      try {
        const fresh = await post('music/genre', { url: it.url, genre: g.key });
        for (const x of Q.items) if (x.url === it.url) x.song = fresh.song || x.song;
        toast(!g.key ? 'NewPipe decides again' : g.key === 'none' ? 'Left out of your music' : 'Now in ' + g.label);
        if (onMusicPage()) render();
      } catch (e) { toast(e.message); }
    } }, h('span', { class: 'dot', style: { background: g.key && g.key !== 'none' ? genreColor(g.key) : 'transparent' } }), h('span', { class: 'n', text: g.label }), g.key === now ? icon('check', 'i sm') : null))),
    buttons: [{ label: 'Cancel', cls: 'ghost' }],
  });
}

// ---------------------------------------------------------------- pieces of the pages

// A cover: up to four songs' pictures under the genre's colour, with the name on it.
function musicCover(c) {
  const pics = c.covers.length >= 4 ? c.covers.slice(0, 4) : c.covers.slice(0, 1);
  return h('div', { class: 'm-cover', style: { '--g': genreColor(c.group) } },
    pics.length ? h('div', { class: 'm-pics' + (pics.length === 4 ? ' four' : '') }, pics.map((p) => h('img', { src: p, loading: 'lazy', alt: '' }))) : null,
    h('div', { class: 'm-cover-name', text: c.title }));
}

function playDot(title, run) {
  return h('button', { class: 'play-dot', type: 'button', title, onclick: (e) => { e.preventDefault(); e.stopPropagation(); run(); } }, icon('play'));
}

function musicCard(c) {
  return h('a', { class: 'm-card', href: musicHref(c.kind, c.key), title: c.title },
    h('div', { class: 'm-pic' }, musicCover(c), playDot('Play ' + c.title, () => playList(c.kind, c.key, c.title, c.kind === 'playlist' ? 'shuffle' : 'own'))),
    h('div', { class: 'm-sub', text: c.subtitle }));
}

function songPicture(it, cls = '') {
  return h('div', { class: 'm-square ' + cls }, it.thumbnail ? h('img', { src: it.thumbnail, loading: 'lazy', alt: '' }) : icon('music'));
}

function songCard(it) {
  const card = h('div', { class: 'm-card song', role: 'button', tabindex: 0, 'data-song': it.url, title: `${songName(it)}: this song, then more like it`,
    onclick: () => playRadio(it), onkeydown: (e) => { if (e.key === 'Enter' && e.target === card) playRadio(it); },
    oncontextmenu: (e) => { e.preventDefault(); openMenu(card, songMenu(it)); } },
  h('div', { class: 'm-pic' }, songPicture(it), h('div', { class: 'play-dot' }, icon('play'))),
  h('div', { class: 'm-name', text: songName(it) }),
  h('div', { class: 'm-sub one', text: songArtist(it) }));
  return card;
}

// A row of cards that scrolls sideways, with arrows for a mouse.
function shelf(title, cards) {
  if (!cards.length) return null;
  const row = h('div', { class: 'shelf' }, cards);
  const by = (dir) => row.scrollBy({ left: dir * row.clientWidth * 0.8, behavior: 'smooth' });
  const left = iconBtn('left', 'Back', () => by(-1)), right = iconBtn('right', 'More', () => by(1));
  const arrows = () => {
    left.disabled = row.scrollLeft < 4;
    right.disabled = row.scrollLeft + row.clientWidth > row.scrollWidth - 4;
    left.hidden = right.hidden = row.scrollWidth <= row.clientWidth + 4;
  };
  row.addEventListener('scroll', arrows, { passive: true });
  new ResizeObserver(arrows).observe(row);
  return h('section', { class: 'm-shelf' }, h('div', { class: 'm-head' }, h('h2', { text: title }), h('div', { class: 'm-arrows' }, left, right)), row);
}

// A song in a list: number (or what plays), picture, name and artist, genre, length, menu.
function songRow(it, { index, play, menu, extra }) {
  const row = h('div', { class: 'song-row', role: 'button', tabindex: 0, 'data-song': it.url,
    onclick: (e) => { if (!e.target.closest('a, button')) play(); },
    onkeydown: (e) => { if (e.key === 'Enter' && e.target === row) play(); },
    oncontextmenu: (e) => { e.preventDefault(); openMenu($('.more', row), menu()); } },
  h('div', { class: 'n' }, h('span', { class: 'num', text: index == null ? '' : String(index + 1) }), icon('play', 'i sm hover'), h('span', { class: 'bars' }, h('i'), h('i'), h('i'))),
  songPicture(it, 'small'),
  h('div', { class: 'text' }, h('div', { class: 'name', text: songName(it), title: it.title }),
    h('div', { class: 'who' }, it.song && it.song.artistKey ? h('a', { href: musicHref('artist', it.song.artistKey) }, songArtist(it)) : songArtist(it))),
  h('div', { class: 'extra', text: extra || '' }),
  h('div', { class: 'len', text: it.duration > 0 ? fmtDuration(it.duration) : '' }),
  h('button', { class: 'icon-btn more', title: 'More', type: 'button', onclick: (e) => openMenu(e.currentTarget, menu()) }, icon('more')));
  return row;
}

// The song that plays, in every list on the page.
function markSongs() {
  const it = Q.music && P.active ? Q.items[Q.index] : null;
  for (const el of $$('#view [data-song]')) el.classList.toggle('playing', !!it && el.dataset.song === it.url);
}

// ---------------------------------------------------------------- the front page

const HOW_MIXES = [
  'Your songs are the music in your playlists and watch history here, and Home Media’s music. Each is sorted into a genre: by a holiday title, by who sings it, by genre words in its title, tags or album, and by the names of your playlists. A song’s ⋮ menu changes its genre.',
  'A mix plays a few songs of one genre, then moves to a genre that sounds like it (worship, hymns, gospel, country…), never from classical to rock to Christmas. It follows what you play at this time of day and week, and what is playing now.',
  'A song’s radio and the mixes also play songs like yours that you haven’t saved, downloaded or heard: about one after every two of yours, marked New under Up next. YouTube says which songs are like one; one you skip and never saved doesn’t come back. ⋮ → New songs on the radio turns this off. Rediscover, Recently added and your playlists stay your own songs.',
  'Holidays come in their season: Christmas from the day after Thanksgiving to New Year’s Day (more as Christmas comes), Easter in Holy Week, Thanksgiving, Halloween, New Year’s and patriotic days. Outside their season their songs stay out of the mixes.',
  'What you play, and the genres you choose, are kept on this computer. A phone paired with it (Settings → Sync with your phone) gets them and gives its own at every sync, so the mixes follow your listening on every device; the newer choice of a song’s genre wins. They go nowhere else.',
];

async function viewMusic(ctx, again) {
  const wait = h('div', { class: 'muted m-wait', text: 'Sorting your music…' });
  const say = setTimeout(() => { if (ctx.alive()) ctx.view.append(wait); }, 400);
  let f;
  try { f = await api('music', { again: again ? 1 : null }); } finally { clearTimeout(say); wait.remove(); }
  if (!ctx.alive()) return;
  // Home Media's songs take a moment when the server has to be looked for: they join in when they come
  clearTimeout(M.timer);
  const homeNote = h('div', { class: 'muted m-foot' });
  const waitForHome = (tries) => {
    M.timer = setTimeout(async () => {
      if (!ctx.alive()) return;
      try {
        const g = await api('music');
        if (!ctx.alive()) return;
        if (g.homeMediaComing && tries > 0) waitForHome(tries - 1);
        else if (g.count !== f.count && $('#main').scrollTop < 200 && !modalCount && !openMenuEl) ctx.rerender();
        else homeNote.textContent = homeText(g);
      } catch { /* the next visit asks again */ }
    }, 2000);
  };
  if (f.homeMediaComing) waitForHome(20);

  const menu = (e) => openMenu(e.currentTarget, [
    { icon: 'playlist', label: 'All songs', run: () => go(musicHref('all')) },
    { icon: 'refresh', label: 'Read the library again', run: () => { ctx.view.replaceChildren(spinner()); viewMusic(ctx, true).catch((x) => { ctx.view.replaceChildren(errorCard(x, ctx.rerender)); }); } },
    { icon: S.radioNew === false ? 'radio' : 'check', label: 'New songs on the radio' + (S.radioNew === false ? ' (off)' : ''), run: async () => {
      M.radio = null;
      await setSetting('radioNew', S.radioNew === false);
      toast(S.radioNew === false ? 'The radio and the mixes play only your own songs' : 'The radio and the mixes also play songs you don’t have');
    } },
    { icon: 'tune', label: 'How the mixes are made', run: () => modal({ title: 'How the mixes are made', body: h('div', {}, HOW_MIXES.map((t) => h('p', { text: t }))), wide: true, buttons: [{ label: 'OK', cls: 'primary' }] }) },
  ]);
  const find = h('input', { type: 'search', class: 'filter', placeholder: 'Find a song or artist', 'aria-label': 'Find a song or artist in your music' });
  const greeting = { morning: 'Good morning', afternoon: 'Good afternoon', evening: 'Good evening', night: 'Good night' }[f.part] || 'Music';
  const now = f.mixes.find((m) => m.key === 'now');
  const head = h('div', { class: 'm-top', style: { '--g': genreColor(now ? now.group : 'other') } },
    h('div', { class: 'page-head' }, h('h1', { text: greeting }),
      h('form', { onsubmit: (e) => { e.preventDefault(); if (find.value.trim()) go(musicHref('search', find.value.trim())); } }, find),
      h('button', { class: 'icon-btn', title: 'More', type: 'button', onclick: menu }, icon('more'))),
    now ? [h('div', { class: 'muted', text: now.subtitle }),
      h('div', { class: 'm-actions' },
        h('button', { class: 'btn red big', onclick: () => playList('mix', 'now', now.title) }, icon('play', 'i sm'), 'Play ' + now.title.replace('Your ', 'your ')),
        h('button', { class: 'btn ghost big', onclick: () => playList('mix', 'now', now.title, 'own', true) }, icon('video', 'i sm'), 'With video'))] : null);
  if (!f.count) {
    mount(ctx, head, h('div', { class: 'empty' }, 'No music yet. Songs in your playlists and watch history show up here, sorted by genre, and so does Home Media’s music when you are signed in (Settings → Home Media).'), homeNote);
    homeNote.textContent = homeText(f);
    return;
  }
  homeNote.textContent = homeText(f);
  mount(ctx, head,
    shelf('Made for you', f.mixes.map(musicCard)),
    shelf('Played lately', f.recent.map(songCard)),
    f.genres.length ? h('section', { class: 'm-shelf' }, h('div', { class: 'm-head' }, h('h2', { text: 'Genres' })),
      h('div', { class: 'm-tiles' }, f.genres.map((g) => h('a', { class: 'm-tile' + (g.outOfSeason ? ' off' : ''), href: musicHref('genre', g.key), style: { '--g': genreColor(g.key) } },
        h('div', { class: 'm-tile-name', text: g.label }), h('div', { text: songCount(g.count) + (g.outOfSeason ? ' · not in season' : '') }))))) : null,
    shelf('Your playlists', f.playlists.map(musicCard)),
    shelf('Your artists', f.artists.map((a) => h('a', { class: 'm-card artist', href: musicHref('artist', a.key) },
      h('div', { class: 'm-pic' }, songPicture({ thumbnail: a.picture }, 'round'), playDot('Play ' + a.name, () => playList('artist', a.key, a.name, 'shuffle'))), h('div', { class: 'm-name', text: a.name })))),
    shelf('Albums', f.albums.map(musicCard)),
    homeNote);
  markSongs();
}

function homeText(f) {
  const count = f.count ? songCount(f.count) + '. ' : '';
  return count + (f.homeMedia ? 'Home Media’s music is included.' : f.homeMediaComing ? 'Looking for Home Media’s music…'
    : f.homeMediaProblem ? 'Home Media’s music isn’t in this time: ' + f.homeMediaProblem : '');
}

// ---------------------------------------------------------------- a list of songs

async function viewMusicList(ctx, kind, key) {
  const sortKey = 'musicSort.' + kind;       // the order you picked for this kind of list
  const saved = () => { try { return localStorage.getItem(sortKey) || ''; } catch { return ''; } };
  const f = await api('music/list', { kind, key, sort: M.sorts[kind] || saved() });
  if (!ctx.alive()) return;
  const songs = f.songs;
  const play = async (i, video) => {
    await playSongs(songs, i, f.title, video);
    if (f.radio) addNewSongs();
  };
  const extra = (it) => (!it.song ? '' : kind === 'genre' ? it.song.album : kind === 'mix' ? it.song.groupLabel : it.song.genreLabel);
  const rows = h('div', { class: 'song-rows' });
  const line = (it) => {
    const i = songs.indexOf(it);
    return songRow(it, { index: i, play: () => play(i), extra: extra(it), menu: () => songMenu(it, { fromHere: () => play(i) }) });
  };
  const STEP = 100;
  rows.append(...songs.slice(0, STEP).map(line));
  const sort = f.sorts.length && songs.length > 1 ? h('label', { class: 'm-sort' }, 'Sort', h('select', { onchange: (e) => {
    M.sorts[kind] = e.target.value;
    try { localStorage.setItem(sortKey, e.target.value); } catch { /* for this run only */ }
    render({ top: true });
  } }, f.sorts.map((s) => h('option', { value: s.id, selected: s.id === f.sort }, s.label)))) : null;
  const length = f.seconds > 0 ? ' · ' + (f.seconds >= 3600 ? `${Math.floor(f.seconds / 3600)} h ${Math.round(f.seconds % 3600 / 60)} min` : `${Math.max(1, Math.round(f.seconds / 60))} min`) : '';
  const what = { mix: 'Mix', genre: 'Genre', artist: 'Artist', playlist: 'Playlist', album: 'Album', search: 'Found in your music', all: 'Your music' }[kind] || '';
  const head = h('div', { class: 'm-list-head', style: { '--g': genreColor(f.group) } },
    kind === 'search' || kind === 'all' ? null : kind === 'artist' ? songPicture({ thumbnail: f.covers[0] }, 'round big') : musicCover({ ...f, title: '' }),
    h('div', { class: 'm-list-text' },
      h('div', { class: 'm-kind', text: what }),
      h('h1', { text: f.title }),
      f.subtitle ? h('div', { class: 'muted', text: f.subtitle }) : null,
      h('div', { class: 'muted', text: songCount(songs.length) + length }),
      h('div', { class: 'm-actions' },
        h('button', { class: 'btn red big', disabled: !songs.length, onclick: () => play(0) }, icon('play', 'i sm'), 'Play'),
        h('button', { class: 'btn big', disabled: songs.length < 2, title: 'A few songs of one genre, then a genre that sounds like it; no artist twice in a row', onclick: () => playList(kind, key, f.title, 'shuffle') }, icon('shuffle', 'i sm'), 'Shuffle'),
        kind === 'genre' ? h('button', { class: 'btn ghost big', title: 'With the genres that sound like it', onclick: () => playList(kind, key, f.title, 'mix') }, icon('radio', 'i sm'), 'Play its mix') : null,
        songs.some((x) => x.streamType !== 'AUDIO_STREAM') ? h('button', { class: 'btn ghost big', onclick: () => play(0, true) }, icon('video', 'i sm'), 'With video') : null,
        sort)));
  if (!songs.length) rows.append(h('div', { class: 'empty', text: kind === 'search' ? 'Nothing in your music by that name.' : 'There are no songs here now.' }));
  if (!mount(ctx, head, rows)) return;
  pager(rows, rows, songs.length > STEP ? STEP : null, async (from) => {
    setTimeout(markSongs, 0);
    return { items: songs.slice(from, from + STEP), next: from + STEP < songs.length ? from + STEP : null };
  }, line);
  markSongs();
  document.title = f.title + ' — NewPipe';
}
M.sorts = {};

// ---------------------------------------------------------------- Now Playing

function viewNowPlaying(ctx) {
  mount(ctx, h('div', { id: 'now-playing' }));
  drawNowPlaying(true);
}

function drawNowPlaying(fresh) {
  const box = $('#now-playing');
  if (!box) return;
  const it = Q.music && P.active ? Q.items[Q.index] : null;
  if (!it) {
    delete box.dataset.shown;
    box.replaceChildren(h('div', { class: 'empty' }, 'No song is playing.', h('br'), h('a', { class: 'btn', href: '#/music' }, 'Go to your music')));
    return;
  }
  const next = Q.items.slice(Q.index + 1, Q.index + 101);
  // (the bar follows the song second by second; this page changes with the song or the queue)
  const best = P.info && sameVideo(P.info.url, it.url) && P.info.thumbnail ? P.info.thumbnail : it.thumbnail;
  const shown = [it.url, it.song && it.song.genre, best, Q.name, Q.items.length, ...next.map((x) => x.url)].join(' ');
  if (!fresh && box.dataset.shown === shown) return;
  box.dataset.shown = shown;
  const s = it.song;
  box.style.setProperty('--g', genreColor(s ? s.group : 'other'));
  const jump = (i) => { Q.index = i; autoNext = null; playInBackground(Q.items[i], true, true); };
  const more = Q.items.length - Q.index - 1 - next.length;
  box.replaceChildren(
    h('div', { class: 'np-left' },
      h('div', { class: 'np-cover' }, best ? h('img', { src: best, alt: '' }) : icon('music')),
      h('div', { class: 'm-kind', text: Q.name ? 'Playing from ' + Q.name : 'Playing' }),
      h('h1', { text: songName(it) }),
      h('div', { class: 'np-artist' }, s && s.artistKey ? h('a', { href: musicHref('artist', s.artistKey) }, songArtist(it)) : songArtist(it)),
      s ? h('div', {}, h('a', { class: 'np-genre', href: musicHref('genre', s.genre) }, songGroup(it))) : null,
      h('div', { class: 'm-actions' },
        s ? h('button', { class: 'btn', onclick: () => playRadio(it) }, icon('radio', 'i sm'), 'Song radio') : null,
        h('button', { class: 'btn', onclick: () => addToPlaylistDialog(it) }, icon('playlistAdd', 'i sm'), 'Save'),
        h('button', { class: 'icon-btn', title: 'More', onclick: (e) => openMenu(e.currentTarget, songMenu(it, { playing: true })) }, icon('more')))),
    h('div', { class: 'np-right' },
      h('h2', { text: next.length ? 'Up next' : 'Nothing up next' }),
      h('div', { class: 'song-rows' }, next.map((x, n) => {
        const i = Q.index + 1 + n;
        return songRow(x, { index: n, play: () => jump(i), extra: songGroup(x), menu: () => songMenu(x, { queueIndex: i }) });
      })),
      more > 0 ? h('div', { class: 'muted m-foot', text: `and ${full.format(more)} more` }) : null));
}
