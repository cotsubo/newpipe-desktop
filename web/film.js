/* NewPipe Desktop: Home Media's films in whichever quality the connection carries. The server
   converts a film while it plays; the engine relays its pieces, so it knows how fast they come,
   and decides which quality to load next (Films.java, the same rules as on the phone). This is the
   player's side of it: it says how much is loaded and does as it is told, and it keeps a film
   going when the connection is gone for a while. */
'use strict';
/* global P, post, startPlayback, playerMsg, playsOn, serviceOf, h, $, shaka */

const FILM = {
  session: '',            // the film playing in pieces (its play session), or ''
  qualities: [],          // best first: {label, lines, width, bps}
  piece: 3,               // how long its pieces are, in seconds
  pieces: 0,
  on: 0,                  // the quality being loaded
  jump: 0,                // the one to start in after a jump to a place that isn't loaded
  speed: 0,               // of the connection, as the engine measured it (bits per second)
  loading: -1,            // the piece asked for, or -1
  waitingSince: 0,        // performance.now() since the film waits for data, or 0
  from: 0,                // where it begins
  place: -1,              // where it was told to go last
  enough: false,          // the engine said that it may begin
  first: false,           // … and that it needs the connection for itself
  goal: 0,                // how much has to be loaded: FILM_WAITS, FILM_BEGINS or FILM_PLAYS
  message: false,         // the player says that the server isn't answering
  refused: 0,             // times in a row the server didn't make a piece
  over: false,            // given up on: the player says why
  startedAgain: 0,        // when it was started again because loading had come to a standstill
  rules: null,            // the FilmRules in use
};

// How many seconds of the film have to be loaded for it to go on while it waits: two pieces, or one
// with the engine's word that the next will be there in time.
const FILM_WAITS = 5.5;
const FILM_BEGINS = 2;
// While it plays, the player stops it when half of this is left. (Its own half a second is too much
// for that: now and then a piece comes that late.)
const FILM_PLAYS = 0.4;
// From the engine's word that it may begin until it moves, in seconds: this looks four times a
// second, the player library does too, and the web engine takes a third of one.
const FILM_LATE = 0.5;

const isFilm = () => !!FILM.session;

/** Whether a film needs the connection for itself: it begins, or has little in store. */
const filmFirst = () => isFilm() && FILM.first && !FILM.over;

const POINTED = { url: '', timer: 0 };

/**
 * What a film's card does when the pointer stays on it for a moment: a click is likely to follow, so the
 * engine looks the film up. Over a slow connection that takes a second or more, and the click would wait for it.
 */
function whenPointedAt({ url, streamType }) {
  if (serviceOf(url) !== 'home' || streamType === 'AUDIO_STREAM') return null;
  const leaves = () => { clearTimeout(POINTED.timer); POINTED.url = ''; };
  return {
    onpointermove: () => {
      if (POINTED.url === url) return;
      leaves();
      POINTED.url = url;
      POINTED.timer = setTimeout(() => { if (!filmFirst()) post('home/soon', { url }).catch(() => {}); }, 100);
    },
    onpointerleave: leaves,
  };
}

/** How much is loaded ahead of where a video is, in seconds. */
function loadedAhead(v) {
  const b = v.buffered;
  let end = v.currentTime;
  for (let i = 0; i < b.length; i++) if (b.start(i) <= end + 0.3 && b.end(i) > end) end = b.end(i);
  return end - v.currentTime;
}

/**
 * Where to begin loading for this moment of the film: at the start of a piece. From the middle of
 * one, less of it would be of use, and the film would begin later.
 */
function filmPlace(sec) {
  let n = Math.floor(sec / FILM.piece);
  if (sec / FILM.piece - n > 0.75 && n + 1 < FILM.pieces) n++;
  return n > 0 ? n * FILM.piece + 0.1 : 0;
}

/**
 * Gets a film ready to load: tells the engine, which chooses the quality to start in. Comes back
 * with the address of its list and the place to start at.
 */
async function filmBegin(source, session, startAt, since) {
  const url = source.url.replace('{session}', session);
  const seq = P.loadSeq;
  const a = await post('home/film', { url, lines: source.height || 0 });
  if (seq !== P.loadSeq) {                // something else plays by now
    post('home/film/end', { session }).catch(() => {});
    return [null, 0];
  }
  Object.assign(FILM, { session, qualities: a.qualities, piece: a.piece, pieces: a.pieces, on: a.start, jump: a.start,
    speed: a.speed, loading: -1, waitingSince: since || performance.now(), place: -1, enough: false, first: !tried.native,
    goal: FILM_WAITS, refused: 0, over: false });
  FILM.from = filmPlace(startAt);         // (with this film's pieces)
  if (a.enough) filmMayBegin(false);
  // (the system's own player chooses by itself: it is told where to begin)
  const own = tried.native ? `?start=${a.start}&lines=${source.height || 0}` : '';
  return [new URL(url + own, location.href).href, FILM.from];
}

/** The film is closed, or another one starts. */
function filmEnd() {
  if (!isFilm()) return;
  post('home/film/end', { session: FILM.session }).catch(() => {});
  FILM.session = '';
}

/**
 * Fetches a film's captions once it plays (the engine keeps them). The player library doesn't: while it
 * waits for captions, it loads no more than one piece ahead, and the server may have to read through the
 * whole file for them.
 */
async function filmCaptions(address) {
  const { session } = FILM;
  const pause = (ms) => new Promise((r) => { setTimeout(r, ms); });
  while (!P.viewed && FILM.session === session) await pause(250);
  for (let i = 0; i < 5 && FILM.session === session; i++) {
    const there = await fetch(address).then((a) => a.ok && a.text()).catch(() => '');
    if (there) return FILM.session === session;
    await pause(3000);
  }
  return false;
}

/** The player's settings for a film, over the usual ones; else what a film before it changed. */
function filmConfig(source) {
  if (!source || source.kind !== 'film') {
    return {
      abrFactory: makeUsualRules,
      manifest: { hls: { disableClosedCaptionsDetection: false } },
      streaming: { segmentPrefetchLimit: 1, maxDisabledTime: 30, inaccurateManifestTolerance: 2, ignoreTextStreamFailures: false },
    };
  }
  return {
    abrFactory: makeFilmRules,
    abr: { enabled: true, restrictions: { maxPixels: Infinity } },
    // (nothing that would leave qualities out)
    preferredVideo: [],
    preferredDecodingAttributes: [],
    // (the list says all there is to know: no need to look into the film's first piece)
    manifest: { hls: { disableClosedCaptionsDetection: true } },
    streaming: {
      preferNativeHls: tried.native,
      rebufferingGoal: FILM_WAITS,
      bufferingGoal: 120,
      segmentPrefetchLimit: 0,          // one piece after the other: the engine asks for the next in time
      maxDisabledTime: 0,               // a piece that fails is the connection's fault, not the quality's
      inaccurateManifestTolerance: 0,   // the times are exact: no need to load the piece before as well
      ignoreTextStreamFailures: true,   // a film goes on without its captions
      // (the server takes a moment to begin a conversion, and longer when it has a lot to do)
      retryParameters: { maxAttempts: 3, baseDelay: 500, backoffFactor: 1.6, timeout: 0, stallTimeout: 15000, connectionTimeout: 30000 },
    },
  };
}

/**
 * Which quality to load, for the player (its "ABR manager"). The engine decides: about the next
 * piece when one has come, and while one is coming whether to take a smaller one instead.
 */
class FilmRules {
  constructor() {
    this.variants = [];
    this.change = null;
    this.on = true;          // false: a size was picked in the player's own menu
    this.timer = 0;
    this.question = 0;       // counts them: only the answer to the last one is of use
    this.asking = false;
    this.then = null;        // what to change to when the piece that came is in the player
  }

  init(change) {
    this.change = change;
    this.on = true;
    FILM.rules = this;
    clearInterval(this.timer);
    this.timer = setInterval(() => this.watch(), 250);
  }

  stop() {
    clearInterval(this.timer);
    this.question++;
    this.change = null;
    this.then = null;
    this.variants = [];
  }

  release() { this.stop(); }

  setVariants(variants) {
    if (variants.length === this.variants.length && variants.every((v) => this.variants.includes(v))) return false;
    this.variants = variants.slice();
    return true;
  }

  // (The player leaves out what it can't play. On Linux that is also what is bigger than the
  // screen. So what it loads may be another quality than the engine chose.)
  chooseVariant() {
    const to = this.variant(FILM.on);
    if (to) FILM.on = qualityOf(to.bandwidth);
    return to;
  }

  variant(quality) {
    const bps = FILM.qualities[quality] ? FILM.qualities[quality].bps : 0;
    const by = (v) => Math.abs(v.bandwidth - bps);
    return this.variants.slice().sort((a, b) => by(a) - by(b))[0] || null;
  }

  /** The size of the biggest picture the player would play (720). */
  most() {
    const q = FILM.qualities[Math.min(...this.variants.map((v) => qualityOf(v.bandwidth)))];
    return q ? q.lines : 0;
  }

  async ask(what) {
    const v = P.video;
    const { session } = FILM;
    const question = ++this.question;
    // (until its first piece is there, a video knows nothing of the place it begins at)
    const at = v.readyState > 0 ? v.currentTime : FILM.from;
    // a size picked in the player's own menu stays until "Auto" is chosen there again
    if (!this.on) FILM.on = pickedInMenu();
    let a = null;
    try {
      a = await post('home/film/next', { session, on: FILM.on, most: this.most(), at, ahead: loadedAhead(v), fixed: !this.on,
        plays: !v.paused && !FILM.waitingSince, rate: P.player.getPlaybackRate() || 1,
        waited: FILM.waitingSince ? (performance.now() - FILM.waitingSince) / 1000 + FILM_LATE : 0, ...what });
    } catch {
      // the engine is starting again, or the window is closing: the next one tells
    }
    if (!a || a.over || question !== this.question || session !== FILM.session || !this.change) return null;
    FILM.speed = a.speed;
    FILM.jump = a.jump;
    FILM.first = a.first;
    if (FILM.waitingSince && a.enough) filmMayBegin(v.readyState > 1 && !v.seeking);
    return a;
  }

  /** Now and then: whether the piece that is coming is the right one, and there is enough to begin. */
  async watch() {
    const v = P.video;
    this.even = !this.even;
    if (!this.change || !isFilm() || FILM.over || !v) return;
    // (when what a jump needs is there at once, the player doesn't say that it waited)
    if (FILM.waitingSince && !P.player.isBuffering() && v.readyState > 2 && !v.seeking) filmGoesOn();
    if (this.asking || this.even && !FILM.waitingSince) return;
    if (!FILM.waitingSince && (v.paused || FILM.loading < 0)) return;      // nothing to decide
    this.asking = true;
    const a = await this.ask(FILM.loading < 0 ? {} : { loading: FILM.loading });
    this.asking = false;
    if (!a) return;
    if (this.on && a.to !== FILM.on) this.changeTo(a.to);
    if (a.idle > 6) filmStands();
  }

  /** A piece has come. The player gets it when this is over, and then asks for the next one. */
  async came(n) {
    FILM.refused = 0;
    const a = await Promise.race([this.ask({ came: n }), new Promise((r) => { setTimeout(r, 500); })]);
    this.then = a && this.on && a.to !== FILM.on ? a : null;
  }

  /** It is in the player, which asks for the next one right after this. */
  appended() {
    FILM.loading = -1;
    const { then } = this;
    this.then = null;
    if (then) this.changeTo(then.to, then.keep);
  }

  /** Before the player goes to a place that isn't loaded: it asks for that at once. */
  jumped() {
    FILM.loading = -1;
    this.then = null;
    if (this.on && FILM.jump !== FILM.on) this.changeTo(FILM.jump);
    this.ask({ jumped: true });
  }

  /** The player loads another quality from now on, and again what is loaded beyond `keep` seconds. */
  changeTo(quality, keep = Infinity) {
    const to = this.variant(quality);
    if (!to) return;
    const was = FILM.on, on = qualityOf(to.bandwidth);
    FILM.on = on;
    // (never while it is clearing what is loaded, that is in the first moments after a jump: it
    // would stand still for good. For the same reason, clearing waits for the player's next turn.)
    if (on >= was || keep > loadedAhead(P.video) - 1) this.change(to, false, 0);
    else setTimeout(() => { if (this.change && FILM.on === on) this.change(to, true, keep); }, 0);
  }

  // (the engine measures: what the player sees of the pieces includes the server's work)
  segmentDownloaded() {}

  getBandwidthEstimate() { return FILM.speed || 1e6; }

  enable() { this.on = true; }

  disable() { this.on = false; }

  trySuggestStreams() {}

  playbackRateChanged() {}

  setMediaElement() {}

  setCmsdManager() {}

  configure() {}
}

const makeFilmRules = () => new FilmRules();
const makeUsualRules = () => new shaka.abr.SimpleAbrManager();

/** Which of the film's qualities the player means, by its bits per second. */
function qualityOf(bandwidth) {
  const by = (i) => Math.abs(FILM.qualities[i].bps - bandwidth);
  return FILM.qualities.map((q, i) => i).sort((a, b) => by(a) - by(b))[0] ?? FILM.on;
}

function pickedInMenu() {
  const t = P.player.getVariantTracks().find((x) => x.active);
  return t ? qualityOf(t.bandwidth) : FILM.on;
}

/**
 * The engine says that the film may begin, or go on: it does, with what is loaded or as soon as
 * that comes. One that begins somewhere in the middle has to be at its place first ('seeked',
 * below, tells): told to run on its way there, WebKit stands still for a second one time in six.
 */
function filmMayBegin(isThere) {
  FILM.enough = true;
  if (isThere || !FILM.from) filmGoal(FILM_BEGINS);
}

/** It waits no longer. */
function filmGoesOn() {
  FILM.waitingSince = 0;
  FILM.enough = false;
  if (FILM.message) playerMsg(null);
  FILM.message = false;
  // (not at once: changed while it begins to move, WebKit stands still for a second now and then)
  setTimeout(() => { if (!FILM.waitingSince) filmGoal(FILM_PLAYS); }, 1500);
}

function filmGoal(goal) {
  if (FILM.goal === goal || !isFilm()) return;
  FILM.goal = goal;
  P.player.configure('streaming.rebufferingGoal', goal);
}

/** The number of the piece at this address, or -1. */
function filmPiece(type, address) {
  const m = isFilm() && type === shaka.net.NetworkingEngine.RequestType.SEGMENT && address.includes(FILM.session) && address.match(/\/(\d+)\.ts/);
  return m ? +m[1] : -1;
}

/**
 * The player wraps the pictures up for the web engine in the size that the list gives them, and
 * looks at the pictures for it only when the list gives none. The server's are now and then a
 * little smaller than the list says (852 across, not 854), depending on how it converts: what the
 * wrapping has too much of is a green line on the screen. So a film's pictures say it themselves.
 */
function pictureSizes() {
  const { TransmuxerEngine, TsTransmuxer } = shaka.transmuxer;
  class Wrapping extends TsTransmuxer {
    transmux(piece, stream, reference, duration, type) {
      const { width, height } = stream;
      if (isFilm() && type === 'video') stream.width = stream.height = 0;
      const wrapped = super.transmux(piece, stream, reference, duration, type);
      stream.width ||= width;            // (there was no picture in it)
      stream.height ||= height;
      return wrapped;
    }
  }
  TransmuxerEngine.registerTransmuxer('video/mp2t', () => new Wrapping('video/mp2t'), TransmuxerEngine.PluginPriority.APPLICATION);
}

/** Once, when the player is made. */
function wireFilm(player, v) {
  pictureSizes();
  const net = player.getNetworkingEngine();
  net.registerRequestFilter((type, request) => {
    const n = filmPiece(type, request.uris[0]);
    if (n >= 0) FILM.loading = n;
  });
  net.registerResponseFilter((type, response) => {
    const n = filmPiece(type, response.originalUri || response.uri);
    return n >= 0 && FILM.rules ? FILM.rules.came(n) : undefined;
  });
  // (captions come this way too)
  player.addEventListener('segmentappended', (e) => { if (isFilm() && FILM.rules && e.contentType !== 'text') FILM.rules.appended(); });
  player.addEventListener('buffering', (e) => {
    if (!isFilm()) return;
    if (e.buffering) {
      FILM.waitingSince ||= performance.now();
      if (FILM.goal === FILM_PLAYS) filmGoal(FILM_WAITS);
      return;
    }
    filmGoesOn();
  });
  // (this comes before the player's own: it was there first)
  v.addEventListener('seeking', () => {
    if (!isFilm()) return;
    FILM.place = v.currentTime;
    // (where it begins is no jump: that has been loading, and waited for, from the start)
    if (!P.viewed && Math.abs(v.currentTime - FILM.from) < 1 || loadedAhead(v) > FILM_PLAYS / 2) return;
    const place = filmPlace(v.currentTime);
    // (more than a tenth of a second before that is still in the piece before)
    if (v.currentTime - place > 0.2 || place - v.currentTime > 0.1) v.currentTime = place;
    FILM.waitingSince = performance.now();
    filmGoal(FILM_WAITS);
    if (FILM.rules) FILM.rules.jumped();
  });
  // Played again from the end, WebKit now and then takes the place it was told to go to for the
  // end of what is loaded, and stays there however much more is loaded.
  v.addEventListener('seeked', () => {
    const { place } = FILM;
    FILM.place = -1;
    if (isFilm() && FILM.waitingSince && FILM.enough) filmGoal(FILM_BEGINS);
    if (isFilm() && place >= 0 && v.currentTime - place > 1 && loadedAhead(v) < 0.2) v.currentTime = place;
  });
  v.addEventListener('resize', filmShown);
  setInterval(() => {
    watchOriginal(v);
    if (P.starting && P.viewed && !P.askedAt && isFilm()) playsOn();
  }, 500);
}

/**
 * A piece didn't load: whether to go on trying. The connection to the server comes and goes, and
 * there may be minutes of film loaded; the film goes on by itself when it is back. Only a server
 * that answers, and doesn't make the piece, is given up on, once there is nothing left to play.
 */
function filmTrouble(err) {
  const { SEGMENT } = shaka.net.NetworkingEngine.RequestType;
  if (!isFilm() || err.category !== shaka.util.Error.Category.NETWORK || filmPiece(SEGMENT, String(err.data[0])) < 0) return false;
  if (serverRefused(err) && ++FILM.refused > 3 && loadedAhead(P.video) < 1) {
    FILM.over = true;
    return false;
  }
  FILM.loading = -1;
  if (loadedAhead(P.video) < 1 && FILM.waitingSince && performance.now() - FILM.waitingSince > 8000) {
    playerMsg(h('div', { text: `Your home media server ${FILM.refused ? 'couldn’t convert this video' : 'isn’t answering'}. Trying again…` }));
    FILM.message = true;
  }
  err.handled = true;
  const { session } = FILM;
  setTimeout(() => { if (FILM.session === session) P.player.retryStreaming(0.1); }, 1000);
  return true;
}

/** Whether the server said no. (502 to 504: it isn't there. The engine got no answer, or it is only just starting.) */
const serverRefused = (err) => err.code === shaka.util.Error.Code.BAD_HTTP_STATUS && !(err.data[1] >= 502 && err.data[1] <= 504);

/** The film waits, and nothing has been asked for in a while: that shouldn't happen. */
function filmStands() {
  const now = performance.now();
  if (!FILM.waitingSince || now - FILM.waitingSince < 6000 || now - FILM.startedAgain < 20000) return;
  if (P.video.paused) return;             // (it would begin to play)
  FILM.startedAgain = now;
  console.warn('film: standing still, starting again');
  startPlayback(P.info, { startAt: placeNow(), sourceId: P.source.id });
}

// ---------------------------------------------------------------- which one plays

// What didn't play here of the video open now.
const tried = { url: '', native: false, kinds: new Set() };

/** Something of Home Media can't be played here: what to try instead, or null. */
function playsInstead(info, source, err) {
  const network = err.category === shaka.util.Error.Category.NETWORK;
  if (network && !serverRefused(err)) return null;       // nothing else would come either
  tried.kinds.add(source.kind);
  if (source.kind === 'film' && !tried.native && !network && P.video.canPlayType('application/vnd.apple.mpegurl')) {
    tried.native = true;                // the system's own HLS player, where there is one
    return source;
  }
  return info.player.sources.find((s) => !tried.kinds.has(s.kind)) || null;
}

/** Another video: everything is worth a try again. */
function newToTry(url) {
  if (tried.url === url) return;
  tried.url = url;
  tried.native = false;
  tried.kinds.clear();
}

const isAuto = () => !P.homeQuality || P.homeQuality === 'auto';

/** What plays now: "720p" (the picture on the screen, which was loaded a while ago), "original". */
function qualityNow() {
  if (!P.source || !P.info || P.info.service !== 'home' || P.audioOnly) return '';
  if (P.source.kind !== 'film') return P.source.kind === 'transcode' ? P.source.label : 'original';
  const w = P.video ? P.video.videoWidth : 0;
  const q = isFilm() && w ? FILM.qualities.slice().sort((a, b) => Math.abs(a.width - w) - Math.abs(b.width - w))[0] : null;
  return q ? q.label : '';
}

/** The Quality button says what plays. */
function filmShown() {
  const b = $('#quality-now');
  if (b) b.textContent = qualityLine();
}

function qualityLine() {
  const now = qualityNow();
  return now ? ` · ${now[0].toUpperCase()}${now.slice(1)}` : '';
}

/** The menu of the Quality button, for Home Media. */
function filmQualities(info, choose) {
  const playing = P.info === info;
  return info.player.sources.map((s) => {
    const on = playing && (isAuto() ? s.id === 'auto' || info.player.sources[0].id !== 'auto' && P.source === s : P.source === s);
    const now = on && s.id === 'auto' ? qualityNow() : '';
    return { icon: on ? 'check' : 'tune', label: s.label + (now ? ` (${now} now)` : ''), bps: s.bps, run: () => choose(s) };
  });
}

// The original plays (at home, or on a fast connection), and nobody asked for it: when it doesn't
// begin, or runs dry after all, the qualities that follow the connection take over.
let dry = 0;
function watchOriginal(v) {
  const s = P.source;
  const film = P.active && s && (s.kind === 'original' || s.kind === 'remux') && P.info.service === 'home' && !P.audioOnly
    && isAuto() && !tried.kinds.has('film') && P.info.player.sources.find((x) => x.id === 'auto');
  const plays = v.paused || v.ended || v.readyState > 2 && !P.player.isBuffering();
  if (!film || !P.loadingSince && plays) { dry = 0; return; }
  dry ||= P.loadingSince || performance.now();
  if (performance.now() - dry < (P.viewed ? 2500 : 3000)) return;
  dry = 0;
  startPlayback(P.info, { startAt: placeNow(), sourceId: film.id });
}
