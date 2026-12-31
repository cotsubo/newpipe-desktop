'use strict';
/*
 * NewPipe Desktop: the app window. It talks to the local engine (NewPipe Extractor) that
 * serves this page, under the same secret path, so every call here is relative ("api/...").
 */

// ==================================================================== helpers

const $ = (s, el = document) => el.querySelector(s);
const $$ = (s, el = document) => [...el.querySelectorAll(s)];

function h(tag, attrs, ...kids) {
  const el = document.createElement(tag);
  if (attrs) {
    // (before its address: a picture given that first loads at once, wherever it is on the page)
    if (tag === 'img' && attrs.loading) el.setAttribute('loading', attrs.loading);
    for (const [k, v] of Object.entries(attrs)) {
      if (v == null || v === false) continue;
      if (k === 'class') el.className = v;
      else if (k === 'text') el.textContent = v;
      else if (k.startsWith('on')) el.addEventListener(k.slice(2), v);
      else if (k === 'style' && typeof v === 'object') {
        for (const [p, x] of Object.entries(v)) { if (p.startsWith('--')) el.style.setProperty(p, x); else el.style[p] = x; }
      }
      else if (k === 'value') el.value = v;
      else if (k === 'checked') el.checked = !!v;
      else if (k === 'src' && tag === 'img') el.setAttribute('src', img(v));
      else el.setAttribute(k, v === true ? '' : v);
    }
  }
  for (const kid of kids.flat(Infinity)) {
    if (kid == null || kid === false || kid === '') continue;
    el.append(kid instanceof Node ? kid : document.createTextNode(String(kid)));
  }
  return el;
}

// Home Media's pictures are on the family's server, under whichever address it had when they were
// listed (on the phone: Tailscale). This engine fetches them from wherever the server is now, after
// a song that is starting (PlayFirst.java). They wait on connections of their own, under this
// computer's other name: a page has six to each name, and the song needs one.
const PICTURES = (() => {
  const u = new URL('.', location.href);
  u.hostname = u.hostname === 'localhost' ? '127.0.0.1' : 'localhost';
  return u.origin + u.pathname;
})();
function img(u) {
  const m = typeof u === 'string' && /^https?:\/\/[^/]+(\/Items\/[0-9a-fA-F]{32}\/Images\/.*)$/.exec(u);
  return m ? PICTURES + 'hm' + m[1] : u;
}

// What this Mac's web engine plays besides H.264 and AAC, so the engine offers Home Media's films
// as they are whenever it can (else it repackages or converts them).
const CAPS = (() => {
  const v = document.createElement('video');
  const can = (t) => { try { return v.canPlayType(t) !== ''; } catch { return false; } };
  return [
    (can('video/mp4; codecs="hvc1.1.6.L120.90"') || can('video/mp4; codecs="hev1.1.6.L120.90"')) && 'hevc',
    can('video/mp4; codecs="av01.0.08M.08"') && 'av1',
    can('audio/mp4; codecs="ac-3"') && 'ac3',
    can('audio/mp4; codecs="ec-3"') && 'eac3',
    (can('audio/flac') || can('audio/x-flac')) && 'flac',
    (can('audio/ogg; codecs="opus"') || can('audio/webm; codecs="opus"')) && 'opus',
    can('video/webm; codecs="vp9, opus"') && 'webm',
  ].filter(Boolean).join(',');
})();

// start: 'now' for something to be played at once (it goes before all else until it plays), 'next'
// for a song looked up early. Either may come without its related videos: see completeInfo.
const streamInfo = (url, fresh, start) => api('stream', { url, caps: CAPS, fresh: fresh ? 1 : null, start }).then((info) => {
  if (info.news) toast(info.news, 10000, { label: 'Settings', run: () => go('#/settings') });   // (once: Route.java)
  return info;
});

// Material Design icons (Apache License 2.0)
const ICONS = {
  feed: 'M6.18 15.64a2.18 2.18 0 0 1 2.18 2.18C8.36 19 7.38 20 6.18 20 5 20 4 19 4 17.82a2.18 2.18 0 0 1 2.18-2.18M4 4.44A15.56 15.56 0 0 1 19.56 20h-2.83A12.73 12.73 0 0 0 4 7.27V4.44m0 5.66a9.9 9.9 0 0 1 9.9 9.9h-2.83A7.07 7.07 0 0 0 4 12.93V10.1z',
  trending: 'M13.5.67s.74 2.65.74 4.8c0 2.06-1.35 3.73-3.41 3.73-2.07 0-3.63-1.67-3.63-3.73l.03-.36C5.21 7.51 4 10.62 4 14c0 4.42 3.58 8 8 8s8-3.58 8-8C20 8.61 17.41 3.8 13.5.67zM11.71 19c-1.78 0-3.22-1.4-3.22-3.14 0-1.62 1.05-2.76 2.81-3.12 1.77-.36 3.6-1.21 4.62-2.58.39 1.29.59 2.65.59 4.04 0 2.65-2.15 4.8-4.8 4.8z',
  subs: 'M20 8H4V6h16v2zm-2-6H6v2h12V2zm4 10v8c0 1.1-.9 2-2 2H4c-1.1 0-2-.9-2-2v-8c0-1.1.9-2 2-2h16c1.1 0 2 .9 2 2zm-6 4l-6-3.27v6.53L16 16z',
  playlist: 'M4 10h12v2H4zm0-4h12v2H4zm0 8h8v2H4zm10 0v6l5-3z',
  history: 'M13 3c-4.97 0-9 4.03-9 9H1l3.89 3.89.07.14L9 12H6c0-3.87 3.13-7 7-7s7 3.13 7 7-3.13 7-7 7c-1.93 0-3.68-.79-4.94-2.06l-1.42 1.42C8.27 19.99 10.51 21 13 21c4.97 0 9-4.03 9-9s-4.03-9-9-9zm-1 5v5l4.28 2.54.72-1.21-3.5-2.08V8H12z',
  settings: 'M19.14 12.94c.04-.3.06-.61.06-.94 0-.32-.02-.64-.07-.94l2.03-1.58c.18-.14.23-.41.12-.61l-1.92-3.32c-.12-.22-.37-.29-.59-.22l-2.39.96c-.5-.38-1.03-.7-1.62-.94l-.36-2.54c-.04-.24-.24-.41-.48-.41h-3.84c-.24 0-.43.17-.47.41l-.36 2.54c-.59.24-1.13.57-1.62.94l-2.39-.96c-.22-.08-.47 0-.59.22L2.74 8.87c-.12.21-.08.47.12.61l2.03 1.58c-.05.3-.09.63-.09.94s.02.64.07.94l-2.03 1.58c-.18.14-.23.41-.12.61l1.92 3.32c.12.22.37.29.59.22l2.39-.96c.5.38 1.03.7 1.62.94l.36 2.54c.05.24.24.41.48.41h3.84c.24 0 .44-.17.47-.41l.36-2.54c.59-.24 1.13-.56 1.62-.94l2.39.96c.22.08.47 0 .59-.22l1.92-3.32c.12-.22.07-.47-.12-.61l-2.01-1.58zM12 15.6c-1.98 0-3.6-1.62-3.6-3.6s1.62-3.6 3.6-3.6 3.6 1.62 3.6 3.6-1.62 3.6-3.6 3.6z',
  search: 'M15.5 14h-.79l-.28-.27C15.41 12.59 16 11.11 16 9.5 16 5.91 13.09 3 9.5 3S3 5.91 3 9.5 5.91 16 9.5 16c1.61 0 3.09-.59 4.23-1.57l.27.28v.79l5 4.99L20.49 19l-4.99-5zm-6 0C7.01 14 5 11.99 5 9.5S7.01 5 9.5 5 14 7.01 14 9.5 11.99 14 9.5 14z',
  back: 'M20 11H7.83l5.59-5.59L12 4l-8 8 8 8 1.41-1.41L7.83 13H20v-2z',
  fwd: 'M12 4l-1.41 1.41L16.17 11H4v2h12.17l-5.58 5.59L12 20l8-8z',
  refresh: 'M17.65 6.35C16.2 4.9 14.21 4 12 4c-4.42 0-7.99 3.58-7.99 8s3.57 8 7.99 8c3.73 0 6.84-2.55 7.73-6h-2.08c-.82 2.33-3.04 4-5.65 4-3.31 0-6-2.69-6-6s2.69-6 6-6c1.66 0 3.14.69 4.22 1.78L13 11h7V4l-2.35 2.35z',
  more: 'M12 8c1.1 0 2-.9 2-2s-.9-2-2-2-2 .9-2 2 .9 2 2 2zm0 2c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2zm0 6c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2z',
  close: 'M19 6.41L17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z',
  expand: 'M21 11V3h-8l3.29 3.29-10 10L3 13v8h8l-3.29-3.29 10-10z',
  play: 'M8 5v14l11-7z',
  next: 'M6 18l8.5-6L6 6v12zM16 6v12h2V6h-2z',
  headphones: 'M12 1c-4.97 0-9 4.03-9 9v7c0 1.66 1.34 3 3 3h3v-8H5v-2c0-3.87 3.13-7 7-7s7 3.13 7 7v2h-4v8h3c1.66 0 3-1.34 3-3v-7c0-4.97-4.03-9-9-9z',
  playlistAdd: 'M14 10H2v2h12v-2zm0-4H2v2h12V6zm4 8v-4h-2v4h-4v2h4v4h2v-4h4v-2h-4zM2 16h8v-2H2v2z',
  link: 'M3.9 12c0-1.71 1.39-3.1 3.1-3.1h4V7H7c-2.76 0-5 2.24-5 5s2.24 5 5 5h4v-1.9H7c-1.71 0-3.1-1.39-3.1-3.1zM8 13h8v-2H8v2zm9-6h-4v1.9h4c1.71 0 3.1 1.39 3.1 3.1s-1.39 3.1-3.1 3.1h-4V17h4c2.76 0 5-2.24 5-5s-2.24-5-5-5z',
  openNew: 'M19 19H5V5h7V3H5c-1.11 0-2 .9-2 2v14c0 1.1.89 2 2 2h14c1.1 0 2-.9 2-2v-7h-2v7zM14 3v2h3.59l-9.83 9.83 1.41 1.41L19 6.41V10h2V3h-7z',
  like: 'M1 21h4V9H1v12zm22-11c0-1.1-.9-2-2-2h-6.31l.95-4.57.03-.32c0-.41-.17-.79-.44-1.06L14.17 1 7.59 7.59C7.22 7.95 7 8.45 7 9v10c0 1.1.9 2 2 2h9c.83 0 1.54-.5 1.79-1.22l3.02-7.05c.09-.23.14-.47.14-.73v-2z',
  delete: 'M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM19 4h-3.5l-1-1h-5l-1 1H5v2h14V4z',
  shuffle: 'M10.59 9.17L5.41 4 4 5.41l5.17 5.17 1.42-1.41zM14.5 4l2.04 2.04L4 18.59 5.41 20 17.96 7.46 20 9.5V4h-5.5zm.33 9.41l-1.41 1.41 3.13 3.13L14.5 20H20v-5.5l-2.04 2.04-3.13-3.13z',
  bookmark: 'M17 3H7c-1.1 0-1.99.9-1.99 2L5 21l7-3 7 3V5c0-1.1-.9-2-2-2z',
  bookmarkOff: 'M17 3H7c-1.1 0-1.99.9-1.99 2L5 21l7-3 7 3V5c0-1.1-.9-2-2-2zm0 15l-5-2.18L7 18V5h10v13z',
  drag: 'M20 9H4v2h16V9zM4 15h16v-2H4v2z',
  edit: 'M3 17.25V21h3.75L17.81 9.94l-3.75-3.75L3 17.25zM20.71 7.04c.39-.39.39-1.02 0-1.41l-2.34-2.34c-.39-.39-1.02-.39-1.41 0l-1.83 1.83 3.75 3.75 1.83-1.83z',
  add: 'M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z',
  queue: 'M4 6H2v14c0 1.1.9 2 2 2h14v-2H4V6zm16-4H8c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zm-1 9h-4v4h-2v-4H9V9h4V5h2v4h4v2z',
  person: 'M12 12c2.21 0 4-1.79 4-4s-1.79-4-4-4-4 1.79-4 4 1.79 4 4 4zm0 2c-2.67 0-8 1.34-8 4v2h16v-2c0-2.66-5.33-4-8-4z',
  group: 'M10 4H4c-1.1 0-1.99.9-1.99 2L2 18c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V8c0-1.1-.9-2-2-2h-8l-2-2z',
  upload: 'M9 16h6v-6h4l-7-7-7 7h4zm-4 2h14v2H5z',
  download: 'M19 9h-4V3H9v6H5l7 7 7-7zM5 18v2h14v-2H5z',
  verified: 'M12 2C6.5 2 2 6.5 2 12s4.5 10 10 10 10-4.5 10-10S17.5 2 12 2zm-2 15l-5-5 1.41-1.41L10 14.17l7.59-7.59L19 8l-9 9z',
  pin: 'M16 9V4h1c.55 0 1-.45 1-1s-.45-1-1-1H7c-.55 0-1 .45-1 1s.45 1 1 1h1v5c0 1.66-1.34 3-3 3v2h5.97v7l1 1 1-1v-7H19v-2c-1.66 0-3-1.34-3-3z',
  heart: 'M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z',
  check: 'M9 16.17L4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z',
  mini: 'M19 11h-8v6h8v-6zm4 8V4.98C23 3.88 22.1 3 21 3H3c-1.1 0-2 .88-2 1.98V19c0 1.1.9 2 2 2h18c1.1 0 2-.9 2-2zm-2 .02H3V4.97h18v14.05z',
  up: 'M7.41 15.41L12 10.83l4.59 4.58L18 14l-6-6-6 6z',
  down: 'M7.41 8.59L12 13.17l4.59-4.58L18 10l-6 6-6-6 1.41-1.41z',
  movie: 'M18 4l2 4h-3l-2-4h-2l2 4h-3l-2-4H8l2 4H7L5 4H4c-1.1 0-1.99.9-1.99 2L2 18c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V4h-4z',
  archive: 'M4 10v7h3v-7H4zm6 0v7h3v-7h-3zM2 22h19v-3H2v3zm14-12v7h3v-7h-3zm-4.5-9L2 6v2h19V6l-9.5-5z',
  saveHome: 'M19.35 10.04C18.67 6.59 15.64 4 12 4 9.11 4 6.6 5.64 5.35 8.04 2.34 8.36 0 10.91 0 14c0 3.31 2.69 6 6 6h13c2.76 0 5-2.24 5-5 0-2.64-2.05-4.78-4.65-4.96zM17 13l-5 5-5-5h3V9h4v4h3z',
  tune: 'M3 17v2h6v-2H3zM3 5v2h10V5H3zm10 16v-2h8v-2h-8v-2h-2v6h2zM7 9v2H3v2h4v2h2V9H7zm14 4v-2H11v2h10zm-6-4h2V7h4V5h-4V3h-2v6z',
  stop: 'M6 6h12v12H6z',
  magnet: 'M3 7v6a9 9 0 0 0 18 0V7h-5v6a4 4 0 0 1-8 0V7H3zm13-4v3h5V3h-5zM3 3v3h5V3H3z',
  music: 'M12 3v10.55c-.59-.34-1.27-.55-2-.55-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4V7h4V3h-6z',
  pause: 'M6 19h4V5H6v14zm8-14v14h4V5h-4z',
  previous: 'M6 6h2v12H6zm3.5 6l8.5 6V6z',
  repeat: 'M7 7h10v3l4-4-4-4v3H5v6h2V7zm10 10H7v-3l-4 4 4 4v-3h12v-6h-2v4z',
  repeatOne: 'M7 7h10v3l4-4-4-4v3H5v6h2V7zm10 10H7v-3l-4 4 4 4v-3h12v-6h-2v4zm-4-2V9h-1l-2 1v1h1.5v4H13z',
  radio: 'M3.24 6.15C2.51 6.43 2 7.17 2 8v12c0 1.1.89 2 2 2h16c1.11 0 2-.9 2-2V8c0-1.11-.89-2-2-2H8.3l8.26-3.34L15.88 1 3.24 6.15zM7 20c-1.66 0-3-1.34-3-3s1.34-3 3-3 3 1.34 3 3-1.34 3-3 3zm13-8h-2v-2h-2v2H4V8h16v4z',
  volume: 'M3 9v6h4l5 5V4L7 9H3zm13.5 3c0-1.77-1.02-3.29-2.5-4.03v8.05c1.48-.73 2.5-2.25 2.5-4.02zM14 3.23v2.06c2.89.86 5 3.54 5 6.71s-2.11 5.85-5 6.71v2.06c4.01-.91 7-4.49 7-8.77s-2.99-7.86-7-8.77z',
  volumeOff: 'M16.5 12c0-1.77-1.02-3.29-2.5-4.03v2.21l2.45 2.45c.03-.2.05-.41.05-.63zm2.5 0c0 .94-.2 1.82-.54 2.64l1.51 1.51C20.63 14.91 21 13.5 21 12c0-4.28-2.99-7.86-7-8.77v2.06c2.89.86 5 3.54 5 6.71zM4.27 3L3 4.27 7.73 9H3v6h4l5 5v-6.73l4.25 4.25c-.67.52-1.42.93-2.25 1.18v2.06c1.38-.31 2.63-.95 3.69-1.81L19.73 21 21 19.73l-9-9L4.27 3zM12 4L9.91 6.09 12 8.18V4z',
  left: 'M15.41 7.41L14 6l-6 6 6 6 1.41-1.41L10.83 12z',
  right: 'M10 6L8.59 7.41 13.17 12l-4.58 4.59L10 18l6-6z',
  album: 'M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm0 14.5c-2.49 0-4.5-2.01-4.5-4.5S9.51 7.5 12 7.5s4.5 2.01 4.5 4.5-2.01 4.5-4.5 4.5zm0-5.5c-.55 0-1 .45-1 1s.45 1 1 1 1-.45 1-1-.45-1-1-1z',
  video: 'M20 4H4c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V6c0-1.1-.9-2-2-2zM9.5 16.5v-9l7 4.5-7 4.5z',
  folder: 'M10 4H4c-1.1 0-1.99.9-1.99 2L2 18c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V8c0-1.1-.9-2-2-2h-8l-2-2z',
};

function icon(name, cls = 'i') {
  const NS = 'http://www.w3.org/2000/svg';
  const s = document.createElementNS(NS, 'svg');
  s.setAttribute('viewBox', '0 0 24 24');
  s.setAttribute('class', cls);
  s.setAttribute('aria-hidden', 'true');
  const p = document.createElementNS(NS, 'path');
  p.setAttribute('d', ICONS[name] || '');
  s.append(p);
  return s;
}

function iconBtn(name, title, onclick, extra = {}) {
  return h('button', { class: 'icon-btn', title, type: 'button', onclick, ...extra }, icon(name));
}

function spinner() { return h('div', { class: 'loading' }, h('div', { class: 'spinner' })); }

const enc = encodeURIComponent;
const watchHref = (url, t) => `#/watch?url=${enc(url)}` + (t ? `&t=${t}` : '');
const channelHref = (url) => `#/channel?url=${enc(url)}`;
const playlistHref = (url) => `#/playlist?url=${enc(url)}`;
const searchHref = (q, f, s) => `#/search?q=${enc(q)}` + (f && f !== 'all' ? `&f=${enc(f)}` : '') + (s && s !== 'youtube' ? `&s=${s}` : '');
// Home Media (the family's Jellyfin server) and the Internet Archive, as on NewPipe Sync
const SERVICE_NAMES = { youtube: 'YouTube', home: 'Home Media', archive: 'Internet Archive' };
const serviceOf = (url) => (/\/web\/#\/(details|list|home|search)\?/.test(url || '') ? 'home'
  : /^https?:\/\/(www\.)?archive\.org\//i.test(url || '') ? 'archive' : 'youtube');
const go = (hash) => { if (location.hash === hash) render(); else location.hash = hash; };

// ==================================================================== api

class ApiError extends Error {
  constructor(message, status, kind, route) { super(message); this.status = status; this.kind = kind; this.route = route; }
}

async function api(path, params, body) {
  let url = 'api/' + path;
  if (params) {
    const q = new URLSearchParams();
    for (const [k, v] of Object.entries(params)) if (v != null && v !== '') q.set(k, v);
    const s = q.toString();
    if (s) url += '?' + s;
  }
  const opts = body === undefined ? {} : {
    method: 'POST',
    headers: { 'Content-Type': body instanceof Blob ? 'application/octet-stream' : 'application/json' },
    body: body instanceof Blob ? body : JSON.stringify(body),
  };
  let r;
  try {
    r = await fetch(url, opts);
  } catch (e) {
    throw new ApiError('The app engine is not answering. Close and reopen NewPipe.', 0, 'Offline');
  }
  const text = await r.text();
  let data = null;
  try { data = text ? JSON.parse(text) : null; } catch { /* not JSON */ }
  if (!r.ok) {
    if (r.status >= 500 && !path.startsWith('home')) suspectOutage();
    throw new ApiError((data && data.error) || `Request failed (${r.status})`, r.status, data && data.kind, data && data.route);
  }
  return data;
}
const post = (path, body = {}) => api(path, null, body);

// ==================================================================== when the internet is out

// Home Media only needs the home network, so when the internet goes out the window goes there by
// itself, and searches there. Looked at when the app opens or comes back to the front, when
// something from the internet fails, and every 15 seconds while it is out.
const NET = {
  out: false,       // the internet can't be reached
  home: false,      // … but the home media server can
  due: false,       // still to go to Home Media (not in the middle of typing, or of a video)
  from: null,       // the page left for it
  checkedAt: 0, running: null, timer: null,
};

function checkInternet() {
  if (!NET.running) {
    NET.running = api('online').then(netState, () => {}).finally(() => { NET.running = null; });
  }
  return NET.running;
}

function suspectOutage() {
  if (NET.out) { NET.due = NET.home; leaveInternetPage(); } else checkInternet();
}

function netState(st) {
  NET.checkedAt = Date.now();
  const wasOut = NET.out, hadHome = NET.home;
  NET.out = !st.internet;
  NET.home = NET.out && st.home;
  clearTimeout(NET.timer);
  if (NET.out) NET.timer = setTimeout(checkInternet, 15000);
  if (NET.home && !hadHome) NET.due = true;
  if (!NET.out) {
    NET.due = false;
    const from = NET.from;
    NET.from = null;
    if (wasOut) {
      toast('The internet is back.', 8000, from && needsHomeOnly(location.hash)
        ? { label: 'Go back to where you were', run: () => go(from) } : null);
    }
  }
  drawNetBar();
  searchPlaceholder();
  leaveInternetPage();
  if (HM.signedIn && !LAN.asked) askLocalNetwork();
}

const needsHomeOnly = (hash) => /^#\/(home|saves)/.test(hash) || /^#\/(watch|playlist)/.test(hash) && serviceOf(pageUrl(hash)) === 'home'
  || /^#\/search/.test(hash) && new URLSearchParams(hash.split('?')[1] || '').get('s') === 'home';
const pageUrl = (hash) => new URLSearchParams(hash.split('?')[1] || '').get('url') || '';

// Pages with nothing to show without the internet. (Your playlists, history, subscriptions,
// downloads and settings are on this Mac.)
const needsInternet = (hash) => !needsHomeOnly(hash)
  && (hash === '' || hash === '#/' || /^#\/(feed|trending|archive|torrents|search|watch|channel|playlist)(?=[/?]|$)/.test(hash));

// Go from a page that needs the internet to Home Media: the same words when it was a search.
// It takes the page's place in the history, so Back doesn't lead to the page that failed.
function leaveInternetPage() {
  if (!NET.due || !NET.home) return;
  const hash = location.hash;
  if (!needsInternet(hash)) { NET.due = false; return; }
  const typing = document.activeElement && /^(INPUT|TEXTAREA)$/.test(document.activeElement.tagName);
  const playing = P.active && P.video && !P.video.paused && P.video.readyState > 2;
  if (modalCount || typing || playing) return;      // tried again at the next look
  NET.due = false;
  NET.from = hash || '#/feed';
  const q = hash.startsWith('#/search') ? new URLSearchParams(hash.split('?')[1] || '').get('q') : null;
  replacingEntry = true;
  location.replace(q ? searchHref(q, null, 'home') : '#/home');
  toast('The internet is out. This is Home Media, over your home network.', 6000);
}

function drawNetBar() {
  const bar = $('#net-bar');
  const refused = LAN.refused && HM.signedIn && !NET.home;
  bar.hidden = !NET.out && !(refused && !LAN.hidden());
  if (bar.hidden) return;
  if (refused) {
    bar.replaceChildren(h('span', { text: NET.out
      ? 'The internet is out, and macOS is keeping NewPipe off your home network. Turn NewPipe on under Local Network and Home Media plays again.'
      : 'macOS is keeping NewPipe off your home network, so Home Media can’t play when the internet is out. Turn NewPipe on under Local Network.' }),
    h('button', { class: 'link', type: 'button', onclick: openLocalNetwork }, 'Open System Settings'),
    ...(NET.out ? [] : [h('button', { class: 'link quiet', type: 'button', title: 'Settings → Home Media keeps saying it', onclick: () => { LAN.hide(true); drawNetBar(); } }, 'Hide')]));
    return;
  }
  const [text, href, label] = NET.home
    ? ['The internet is out. Home Media still plays, over your home network.', '#/home', 'Home Media']
    : HM.signedIn ? ['The internet is out, and your home media server can’t be found on this network.', null, null]
      : ['The internet is out. Sign in to Home Media to play from your own server over the home network.', '#/home', 'Sign in'];
  bar.replaceChildren(h('span', { text }), ...(href ? [h('a', { href, text: label })] : []));
}

// macOS asks once whether NewPipe may use the home network. After a no, the server at home can't be
// reached even though this Mac is on its Wi-Fi: Home Media then plays only by a way through the
// internet (or not at all), which nobody notices until the internet is out. Only the Mac window can
// ask macOS (LocalNetwork.swift); it says so again when that changes.
const LAN = {
  refused: false, asked: false,
  hidden: () => localStorage.getItem('npdLocalNetworkHidden') === '1',
  hide: (on) => (on ? localStorage.setItem('npdLocalNetworkHidden', '1') : localStorage.removeItem('npdLocalNetworkHidden')),
};

/** Asks macOS (the first time ever, macOS asks you). Only when something here uses the home network. */
async function askLocalNetwork() {
  if (S.platform !== 'mac' || !macShell) return;
  LAN.asked = true;
  try { await localNetworkState(await mac('localNetwork')); } catch { /* an older Mac app */ }
}

async function localNetworkState(st) {
  const refused = !!(st && st.blocked);
  const before = LAN.refused;
  LAN.refused = refused;
  if (!refused) LAN.hide(false);              // a later no is worth saying again
  drawNetBar();
  if (refused !== before) {
    for (const box of document.querySelectorAll('.lan-row')) box.draw();
    try { await post('home/refused', { refused }); } catch { /* the engine is gone: the page says so elsewhere */ }
  }
  if (before && !refused) {
    toast('NewPipe can use your home network now.', 5000);
    if (NET.out) checkInternet();
  }
}
window.npdMacLocalNetwork = (st) => { if (LAN.asked) localNetworkState(st); };

const openLocalNetwork = () => mac('openLocalNetwork').catch((e) => toast(e.message || String(e)));

/** A row for Settings that is there only while macOS refuses, and goes when it doesn't. */
function localNetworkRow(row, text) {
  const box = h('div', { class: 'lan-row' });
  box.draw = () => box.replaceChildren(...(LAN.refused ? [row('macOS is keeping NewPipe off your home network',
    text + ' Turn NewPipe on in System Settings, under Privacy & Security → Local Network.',
    h('button', { class: 'btn red', onclick: openLocalNetwork }, 'Open System Settings'))] : []));
  box.draw();
  if (!LAN.asked) askLocalNetwork();
  return box;
}

// ==================================================================== formatting

const compact = new Intl.NumberFormat(undefined, { notation: 'compact', maximumFractionDigits: 1 });
const full = new Intl.NumberFormat();
const rtf = new Intl.RelativeTimeFormat(undefined, { numeric: 'auto' });

function fmtCount(n, one, many) {
  if (n == null || n < 0) return '';
  return compact.format(n) + ' ' + (n === 1 ? one : many);
}
const fmtViews = (n) => fmtCount(n, 'view', 'views');
const fmtSubs = (n) => fmtCount(n, 'subscriber', 'subscribers');

function fmtDuration(sec) {
  if (sec == null || sec < 0) return '';
  sec = Math.floor(sec);
  const hh = Math.floor(sec / 3600), mm = Math.floor(sec / 60) % 60, ss = sec % 60;
  return (hh ? hh + ':' + String(mm).padStart(2, '0') : mm) + ':' + String(ss).padStart(2, '0');
}

function fmtAgo(ms, textual) {
  if (ms) {
    const diff = (ms - Date.now()) / 1000, abs = Math.abs(diff);
    const units = [['year', 31536000], ['month', 2592000], ['week', 604800], ['day', 86400], ['hour', 3600], ['minute', 60]];
    for (const [u, s] of units) if (abs >= s) return rtf.format(Math.round(diff / s), u);
    return diff > 0 ? 'in a moment' : 'just now';
  }
  if (textual && /^\d{4}-\d\d-\d\dT/.test(textual)) return fmtAgo(Date.parse(textual));
  return textual || '';
}

function fmtDay(ms) {
  const d = new Date(ms), today = new Date();
  const start = (x) => new Date(x.getFullYear(), x.getMonth(), x.getDate()).getTime();
  const days = Math.round((start(today) - start(d)) / 86400000);
  if (days === 0) return 'Today';
  if (days === 1) return 'Yesterday';
  if (days < 7) return d.toLocaleDateString(undefined, { weekday: 'long' });
  return d.toLocaleDateString(undefined, { year: 'numeric', month: 'long', day: 'numeric' });
}

function parseTime(t) {
  if (t == null || t === '') return 0;
  if (/^\d+(\.\d+)?s?$/.test(t)) return parseFloat(t);
  let total = 0;
  const re = /(\d+)([hms])/g;
  let m;
  while ((m = re.exec(t))) total += +m[1] * (m[2] === 'h' ? 3600 : m[2] === 'm' ? 60 : 1);
  return total;
}

const isLive = (it) => it.streamType === 'LIVE_STREAM' || it.streamType === 'AUDIO_LIVE_STREAM';
// A scheduled premiere or live stream: YouTube lists it with its start time, before it can be played.
const isUpcoming = (it) => it.uploadDate > Date.now() + 60000;
function isFinished(it) {
  const d = (it.duration || 0) * 1000, p = it.progressMs || 0;
  return d > 0 && p >= d - 60000 && p >= d * 3 / 4;
}

// ==================================================================== UI primitives

function toast(msg, ms = 3500, action) {
  const t = h('div', { class: 'toast' }, msg,
    action ? h('button', { class: 'toast-act', type: 'button', onclick: () => { t.remove(); action.run(); } }, action.label) : null);
  $('#toast-root').append(t);
  setTimeout(() => t.remove(), ms);
}

let modalCount = 0;
function modal({ title, body, buttons = [], wide = false, onclose }) {
  const back = h('div', { class: 'modal-back' });
  const box = h('div', { class: 'modal' + (wide ? ' wide' : ''), role: 'dialog' });
  let closed = false;
  const close = () => {
    if (closed) return;
    closed = true;
    back.remove();
    modalCount--;
    document.removeEventListener('keydown', onKey, true);
    onclose && onclose();
  };
  // Escape closes only the top dialog (a prompt opened from another dialog leaves that one open)
  const onKey = (e) => {
    if (e.key !== 'Escape' || $('#modal-root').lastElementChild !== back) return;
    e.stopImmediatePropagation();
    close();
  };
  const foot = h('div', { class: 'mfoot' }, buttons.map((b) =>
    h('button', { class: 'btn ' + (b.cls || ''), type: 'button', onclick: () => b.onclick ? b.onclick(close) : close() }, b.label)));
  box.append(h('h2', { text: title }), h('div', { class: 'mbody' }, body), foot);
  back.append(box);
  back.addEventListener('mousedown', (e) => { if (e.target === back) close(); });
  document.addEventListener('keydown', onKey, true);
  $('#modal-root').append(back);
  modalCount++;
  const first = box.querySelector('input, select, textarea');
  if (first) setTimeout(() => first.focus(), 30);
  return { close, box };
}

function confirmBox(title, text, okLabel = 'OK', danger = false) {
  return new Promise((resolve) => {
    let done = false;
    modal({
      title, body: h('div', { text }),
      onclose: () => { if (!done) resolve(false); },
      buttons: [
        { label: 'Cancel', cls: 'ghost' },
        { label: okLabel, cls: danger ? 'red' : 'primary', onclick: (close) => { done = true; resolve(true); close(); } },
      ],
    });
  });
}

function promptBox(title, value = '', okLabel = 'Save') {
  return new Promise((resolve) => {
    let done = false;
    const input = h('input', { type: 'text', value });
    const finish = (close) => { const v = input.value.trim(); if (!v) return; done = true; resolve(v); close(); };
    const m = modal({
      title, body: input,
      onclose: () => { if (!done) resolve(null); },
      buttons: [{ label: 'Cancel', cls: 'ghost' }, { label: okLabel, cls: 'primary', onclick: finish }],
    });
    input.addEventListener('keydown', (e) => { if (e.key === 'Enter') finish(m.close); });
  });
}

let openMenuEl = null;
function closeMenu() { if (openMenuEl) { openMenuEl.remove(); openMenuEl = null; } }
function openMenu(anchor, entries) {
  closeMenu();
  const menu = h('div', { class: 'menu', role: 'menu' });
  for (const e of entries) {
    if (!e) continue;
    if (e === 'sep') { menu.append(h('div', { class: 'sep' })); continue; }
    menu.append(h('button', { type: 'button', onclick: () => { closeMenu(); e.run(); } }, icon(e.icon, 'i sm'), e.label));
  }
  $('#menu-root').append(menu);
  const r = anchor.getBoundingClientRect();
  const mw = menu.offsetWidth, mh = menu.offsetHeight;
  let x = r.right - mw, y = r.bottom + 4;
  if (x < 8) x = 8;
  if (y + mh > innerHeight - 8) y = Math.max(8, r.top - mh - 4);
  menu.style.left = x + 'px';
  menu.style.top = y + 'px';
  openMenuEl = menu;
}
document.addEventListener('mousedown', (e) => { if (openMenuEl && !openMenuEl.contains(e.target)) closeMenu(); }, true);
window.addEventListener('blur', closeMenu);

async function copyText(text) {
  try {
    await navigator.clipboard.writeText(text);
  } catch {
    const ta = h('textarea', { style: { position: 'fixed', opacity: 0 } }, text);
    document.body.append(ta);
    ta.select();
    document.execCommand('copy');
    ta.remove();
  }
  toast('Link copied');
}

function openExternal(url) {
  post('open', { url }).catch((e) => toast(e.message));
}

// YouTube refuses the connection, not the video (the engine's Route.java). With a VPN on, it is
// the VPN's address that it refuses, and its requests can go around the VPN.
const canGoAround = (route) => !!route && route.vpn && route.aroundVpn !== 'on';

async function goAround(then) {
  try { await post('route', { aroundVpn: 'on' }); } catch (e) { toast(e.message); return; }
  toast('Whenever YouTube refuses your VPN’s address, NewPipe now uses your normal connection for YouTube.', 8000,
    { label: 'Settings', run: () => go('#/settings') });
  then();
}

const robotTitle = (e) => e.route && e.route.vpn && e.route.why !== 'both' ? 'YouTube refuses your VPN’s address' : 'YouTube refuses this connection';

function robotCard(e, retry) {
  const around = canGoAround(e.route);
  const card = h('div', { class: 'error-card' },
    h('h3', { text: robotTitle(e) }),
    h('div', { class: 'muted', text: e.message }),
    around ? h('div', { class: 'muted', style: { marginTop: '8px' }, text: 'YouTube and your internet provider then see what NewPipe loads from YouTube. Everything else stays in the VPN.' }) : null,
    h('div', { class: 'error-acts' },
      around ? h('button', { class: 'btn red', onclick: () => goAround(retry || render) }, 'Use my normal connection for YouTube') : null,
      retry ? h('button', { class: 'btn', onclick: retry }, icon('refresh', 'i sm'), 'Try again') : null));
  if (retry) retryOnReturn(card, retry);
  return card;
}

// Try again when the window comes back to the front: the VPN or the network may be another by now.
function retryOnReturn(card, retry) {
  const since = Date.now();
  const back = () => {
    if (card.isConnected && (document.hidden || Date.now() - since < 5000)) return;
    window.removeEventListener('focus', back);
    document.removeEventListener('visibilitychange', back);
    if (card.isConnected) retry();
  };
  window.addEventListener('focus', back);
  document.addEventListener('visibilitychange', back);
}

function errorCard(e, retry) {
  if (e.kind === 'RobotCheck') return robotCard(e, retry);
  const title = e.status === 403 ? 'Not available'
    : e.status === 404 ? 'Not found' : e.status === 0 ? 'Engine stopped' : 'Something went wrong';
  return h('div', { class: 'error-card' }, h('h3', { text: title }), h('div', { class: 'muted', text: e.message || String(e) }),
    retry ? h('button', { class: 'btn', style: { marginTop: '14px' }, onclick: retry }, icon('refresh', 'i sm'), 'Try again') : null);
}

// Infinite scrolling: calls load(next) when the end of the list comes into view.
function pager(list, after, next, load, renderItem) {
  if (next == null) return;
  const sentinel = h('div', { class: 'sentinel' });
  after.after(sentinel);
  let busy = false;
  const io = new IntersectionObserver(async (entries) => {
    if (!entries.some((x) => x.isIntersecting) || busy || next == null) return;
    busy = true;
    sentinel.replaceChildren(h('div', { class: 'spinner' }));
    try {
      const r = await load(next);
      next = r.next;
      for (const it of r.items) { const el = renderItem(it); if (el) list.append(el); }
      sentinel.replaceChildren();
    } catch (e) {
      next = null;
      sentinel.replaceChildren(h('span', { class: 'muted', text: e.message }));
    }
    busy = false;
    if (next == null) { io.disconnect(); if (!sentinel.textContent) sentinel.remove(); }
    else { io.unobserve(sentinel); io.observe(sentinel); }
  }, { root: $('#main'), rootMargin: '800px' });
  io.observe(sentinel);
}

// ==================================================================== rich text

function sanitize(html) {
  const doc = new DOMParser().parseFromString('<body>' + html + '</body>', 'text/html');
  const out = document.createDocumentFragment();
  const KEEP = new Set(['A', 'B', 'STRONG', 'I', 'EM', 'S', 'U', 'BR', 'SPAN', 'CODE', 'PRE', 'P', 'UL', 'OL', 'LI', 'BLOCKQUOTE']);
  const DROP = new Set(['SCRIPT', 'STYLE', 'IFRAME', 'OBJECT', 'EMBED', 'TEMPLATE']);
  (function walk(node, parent) {
    for (const n of node.childNodes) {
      if (n.nodeType === Node.TEXT_NODE) parent.append(n.textContent);
      else if (n.nodeType === Node.ELEMENT_NODE) {
        if (DROP.has(n.tagName)) continue;
        if (!KEEP.has(n.tagName)) { walk(n, parent); continue; }
        const el = document.createElement(n.tagName);
        if (n.tagName === 'A') {
          const href = n.getAttribute('href');
          if (href && /^(https?:|\/|#)/i.test(href)) el.setAttribute('href', href);
        }
        walk(n, el);
        parent.append(el);
      }
    }
  })(doc.body, out);
  return out;
}

// Plain text: link web addresses and timestamps.
function linkify(text) {
  const frag = document.createDocumentFragment();
  const re = /(https?:\/\/[^\s<>"']+)|(\b(?:\d{1,2}:)?\d{1,2}:\d{2}\b)/g;
  let last = 0, m;
  while ((m = re.exec(text))) {
    frag.append(text.slice(last, m.index));
    if (m[1]) frag.append(h('a', { href: m[1] }, m[1]));
    else frag.append(h('a', { href: '#', 'data-seek': String(parseClock(m[2])) }, m[2]));
    last = m.index + m[0].length;
  }
  frag.append(text.slice(last));
  return frag;
}
function parseClock(s) { return s.split(':').reduce((a, b) => a * 60 + +b, 0); }

function richText(text, type) {
  const box = h('div', { class: 'body' });
  if (type === 'HTML') { box.style.whiteSpace = 'normal'; box.append(sanitize(text || '')); }
  else box.append(linkify(text || ''));
  return box;
}

function tParam(u) {
  const t = u.searchParams.get('t') || u.searchParams.get('start') || (u.hash.match(/t=([\dhms]+)/) || [])[1];
  return t ? parseTime(t) : null;
}

function parseYouTube(href) {
  let u;
  try { u = new URL(href, 'https://www.youtube.com/'); } catch { return null; }
  const host = u.hostname.replace(/^(www|m|music)\./, '');
  const watch = (id) => ({ kind: 'stream', id, url: 'https://www.youtube.com/watch?v=' + id, t: tParam(u) });
  if (host === 'youtu.be') return /^\/[\w-]{11}/.test(u.pathname) ? watch(u.pathname.slice(1, 12)) : null;
  if (host !== 'youtube.com' && host !== 'youtube-nocookie.com') return null;
  const p = u.pathname;
  let m;
  if (p === '/watch' && u.searchParams.get('v')) return watch(u.searchParams.get('v'));
  if ((m = p.match(/^\/(?:shorts|live|embed|v)\/([\w-]{11})/))) return watch(m[1]);
  if (p === '/playlist' && u.searchParams.get('list')) return { kind: 'playlist', url: 'https://www.youtube.com/playlist?list=' + u.searchParams.get('list') };
  if ((m = p.match(/^\/(channel\/[\w-]+|c\/[^/]+|user\/[^/]+|@[^/]+)/))) return { kind: 'channel', url: 'https://www.youtube.com/' + m[1] };
  if ((m = p.match(/^\/hashtag\/([^/]+)/))) return { kind: 'search', q: '#' + decodeURIComponent(m[1]) };
  if (p === '/results' && u.searchParams.get('search_query')) return { kind: 'search', q: u.searchParams.get('search_query') };
  return null;
}

// Links inside descriptions and comments: YouTube ones open here, the rest in the browser.
function wireLinks(container) {
  container.addEventListener('click', (e) => {
    const a = e.target.closest('a');
    if (!a || !container.contains(a)) return;
    const seek = a.getAttribute('data-seek');
    const href = a.getAttribute('href');
    if (seek != null) { e.preventDefault(); seekTo(+seek); return; }
    if (!href || href.startsWith('#/')) return;
    e.preventDefault();
    const yt = parseYouTube(href);
    if (yt) {
      if (yt.kind === 'stream' && P.info && yt.id === P.info.id && yt.t != null) { seekTo(yt.t); return; }
      if (yt.kind === 'stream') return go(watchHref(yt.url, yt.t));
      if (yt.kind === 'channel') return go(channelHref(yt.url));
      if (yt.kind === 'playlist') return go(playlistHref(yt.url));
      if (yt.kind === 'search') return go(searchHref(yt.q));
    }
    if (/^https?:/i.test(href)) openExternal(href);
  });
}

// ==================================================================== list items

function verifiedMark() { return icon('verified', 'verified'); }

function thumbEl(it) {
  const t = h('div', { class: 'thumb' }, it.thumbnail ? h('img', { src: it.thumbnail, loading: 'lazy', alt: '' }) : null);
  if (isUpcoming(it)) t.append(h('span', { class: 'dur', text: 'UPCOMING' }));
  else if (isLive(it)) t.append(h('span', { class: 'dur live', text: 'LIVE' }));
  else if (it.duration > 0) t.append(h('span', { class: 'dur', text: fmtDuration(it.duration) }));
  else if (it.isShort) t.append(h('span', { class: 'dur', text: 'SHORT' }));
  if (it.progressMs > 0 && it.duration > 0) {
    t.append(h('div', { class: 'prog-bg' }),
      h('div', { class: 'prog', style: { width: Math.min(100, it.progressMs / (it.duration * 10)) + '%' } }));
  }
  return t;
}

function metaLine(it) {
  const parts = [];
  if (isUpcoming(it)) {
    const when = new Date(it.uploadDate);
    parts.push((isLive(it) ? 'Live ' : 'Premieres ') + fmtAgo(it.uploadDate) + ' · ' +
      when.toLocaleString(undefined, { weekday: 'short', month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit' }));
  } else if (isLive(it)) parts.push(it.viewCount > 0 ? fmtCount(it.viewCount, 'watching', 'watching') : 'Live');
  else {
    if (it.viewCount >= 0 && it.viewCount != null) parts.push(fmtViews(it.viewCount));
    const ago = fmtAgo(it.uploadDate, it.textualUploadDate);
    if (ago) parts.push(ago);
  }
  return parts.join(' · ');
}

function uploaderLink(it) {
  if (!it.uploader) return null;
  return it.uploaderUrl ? h('a', { href: channelHref(it.uploaderUrl), onclick: (e) => e.stopPropagation() }, it.uploader) : it.uploader;
}

// Where a click on a video should take you, keeping a list as the play queue.
function playFromList(list, index, name) {
  setQueue(list.filter((x) => x.type === 'stream'), list[index], name);
  go(watchHref(list[index].url));
}

function streamCard(it, ctx = {}) {
  const href = watchHref(it.url);
  const open = (e) => { if (ctx.list) { e.preventDefault(); playFromList(ctx.list, ctx.list.indexOf(it), ctx.queueName); } };
  return h('div', { class: 'card' + (isFinished(it) ? ' watched' : ''), ...whenPointedAt(it) },
    h('a', { href, onclick: open }, thumbEl(it)),
    h('div', { class: 'info' },
      it.uploaderAvatar && it.uploaderUrl && !ctx.noAvatar ? h('a', { href: channelHref(it.uploaderUrl) }, h('img', { class: 'avatar', src: it.uploaderAvatar, loading: 'lazy', alt: '' })) : null,
      h('div', { class: 'text' },
        h('a', { href, class: 'title', title: it.title, onclick: open }, it.title),
        ctx.noUploader ? null : h('div', { class: 'meta' }, uploaderLink(it), it.verified ? verifiedMark() : null),
        h('div', { class: 'meta', text: metaLine(it) })),
      moreBtn(it, ctx)));
}

function streamRow(it, ctx = {}) {
  const href = watchHref(it.url);
  const open = (e) => { if (ctx.list) { e.preventDefault(); playFromList(ctx.list, ctx.list.indexOf(it), ctx.queueName); } };
  const row = h('div', { class: 'row' + (ctx.compact ? ' compact' : '') + (isFinished(it) ? ' watched' : ''), ...whenPointedAt(it) },
    ctx.lead || null,
    h('a', { href, onclick: open }, thumbEl(it)),
    h('div', { class: 'text' },
      h('a', { href, class: 'title', title: it.title, onclick: open }, it.title),
      ctx.compact
        ? [h('div', { class: 'meta' }, uploaderLink(it)), h('div', { class: 'meta', text: metaLine(it) })]
        : [h('div', { class: 'meta', text: metaLine(it) }),
          h('div', { class: 'uploader' }, it.uploaderAvatar ? h('img', { src: it.uploaderAvatar, loading: 'lazy', alt: '' }) : null,
            uploaderLink(it), it.verified ? verifiedMark() : null)]),
    ctx.trail || null,
    moreBtn(it, ctx));
  return row;
}

function channelRow(it) {
  const href = channelHref(it.url);
  return h('div', { class: 'row channel' },
    h('a', { href, class: 'thumb' }, it.thumbnail ? h('img', { src: it.thumbnail, loading: 'lazy', alt: '' }) : icon('person')),
    h('div', { class: 'text', style: { alignSelf: 'center' } },
      h('a', { href, class: 'title' }, it.title, it.verified ? verifiedMark() : null),
      h('div', { class: 'meta', text: [fmtSubs(it.subscriberCount), it.streamCount > 0 ? fmtCount(it.streamCount, 'video', 'videos') : ''].filter(Boolean).join(' · ') }),
      it.description ? h('div', { class: 'snippet', text: it.description }) : null));
}

function playlistThumb(thumb, count) {
  return h('div', { class: 'thumb' }, thumb ? h('img', { src: thumb, loading: 'lazy', alt: '' }) : null,
    h('div', { class: 'pl-count' }, icon('playlist'), count != null && count >= 0 ? String(count) : ''));
}

function playlistRow(it) {
  const href = playlistHref(it.url);
  return h('div', { class: 'row' },
    h('a', { href }, playlistThumb(it.thumbnail, it.streamCount)),
    h('div', { class: 'text' },
      h('a', { href, class: 'title' }, it.title),
      h('div', { class: 'meta' }, uploaderLink({ uploader: it.uploader, uploaderUrl: it.uploaderUrl })),
      it.streamCount >= 0 ? h('div', { class: 'meta', text: fmtCount(it.streamCount, 'video', 'videos') }) : null));
}

function playlistCard(it, href, menuEntries) {
  return h('div', { class: 'card' },
    h('a', { href }, playlistThumb(it.thumbnail, it.count ?? it.streamCount)),
    h('div', { class: 'info' }, h('div', { class: 'text' },
      h('a', { href, class: 'title' }, it.name || it.title),
      it.uploader ? h('div', { class: 'meta', text: it.uploader }) : null),
    menuEntries ? h('button', { class: 'icon-btn more', title: 'More', onclick: (e) => { e.preventDefault(); openMenu(e.currentTarget, menuEntries()); } }, icon('more')) : null));
}

function anyItem(it, ctx) {
  if (it.type === 'stream') return ctx.grid ? streamCard(it, ctx) : streamRow(it, ctx);
  if (it.type === 'channel') return channelRow(it);
  if (it.type === 'playlist') return ctx.grid ? playlistCard(it, playlistHref(it.url)) : playlistRow(it);
  return null;
}

function moreBtn(it, ctx = {}) {
  return h('button', {
    class: 'icon-btn more', title: 'More', type: 'button',
    onclick: (e) => { e.preventDefault(); e.stopPropagation(); openMenu(e.currentTarget, itemMenu(it, ctx)); },
  }, icon('more'));
}

function itemMenu(it, ctx = {}) {
  return [
    ...(ctx.queueIndex != null ? queueMenu(ctx.queueIndex) : [
      { icon: 'headphones', label: 'Play in the background', run: () => playInBackground(it, true) },
      { icon: 'queue', label: 'Play next', run: () => enqueue(it, true) },
      { icon: 'playlist', label: 'Add to queue', run: () => enqueue(it, false) }]),
    { icon: 'playlistAdd', label: 'Add to playlist…', run: () => addToPlaylistDialog(it) },
    { icon: 'download', label: 'Download…', run: () => downloadDialog(it) },
    HM.signedIn && serviceOf(it.url) !== 'home' && !isLive(it) ? { icon: 'saveHome', label: 'Save to Home Media…', run: () => saveToHomeDialog(it.url, it.title, false, it.streamType === 'AUDIO_STREAM') } : null,
    ...homeLibraryMenu(it, ctx.homeList),
    'sep',
    it.uploaderUrl ? { icon: 'person', label: 'Go to channel', run: () => go(channelHref(it.uploaderUrl)) } : null,
    { icon: 'link', label: 'Copy link', run: () => copyText(it.url) },
    { icon: 'openNew', label: 'Open in web browser', run: () => openExternal(it.url) },
    ...(ctx.extra ? ['sep', ...ctx.extra(it)] : []),
  ];
}

// ==================================================================== dialogs

async function addToPlaylistDialog(item) {
  let data;
  try { data = await api('playlists'); } catch (e) { toast(e.message); return; }
  const list = h('div');
  const m = modal({
    title: 'Add to playlist', body: list,
    buttons: [
      { label: 'New playlist', cls: 'ghost', onclick: async (close) => {
        const name = await promptBox('New playlist', '', 'Create');
        if (!name) return;
        try { await post('playlists/create', { name, item }); toast(`Added to “${name}”`); close(); } catch (e) { toast(e.message); }
      } },
      { label: 'Close', cls: 'primary' },
    ],
  });
  if (!data.local.length) list.append(h('div', { class: 'muted', text: 'No playlists yet. Create one below.' }));
  for (const p of data.local) {
    list.append(h('div', { class: 'pick', onclick: async () => {
      try { await post('playlists/add', { uid: p.uid, item }); toast(`Added to “${p.name}”`); m.close(); } catch (e) { toast(e.message); }
    } }, p.thumbnail ? h('img', { src: p.thumbnail, alt: '' }) : h('img', { alt: '' }), h('span', { class: 'n', text: p.name }), h('span', { class: 'muted', text: String(p.count) })));
  }
}

async function groupEditor(group) {
  let subs;
  try { subs = await api('subscriptions'); } catch (e) { toast(e.message); return; }
  const chosen = new Set(group ? group.subscriptions : []);
  // "Add to a new group" passes a group without an id: that is a new group, not one to edit
  const existing = group && group.uid != null;
  const name = h('input', { type: 'text', value: group ? group.name : '', placeholder: 'Group name' });
  const filter = h('input', { type: 'text', placeholder: 'Find a channel', style: { marginTop: '10px' } });
  const list = h('div', { style: { marginTop: '8px' } });
  const count = h('div', { class: 'muted', style: { marginTop: '8px', fontSize: '12px' } });
  const draw = () => {
    const f = filter.value.trim().toLowerCase();
    list.replaceChildren(...subs.filter((s) => !f || (s.name || '').toLowerCase().includes(f)).slice(0, 400).map((s) => {
      const cb = h('input', { type: 'checkbox', checked: chosen.has(s.uid), onchange: () => { cb.checked ? chosen.add(s.uid) : chosen.delete(s.uid); count.textContent = `${chosen.size} channels in this group`; } });
      return h('label', { class: 'pick' }, cb, s.avatar ? h('img', { class: 'round', src: s.avatar, loading: 'lazy', alt: '' }) : null, h('span', { class: 'n', text: s.name }));
    }));
    count.textContent = `${chosen.size} channels in this group`;
  };
  filter.addEventListener('input', draw);
  draw();
  const buttons = [];
  if (existing) buttons.push({ label: 'Delete group', cls: 'ghost', onclick: async (close) => {
    if (!await confirmBox('Delete group', `Delete the group “${group.name}”? The channels stay subscribed.`, 'Delete', true)) return;
    try { await post('feed/groups/delete', { uid: group.uid }); } catch (e) { toast(e.message); return; }
    close(); await refreshNav(); go('#/subscriptions');
  } });
  buttons.push({ label: 'Cancel', cls: 'ghost' }, { label: 'Save', cls: 'primary', onclick: async (close) => {
    if (!name.value.trim()) { name.focus(); return; }
    try {
      await post('feed/groups/save', { uid: existing ? group.uid : null, name: name.value.trim(), subscriptions: [...chosen] });
      close(); await refreshNav(); render();
    } catch (e) { toast(e.message); }
  } });
  modal({ title: existing ? 'Edit group' : 'New feed group', wide: true, body: [name, filter, count, list], buttons });
}

// ==================================================================== settings & navigation

let S = {};
// This computer in a sentence, as people call it: "this Mac", "this PC".
const here = () => (S.platform === 'mac' ? 'this Mac' : S.platform === 'windows' ? 'this PC' : 'this computer');
const Here = () => 'T' + here().slice(1);
let GROUPS = [];
let HM = { signedIn: false };   // Home Media: signed in, categories (api/home)

function applyTheme() { document.documentElement.dataset.theme = S.theme || 'black'; }

async function setSetting(key, value) {
  S[key] = value;
  try { S = await post('settings', { [key]: value }); } catch (e) { toast(e.message); }
  if (key === 'theme') applyTheme();
}

async function refreshNav() {
  try { GROUPS = await api('feed/groups'); } catch { GROUPS = []; }
  try { HM = await api('home'); } catch { /* keeps what it knew */ }
  const nav = $('#nav');
  const link = (href, ic, label, cls = '') => h('a', { href, class: cls, 'data-path': href }, ic ? icon(ic) : null, h('span', { text: label }));
  nav.replaceChildren(...[
    link('#/feed', 'feed', "What's New"),
    ...GROUPS.map((g) => link('#/feed/' + g.uid, null, g.name, 'sub')),
    link('#/trending', 'trending', 'Trending'),
    link('#/music', 'music', 'Music player'),
    link('#/home', 'movie', 'Home Media'),
    HM.signedIn ? link('#/saves', null, 'Saving to Home Media', 'sub') : null,
    link('#/torrents', 'magnet', 'Find torrents'),
    link('#/archive', 'archive', 'Internet Archive'),
    link('#/subscriptions', 'subs', 'Subscriptions'),
    link('#/playlists', 'playlist', 'Playlists'),
    link('#/history', 'history', 'History'),
    link('#/downloads', 'download', 'Downloads'),
    h('div', { class: 'sep' }),
    link('#/settings', 'settings', 'Settings')].filter(Boolean));
  markNav();
  watchDownloads();
}

function markNav() {
  const hash = location.hash || '#/feed';
  const path = hash.split('?')[0];
  for (const a of $$('#nav a')) {
    const p = a.dataset.path;
    a.classList.toggle('on', p === path || (p !== '#/feed' && path.startsWith(p + '/')) ||
      (p === '#/playlists' && (path === '#/playlist' || path.startsWith('#/local'))));
  }
}

// ==================================================================== player

const P = {
  player: null, ui: null, video: null, box: null, info: null, active: false,
  audioOnly: false, viewed: false, lastSave: 0, retried: false, loadSeq: 0, loading: null, wanted: 0,
  // Home Media and Internet Archive: the file or HLS address playing (one of info.player.sources),
  // a quality picked from the menu, and Home Media's play session (for the server's reports)
  source: null, sourceId: null, homeQuality: null, playSession: '', reported: false, reportAt: 0,
  startAt: 0,                  // where playing started
  askedAt: 0, loadingSince: 0, // performance.now(): when the video that isn't playing yet was asked for, and began to load
};
// music: the queue is songs from the music player (music.js), playing as 'sound' or with 'video'
const Q = { items: [], index: -1, name: '', music: false };
const playedThisSession = new Set();

function sameVideo(a, b) {
  const id = (u) => (parseYouTube(u) || {}).id || u;
  return id(a) === id(b);
}

async function ensurePlayer() {
  if (P.player) return;
  P.box = $('#player-box');
  P.video = $('#video');
  shaka.polyfill.installAll();
  if (!shaka.Player.isBrowserSupported()) throw new Error('This system’s web engine cannot play adaptive video.');
  P.player = new shaka.Player();
  // false: do not open a media source until a video is loaded (WebKit waits on hidden players)
  await P.player.attach(P.video, false);
  registerMiniButton();
  P.ui = new shaka.ui.Overlay(P.player, $('#shaka-box'), P.video);
  P.ui.configure({
    controlPanelElements: ['play_pause', 'mute', 'volume', 'time_and_duration', 'spacer', 'chapter', 'captions', 'overflow_menu', 'mini_player', 'fullscreen'],
    overflowMenuButtons: ['quality', 'language', 'playback_rate', 'captions', 'chapter', 'picture_in_picture', 'loop', 'statistics'],
    customContextMenu: false,
    enableKeyboardPlaybackControls: false,
    doubleClickForFullscreen: true,
    seekBarColors: { base: 'rgba(255,255,255,0.25)', buffered: 'rgba(255,255,255,0.5)', played: '#e53935' },
    playbackRates: [0.5, 0.75, 1, 1.25, 1.5, 1.75, 2, 2.5, 3],
  });
  P.player.addEventListener('error', (e) => onPlayerError(e.detail));
  P.player.addEventListener('loading', () => { if (!P.loading) dropLoad(); });   // given up before it got to it
  const v = P.video;
  v.volume = Math.max(0, Math.min(1, S.volume ?? 1));
  v.addEventListener('playing', onPlaying);
  v.addEventListener('canplay', () => { if (v.paused) itPlays(); });     // (paused before it had begun)
  v.addEventListener('pause', () => { saveProgress(); homeReport('progress'); });
  v.addEventListener('timeupdate', onTime);
  v.addEventListener('ended', onEnded);
  let volTimer;
  v.addEventListener('volumechange', () => {
    clearTimeout(volTimer);
    volTimer = setTimeout(() => { if (v.volume !== S.volume) setSetting('volume', v.volume); }, 800);
  });
  // The player sets the speed to 0 while it waits for data; only a real speed is a choice to keep.
  let rateTimer;
  v.addEventListener('ratechange', () => {
    clearTimeout(rateTimer);
    if (Q.music) return;      // songs play at their own speed, whatever videos play at
    rateTimer = setTimeout(() => { if (v.playbackRate > 0 && v.playbackRate !== S.speed) setSetting('speed', v.playbackRate); }, 500);
  });
  wireFilm(P.player, v);
  wireMusic(v);
}

// The mini player button in the player's control bar, next to full screen.
function registerMiniButton() {
  class MiniButton extends shaka.ui.Element {
    constructor(parent, controls) {
      super(parent, controls);
      const b = document.createElement('button');
      b.className = 'shaka-tooltip shaka-no-propagation npd-mini-btn';
      b.ariaLabel = 'Mini player (i)';
      new shaka.ui.Icon(b, { path: ICONS.mini, viewBox: '0 0 24 24' });
      b.addEventListener('click', () => minimizePlayer());
      this.parent.appendChild(b);
    }
  }
  shaka.ui.Controls.registerElement('mini_player', { create: (root, controls) => new MiniButton(root, controls) });
}

function playerMsg(content) {
  const box = $('#shaka-box');
  $$('.player-msg', box).forEach((x) => x.remove());
  if (content) box.append(h('div', { class: 'player-msg' }, content));
  musicMessage(content);
}

// Which picture format to load. The player keeps one format per resolution and has to be told
// before loading (version 1.0.0 picked H.264 afterwards, but by then the player had already
// dropped it). The format chosen in Settings comes first; on "Automatic" the player takes the
// most compact format this Mac decodes in hardware (least data and least power: on Apple
// silicon that is VP9 or AV1, on older Intel Macs H.264).
function preferredCodecs() {
  const order = S.codec === 'avc1' ? ['avc1', 'vp09', 'vp9'] : S.codec === 'vp9' ? ['vp09', 'vp9', 'avc1'] : [''];
  return order.map((codec) => ({ label: '', role: '', language: '', codec, hdrLevel: 'AUTO', layout: '' }));
}

// The "p" number people know a picture by, as the player's quality menu shows it: the short
// side for upright videos (a 1080×1920 Short is 1080p, not 1920p) and the 16:9 equivalent for
// very wide ones.
function resClass(t) {
  if (!t.width || !t.height) return t.height || 0;
  return Math.max(Math.min(t.width, t.height), Math.round(Math.max(t.width, t.height) * 9 / 16));
}

// Which audio track plays when a video has several (YouTube's dubs). With no preference the
// player took the first track listed, and YouTube lists dubs alphabetically: Arabic. Now: the
// chosen language (the original recording in it first), else the video's original audio.
function preferredAudio() {
  const base = { label: '', channelCount: 2, codec: '' };
  const lang = S.audioLanguage || 'en';
  const list = lang === 'original' ? [] : ['main', 'dub', ''].map((role) => ({ ...base, language: lang, role }));
  return [...list, { ...base, language: '', role: 'main' }];
}

function configurePlayer() {
  const fixed = S.quality !== 'auto';
  const maxH = parseInt(S.quality, 10) || 1080;
  P.player.configure({
    // A fixed default resolution (as in NewPipe): start straight at the best picture up to it.
    // The limit is in pixels, not height, so upright videos get the same resolution as wide ones.
    abr: {
      enabled: true, defaultBandwidthEstimate: fixed ? 1e9 : 4e6,
      restrictions: { maxPixels: fixed ? Math.ceil(maxH * maxH * 16 / 9 * 1.05) : Infinity },
    },
    preferredVideo: preferredCodecs(),
    preferredAudio: preferredAudio(),
    // (only with a picture: Shaka 5.3 fails on sound-only streams when these are set)
    preferredDecodingAttributes: P.audioOnly || (P.info && (P.info.player.live || P.info.streamType === 'AUDIO_STREAM'))
      ? [] : ['smooth', 'powerEfficient'],
    streaming: {
      // (sound is small: a whole song fits; the ones after it are loaded by the engine, music.js)
      bufferingGoal: P.audioOnly ? 300 : 60, rebufferingGoal: 2, bufferBehind: 30,
      // Home Media's converted copies are HLS: the system's own player handles those best
      // (not for an archive.org MP3: WebKit's own player can't, so it goes through Media Source)
      // (Windows: its web engine is Chromium, where Media Source is the surer way)
      preferNativeHls: S.platform !== 'windows' && !!(P.info && P.info.player && P.info.player.sources) && !(P.source && P.source.mse),
      retryParameters: { maxAttempts: 4, baseDelay: 600, backoffFactor: 2, timeout: 40000, stallTimeout: 5000, connectionTimeout: 10000 },
    },
    manifest: { retryParameters: { maxAttempts: 3, baseDelay: 600, backoffFactor: 2, timeout: 40000 } },
  });
  P.player.configure(filmConfig(P.source));      // (Home Media's films follow the connection: film.js)
}

const NATIVE_AUDIO = { 'audio/mp4': 'audio/x-m4a', 'audio/flac': 'audio/x-flac', 'audio/wav': 'audio/x-wav' };

// Home Media or Internet Archive: the quality to play. One picked from the menu for this video
// first, then the one picked last time (the same or the next smaller), then the engine's choice
// (Home Media: the original where it plays at once, else the quality follows the connection).
function pickSource(info) {
  const list = info.player.sources || [];
  if (P.sourceId) { const s = list.find((x) => x.id === P.sourceId); if (s) return s; }
  if (info.service === 'home' && !isAuto()) {
    if (P.homeQuality === 'original') { const s = list.find((x) => x.kind === 'original' || x.kind === 'remux'); if (s) return s; }
    const hq = parseInt(P.homeQuality, 10);
    if (hq) { const s = list.filter((x) => x.height && x.height <= hq).sort((a, b) => b.height - a.height)[0]; if (s) return s; }
  }
  return list.find((x) => x.id === info.player.default) || list[0] || null;
}

function sourceFor(info, audioOnly) {
  const pl = info.player;
  const abs = (u) => new URL(u, location.href).href;
  if (pl.sources) {
    P.source = audioOnly && pl.audio ? pl.audio : pickSource(info);
    if (!P.source) return [null, null];
    let url = abs(P.source.url);
    if (info.service === 'home' && P.source.kind !== 'film') url += (url.includes('?') ? '&' : '?') + 'PlaySessionId=' + P.playSession;
    // A sound file goes to the system's own player: given "audio/mpeg" and the like, the player
    // library cuts it into Media Source pieces itself, and in WebKit an MP3 then ends at once.
    // (These other names for the same formats it leaves to the system.)
    const other = NATIVE_AUDIO[P.source.mime];
    return [url, other && P.video.canPlayType(other) ? other : P.source.mime];
  }
  if (pl.live) {
    if (pl.hls) return [abs(pl.hls), 'application/x-mpegurl'];
    if (pl.dashLive) return [abs(pl.dashLive), 'application/dash+xml'];
  }
  if (audioOnly && pl.dashAudio) return [abs(pl.dashAudio), 'application/dash+xml'];
  if (pl.dash) return [abs(pl.dash), 'application/dash+xml'];
  if (pl.hls) return [abs(pl.hls), 'application/x-mpegurl'];
  if (pl.progressive.length) return [abs(pl.progressive[pl.progressive.length - 1].url), 'video/mp4'];
  return [null, null];
}

function resumePoint(info) {
  if (!S.resumePlayback || isLive(info)) return 0;
  if (info.progressMs) {
    const it = { duration: info.duration, progressMs: info.progressMs };
    return isFinished(it) ? 0 : info.progressMs / 1000;
  }
  // Home Media: stopped part-way on another device (the TV, the phone): pick up there
  const there = (info.player && info.player.serverResumeMs) || 0;
  if (there > 30000 && !(info.duration > 0 && there > (info.duration - 60) * 1000)) return there / 1000;
  return 0;
}

function resumeToast(info, start) {
  if (start > 0) toast(info.progressMs ? `Resuming at ${fmtDuration(start)}` : `Picking up at ${fmtDuration(start)}, where you stopped last time.`);
}

// Tells the home media server where you are (start, every 15 s, on pause, stop), so Continue
// watching and the other apps know, and a conversion stops when you stop, as on the phone.
function homeReport(event) {
  if (!P.info || P.info.service !== 'home' || !P.source || !P.video) return;
  if (event === 'start') P.reported = true;
  else if (!P.reported) return;
  if (event === 'stop') P.reported = false;
  P.reportAt = Date.now();
  post('home/playing', {
    url: P.info.url, event, ms: Math.floor((P.video.currentTime || 0) * 1000), paused: P.video.paused || event === 'stop',
    kind: P.source.kind, mediaSourceId: P.info.player.mediaSourceId, playSessionId: P.playSession,
  }).catch(() => {});
}

async function startPlayback(info, { startAt = 0, audioOnly = !!S.audioOnly, sourceId = null } = {}) {
  await ensurePlayer();
  letGo();
  const seq = ++P.loadSeq;
  if (P.info && !sameVideo(P.info.url, info.url)) saveProgress();
  homeReport('stop');   // the one before (or this one in another quality)
  filmEnd();
  autoNext = null;
  const since = performance.now() - P.askedAt < 60000 ? P.askedAt : performance.now();
  P.startAt = startAt;
  newToTry(info.url);
  P.info = info;
  P.active = true;
  P.viewed = false;
  P.retried = false;
  P.audioOnly = audioOnly && !!(info.player.dashAudio || info.player.audio);
  // a song whose picture is turned on (or off) on the video page stays that way for the next ones
  if (Q.music && info.streamType !== 'AUDIO_STREAM') Q.music = audioOnly ? 'sound' : 'video';
  P.sourceId = sourceId;
  P.source = null;
  P.playSession = Math.random().toString(16).slice(2) + Date.now().toString(16);
  playedThisSession.add(info.url);
  P.box.hidden = false;
  const soundOnly = P.audioOnly || info.streamType === 'AUDIO_STREAM';
  P.box.classList.toggle('audio-only', soundOnly);
  $('#shaka-box').style.backgroundImage = soundOnly && info.thumbnail ? `url("${img(info.thumbnail)}")` : '';
  P.video.poster = info.thumbnail ? img(info.thumbnail) : '';
  $('#mini-title').textContent = info.title;
  let [src, mime] = sourceFor(info, P.audioOnly);
  configurePlayer();   // (after the source: its player settings depend on it)
  if (!src) { playerMsg(h('div', { text: 'This video has nothing this app can play.' })); return; }
  playerMsg(h('div', { class: 'spinner' }));
  P.loadingSince = performance.now();
  try {
    if (P.source && P.source.kind === 'film') {
      [src, startAt] = await filmBegin(P.source, P.playSession, startAt, since);
      if (seq !== P.loadSeq) return;
    }
    await loadSource(src, startAt, mime);
  } catch (e) {
    if (seq !== P.loadSeq || (e && e.code === 7000)) return; // replaced by a newer load
    P.loadingSince = 0;
    onPlayerError(e);
    return;
  }
  if (seq !== P.loadSeq) return;
  P.loadingSince = 0;
  playerMsg(null);
  applyQuality(info);
  P.video.playbackRate = Q.music ? 1 : S.speed || 1;
  addTracks(info, seq);
  setMediaSession(info);
  P.video.play().catch(() => { /* waits for a click */ });
  updateQueueHighlight();
}

function loadSource(src, at, mime) {
  const p = P.player.load(src, at > 1 ? at : null, mime);
  const over = () => { if (P.loading === p) P.loading = null; };
  P.loading = p;
  p.then(over, over);
  return p;
}

const dropLoad = () => P.player.unload(false).catch(() => {});

// What the player still loads is given up. The player library loads one after the other: the next one
// would have to wait until this one has its index, or fails.
function letGo() {
  if (!P.loading) return;
  P.loading = null;
  P.loadSeq++;                              // (how it ends is no news to anybody)
  dropLoad();                               // the library takes it no further
  const v = P.video;
  if (v.readyState || !v.src || v.src.startsWith('blob:')) return;
  v.removeAttribute('src');                 // a file is not on its way any more,
  v.load();
  v.dispatchEvent(new Event('error'));      // and isn't waited for
}

// Lock the picture at the default resolution (or let it adapt when the setting is Auto).
function applyQuality(info) {
  if (S.quality === 'auto' || P.audioOnly || info.player.live || info.player.sources) return;
  const maxH = parseInt(S.quality, 10) || 1080;
  const all = P.player.getVariantTracks();
  const active = all.find((t) => t.active);
  let pool = all.filter((t) => t.height && resClass(t) <= maxH);
  if (!pool.length) pool = all.filter((t) => t.height).sort((a, b) => resClass(a) - resClass(b)).slice(0, 1);
  if (!pool.length) return;
  if (active) { const same = pool.filter((t) => t.audioId === active.audioId); if (same.length) pool = same; }
  const top = Math.max(...pool.map(resClass));
  // (the format was chosen before loading: see preferredCodecs)
  pool = pool.filter((t) => resClass(t) === top).sort((a, b) => b.bandwidth - a.bandwidth);
  P.player.configure({ abr: { enabled: false } });
  if (!pool[0].active) P.player.selectVariantTrack(pool[0], true);
}

async function addTracks(info, seq) {
  const abs = (u) => new URL(u, location.href).href;
  const from = new Map();
  try {
    for (const s of info.subtitles) {
      if (seq !== P.loadSeq) return;
      const address = abs(`api/subtitle.vtt?url=${enc(info.url)}&i=${s.index}`);
      const track = await P.player.addTextTrackAsync(address, s.lang, 'subtitles', 'text/vtt', '', s.name + (s.auto ? ' (auto-generated)' : ''));
      from.set(track.id, address);
    }
    if (info.player.chapters && seq === P.loadSeq) await P.player.addChaptersTrack(abs(info.player.chapters), 'en', 'text/vtt');
    if (S.captions && seq === P.loadSeq) {
      const t = P.player.getTextTracks().find((x) => (x.language || '').toLowerCase().startsWith(S.captions.toLowerCase()));
      if (t && (!isFilm() || !from.has(t.id) || await filmCaptions(from.get(t.id)))) P.player.selectTextTrack(t);
    }
  } catch (e) {
    console.warn('captions/chapters', e);
  }
}

// Where it is. (A video that hasn't begun yet doesn't know that it begins somewhere in the middle.)
const placeNow = () => P.video.currentTime || (P.viewed ? 0 : P.startAt);

async function onPlayerError(err) {
  if (!err || err.code === 7000 || filmTrouble(err)) return;
  const seq = P.loadSeq;
  itPlays();
  console.warn('player error', err);
  post('log', { message: `player error ${err.code} on ${P.info ? P.info.url : '?'} (${P.source ? P.source.mime + ' ' + P.source.id : 'dash'}): ${JSON.stringify(err.data || []).slice(0, 300)} ${String(err && err.message || err).slice(0, 200)}` }).catch(() => {});
  const status = err.data && err.data[1];
  // Home Media, Internet Archive: a quality this Mac can't play (or that failed to load) gives way
  // to the next one in the list
  const list = P.info && P.info.player.sources;
  const next = !list || P.audioOnly || list.indexOf(P.source) < 0 ? null
    : P.info.service === 'home' ? playsInstead(P.info, P.source, err) : list[list.indexOf(P.source) + 1];
  if (next) {
    if (next !== P.source) toast(`${P.source.label} didn’t play here; trying ${next.label}.`);
    startPlayback(P.info, { startAt: placeNow(), sourceId: next.id });
    return;
  }
  // Stream addresses expire after a few hours: fetch fresh ones once and carry on.
  let refused = null;
  if (P.info && !list && !P.retried && (err.code === 1001 || err.code === 1002 || err.code === 1003)) {
    P.retried = true;
    const at = P.video.currentTime;
    try {
      const fresh = await streamInfo(P.info.url, true);
      if (seq !== P.loadSeq) return;       // something else plays now
      P.info.player = fresh.player;
      const [src, mime] = sourceFor(P.info, P.audioOnly);
      await loadSource(src, at, mime);
      playerMsg(null);
      P.video.play().catch(() => {});
      return;
    } catch (e2) {
      if (seq !== P.loadSeq) return;
      console.warn('retry failed', e2);
      if (e2.kind === 'RobotCheck') refused = e2;
    }
  }
  const who = P.info && P.info.service === 'home' ? 'Your home media server' : P.info && P.info.service === 'archive' ? 'archive.org' : 'YouTube';
  const msg = refused ? refused.message : err.code === 1001 && status === 504 ? `${who} isn’t answering.`
    : err.code === 1001 ? `${who} refused the video data (HTTP ${status || 'error'}).`
    : err.code === 4032 || err.code === 3016 ? 'This video’s format cannot be played on this system.'
      : (err.message || `Playback failed (code ${err.code}).`);
  // (videos can be looked up through this VPN, but not loaded)
  const route = refused ? refused.route : who === 'YouTube' && err.code === 1001 ? await api('route').catch(() => null) : null;
  playerMsg([h('div', { text: msg }),
    h('div', { style: { display: 'flex', gap: '8px' } },
      canGoAround(route) ? h('button', { class: 'btn red', onclick: () => goAround(() => { P.retried = false; startPlayback(P.info, { startAt: placeNow(), audioOnly: P.audioOnly }); }) }, 'Use my normal connection for YouTube') : null,
      h('button', { class: 'btn', onclick: () => { P.retried = false; startPlayback(P.info, { startAt: placeNow(), audioOnly: P.audioOnly }); } }, 'Try again'),
      !P.audioOnly && P.info && (P.info.player.dashAudio || P.info.player.audio) ? h('button', { class: 'btn ghost', onclick: () => startPlayback(P.info, { startAt: placeNow(), audioOnly: true }) }, 'Play audio only') : null)]);
}

// Something is started, and looked up first.
function startsNow() {
  P.starting = true;
  letGo();
}

// What was started plays (or won't): the pictures and the next songs may load now.
function itPlays() {
  if (!P.starting) return;
  P.starting = false;
  post('started', {}).catch(() => {});
}

// It plays. (A film shares the connection only once it has some in store: film.js.)
function playsOn() {
  if (filmFirst()) return;
  itPlays();
  if (relatedNext()) completeInfo(P.info);
}

// That moment, or a while when it doesn't come.
async function untilItPlays() {
  for (let i = 0; P.starting && i < (filmFirst() ? 720 : 120); i++) await new Promise((r) => setTimeout(r, 250));
}

// What something started without, for "Up next": the others of its album or series, those like it.
function completeInfo(info) {
  if (!info.lean) return Promise.resolve();
  info.rest ??= streamInfo(info.url).then((all) => { info.related = all.related; info.lean = false; },
    () => { info.rest = null; });
  return info.rest;
}

function onPlaying() {
  playerMsg(null);
  P.askedAt = 0;
  playsOn();
  if (P.info && !P.viewed) {
    P.viewed = true;
    post('history/viewed', { url: P.info.url, item: P.info.item }).catch(() => {});
  }
  homeReport(P.reported ? 'progress' : 'start');
}

function onTime() {
  if (!P.info || P.video.paused) return;
  const now = Date.now();
  if (now - P.lastSave > 10000) { P.lastSave = now; saveProgress(); }
  if (P.reported && now - P.reportAt > 15000) homeReport('progress');
}

function saveProgress(ms) {
  if (!P.info || !P.viewed || P.info.player.live) return;
  const value = ms ?? Math.floor(P.video.currentTime * 1000);
  if (!(value > 0)) return;
  post('history/progress', { url: P.info.url, item: P.info.item, ms: value }).catch(() => {});
}

function onEnded() {
  if (P.info && P.info.duration > 0) saveProgress(P.info.duration * 1000);
  homeReport('stop');
  if (Q.music && M.repeat === 'one') { P.video.currentTime = 0; P.video.play().catch(() => {}); return; }
  playNext(true);
}

function seekTo(sec) {
  if (!P.active || !P.video) return;
  P.video.currentTime = sec;
  P.video.play().catch(() => {});
  if ($('#player-slot')) $('#main').scrollTo({ top: 0, behavior: 'smooth' });
}

function setMediaSession(info) {
  if (!('mediaSession' in navigator)) return;
  const song = Q.music && Q.items[Q.index] && sameVideo(Q.items[Q.index].url, info.url) ? Q.items[Q.index] : null;
  try {
    navigator.mediaSession.metadata = new MediaMetadata({
      title: song ? songName(song) : info.title, artist: song ? songArtist(song) : info.uploader,
      album: (song && song.song && song.song.album) || SERVICE_NAMES[info.service] || 'NewPipe',
      artwork: info.thumbnail ? [{ src: new URL(img(info.thumbnail), location.href).href, sizes: '1280x720', type: 'image/jpeg' }] : [],
    });
    const ms = navigator.mediaSession;
    ms.setActionHandler('play', () => P.video.play());
    ms.setActionHandler('pause', () => P.video.pause());
    ms.setActionHandler('nexttrack', () => playNext(false));
    ms.setActionHandler('previoustrack', () => playPrevious());
    ms.setActionHandler('seekbackward', () => { P.video.currentTime -= 10; });
    ms.setActionHandler('seekforward', () => { P.video.currentTime += 10; });
  } catch { /* not supported here */ }
}

function dockPlayer(slot) {
  if (!P.box) P.box = $('#player-box');
  P.box.classList.remove('mini');
  slot.append(P.box);
  P.box.hidden = false;
}

function undockPlayer() {
  if (!P.box) return;
  if (!P.active) { P.box.hidden = true; if (P.box.parentElement !== document.body) document.body.append(P.box); return; }
  if (P.box.parentElement !== document.body) document.body.append(P.box);
  P.box.classList.add('mini');
  P.box.hidden = false;
}

async function closePlayer() {
  letGo();
  itPlays();
  saveProgress();
  homeReport('stop');
  P.active = false;
  P.info = null;
  P.loadSeq++;
  filmEnd();
  if (P.player) { try { await P.player.unload(); } catch { /* already empty */ } }
  if (P.box) { P.box.hidden = true; P.box.classList.remove('mini'); }
  emptyQueue();
  if ('mediaSession' in navigator) navigator.mediaSession.metadata = null;
  syncMusic();
}

// ---------------------------------------------------------------- queue

function emptyQueue() { Q.items = []; Q.index = -1; Q.name = ''; Q.music = false; M.radio = null; }

// Whether the queue's next one plays as sound: as chosen for the music, else as this one does.
const soundNext = () => (Q.music ? Q.music === 'sound' : P.audioOnly);

function setQueue(items, current, name = '') {
  Q.music = false;
  M.radio = null;
  Q.items = items.slice();
  Q.index = current ? Q.items.indexOf(current) : 0;
  Q.name = name;
}

function syncQueue(url) {
  if (Q.index >= 0 && Q.items[Q.index] && sameVideo(Q.items[Q.index].url, url)) return;
  const i = Q.items.findIndex((x) => sameVideo(x.url, url));
  if (i >= 0) Q.index = i;
  else emptyQueue();
}

function enqueue(item, next) {
  if (!P.active || !P.info) { playInBackground(item, false); return; }
  if (Q.index < 0) { Q.items = [P.info.item]; Q.index = 0; }
  const at = next ? Q.index + 1 : Q.items.length;
  Q.items.splice(at, 0, item);
  toast(next ? 'Plays next' : 'Added to the queue');
  drawQueue(true);
}

// Move a queued video to another place. The video that is playing keeps playing wherever it
// ends up; what plays after it is whatever follows it in the queue.
function moveInQueue(from, to) {
  if (from === to || from < 0 || to < 0 || from >= Q.items.length || to >= Q.items.length) return;
  const [it] = Q.items.splice(from, 1);
  Q.items.splice(to, 0, it);
  if (Q.index === from) Q.index = to;
  else if (from < Q.index && to >= Q.index) Q.index--;
  else if (from > Q.index && to <= Q.index) Q.index++;
  drawQueue(true);
}

function removeFromQueue(i) {
  if (i === Q.index) return;
  Q.items.splice(i, 1);
  if (i < Q.index) Q.index--;
  drawQueue(true);
}

function queueMenu(i) {
  const last = Q.items.length - 1;
  const playing = i === Q.index;
  return [
    !playing && i !== Q.index + 1 ? { icon: 'queue', label: 'Play next', run: () => moveInQueue(i, i < Q.index ? Q.index : Q.index + 1) } : null,
    i > 0 ? { icon: 'up', label: 'Move up', run: () => moveInQueue(i, i - 1) } : null,
    i < last ? { icon: 'down', label: 'Move down', run: () => moveInQueue(i, i + 1) } : null,
    !playing && i < last ? { icon: 'down', label: 'Move to the end', run: () => moveInQueue(i, last) } : null,
    playing ? null : { icon: 'close', label: 'Remove from queue', run: () => removeFromQueue(i) },
  ].filter(Boolean);
}

function nextItem() {
  if (Q.music) {
    // the songs of the queue (while the internet is out, those on Home Media), then once more from
    // the top when the queue repeats; never a related video
    const after = Q.items.findIndex((x, i) => i > Q.index && playableNow(x));
    const at = after >= 0 || M.repeat !== 'all' ? after : Q.items.findIndex(playableNow);
    return at < 0 ? null : { item: Q.items[at], fromQueue: true, at };
  }
  if (Q.index >= 0 && Q.index + 1 < Q.items.length) return { item: Q.items[Q.index + 1], fromQueue: true };
  if (S.autoplay && P.info) {
    const rel = P.info.related.find((r) => r.type === 'stream' && !isLive(r) && !playedThisSession.has(r.url));
    if (rel) return { item: rel, fromQueue: false };
  }
  return null;
}

// Whether one of the related videos would play next, if they were known.
const relatedNext = () => !!P.info && !!P.info.lean && !Q.music && S.autoplay && !nextItem();

// The video that opened by itself because the one before it ended. If it cannot play (a live
// stream that has not started yet, a removed or private video), the queue moves on to the next
// one instead of stopping on an error.
let autoNext = null;

async function playNext(auto, skipping) {
  if (relatedNext()) {
    const { info } = P;
    await completeInfo(info);
    if (P.info !== info) return;          // something else was started meanwhile
  }
  const n = nextItem();
  if (!n) { if (!auto) toast('Nothing up next'); return; }
  if (n.fromQueue) Q.index = n.at ?? Q.index + 1;
  else emptyQueue();
  autoNext = auto || Q.music ? n.item : null;
  if (location.hash.startsWith('#/watch')) {
    if (Q.music) nextAudioOnly = soundNext();
    const href = watchHref(n.item.url);
    // a skipped video leaves no page behind for Back to return to
    if (skipping && location.hash !== href) { replacingEntry = true; location.replace(href); }
    else go(href);
  } else await playInBackground(n.item, soundNext(), true);
}

function skipUnplayable(url, e) {
  const it = autoNext && sameVideo(autoNext.url, url) ? autoNext : null;
  autoNext = null;
  if (!it || !(e.status === 403 || e.status === 404)) return false;
  playedThisSession.add(it.url); // so autoplay does not pick it again
  if (Q.music && ++M.skipped >= Q.items.length) return false;     // a repeating queue ends here too
  if (!nextItem()) return false;
  toast(`Skipped “${it.title || 'a video'}”: ${e.message}`, 6000);
  playNext(true, true);
  return true;
}

function playPrevious() {
  if (P.video && P.video.currentTime > 5) { P.video.currentTime = 0; return; }
  if (Q.index > 0) {
    Q.index--;
    const it = Q.items[Q.index];
    if (location.hash.startsWith('#/watch')) { if (Q.music) nextAudioOnly = soundNext(); go(watchHref(it.url)); }
    else playInBackground(it, soundNext(), true);
  }
}

// Play without leaving the current page (the small player in the corner).
let nextAudioOnly = null;
async function playInBackground(item, audioOnly, keepQueue) {
  if (location.hash.startsWith('#/watch')) {
    // on a video page: just switch to that video (as audio when asked)
    if (!keepQueue) emptyQueue();
    nextAudioOnly = audioOnly;
    go(watchHref(item.url));
    return;
  }
  if (!keepQueue) { emptyQueue(); Q.items = [item]; Q.index = 0; }
  const wanted = ++P.wanted;
  P.askedAt = performance.now();
  const current = () => wanted === P.wanted && P.active;     // (another one may be picked meanwhile)
  try {
    await ensurePlayer();
    undockPlayer();
    P.active = true;
    P.box.hidden = false;
    P.box.classList.add('mini');
    $('#mini-title').textContent = item.title || 'Loading…';
    playerMsg(h('div', { class: 'spinner' }));
    syncMusic();
    if (Q.music && P.video && !P.video.paused) P.video.pause();     // the song you left is over at once
    startsNow();
    const info = await streamInfo(item.url, false, 'now');
    if (!current()) return;
    const start = Q.music ? 0 : resumePoint(info);                   // songs play from the start
    if (!info.progressMs) resumeToast(info, start);
    await startPlayback(info, { startAt: start, audioOnly });
    syncMusic();
  } catch (e) {
    if (!current() || skipUnplayable(item.url, e)) return;
    if (canGoAround(e.route)) toast(e.message, 15000, { label: 'Use my normal connection', run: () => goAround(() => playInBackground(item, audioOnly, true)) });
    else toast(e.message);
    playerMsg(h('div', { text: e.message }));
  }
}

// ==================================================================== views

const routes = [
  [/^#\/feed(?:\/(\d+))?$/, (c, m) => viewFeed(c, m[1] ? +m[1] : null)],
  [/^#\/trending(?:\/([\w-]+))?$/, (c, m) => viewTrending(c, m[1])],
  [/^#\/subscriptions$/, (c) => viewSubscriptions(c)],
  [/^#\/playlists$/, (c) => viewPlaylists(c)],
  [/^#\/local\/(\d+)$/, (c, m) => viewLocalPlaylist(c, +m[1])],
  [/^#\/history(?:\/(search))?$/, (c, m) => viewHistory(c, m[1])],
  [/^#\/settings$/, (c) => viewSettings(c)],
  [/^#\/downloads$/, (c) => viewDownloads(c)],
  [/^#\/search$/, (c, m, q) => viewSearch(c, q.get('q') || '', q.get('f') || 'all', q.get('s') || 'youtube')],
  [/^#\/music$/, (c) => viewMusic(c)],
  [/^#\/music\/list$/, (c, m, q) => viewMusicList(c, q.get('kind') || 'all', q.get('key') || '')],
  [/^#\/music\/playing$/, (c) => viewNowPlaying(c)],
  [/^#\/home(?:\/(.+))?$/, (c, m) => viewHome(c, m[1] ? decodeURIComponent(m[1]) : null)],
  [/^#\/archive(?:\/(.+))?$/, (c, m) => viewArchive(c, m[1] ? decodeURIComponent(m[1]) : null)],
  [/^#\/saves$/, (c) => viewSaves(c)],
  [/^#\/torrents$/, (c) => viewTorrents(c)],
  [/^#\/torrents\/sources$/, (c) => viewTorrentSources(c)],
  [/^#\/torrents\/rules$/, (c) => viewTorrentRules(c)],
  [/^#\/torrents\/history$/, (c) => viewTorrentHistory(c)],
  [/^#\/watch$/, (c, m, q) => viewWatch(c, q.get('url'), q.get('t'))],
  [/^#\/channel$/, (c, m, q) => viewChannel(c, q.get('url'), q.get('tab'))],
  [/^#\/playlist$/, (c, m, q) => viewRemotePlaylist(c, q.get('url'))],
];

let renderSeq = 0;
const scrollMemory = new Map();
let currentEntry = null;
let entryCount = 0;
// For each history entry: its page and the entry before it, so the mini player can tell how far
// Back the page a video was opened from is. (replacingEntry: the next page takes the current
// one's place in the history instead of following it.)
const pageTrail = new Map();
let replacingEntry = false;
let lastBrowsePage = null;

// Each history entry gets an id in its state: an entry seen before (Back, Forward, or the same
// page drawn again) gets its scroll position back, a new one starts at the top. (The browser's
// popstate event fires for every link click as well, so it cannot tell the two apart.)
async function render(opts = {}) {
  const seq = ++renderSeq;
  closeMenu();
  hideSuggest();
  if (currentEntry) scrollMemory.set(currentEntry, $('#main').scrollTop);
  const hash = location.hash && location.hash !== '#' && location.hash !== '#/' ? location.hash : '#/feed';
  let entry = history.state && history.state.npd;
  const returning = !!entry && !opts.top;
  if (!entry) {
    entry = `${Date.now().toString(36)}-${++entryCount}`;
    history.replaceState({ npd: entry }, '');
    const before = replacingEntry ? (pageTrail.get(currentEntry) || {}).prev : currentEntry;
    pageTrail.set(entry, { hash, prev: before || null });
  } else if (!pageTrail.has(entry)) pageTrail.set(entry, { hash, prev: null });
  replacingEntry = false;
  currentEntry = entry;
  const [path, qs] = hash.split('?');
  const q = new URLSearchParams(qs || '');
  if (path !== '#/watch') { undockPlayer(); lastBrowsePage = hash; }
  else if (P.box && P.box.parentElement !== document.body) document.body.append(P.box); // keep playing while the page is rebuilt
  syncMusic();
  const view = $('#view');
  view.replaceChildren();
  $('#main').scrollTop = 0;
  markNav();
  document.title = 'NewPipe';
  if (path !== '#/search') $('#search-input').value = '';
  searchPlaceholder(hash);
  const ctx = { view, alive: () => seq === renderSeq, rerender: () => { if (seq === renderSeq) render(); } };
  const route = routes.find(([re]) => re.test(path));
  if (!route) { view.append(errorCard({ message: 'That page does not exist.', status: 404 })); return; }
  view.append(spinner());
  try {
    await route[1](ctx, path.match(route[0]), q);
  } catch (e) {
    if (!ctx.alive()) return;
    console.error(e);
    $$('.loading', view).forEach((x) => x.remove());
    view.append(errorCard(e, ctx.rerender));
  }
  if (ctx.alive()) {
    $$(':scope > .loading', view).forEach((x) => x.remove());
    const y = scrollMemory.get(entry);
    if (y && returning) $('#main').scrollTop = y;
  }
}
window.addEventListener('hashchange', () => render());

function mount(ctx, ...els) {
  if (!ctx.alive()) return false;
  $$(':scope > .loading', ctx.view).forEach((x) => x.remove());
  ctx.view.append(...els.flat().filter((x) => x != null && x !== false));
  return true;
}

// ---------------------------------------------------------------- What's New

async function viewFeed(ctx, groupId) {
  const group = GROUPS.find((g) => g.uid === groupId);
  const hide = !!S.feedHideWatched;
  const noShorts = !!S.feedHideShorts;
  const filters = { hideWatched: hide ? 1 : 0, hideShorts: noShorts ? 1 : 0 };
  const data = await api('feed', { group: groupId, limit: 60, offset: 0, ...filters });
  const st = data.status;
  const items = data.items;
  const head = h('div', { class: 'page-head' },
    h('h1', { text: group ? group.name : "What's New" }),
    h('label', { class: 'switch' }, h('input', { type: 'checkbox', checked: noShorts, onchange: (e) => { setSetting('feedHideShorts', e.target.checked).then(ctx.rerender); } }), 'Hide Shorts'),
    h('label', { class: 'switch' }, h('input', { type: 'checkbox', checked: hide, onchange: (e) => { setSetting('feedHideWatched', e.target.checked).then(ctx.rerender); } }), 'Hide watched'),
    h('button', { class: 'btn', onclick: () => refreshFeed(groupId) }, icon('refresh', 'i sm'), st.running ? `Updating ${st.done}/${st.total}…` : 'Refresh'));
  const chips = h('div', { class: 'chips' },
    h('a', { class: 'chip' + (groupId == null ? ' on' : ''), href: '#/feed' }, 'All'),
    GROUPS.map((g) => h('a', { class: 'chip' + (g.uid === groupId ? ' on' : ''), href: '#/feed/' + g.uid }, g.name)));
  const when = st.lastUpdated ? `Updated ${fmtAgo(st.lastUpdated)}` : 'Not updated yet';
  const status = h('div', { class: 'muted', style: { margin: '-6px 0 16px', fontSize: '13px' } },
    when, st.failed ? ` · ${st.failed} channel${st.failed === 1 ? '' : 's'} could not be read` : '');
  if (!items.length) {
    const subs = await api('subscriptions');
    if (!ctx.alive()) return;
    const empty = subs.length
      ? h('div', { class: 'empty' }, hide || noShorts ? 'Nothing to show with these filters.' : 'No new videos yet.', h('br'),
        h('button', { class: 'btn', onclick: () => refreshFeed(groupId) }, icon('refresh', 'i sm'), 'Check for new videos'))
      : h('div', { class: 'empty' }, 'No subscriptions yet.', h('br'),
        'Bring over everything from NewPipe on your phone (Settings → Backup and restore → Export database), or search for channels and subscribe.', h('br'),
        h('a', { class: 'btn red', href: '#/settings' }, icon('upload', 'i sm'), 'Import a NewPipe backup'));
    mount(ctx, head, GROUPS.length ? chips : null, status, empty);
    return;
  }
  const grid = h('div', { class: 'grid' });
  const all = items.slice();
  const ctxItem = { list: all, queueName: group ? group.name : "What's New" };
  for (const it of items) grid.append(streamCard(it, ctxItem));
  if (!mount(ctx, head, GROUPS.length ? chips : null, status, grid)) return;
  pager(grid, grid, items.length === 60 ? 60 : null, async (offset) => {
    const r = await api('feed', { group: groupId, limit: 60, offset, ...filters });
    all.push(...r.items);
    return { items: r.items, next: r.items.length === 60 ? offset + 60 : null };
  }, (it) => streamCard(it, ctxItem));
}

let feedPoll = null;
async function refreshFeed(groupId) {
  try {
    await post('feed/refresh', { group: groupId == null ? '' : String(groupId) });
    toast('Checking your channels for new videos…');
    watchFeed();
  } catch (e) { toast(e.message); }
}

const onFeedPage = () => location.hash.startsWith('#/feed') || location.hash === '' || location.hash === '#/';

function watchFeed() {
  if (feedPoll) return;
  feedPoll = true; // set before the first answer, so a second call does not start a second watcher
  const el = $('#feed-progress');
  let sawRunning = false;
  const tick = async () => {
    let st;
    try { st = await api('feed/status'); } catch { st = { running: false }; }
    if (st.running) {
      sawRunning = true;
      el.hidden = false;
      el.textContent = st.total ? `Updating feed ${st.done}/${st.total}` : 'Updating feed…';
      feedPoll = setTimeout(tick, 1000);
    } else {
      el.hidden = true;
      feedPoll = null;
      // Show the new videos only when a refresh actually ran, and do not yank someone who has
      // scrolled down the list back to the top: offer it instead.
      if (!sawRunning || !onFeedPage()) return;
      if ($('#main').scrollTop < 200 && !modalCount) render();
      else toast('New videos are in', 8000, { label: 'Show', run: () => { if (onFeedPage()) render({ top: true }); } });
    }
  };
  tick();
}

// ---------------------------------------------------------------- Trending

// YouTube retired its general Trending page in 2025; the topic pages still work.
const KIOSK_NAMES = {
  trending_podcasts_episodes: 'Podcasts', live: 'Live', trending_gaming: 'Gaming',
  trending_music: 'Music', trending_movies_and_shows: 'Movies & shows',
};

async function viewTrending(ctx, id) {
  const order = Object.keys(KIOSK_NAMES);
  const kiosks = (await api('kiosks')).filter((k) => KIOSK_NAMES[k.id]);
  kiosks.sort((a, b) => order.indexOf(a.id) - order.indexOf(b.id));
  if (!kiosks.length) { mount(ctx, h('div', { class: 'empty', text: 'YouTube offers no trending lists right now.' })); return; }
  const chosen = id || kiosks[0].id;
  const chips = h('div', { class: 'chips' }, kiosks.map((k) =>
    h('a', { class: 'chip' + (k.id === chosen ? ' on' : ''), href: '#/trending/' + k.id }, KIOSK_NAMES[k.id] || k.id)));
  mount(ctx, h('div', { class: 'page-head' }, h('h1', { text: 'Trending' })), chips, spinner());
  let data;
  try { data = await api('kiosk', { id: chosen }); } catch (e) {
    if (!ctx.alive()) return;
    $$('.loading', ctx.view).forEach((x) => x.remove());
    ctx.view.append(errorCard(e, ctx.rerender));
    return;
  }
  if (!ctx.alive()) return;
  $$('.loading', ctx.view).forEach((x) => x.remove());
  const grid = h('div', { class: 'grid' });
  const list = data.items.slice();
  const itemCtx = { grid: true, list, queueName: KIOSK_NAMES[chosen] };
  for (const it of data.items) grid.append(anyItem(it, itemCtx));
  ctx.view.append(data.items.length ? grid : h('div', { class: 'empty', text: 'YouTube shows nothing in this list right now. Try another one.' }));
  pager(grid, grid, data.next, (p) => api('more', { page: p }).then((r) => { list.push(...r.items); return r; }),
    (it) => anyItem(it, itemCtx));
}

// ---------------------------------------------------------------- Home Media, Internet Archive

// One category of a service (YouTube's Trending, Home Media's Movies, the Archive's Audiobooks):
// a grid that loads more as you scroll, played as a queue when you click a video.
async function kioskGrid(ctx, service, id, name, empty) {
  let data;
  try { data = await api('kiosk', { id, service: service === 'youtube' ? null : service }); } catch (e) {
    if (!ctx.alive()) return;
    $$('.loading', ctx.view).forEach((x) => x.remove());
    ctx.view.append(errorCard(e, ctx.rerender));
    return;
  }
  if (!ctx.alive()) return;
  $$('.loading', ctx.view).forEach((x) => x.remove());
  const grid = h('div', { class: 'grid' });
  const list = data.items.slice();
  // Home Media's and the Archive's films play on their own (as on the phone): "Up next" is
  // then the next episode, lesson or song, not the next film in the list
  const itemCtx = service === 'youtube' ? { grid: true, list, queueName: name } : { grid: true };
  for (const it of data.items) { const el = anyItem(it, itemCtx); if (el) grid.append(el); }
  ctx.view.append(data.items.length ? grid : h('div', { class: 'empty', text: empty }));
  pager(grid, grid, data.next, (p) => api('more', { page: p }).then((r) => { list.push(...r.items); return r; }),
    (it) => anyItem(it, itemCtx));
}

// Home Media: the family's movies, shows, courses and music on their Jellyfin server, sorted the
// NewPipe way, as NewPipe Sync shows them on the phone.
async function viewHome(ctx, kiosk) {
  HM = await api('home');
  if (!HM.signedIn) { mount(ctx, homeSignIn(ctx.rerender)); return; }
  const kiosks = await api('kiosks', { service: 'home' });
  const chosen = kiosk && kiosks.some((k) => k.id === kiosk) ? kiosk : (kiosks[0] && kiosks[0].id);
  const head = h('div', { class: 'page-head' }, h('h1', { text: 'Home Media' }),
    h('a', { class: 'btn ghost', href: '#/saves' }, icon('saveHome', 'i sm'), 'Saving to Home Media'));
  const chips = h('div', { class: 'chips' }, kiosks.map((k) =>
    h('a', { class: 'chip' + (k.id === chosen ? ' on' : ''), href: '#/home/' + enc(k.id) }, k.id)));
  const tools = h('div', { class: 'chips movie-tools' });
  mount(ctx, head, chips, chosen === 'Movies' ? tools : null, spinner());
  document.title = 'Home Media — NewPipe';
  await kioskGrid(ctx, 'home', chosen, chosen, chosen === 'Continue watching'
    ? 'Nothing started and left part-way, here or on another device.' : 'Nothing here yet.');
  if (chosen === 'Movies' && ctx.alive()) drawMovieTools(ctx, tools);
  post('home/speed').catch(() => {});      // how fast the server is from here, for films to start in the right quality
}

// Movies, as on the phone: a category (All movies, Kids & family, each genre the movies have,
// with counts) and an order (A–Z with each series together, Recently added, Year, Rating).
async function drawMovieTools(ctx, tools) {
  let mv;
  try { mv = await api('home/movies'); } catch { return; }
  if (!ctx.alive()) return;
  const set = async (change) => {
    try { await post('home/movies', change); } catch (e) { toast(e.message); return; }
    ctx.rerender();
  };
  tools.replaceChildren(
    h('button', { class: 'chip', onclick: (e) => openMenu(e.currentTarget, mv.categories.length ? mv.categories.map((c) => ({
      icon: c.id === mv.category ? 'check' : null, label: `${c.label} (${c.count})`, run: () => set({ category: c.id }) }))
      : [{ label: 'Movies hasn’t loaded yet. Try again in a moment.', run: () => {} }]) }, `Category: ${mv.categoryLabel}`),
    h('button', { class: 'chip', onclick: (e) => openMenu(e.currentTarget, mv.sorts.map((o) => ({
      icon: o.id === mv.sort ? 'check' : null, label: o.label, run: () => set({ sort: o.id }) }))) }, `Sort: ${mv.sortLabel}`));
  if (mv.category) $('h1', ctx.view).textContent = `Home Media · ${mv.categoryLabel}`;
}

// The Internet Archive: public-domain films, TV, cartoons, LibriVox audiobooks and old-time
// radio, played straight from archive.org.
async function viewArchive(ctx, kiosk) {
  const kiosks = await api('kiosks', { service: 'archive' });
  const chosen = kiosk && kiosks.some((k) => k.id === kiosk) ? kiosk : kiosks[0].id;
  const head = h('div', { class: 'page-head' }, h('h1', { text: 'Internet Archive' }));
  const note = h('div', { class: 'muted', style: { margin: '-6px 0 12px' }, text: 'Public-domain films, TV, cartoons, audiobooks and old-time radio, played straight from archive.org.' });
  const chips = h('div', { class: 'chips' }, kiosks.map((k) =>
    h('a', { class: 'chip' + (k.id === chosen ? ' on' : ''), href: '#/archive/' + enc(k.id) }, k.id)));
  mount(ctx, head, note, chips, spinner());
  document.title = 'Internet Archive — NewPipe';
  await kioskGrid(ctx, 'archive', chosen, chosen, 'archive.org shows nothing in this list right now. Try another one.');
}

function homeSignIn(after) {
  return h('div', { class: 'home-signin' },
    icon('movie', 'i big'),
    h('h2', { text: 'Your movies, shows, courses and music' }),
    h('div', { class: 'muted', text: `Home Media is the family’s Jellyfin server, as NewPipe Sync shows it on the phone. Sign in once on ${here()}; it finds the server on your home Wi-Fi by itself.` }),
    h('div', { class: 'actions' },
      h('button', { class: 'btn red', onclick: () => homeCodeDialog(after) }, 'Sign in with a code'),
      h('button', { class: 'btn', onclick: () => homePasswordDialog(after) }, 'Sign in with a password')));
}

// Quick Connect, as on the phone: this Mac shows a code; a Jellyfin app that is signed in
// approves it (Settings → Quick Connect), and this Mac is signed in as that person.
async function homeCodeDialog(after) {
  const body = h('div', {}, h('div', { class: 'spinner', style: { margin: '20px auto' } }));
  let done = false;
  const m = modal({ title: 'Sign in to Home Media', body, buttons: [{ label: 'Cancel', cls: 'ghost' }],
    onclose: () => { if (!done) { done = true; post('home/code/cancel').catch(() => {}); } } });
  let st;
  try { st = await post('home/code'); } catch (e) { body.replaceChildren(h('div', { text: e.message })); return; }
  body.replaceChildren(
    h('div', { class: 'muted', text: 'On a device where Jellyfin is signed in (the Jellyfin app on your phone or TV, or Jellyfin’s web page), open Settings → Quick Connect and type this code:' }),
    h('div', { class: 'code-big', text: st.code }),
    h('div', { class: 'muted', text: 'Waiting for it to be approved…' }));
  const poll = async () => {
    if (done) return;
    try {
      const r = await api('home/code/poll');
      if (r.signedIn) {
        done = true;
        m.close();
        toast('Signed in to Home Media' + (r.user ? ` as ${r.user}` : ''));
        await refreshNav();
        if (after) after();
        return;
      }
      if (r.expired) { body.replaceChildren(h('div', { text: 'The code ran out. Close this and try again.' })); done = true; return; }
    } catch (e) { /* the server may be busy: ask again */ }
    setTimeout(poll, 2000);
  };
  setTimeout(poll, 2000);
}

async function homePasswordDialog(after) {
  const user = h('input', { type: 'text', placeholder: 'User name', autocomplete: 'username' });
  const pass = h('input', { type: 'password', placeholder: 'Password', autocomplete: 'current-password', style: { marginTop: '8px' } });
  const msg = h('div', { class: 'muted', style: { marginTop: '8px' } });
  modal({ title: 'Sign in to Home Media', body: [h('div', { class: 'muted', style: { marginBottom: '10px' }, text: `Your Jellyfin user name and password. Only the sign-in it gives back is kept on ${here()}, not the password.` }), user, pass, msg],
    buttons: [{ label: 'Cancel', cls: 'ghost' }, { label: 'Sign in', cls: 'primary', onclick: async (close) => {
      msg.textContent = 'Signing in…';
      try {
        const r = await post('home/signin', { user: user.value, password: pass.value });
        close();
        toast('Signed in to Home Media' + (r.user ? ` as ${r.user}` : ''));
        await refreshNav();
        if (after) after();
      } catch (e) { msg.textContent = e.message; }
    } }] });
  setTimeout(() => user.focus(), 50);
}

// Save to Home Media, as on the phone: the laptop downloads it and files it (a video, a song or
// an audiobook; a whole YouTube playlist as songs or videos; a torrent also as an ebook or files).
async function saveToHomeDialog(url, title, playlist, sound) {
  if (!HM.signedIn) { toast('Sign in to Home Media first: Settings → Home Media', 5000, { label: 'Settings', run: () => go('#/settings') }); return; }
  let c;
  try { c = await api('home/save/choices', { url, playlist: playlist ? 1 : null, sound: sound ? 1 : null }); } catch (e) { toast(e.message); return; }
  let kind = c.kinds[0].kind;
  const body = h('div', {},
    h('div', { class: 'muted', style: { marginBottom: '10px' }, text: title || url }),
    c.kinds.map((k, i) => h('label', { class: 'pick' },
      h('input', { type: 'radio', name: 'savekind', checked: i === 0, onchange: () => { kind = k.kind; } }), h('span', { class: 'n', text: k.label }))),
    h('div', { class: 'muted', style: { marginTop: '10px', fontSize: '12px' }, text: 'The laptop downloads it and files it in Home Media. If the server can’t be reached now, it goes as soon as it can.' }));
  modal({ title: playlist ? 'Save the whole playlist to Home Media' : 'Save to Home Media', body, buttons: [
    { label: 'Cancel', cls: 'ghost' },
    { label: 'Save', cls: 'primary', onclick: async (close) => {
      try {
        await post('home/save', { url, kind, title, playlist: !!playlist });
        close();
        toast(`Saving “${title || 'it'}” to Home Media`, 5000, { label: 'Show', run: () => go('#/saves') });
        if (!HM.signedIn) return;
        refreshNav();
      } catch (e) { toast(e.message); }
    } }] });
}

// Saving to Home Media: each save with a bar, as on the phone (NewPipe Sync's own rows): still on
// this Mac, sent, in the laptop's queue, downloading, then saved or failed. Saves made on the
// phone show too. Looks again every 4 s while open.
async function viewSaves(ctx) {
  HM = await api('home');
  const head = h('div', { class: 'page-head' }, h('h1', { text: 'Saving to Home Media' }));
  if (!HM.signedIn) { mount(ctx, head, homeSignIn(ctx.rerender)); return; }
  const note = h('div', { class: 'muted', style: { margin: '-6px 0 14px' }, text: 'Videos, songs, playlists and torrents saved to Home Media, here or on the phone. The laptop downloads them; this page looks again every few seconds.' });
  const list = h('div', { class: 'saves' }, spinner());
  mount(ctx, head, note, list);
  document.title = 'Saving to Home Media — NewPipe';
  let first = true;
  const act = async (fn) => { try { await fn(); } catch (e) { toast(e.message); } tick(true); };
  const button = (e) => {
    const b = (label, cls, run) => h('button', { class: 'btn ' + cls, onclick: () => act(run) }, label);
    if (e.late && (e.pending === 'move' || e.move)) return b('Ask again', '', () => post('home/move/again', { id: e.id }));
    if (e.late && e.pending) return b('Ask again', '', () => post('home/saves/command', { action: e.pending, target: e.id }));
    if (e.pending) return null;
    if (e.move) return e.active ? null : b('Take off the list', 'ghost', () => post('home/saves/hide', { id: e.id }));
    if (e.phase === 'ON_PHONE') return b('Don’t send', 'ghost', () => post('home/saves/dontsend', { id: e.id }));
    if (e.active) {
      return b('Stop', 'ghost', async () => {
        if (await confirmBox('Stop this save?', e.playlist ? 'The laptop stops downloading this playlist. The videos it already saved stay.'
          : 'The laptop stops downloading it and deletes what it got so far.', 'Stop', true)) await post('home/saves/command', { action: 'stop', target: e.id });
      });
    }
    if (e.phase === 'DONE' || e.phase === 'FAILED') {
      return b('Delete', 'ghost', async () => {
        if (await confirmBox('Delete it from Home Media?', e.phase === 'DONE' ? (e.playlist ? 'The laptop deletes the playlist and its folder from Home Media, on every device.'
          : 'The laptop deletes its files from Home Media, on every device.') : 'The laptop deletes what it had downloaded.', 'Delete', true)) await post('home/saves/command', { action: 'delete', target: e.id });
      });
    }
    return b('Take off the list', 'ghost', () => post('home/saves/hide', { id: e.id }));
  };
  const row = (e) => {
    const pct = e.fraction >= 0 ? Math.round(e.fraction * 100) : null;
    return h('div', { class: 'save-row ' + e.phase.toLowerCase() },
      h('div', { class: 'text' },
        h('div', { class: 'title', text: e.title }),
        h('div', { class: 'meta', text: e.where + (e.playlist ? ' · whole playlist' : '') }),
        e.busy || e.phase === 'DONE' ? h('div', { class: 'save-bar' + (pct == null ? ' moving' : '') }, h('div', { style: { width: (pct == null ? 30 : pct) + '%' } })) : null,
        h('div', { class: 'meta line', text: e.line })),
      h('div', { class: 'save-act' }, button(e),
        !e.busy && !e.move && e.phase !== 'ON_PHONE' && (e.phase === 'DONE' || e.phase === 'FAILED')
          ? h('button', { class: 'icon-btn', title: 'More', onclick: (ev) => openMenu(ev.currentTarget, [
            // a torrent of films saved as Video, say: all of it goes to the right place
            e.phase === 'DONE' && !e.playlist && placeOfWhere(e.where) ? { icon: 'folder', label: 'Move it to Movies, Shows or Saved videos…', run: () => moveSaveDialog(e) } : null,
            { icon: 'close', label: 'Take off this list (here only)', run: () => act(() => post('home/saves/hide', { id: e.id })) }]) }, icon('more')) : null));
  };
  const moveSaveDialog = (e) => {
    const now = placeOfWhere(e.where);
    const m = modal({ title: `Move all of “${e.title}” to…`, body: h('div', {}, PLACES.filter((p) => p[0] !== now).map((p) => h('div', { class: 'pick', onclick: () => {
      m.close();
      act(() => post('home/move/save', { request: e.id, to: p[0] }));
      toast(`Asked the laptop to move it to ${p[1]}.`);
    } }, h('span', { class: 'n' }, h('b', { text: p[1] }), ' — ' + p[2])))), buttons: [{ label: 'Cancel', cls: 'ghost' }] });
  };
  let timer = null;
  async function tick(now) {
    clearTimeout(timer);
    if (!ctx.alive()) return;
    try {
      const d = await api('home/saves', { send: first || now ? 1 : null });
      first = false;
      if (!ctx.alive()) return;
      list.replaceChildren(...(d.error ? [h('div', { class: 'muted', style: { marginBottom: '10px' }, text: d.error })] : []),
        ...(d.rows.length ? d.rows.map(row) : [h('div', { class: 'empty', text: 'Nothing saved lately. Use “Save to Home” on a YouTube or Internet Archive video, a YouTube playlist, or paste a magnet link into the search box.' })]));
    } catch (e) {
      if (ctx.alive()) list.replaceChildren(errorCard(e, () => tick(true)));
    }
    if (ctx.alive()) timer = setTimeout(tick, 4000);
  }
  tick(true);
}

// ---------------------------------------------------------------- Putting a Home Media video where it belongs

// As on the phone (LibraryMenu): move a video to Movies, Shows or Saved videos (the laptop moves
// the file; Saving to Home Media shows how it went), add it to one of the server's playlists or
// movie series (or a new one), or take it out of the one it is in.
const PLACES = [['movie', 'Movies', 'a film: the server finds its poster, year and series'], ['show', 'Shows', 'an episode of a TV show'], ['video', 'Saved videos', 'anything else']];
const placeOfWhere = (where) => (PLACES.find((p) => `Home Media › ${p[1]}` === where) || [])[0] || null;

function homeLibraryMenu(it, listCtx) {
  if (!HM.signedIn || serviceOf(it.url) !== 'home' || it.type === 'playlist') return [];
  return [
    it.streamType === 'AUDIO_STREAM' ? null : { icon: 'folder', label: 'Move to Movies, Shows or Saved videos…', run: () => homeMoveDialog(it) },
    { icon: 'playlistAdd', label: 'Add to a Home Media playlist or series…', run: () => homeAddDialog(it) },
    listCtx && listCtx.canTakeOut ? { icon: 'close', label: `Remove from this ${listCtx.listKind}`, run: () => homeTakeOut(it, listCtx) } : null,
  ];
}

async function homeMoveDialog(it) {
  let item;
  try { item = await api('home/item', { url: it.url }); } catch (e) { toast(e.message); return; }
  if (item.isSound) { modal({ title: 'Songs stay in Music', body: h('div', { text: 'Only videos can be moved between Movies, Shows and Saved videos.' }), buttons: [{ label: 'OK', cls: 'primary' }] }); return; }
  const now = item.isMovie ? 'movie' : item.isEpisode ? 'show' : item.saved ? 'video' : '';
  const choices = PLACES.filter((p) => p[0] !== now);
  const m = modal({ title: `Move “${item.name}” to…`, body: h('div', {}, choices.map((p) => h('div', { class: 'pick', onclick: () => { m.close(); askPlace(p[0]); } },
    h('span', { class: 'n' }, h('b', { text: p[1] }), ' — ' + p[2])))), buttons: [{ label: 'Cancel', cls: 'ghost' }] });
  const send = async (to, title, year, season, episode, nameWithYear) => {
    try {
      await post('home/move', { url: it.url, to, name: item.name, title, year, season, episode, nameWithYear });
      toast(`Asked the laptop to move it to ${PLACES.find((p) => p[0] === to)[1]}. It takes a minute or two; Saving to Home Media shows how it went.`, 7000, { label: 'Show', run: () => go('#/saves') });
    } catch (e) { toast(e.message); }
  };
  function askPlace(to) {
    if (to === 'video') { send('video', '', 0, 0, 0); return; }
    const field = (label, control) => h('label', { class: 'dl-field' }, h('span', { text: label }), control);
    if (to === 'movie') {
      const name = h('input', { type: 'text', value: item.movieName });
      modal({ title: 'Move to Movies', body: [h('div', { class: 'muted', style: { marginBottom: '8px' }, text: 'Its name as a movie database lists it, with the year in brackets if you know it. The server looks up its poster, genres and series by this.' }), field('Name (Year)', name)],
        buttons: [{ label: 'Cancel', cls: 'ghost' }, { label: 'Move', cls: 'primary', onclick: (close) => {
          const typed = name.value.trim();
          close();
          send('movie', '', 0, 0, 0, typed);
        } }] });
      return;
    }
    const show = h('input', { type: 'text', placeholder: 'The show’s name' });
    const season = h('input', { type: 'number', min: 0, placeholder: 'Season' });
    const episode = h('input', { type: 'number', min: 0, placeholder: 'Episode' });
    modal({ title: 'Move to Shows', body: [h('div', { class: 'muted', style: { marginBottom: '8px' }, text: 'Which show is it an episode of? With the season and episode number the server puts it in order; leave them empty if you don’t know.' }),
      field('The show’s name', show), field('Season (a number)', season), field('Episode (a number)', episode)],
    buttons: [{ label: 'Cancel', cls: 'ghost' }, { label: 'Move', cls: 'primary', onclick: (close) => {
      if (!show.value.trim()) { show.focus(); toast('The show’s name is needed'); return; }
      close();
      send('show', show.value.trim(), 0, +season.value || 0, +episode.value || 0);
    } }] });
  }
}

async function homeAddDialog(it) {
  let data;
  try { data = await api('home/shelves', { url: it.url }); } catch (e) { toast(e.message); return; }
  const add = async (shelf) => {
    try { const r = await post('home/shelves/add', { url: it.url, shelf: shelf.id }); toast(r.added ? `Added to ${shelf.name}.` : `It is already in ${shelf.name}.`); } catch (e) { toast(e.message); }
  };
  const askNew = async (series) => {
    const name = await promptBox(series ? 'New movie series: its name' : 'New playlist: its name', '', 'Make it');
    if (!name) return;
    try {
      const r = await post('home/shelves/new', { url: it.url, series, name });
      toast(r.existing ? (r.added ? `Added to ${r.name}.` : `It is already in ${r.name}.`) : `Made the ${series ? 'movie series' : 'playlist'} ${r.name}, with this in it.`, 6000);
    } catch (e) { toast(e.message); }
  };
  const m = modal({ title: `Add “${data.item.name}” to…`, body: h('div', {},
    data.shelves.map((sh) => h('div', { class: 'pick', onclick: () => { m.close(); add(sh); } },
      h('span', { class: 'n', text: (sh.series ? 'Series: ' : 'Playlist: ') + sh.name }), sh.count >= 0 ? h('span', { class: 'muted', text: String(sh.count) }) : null)),
    h('div', { class: 'pick', onclick: () => { m.close(); askNew(false); } }, icon('add', 'i sm'), h('span', { class: 'n', text: 'New playlist…' })),
    data.item.isMovie ? h('div', { class: 'pick', onclick: () => { m.close(); askNew(true); } }, icon('add', 'i sm'), h('span', { class: 'n', text: 'New movie series…' })) : null,
    h('div', { class: 'muted', style: { marginTop: '8px', fontSize: '12px' }, text: data.item.isMovie ? 'A movie series is one row in Movies that opens its films in the order they came out; it shows once it has two films.' : 'A playlist plays in the order you add to it; it shows in Home Media → Playlists.' })),
  buttons: [{ label: 'Cancel', cls: 'ghost' }] });
}

async function homeTakeOut(it, listCtx) {
  if (!await confirmBox(`Remove “${it.title}” from this ${listCtx.listKind}?`, `It stays in Home Media; only this ${listCtx.listKind} loses it.`, 'Remove', true)) return;
  try {
    const r = await post('home/shelves/remove', { list: listCtx.listUrl, url: it.url });
    toast(r.removed ? `Removed from this ${listCtx.listKind}.` : `It wasn’t in this ${listCtx.listKind} any more.`);
    if (listCtx.after) listCtx.after();
  } catch (e) { toast(e.message); }
}

// ---------------------------------------------------------------- Find torrents

// Find torrents, as on the phone: Torrent Finder inside NewPipe, with Home Media in qBittorrent's
// place. One name or a list (one per line, or a .txt/.csv file: its first column); every source
// that is on is searched; results are ranked by how many of your words are in the name,
// preferred words and seeders. Pick one to save it to Home Media (the laptop downloads it).
const TF = { job: null, text: '', auto: false, ticked: new Set(), timer: null };

function torrentLinks() {
  return h('div', { class: 'tf-links' },
    h('a', { class: 'btn ghost', href: '#/torrents/sources' }, 'Sources'),
    h('a', { class: 'btn ghost', href: '#/torrents/rules' }, 'Picking the best match'),
    h('a', { class: 'btn ghost', href: '#/torrents/history' }, 'Saved torrents'),
    h('a', { class: 'btn ghost', href: '#/saves' }, icon('saveHome', 'i sm'), 'Saving to Home Media'));
}

async function pickTorrentKind(title) {
  const k = await api('torrents/kinds');
  return new Promise((resolve) => {
    let kind = k.kinds[0].kind;
    let done = false;
    const body = h('div', {}, k.kinds.map((x, i) => h('label', { class: 'pick' },
      h('input', { type: 'radio', name: 'tkind', checked: i === 0, onchange: () => { kind = x.kind; } }), h('span', { class: 'n', text: x.label }))));
    modal({ title, body, onclose: () => { if (!done) resolve(null); },
      buttons: [{ label: 'Cancel', cls: 'ghost' }, { label: 'Save', cls: 'primary', onclick: (close) => { done = true; close(); resolve(kind); } }] });
  });
}

async function viewTorrents(ctx) {
  HM = await api('home');
  const src = await api('torrents/sources');
  const on = src.sources.filter((x) => x.enabled);
  document.title = 'Find torrents — NewPipe';
  const text = h('textarea', { class: 'tf-input', rows: 4, placeholder: 'What to look for: one name, or a list (one per line)', spellcheck: 'false' });
  text.value = TF.text;
  const auto = h('input', { type: 'checkbox', checked: TF.auto });
  const file = h('input', { type: 'file', accept: '.txt,.csv,text/plain,text/csv', style: { display: 'none' } });
  file.addEventListener('change', async () => {
    const f = file.files[0];
    if (!f) return;
    const csv = /\.csv$/i.test(f.name) || f.type === 'text/csv';
    const lines = (await f.text()).split(/\r?\n/).map((l) => (csv ? firstColumn(l) : l).trim()).filter(Boolean);
    text.value = lines.join('\n');
    toast(`${lines.length} item${lines.length === 1 ? '' : 's'} loaded. Press Search.`);
    file.value = '';
  });
  const results = h('div', { class: 'tf-results' });
  const search = async () => {
    TF.text = text.value;
    TF.auto = auto.checked;
    if (!text.value.trim()) { toast('Type what to look for first'); return; }
    let kind = null;
    if (auto.checked) {
      if (!HM.signedIn) { toast('Sign in to Home Media first: Settings → Home Media', 5000, { label: 'Settings', run: () => go('#/settings') }); return; }
      kind = await pickTorrentKind('Save the best matches as');
      if (!kind) return;
    }
    if (TF.job && TF.job.state === 'running') post('torrents/cancel', { id: TF.job.id }).catch(() => {});
    try {
      TF.job = await post('torrents/search', { text: text.value, auto: kind });
      TF.ticked = new Set();
      preTick(TF.job);
      drawTorrentJob(results, ctx);
      watchTorrentJob(results, ctx);
    } catch (e) { toast(e.message); }
  };
  text.addEventListener('keydown', (e) => { if (e.key === 'Enter' && (e.metaKey || e.ctrlKey)) { e.preventDefault(); search(); } });
  mount(ctx,
    h('div', { class: 'page-head' }, h('h1', { text: 'Find torrents' })),
    h('div', { class: 'muted', style: { margin: '-6px 0 12px', maxWidth: '820px' }, text: `What you pick is saved to Home Media, and the laptop downloads it. Searching ${on.length ? on.map((x) => x.displayName).join(', ') : 'nothing: turn on a source first (Sources)'}.` }),
    torrentLinks(),
    h('div', { class: 'tf-form' }, text,
      h('div', { class: 'tf-bar' },
        h('button', { class: 'btn ghost', onclick: () => file.click() }, icon('folder', 'i sm'), 'Open a list…'), file,
        h('label', { class: 'switch', title: 'Works through the whole list and saves each one’s best match, skipping what was saved before' }, auto, 'Save the best match by itself'),
        h('span', { style: { flex: 1 } }),
        h('button', { class: 'btn red', onclick: search }, icon('search', 'i sm'), 'Search'))),
    results);
  if (TF.job) {
    try { TF.job = await api('torrents/job', { id: TF.job.id }); } catch { TF.job = null; }
    if (TF.job && ctx.alive()) { drawTorrentJob(results, ctx); watchTorrentJob(results, ctx); }
  }
}

// A CSV line's first column, as the phone reads it ("a, b" in quotes stays one; "" is a quote).
function firstColumn(line) {
  const s = line.replace(/^\uFEFF/, '');
  if (!s.startsWith('"')) { const comma = s.indexOf(','); return comma < 0 ? s : s.slice(0, comma); }
  let out = '';
  for (let i = 1; i < s.length; i++) {
    if (s[i] === '"') { if (s[i + 1] === '"') { out += '"'; i++; } else break; } else out += s[i];
  }
  return out;
}

// On a list, the best match of each is ticked, ready for "Save ticked" (not what was saved before).
function preTick(job) {
  if (!job || job.auto || job.items.length < 2) return;
  job.items.forEach((it, i) => {
    if (it.state !== 'done' || TF.ticked.has(`${i}:pre`)) return;
    const k = it.results.findIndex((r) => r.eligible && !r.seen);
    if (k >= 0) TF.ticked.add(`${i}:${k}`);
    TF.ticked.add(`${i}:pre`);
  });
}

function watchTorrentJob(box, ctx) {
  clearTimeout(TF.timer);
  if (!TF.job || TF.job.state !== 'running') return;
  TF.timer = setTimeout(async () => {
    if (!ctx.alive() || !TF.job) return;
    try { TF.job = await api('torrents/job', { id: TF.job.id }); } catch { return; }
    if (!ctx.alive()) return;
    preTick(TF.job);
    drawTorrentJob(box, ctx);
    watchTorrentJob(box, ctx);
  }, 1000);
}

function torrentDetails(r) {
  return [r.sizeText, r.seeders != null ? `${r.seeders} seeder${r.seeders === 1 ? '' : 's'}` : (r.webseed ? 'always seeded' : null),
    r.leechers != null ? `${r.leechers} leeching` : null, r.source || null, `${Math.round((r.match || 0) * 100)}% of your words`].filter(Boolean).join(' · ');
}

async function saveTorrents(picks, kind) {
  try {
    const out = await post('torrents/pick', { job: TF.job.id, picks, kind });
    TF.job = out.job;
    if (out.problems.length) toast(out.problems[0], 7000);
    if (out.saved) toast(out.saved === 1 ? 'Saving to Home Media' : `Saving ${out.saved} to Home Media`, 5000, { label: 'Show', run: () => go('#/saves') });
    return out;
  } catch (e) { toast(e.message); return null; }
}

function drawTorrentJob(box, ctx) {
  const job = TF.job;
  if (!job) { box.replaceChildren(); return; }
  const y = $('#main').scrollTop;
  const list = job.items.length > 1;
  const head = h('div', { class: 'tf-status' },
    job.state === 'running' ? h('div', { class: 'spinner', style: { width: '18px', height: '18px', borderWidth: '2px' } }) : null,
    h('span', { text: job.notice || (job.state === 'running' ? `Searching… ${job.done} of ${job.total} done`
      : job.state === 'cancelled' ? `Stopped: ${job.done} of ${job.total} done` : list ? `Done: ${job.total} names` : '') }),
    job.state === 'running' ? h('button', { class: 'btn ghost', onclick: async (e) => {
      e.currentTarget.disabled = true;
      try { await post('torrents/cancel', { id: job.id }); TF.job = await api('torrents/job', { id: job.id }); drawTorrentJob(box, ctx); } catch (err) { toast(err.message); }
    } }, 'Stop') : null);
  const ticks = [...TF.ticked].filter((k) => !k.endsWith(':pre'));
  const footer = list && !job.auto ? h('div', { class: 'tf-footer' },
    h('button', { class: 'btn red', disabled: !ticks.length || !HM.signedIn, onclick: async () => {
      const kind = await pickTorrentKind(`Save ${ticks.length} ticked as`);
      if (!kind) return;
      const picks = ticks.map((k) => { const [i, r] = k.split(':').map(Number); return { item: i, result: r }; });
      if (await saveTorrents(picks, kind)) { TF.ticked = new Set([...TF.ticked].filter((k) => k.endsWith(':pre'))); drawTorrentJob(box, ctx); }
    } }, `Save ticked (${ticks.length})`)) : null;
  const items = job.items.map((it, i) => {
    const summary = it.state === 'waiting' ? 'Waiting…' : it.state === 'searching' ? 'Searching…'
      : it.outcome ? it.outcomeMessage
        : `${it.results.length} result${it.results.length === 1 ? '' : 's'}, ${it.eligible} good match${it.eligible === 1 ? '' : 'es'}` + (it.hidden ? `, ${it.hidden} hidden by your filters` : '');
    const rows = it.results.slice(0, list ? 8 : 60).map((r, k) => {
      const key = `${i}:${k}`;
      const tick = list && !job.auto ? h('input', { type: 'checkbox', checked: TF.ticked.has(key), onchange: (e) => { e.target.checked ? TF.ticked.add(key) : TF.ticked.delete(key); drawTorrentJob(box, ctx); } }) : null;
      return h('div', { class: 'tf-row' + (r.eligible ? ' good' : '') + (r.picked ? ' picked' : '') },
        tick,
        h('div', { class: 'text' },
          h('div', { class: 'title', text: r.title }),
          h('div', { class: 'meta', text: torrentDetails(r) + (r.seen ? ' · saved before' : '') })),
        r.picked ? h('span', { class: 'muted', text: '✓ Saved' })
          : h('button', { class: 'btn', disabled: !r.hasLink, onclick: async () => {
            if (!HM.signedIn) { toast('Sign in to Home Media first: Settings → Home Media', 5000, { label: 'Settings', run: () => go('#/settings') }); return; }
            const kind = await pickTorrentKind(`Save “${r.title}” as`);
            if (kind && await saveTorrents([{ item: i, result: k }], kind)) drawTorrentJob(box, ctx);
          } }, icon('saveHome', 'i sm'), 'Save'),
        h('button', { class: 'icon-btn', title: 'More', onclick: (e) => openMenu(e.currentTarget, [
          r.pageUrl ? { icon: 'openNew', label: 'Open its page', run: () => openExternal(r.pageUrl) } : null,
          r.link ? { icon: 'link', label: 'Copy its link', run: () => copyText(r.link) } : null]) }, icon('more')));
    });
    return h('div', { class: 'tf-item' },
      h('div', { class: 'tf-item-head' }, h('b', { text: it.query }), h('span', { class: 'muted', text: ' · ' + summary })),
      it.errors.length ? h('div', { class: 'tf-errors' }, it.errors.map((e) => h('div', { text: `${e.source}: ${e.error}` }))) : null,
      rows, list && it.results.length > 8 ? h('div', { class: 'muted small', text: `…and ${it.results.length - 8} more` }) : null);
  });
  box.replaceChildren(head, ...items, ...(footer ? [footer] : []));
  if (ctx.alive()) $('#main').scrollTop = y;
}

// Sources, as on the phone: your sites (paste the address: its search address is found),
// Jackett, Prowlarr, RSS/Torznab feeds, the Internet Archive and typed search addresses.
async function viewTorrentSources(ctx) {
  let data = await api('torrents/sources');
  document.title = 'Torrent sources — NewPipe';
  const list = h('div', { class: 'saves' });
  const draw = () => {
    list.replaceChildren(...data.sources.map((x, i) => h('div', { class: 'save-row' + (x.enabled ? '' : ' off') },
      h('label', { class: 'switch', title: x.enabled ? 'On: searched' : 'Off' },
        h('input', { type: 'checkbox', checked: x.enabled, onchange: async (e) => { try { data = await post('torrents/sources/enable', { index: i, on: e.target.checked }); draw(); } catch (err) { toast(err.message); } } })),
      h('div', { class: 'text' }, h('div', { class: 'title', text: x.displayName }),
        h('div', { class: 'meta', text: x.kind + (x.type === 'archive' ? (x.mediatype ? ' · ' + (data.mediatypes.find((m) => m.id === x.mediatype) || {}).label : '') : ' · ' + x.url) })),
      h('div', { class: 'save-act' },
        h('button', { class: 'btn ghost', onclick: () => editTorrentSource(i, x, null, (d) => { data = d; draw(); }, data) }, 'Change'),
        h('button', { class: 'icon-btn', title: 'More', onclick: (e) => openMenu(e.currentTarget, [
          { icon: 'search', label: 'Test', run: () => editTorrentSource(i, x, null, (d) => { data = d; draw(); }, data, true) },
          i > 0 ? { icon: 'up', label: 'Move up', run: async () => { data = await post('torrents/sources/move', { index: i, by: -1 }); draw(); } } : null,
          i < data.sources.length - 1 ? { icon: 'down', label: 'Move down', run: async () => { data = await post('torrents/sources/move', { index: i, by: 1 }); draw(); } } : null,
          { icon: 'delete', label: 'Delete', run: async () => { if (await confirmBox('Delete this source?', `Delete ${x.displayName}?`, 'Delete', true)) { data = await post('torrents/sources/delete', { index: i }); draw(); } } }]) }, icon('more'))))));
  };
  draw();
  const SERVER_NOTE = `127.0.0.1 is ${here()}: if it runs on the laptop, put the laptop’s address instead. `;
  const add = (e) => openMenu(e.currentTarget, [
    { icon: 'search', label: 'A website (find its search address)', run: () => detectTorrentSite((d) => { data = d; draw(); }, data) },
    { icon: 'add', label: 'Jackett (all its indexers)', run: () => editTorrentSource(-1, { type: 'web', name: 'Jackett (all indexers)', url: 'http://127.0.0.1:9117/api/v2.0/indexers/all/results/torznab/api?apikey=PASTE_API_KEY&t=search&q={query}', pages: 1, enabled: true }, SERVER_NOTE + 'Replace PASTE_API_KEY with the API key shown at the top of Jackett’s dashboard.', (d) => { data = d; draw(); }, data) },
    { icon: 'add', label: 'Prowlarr (one indexer)', run: () => editTorrentSource(-1, { type: 'web', name: 'Prowlarr', url: 'http://127.0.0.1:9696/1/api?apikey=PASTE_API_KEY&t=search&q={query}', pages: 1, enabled: true }, SERVER_NOTE + 'In Prowlarr, each indexer has a number (the 1 here); its API key is under Settings › General. Add one source per indexer.', (d) => { data = d; draw(); }, data) },
    { icon: 'add', label: 'RSS or Torznab feed', run: () => editTorrentSource(-1, { type: 'web', name: 'RSS feed', url: '', pages: 1, enabled: true }, 'Paste the feed address. If the feed can search, put {query} where your words go; otherwise its latest items are filtered by your words.', (d) => { data = d; draw(); }, data) },
    { icon: 'archive', label: 'Internet Archive', run: () => editTorrentSource(-1, { type: 'archive', name: 'Internet Archive', mediatype: '', enabled: true }, 'Free, legal films, music, books and software. Every item downloads by torrent.', (d) => { data = d; draw(); }, data) },
    { icon: 'edit', label: 'Type a search address', run: () => editTorrentSource(-1, { type: 'web', name: '', url: 'https://', pages: 1, enabled: true }, 'Search for something on the site, copy the results page address, and replace your search words with {query}.', (d) => { data = d; draw(); }, data) }]);
  mount(ctx,
    h('div', { class: 'page-head' }, h('h1', { text: 'Torrent sources' }), h('button', { class: 'btn red', onclick: add }, icon('add', 'i sm'), 'Add a source')),
    h('div', { class: 'muted', style: { margin: '-6px 0 14px', maxWidth: '820px' }, text: `Find torrents searches the sources that are on. Sites built like The Pirate Bay are read through their search service by themselves. Other sites that draw their results with JavaScript, need a login or check for bots can’t be read directly: add them through Jackett or Prowlarr instead. These are ${here()}’s own sources (the phone keeps its own).` }),
    h('div', { style: { marginBottom: '12px' } }, h('a', { class: 'btn ghost', href: '#/torrents' }, icon('back', 'i sm'), 'Find torrents')),
    list);
}

async function detectTorrentSite(done, data) {
  const address = await promptBox('A website: paste the site’s address', '', 'Find its search');
  if (!address) return;
  toast('Looking at ' + address + '…', 2500);
  try {
    const d = await post('torrents/sources/detect', { address });
    editTorrentSource(-1, { type: 'web', name: d.name, url: d.url, pages: 1, enabled: true, trackers: d.trackers, resultPage: d.resultPage }, d.note + ' Test it, then save.', done, data);
  } catch (e) {
    modal({ title: 'Couldn’t set it up', body: h('div', { text: e.message }), buttons: [{ label: 'OK', cls: 'primary' }] });
  }
}

function editTorrentSource(index, x, note, done, data, testFirst) {
  const web = x.type !== 'archive';
  const field = (label, control, help) => h('label', { class: 'dl-field' }, h('span', { text: label }), control, help ? h('div', { class: 'muted', text: help }) : null);
  const name = h('input', { type: 'text', value: x.name || '', placeholder: 'Its name (blank: the site’s)' });
  const url = h('input', { type: 'text', value: x.url || '', placeholder: 'https://…{query}…' });
  const pages = h('input', { type: 'number', min: 1, max: 10, value: x.pages || 1, style: { width: '90px', minWidth: '90px' } });
  const follow = h('input', { type: 'text', value: x.follow || '' });
  const maxFollow = h('input', { type: 'number', min: 1, max: 30, value: x.maxFollow ?? '', placeholder: 'the setting', style: { width: '120px', minWidth: '120px' } });
  const mediatype = h('select', {}, data.mediatypes.map((m) => { const o = h('option', { value: m.id }, m.label); if ((x.mediatype || '') === m.id) o.selected = true; return o; }));
  const words = h('input', { type: 'text', placeholder: 'Test search words' });
  const out = h('div', { class: 'muted tf-test' });
  const current = () => ({ ...x, name: name.value.trim(), url: web ? url.value.trim() : '', pages: +pages.value || 1, follow: follow.value.trim(),
    maxFollow: maxFollow.value === '' ? null : +maxFollow.value, mediatype: web ? '' : mediatype.value });
  const test = async () => {
    out.textContent = 'Searching…';
    try { const r = await post('torrents/sources/test', { source: current(), words: words.value }); out.replaceChildren(h('div', { text: r.text }), ...(r.results || []).map((t) => h('div', { text: '• ' + t.title + ' (' + torrentDetails(t) + ')' }))); } catch (e) { out.textContent = e.message; }
  };
  const body = h('div', {},
    note ? h('div', { class: 'muted', style: { marginBottom: '10px' }, text: note }) : null,
    field('Name', name),
    web ? [field('Search address', url, 'Put {query} where the search words go and {page} for a page number. Leave {query} out for a feed of the latest items.'),
      field('Pages of results to read', pages),
      field('Open links whose address contains', follow, 'For sites that only show the magnet on each result’s own page. Blank = work it out.'),
      field('Most result pages to open', maxFollow)]
      : field('Kind of items', mediatype),
    h('div', { class: 'tf-testbar' }, words, h('button', { class: 'btn', onclick: test }, 'Test')), out);
  modal({ title: index < 0 ? 'New source' : 'Change source', wide: true, body, buttons: [
    { label: 'Cancel', cls: 'ghost' },
    { label: 'Save', cls: 'primary', onclick: async (close) => {
      try { const d = await post('torrents/sources/put', { index, source: current() }); close(); done(d); toast('Source saved'); } catch (e) { toast(e.message); }
    } }] });
  if (testFirst) setTimeout(() => words.focus(), 50);
}

// Picking the best match, as on the phone (Torrent Finder's settings).
async function viewTorrentRules(ctx) {
  let st = await api('torrents/settings');
  document.title = 'Picking the best match — NewPipe';
  const row = (label, desc, control) => h('div', { class: 'set-row' }, h('div', { class: 'l' }, h('div', { text: label }), desc ? h('div', { class: 'd', text: desc }) : null), control);
  const save = async (key, value) => { try { st = await post('torrents/settings', { [key]: value }); } catch (e) { toast(e.message); } };
  const num = (key, w = '90px') => h('input', { type: 'number', step: 'any', min: 0, value: st[key], style: { width: w, minWidth: w }, onchange: (e) => save(key, e.target.value === '' ? 0 : +e.target.value) });
  const words = (key) => h('textarea', { rows: 2, style: { minWidth: '280px' }, onchange: (e) => save(key, e.target.value) }, st[key] || '');
  const match = h('select', { onchange: (e) => save('minMatch', +e.target.value) }, [[1, 'All of them'], [0.75, 'Most of them'], [0.5, 'Half of them']].map(([v, l]) => { const o = h('option', { value: v }, l); if (Math.abs(st.minMatch - v) < 0.01) o.selected = true; return o; }));
  mount(ctx, h('div', { class: 'settings' },
    h('div', { class: 'page-head' }, h('h1', { text: 'Picking the best match' })),
    h('div', { style: { marginBottom: '12px' } }, h('a', { class: 'btn ghost', href: '#/torrents' }, icon('back', 'i sm'), 'Find torrents')),
    h('section', {}, h('h2', { text: 'What counts as a good match' }),
      row('How many of your words must be in the name', null, match),
      row('Fewest seeders', 'Fewer and it isn’t picked (the Internet Archive’s are always seeded).', num('minSeeders')),
      row('Largest size, in GB', '0 means any size.', num('maxSizeGb')),
      row('Prefer names with these words', 'Comma, semicolon or one per line: these come first, such as 1080p.', words('preferWords')),
      row('Leave out names with these words', 'Such as CAM or sample.', words('excludeWords')),
      row('Skip what was saved before', 'When saving the best matches of a list by itself: don’t search an item again, or pick a torrent, that is in Saved torrents.',
        h('input', { type: 'checkbox', checked: !!st.skipDownloaded, onchange: (e) => save('skipDownloaded', e.target.checked) }))),
    h('section', {}, h('h2', { text: 'Reading sites politely' }),
      row('Seconds between two requests to one site', null, num('requestDelay')),
      row('Most result pages to open', 'For sites that only show the magnet on each result’s own page.', num('maxFollow')))));
}

async function viewTorrentHistory(ctx) {
  const [data, kinds] = await Promise.all([api('torrents/history'), api('torrents/kinds').catch(() => ({ kinds: [] }))]);
  const kindName = (k) => (kinds.kinds.find((x) => x.kind === k) || {}).label || k;
  document.title = 'Saved torrents — NewPipe';
  const items = data.items.slice().reverse();
  const list = h('div', { class: 'saves' }, items.length ? items.map((x) => h('div', { class: 'save-row' },
    h('div', { class: 'text' }, h('div', { class: 'title', text: x.title }),
      h('div', { class: 'meta', text: [kindName(x.kind), x.source, x.item ? 'for “' + x.item + '”' : null, x.time ? fmtAgo(x.time * 1000) : null].filter(Boolean).join(' · ') })),
    x.pageUrl ? h('button', { class: 'icon-btn', title: 'Open its page', onclick: () => openExternal(x.pageUrl) }, icon('openNew')) : null))
    : [h('div', { class: 'empty', text: `Nothing saved from Find torrents on ${here()} yet.` })]);
  mount(ctx,
    h('div', { class: 'page-head' }, h('h1', { text: 'Saved torrents' }),
      items.length ? h('button', { class: 'btn ghost', onclick: async () => { if (await confirmBox('Clear this list?', 'Torrents saved before can then be picked again. Nothing in Home Media changes.', 'Clear', true)) { await post('torrents/history/clear'); ctx.rerender(); } } }, 'Clear the list') : null),
    h('div', { style: { marginBottom: '12px' } }, h('a', { class: 'btn ghost', href: '#/torrents' }, icon('back', 'i sm'), 'Find torrents')),
    list);
}

function homeMediaSection(row) {
  const box = h('section', {}, h('h2', { text: 'Home Media' }));
  const body = h('div');
  box.append(body);
  const draw = (st) => {
    HM = st;
    drawNetBar();
    const rows = [];
    if (st.signedIn) {
      rows.push(localNetworkRow(row, 'Home Media can’t reach your server there, so it doesn’t play when the internet is out.'));
      rows.push(row('Signed in' + (st.user ? ` as ${st.user}` : ''), 'Your movies, shows, courses and music from the family’s Jellyfin server, as NewPipe Sync shows them on the phone. Where you stop is kept on the server, so the TV and the phone pick up there.',
        h('button', { class: 'btn ghost', onclick: async () => {
          if (!await confirmBox('Sign out of Home Media?', `${Here()} stops showing Home Media until you sign in again.`, 'Sign out', true)) return;
          try { draw(await post('home/signout')); refreshNav(); } catch (e) { toast(e.message); }
        } }, 'Sign out')));
      rows.push(row('Saving to Home Media', 'What you saved from YouTube, the Internet Archive or a torrent, on its way to Home Media.',
        h('a', { class: 'btn', href: '#/saves' }, icon('saveHome', 'i sm'), 'Open')));
    } else {
      rows.push(row('Sign in', 'With a code: approve it in a Jellyfin app that is signed in (Settings → Quick Connect). Or with your Jellyfin user name and password.',
        h('div', { style: { display: 'flex', gap: '8px' } },
          h('button', { class: 'btn red', onclick: () => homeCodeDialog(() => api('home').then(draw)) }, 'Sign in with a code'),
          h('button', { class: 'btn', onclick: () => homePasswordDialog(() => api('home').then(draw)) }, 'Password'))));
    }
    rows.push(row('Server address', st.lan ? `Found on your home network at ${st.lan.replace(/^https?:\/\//, '')}. Type an address only if it isn’t found by itself.`
      : 'Found by itself on your home network. Type an address only if it isn’t.',
    h('input', { type: 'text', value: st.custom || '', placeholder: 'e.g. 192.168.0.20:8096', style: { minWidth: '220px' }, onchange: async (e) => {
      try { draw(await post('home/address', { address: e.target.value.trim() })); toast(e.target.value.trim() ? 'Server address saved' : 'Server address cleared'); } catch (err) { toast(err.message); }
    } })));
    body.replaceChildren(...rows);
  };
  api('home').then(draw).catch((e) => body.replaceChildren(h('div', { class: 'muted', text: e.message })));
  return box;
}

// ---------------------------------------------------------------- Subscriptions

async function viewSubscriptions(ctx) {
  const subs = await api('subscriptions');
  const filter = h('input', { class: 'filter', type: 'search', placeholder: `Filter ${subs.length} channels` });
  const head = h('div', { class: 'page-head' }, h('h1', { text: 'Subscriptions' }), filter,
    h('button', { class: 'btn', onclick: () => groupEditor(null) }, icon('add', 'i sm'), 'New feed group'));
  const groups = h('div', { class: 'chips' }, GROUPS.map((g) =>
    h('button', { class: 'chip', title: 'Edit group', onclick: () => groupEditor(g) }, icon('group', 'i sm'), ' ', g.name, ` (${g.subscriptions.length})`)));
  const tiles = h('div', { class: 'tiles' });
  const draw = () => {
    const f = filter.value.trim().toLowerCase();
    tiles.replaceChildren(...subs.filter((s) => !f || (s.name || '').toLowerCase().includes(f)).map((s) => {
      const href = channelHref(s.url);
      return h('div', { class: 'tile card' },
        h('a', { href }, s.avatar ? h('img', { src: s.avatar, loading: 'lazy', alt: '' }) : h('img', { alt: '' })),
        h('a', { href, class: 'name', text: s.name }),
        s.subscriberCount > 0 ? h('div', { class: 'meta', text: fmtSubs(s.subscriberCount) }) : null,
        h('button', { class: 'icon-btn more', style: { top: '0', right: '0' }, title: 'More', onclick: (e) => openMenu(e.currentTarget, [
          { icon: 'group', label: 'Add to a feed group…', run: () => pickGroupFor(s) },
          { icon: 'openNew', label: 'Open in web browser', run: () => openExternal(s.url) },
          'sep',
          { icon: 'close', label: 'Unsubscribe', run: async () => {
            if (!await confirmBox('Unsubscribe', `Unsubscribe from ${s.name}?`, 'Unsubscribe', true)) return;
            await post('unsubscribe', { url: s.url });
            subs.splice(subs.indexOf(s), 1);
            draw();
            toast(`Unsubscribed from ${s.name}`);
          } },
        ]) }, icon('more')));
    }));
  };
  filter.addEventListener('input', draw);
  draw();
  if (!subs.length) {
    mount(ctx, head, h('div', { class: 'empty' }, 'You have no subscriptions yet.', h('br'),
      h('a', { class: 'btn red', href: '#/settings' }, icon('upload', 'i sm'), 'Import a NewPipe backup')));
    return;
  }
  mount(ctx, head, GROUPS.length ? groups : null, tiles);
}

async function pickGroupFor(sub) {
  if (!GROUPS.length) { groupEditor({ name: '', subscriptions: [sub.uid], uid: null }); return; }
  const list = h('div');
  const m = modal({ title: `Add ${sub.name} to a group`, body: list, buttons: [
    { label: 'New group', cls: 'ghost', onclick: (close) => { close(); groupEditor({ name: '', subscriptions: [sub.uid], uid: null }); } },
    { label: 'Close', cls: 'primary' }] });
  for (const g of GROUPS) {
    const has = g.subscriptions.includes(sub.uid);
    list.append(h('div', { class: 'pick', onclick: async () => {
      const ids = has ? g.subscriptions.filter((x) => x !== sub.uid) : [...g.subscriptions, sub.uid];
      await post('feed/groups/save', { uid: g.uid, name: g.name, subscriptions: ids });
      await refreshNav();
      toast(has ? `Removed from ${g.name}` : `Added to ${g.name}`);
      m.close();
    } }, icon(has ? 'check' : 'group', 'i sm'), h('span', { class: 'n', text: g.name })));
  }
}

// ---------------------------------------------------------------- Playlists

async function viewPlaylists(ctx) {
  const data = await api('playlists');
  const local = h('div', { class: 'grid' }, data.local.map((p) => playlistCard(p, '#/local/' + p.uid, () => [
    { icon: 'edit', label: 'Rename', run: async () => { const n = await promptBox('Rename playlist', p.name); if (n) { await post('playlists/rename', { uid: p.uid, name: n }); ctx.rerender(); } } },
    { icon: 'delete', label: 'Delete', run: async () => { if (await confirmBox('Delete playlist', `Delete “${p.name}”?`, 'Delete', true)) { await post('playlists/delete', { uid: p.uid }); ctx.rerender(); } } },
  ])));
  const remote = h('div', { class: 'grid' }, data.remote.map((p) => playlistCard({ name: p.name, thumbnail: p.thumbnail_url, count: p.stream_count, uploader: p.uploader },
    playlistHref(p.url), () => [
      { icon: 'openNew', label: 'Open in web browser', run: () => openExternal(p.url) },
      { icon: 'bookmarkOff', label: 'Remove from saved', run: async () => { await post('unbookmark', { url: p.url }); ctx.rerender(); } },
    ])));
  mount(ctx,
    h('div', { class: 'section-title' }, h('h1', { text: 'Your playlists', style: { fontSize: '22px' } }),
      h('button', { class: 'btn', onclick: async () => { const n = await promptBox('New playlist', '', 'Create'); if (n) { await post('playlists/create', { name: n }); ctx.rerender(); } } }, icon('add', 'i sm'), 'New playlist')),
    data.local.length ? local : h('div', { class: 'muted', text: 'No playlists yet. Use “Add to playlist” on any video.' }),
    h('div', { class: 'section-title' }, h('h2', { text: 'Saved playlists' })),
    data.remote.length ? remote : h('div', { class: 'muted', text: 'Playlists you bookmark on YouTube pages show up here.' }));
}

// more: for a playlist whose next pages aren't on the screen yet, a function that returns them all
// (with the ones on screen), or null when there are none
function playlistActions(items, name, more) {
  const streams = items.filter((x) => x.type === 'stream');
  const smart = S.smartShuffle !== false;
  return [
    h('button', { class: 'btn primary', disabled: !streams.length, onclick: () => playFromList(streams, 0, name) }, icon('play', 'i sm'), 'Play all'),
    h('button', { class: 'btn', disabled: !streams.length, title: smart ? 'Songs you haven’t heard lately first, the ones you just heard last, and never one artist twice in a row' : null,
      onclick: (e) => shufflePlay(streams, name, more, e.currentTarget) }, icon('shuffle', 'i sm'), smart ? 'Smart shuffle' : 'Shuffle'),
    h('button', { class: 'btn', disabled: !streams.length, onclick: () => { setQueue(streams, streams[0], name); playInBackground(streams[0], true, true); } }, icon('headphones', 'i sm'), 'Background'),
  ];
}

function shuffle(a) { for (let i = a.length - 1; i > 0; i--) { const j = Math.floor(Math.random() * (i + 1)); [a[i], a[j]] = [a[j], a[i]]; } return a; }

// Smart shuffle (the same order as NewPipe Sync's on the phone, worked out by the engine): every
// video once, the ones not played lately first and those just played last (watch history), and no
// artist twice in a row when the list allows it. Settings → Smart shuffle off: plain random.
async function shufflePlay(streams, name, more, button) {
  if (S.smartShuffle === false) { playFromList(shuffle(streams.slice()), 0, name); return; }
  if (button) button.disabled = true;
  let all = streams;
  try {
    const rest = more ? more() : null;
    if (rest) { toast('Smart shuffle: getting the whole playlist…'); all = await rest; }
    const r = await post('smart-shuffle', { items: all.map((x) => ({ url: x.url, title: x.title, uploader: x.uploader })) });
    playFromList(r.order.map((i) => all[i]), 0, name);
  } catch (e) {
    toast(e.message);
    playFromList(shuffle(all.slice()), 0, name);
  } finally {
    if (button) button.disabled = false;
  }
}

async function viewLocalPlaylist(ctx, uid) {
  const data = await api('local-playlist', { uid });
  let items = data.items;
  const totalSec = items.reduce((a, b) => a + Math.max(0, b.duration || 0), 0);
  const rows = h('div', { class: 'rows' });
  const saveOrder = async () => {
    try { await post('playlists/order', { uid, streams: items.map((x) => x.uid) }); } catch (e) { toast(e.message); }
  };
  let dragFrom = -1;
  const draw = () => {
    rows.replaceChildren(...items.map((it, i) => {
      const r = streamRow(it, {
        list: items, queueName: data.name,
        lead: [h('span', { class: 'handle', title: 'Drag to reorder' }, icon('drag', 'i sm')), h('span', { class: 'idx', text: String(i + 1) })],
        // redraw the whole page after a removal so the count, length, picture and "Play all" follow
        extra: () => [{ icon: 'delete', label: 'Remove from this playlist', run: async () => { items.splice(i, 1); draw(); await saveOrder(); ctx.rerender(); } },
          { icon: 'bookmark', label: 'Use as playlist picture', run: async () => {
            try { await post('playlists/thumbnail', { uid, stream: it.uid }); toast('Playlist picture changed'); ctx.rerender(); } catch (e) { toast(e.message); }
          } }],
      });
      r.draggable = true;
      r.addEventListener('dragstart', (e) => { dragFrom = i; r.classList.add('dragging'); e.dataTransfer.effectAllowed = 'move'; e.dataTransfer.setData('text/plain', String(i)); });
      r.addEventListener('dragend', () => { r.classList.remove('dragging'); $$('.drop-above', rows).forEach((x) => x.classList.remove('drop-above')); });
      r.addEventListener('dragover', (e) => { e.preventDefault(); $$('.drop-above', rows).forEach((x) => x.classList.remove('drop-above')); r.classList.add('drop-above'); });
      r.addEventListener('drop', async (e) => {
        e.preventDefault();
        if (dragFrom < 0 || dragFrom === i) return;
        const [moved] = items.splice(dragFrom, 1);
        items.splice(dragFrom < i ? i - 1 : i, 0, moved);
        dragFrom = -1;
        draw();
        await saveOrder();
      });
      return r;
    }));
  };
  draw();
  const head = h('div', { class: 'pl-head' },
    playlistThumb(data.thumbnail || (items[0] && items[0].thumbnail), items.length),
    h('div', {},
      h('h1', { text: data.name }),
      h('div', { class: 'muted', text: `${items.length} video${items.length === 1 ? '' : 's'}` + (totalSec ? ` · ${fmtDuration(totalSec)}` : '') }),
      h('div', { class: 'actions' }, playlistActions(items, data.name),
        h('button', { class: 'btn ghost', onclick: async () => { const n = await promptBox('Rename playlist', data.name); if (n) { await post('playlists/rename', { uid, name: n }); ctx.rerender(); } } }, icon('edit', 'i sm'), 'Rename'),
        h('button', { class: 'btn ghost', onclick: async () => { if (await confirmBox('Delete playlist', `Delete “${data.name}”?`, 'Delete', true)) { await post('playlists/delete', { uid }); go('#/playlists'); } } }, icon('delete', 'i sm'), 'Delete'))));
  mount(ctx, head, items.length ? rows : h('div', { class: 'empty', text: 'This playlist is empty.' }));
}

async function viewRemotePlaylist(ctx, url) {
  const data = await api('playlist', { url });
  const list = data.items.slice();
  let next = data.next;   // the page after the ones on screen
  // Smart shuffle shuffles the whole playlist: the pages not on screen yet, read to the end (a
  // YouTube Mix never ends: at most 1,500 videos), leaving out videos a page brings again
  const readAll = async () => {
    const all = list.filter((x) => x.type === 'stream');
    const seen = new Set(all.map((x) => x.url));
    let page = next;
    for (let pages = 0; page && all.length < 1500 && pages < 40; pages++) {
      const r = await api('more', { page });
      for (const it of r.items) if (it.type === 'stream' && !seen.has(it.url)) { seen.add(it.url); all.push(it); }
      page = r.next;
    }
    return all;
  };
  const rows = h('div', { class: 'rows' });
  const rowCtx = { list, queueName: data.name,
    homeList: data.canTakeOut ? { canTakeOut: true, listKind: data.listKind, listUrl: data.url, after: () => ctx.rerender() } : null };
  for (const it of list) rows.append(streamRow(it, rowCtx));
  let saved = data.bookmarked;
  const bm = h('button', { class: 'btn ghost', onclick: async () => {
    if (saved) await post('unbookmark', { url: data.url });
    else await post('bookmark', { url: data.url, name: data.name, thumbnail: data.thumbnail, uploader: data.uploader, streamCount: data.streamCount });
    saved = !saved;
    bm.replaceChildren(icon(saved ? 'bookmark' : 'bookmarkOff', 'i sm'), saved ? 'Saved' : 'Save');
    toast(saved ? 'Saved to your playlists' : 'Removed from saved playlists');
  } }, icon(saved ? 'bookmark' : 'bookmarkOff', 'i sm'), saved ? 'Saved' : 'Save');
  const head = h('div', { class: 'pl-head' },
    playlistThumb(data.thumbnail, data.streamCount),
    h('div', {},
      h('h1', { text: data.name }),
      h('div', { class: 'meta' }, uploaderLink(data), data.streamCount >= 0 ? `${data.uploader ? ' · ' : ''}${data.service && data.service !== 'youtube' ? fmtCount(data.streamCount, 'item', 'items') : fmtCount(data.streamCount, 'video', 'videos')}` : ''),
      data.description ? h('div', { class: 'muted', style: { marginTop: '8px', maxWidth: '760px' }, text: data.description.replace(/<[^>]+>/g, ' ').slice(0, 300) }) : null,
      h('div', { class: 'actions' }, playlistActions(list, data.name, () => (next ? readAll() : null)), bm,
        HM.signedIn && youtubePlaylistSavable(data.url) ? h('button', { class: 'btn ghost', title: 'The laptop downloads every video into a folder of its own and keeps it as a playlist',
          onclick: () => saveToHomeDialog(data.url, data.name, true) }, icon('saveHome', 'i sm'), 'Save to Home Media') : null,
        data.service === 'home' ? null : h('button', { class: 'btn ghost', onclick: () => openExternal(data.url) }, icon('openNew', 'i sm'), 'Browser'))));
  if (!mount(ctx, head, rows)) return;
  pager(rows, rows, data.next, (p) => api('more', { page: p }).then((r) => { list.push(...r.items); next = r.next; return r; }), (it) => streamRow(it, rowCtx));
}

// A YouTube playlist that can be saved whole to Home Media (not a mix: those never end).
function youtubePlaylistSavable(url) {
  if (serviceOf(url) !== 'youtube') return false;
  const m = /[?&]list=([\w-]+)/.exec(url || '');
  return !!m && !/^RD/.test(m[1]) && m[1] !== 'WL' && m[1] !== 'LL';
}

// ---------------------------------------------------------------- History

async function viewHistory(ctx, tab) {
  const tabs = h('div', { class: 'tabs' },
    h('a', { class: 'tab' + (!tab ? ' on' : ''), href: '#/history' }, 'Watch history'),
    h('a', { class: 'tab' + (tab ? ' on' : ''), href: '#/history/search' }, 'Search history'));
  if (tab === 'search') {
    const list = await api('search-history', { limit: 300 });
    const box = h('div', { class: 'rows', style: { gap: '2px' } }, list.map((s) => h('div', { class: 'pick' },
      icon('history', 'i sm'), h('a', { class: 'n', href: searchHref(s), text: s }),
      h('button', { class: 'icon-btn', title: 'Remove', onclick: async (e) => { await post('search-history/delete', { search: s }); e.currentTarget.closest('.pick').remove(); } }, icon('close', 'i sm')))));
    mount(ctx, h('div', { class: 'page-head' }, h('h1', { text: 'History' }),
      h('button', { class: 'btn ghost', onclick: async () => { if (await confirmBox('Clear search history', 'Remove every saved search?', 'Clear', true)) { await post('search-history/delete', { all: true }); ctx.rerender(); } } }, icon('delete', 'i sm'), 'Clear search history')),
    tabs, list.length ? box : h('div', { class: 'empty', text: 'No searches saved.' }));
    return;
  }
  const filter = h('input', { class: 'filter', type: 'search', placeholder: 'Search your watch history' });
  const body = h('div');
  const head = h('div', { class: 'page-head' }, h('h1', { text: 'History' }), filter,
    h('button', { class: 'btn ghost', onclick: async () => { if (await confirmBox('Clear watch history', 'Remove every watched video and saved position? This cannot be undone.', 'Clear', true)) { await post('history/delete', { all: true }); ctx.rerender(); } } }, icon('delete', 'i sm'), 'Clear watch history'));
  if (!mount(ctx, head, tabs, body)) return;
  let lastDay = null;
  const all = [];
  const rowFor = (it) => {
    const els = [];
    const day = fmtDay(it.accessDate);
    if (day !== lastDay) { lastDay = day; els.push(h('div', { class: 'day', text: day })); }
    all.push(it);
    const r = streamRow(it, { list: all, queueName: 'History', extra: () => [{ icon: 'delete', label: 'Remove from history', run: async () => { await post('history/delete', { uid: it.uid }); r.remove(); } }] });
    if (it.repeatCount > 1) $('.meta', $('.text', r)).append(` · watched ${it.repeatCount} times`);
    els.push(r);
    return els;
  };
  const load = async (q) => {
    body.replaceChildren(spinner());
    lastDay = null;
    all.length = 0;
    const r = await api('history', { limit: 60, offset: 0, q });
    const rows = h('div', { class: 'rows' });
    for (const it of r.items) rows.append(...rowFor(it));
    body.replaceChildren(r.items.length ? rows : h('div', { class: 'empty', text: q ? 'Nothing matches.' : 'Videos you watch show up here.' }));
    const wrap = { append: (els) => rows.append(...els) };
    pager({ append: (x) => wrap.append(x) }, rows, r.items.length === 60 ? 60 : null, async (offset) => {
      const more = await api('history', { limit: 60, offset, q });
      return { items: more.items, next: more.items.length === 60 ? offset + 60 : null };
    }, (it) => rowFor(it));
  };
  let t;
  filter.addEventListener('input', () => { clearTimeout(t); t = setTimeout(() => load(filter.value.trim()), 250); });
  await load('');
}

// ---------------------------------------------------------------- Search

function searchPlaceholder(hash = location.hash) {
  const svc = searchServiceHere(hash);
  $('#search-input').placeholder = svc === 'home' ? 'Search Home Media' : svc === 'archive' ? 'Search the Internet Archive'
    : 'Search YouTube or paste a link';
}

// Which service the search box searches on this page: the one whose pages you are on (Home Media
// while the internet is out: nothing else can answer).
function searchServiceHere(hash = location.hash) {
  if (NET.home) return 'home';
  if (hash.startsWith('#/home') || hash.startsWith('#/saves')) return 'home';
  if (hash.startsWith('#/archive')) return 'archive';
  if (hash.startsWith('#/search')) return new URLSearchParams(hash.split('?')[1] || '').get('s') || 'youtube';
  return 'youtube';
}

const HOME_FILTERS = { all: 'All', videos: 'Videos', playlists: 'Courses, shows and albums', tracks: 'Songs' };

async function viewSearch(ctx, q, f, svc = 'youtube') {
  $('#search-input').value = q;
  if (!q) { mount(ctx, h('div', { class: 'empty', text: 'Type something to search for.' })); return; }
  const services = h('div', { class: 'chips services' }, Object.entries(SERVICE_NAMES).map(([k, l]) =>
    h('a', { class: 'chip' + (k === svc ? ' on' : ''), href: searchHref(q, null, k) }, l)));
  if (svc !== 'youtube') mount(ctx, services, spinner());
  const data = await api('search', { q, filter: f, service: svc === 'youtube' ? null : svc });
  const filters = svc === 'youtube'
    ? [['all', 'All'], ['videos', 'Videos'], ['channels', 'Channels'], ['playlists', 'Playlists'], ['music_songs', 'Songs'], ['music_videos', 'Music videos'], ['music_albums', 'Albums']]
    : (data.filters || []).map((k) => [k, (svc === 'home' && HOME_FILTERS[k]) || k]);
  const current = svc === 'youtube' ? f : data.filter;
  const chips = h('div', { class: 'chips' }, filters.map(([k, l]) => h('a', { class: 'chip' + (k === current ? ' on' : ''), href: searchHref(q, k, svc) }, l)));
  const list = data.items.slice();
  const rows = h('div', { class: 'rows' });
  const ctxItem = svc === 'youtube' ? { list, queueName: 'Search' } : {};
  for (const it of list) { const el = anyItem(it, ctxItem); if (el) rows.append(el); }
  const note = data.suggestion ? h('div', { class: 'muted', style: { marginBottom: '14px' } },
    data.corrected ? 'Showing results for ' : 'Did you mean ', h('a', { href: searchHref(data.suggestion, f, svc), style: { color: '#3ea6ff', fontWeight: 600 } }, data.suggestion), '?') : null;
  if (!mount(ctx, svc === 'youtube' ? services : null, chips, note, list.length ? rows : h('div', { class: 'empty', text: 'No results.' }))) return;
  pager(rows, rows, data.next, (p) => api('search/more', { page: p }).then((r) => { list.push(...r.items); return r; }), (it) => anyItem(it, ctxItem));
}

// ---------------------------------------------------------------- Channel

const TAB_NAMES = { videos: 'Videos', shorts: 'Shorts', livestreams: 'Live', playlists: 'Playlists', albums: 'Albums', channels: 'Channels', tracks: 'Tracks', podcasts: 'Podcasts', courses: 'Courses', likes: 'Likes' };

async function viewChannel(ctx, url, tab) {
  const ch = await api('channel', { url });
  const tabs = ch.tabs.filter((t) => TAB_NAMES[t]);
  const current = tab || (tabs.includes('videos') ? 'videos' : tabs[0] || 'about');
  let subscribed = ch.subscribed;
  const subBtn = h('button', { class: 'btn ' + (subscribed ? '' : 'red'), onclick: async () => {
    subBtn.disabled = true;
    try {
      if (subscribed) {
        if (!await confirmBox('Unsubscribe', `Unsubscribe from ${ch.name}?`, 'Unsubscribe', true)) return;
        await post('unsubscribe', { url: ch.url });
      } else {
        await post('subscribe', { url: ch.url, name: ch.name, avatar: ch.avatar, subscriberCount: ch.subscriberCount, description: ch.description });
      }
      subscribed = !subscribed;
      subBtn.className = 'btn ' + (subscribed ? '' : 'red');
      subBtn.textContent = subscribed ? 'Subscribed' : 'Subscribe';
      toast(subscribed ? `Subscribed to ${ch.name}` : `Unsubscribed from ${ch.name}`);
    } catch (e) { toast(e.message); } finally { subBtn.disabled = false; }
  } }, subscribed ? 'Subscribed' : 'Subscribe');
  const head = [
    ch.banner ? h('div', { class: 'banner' }, h('img', { src: ch.banner, alt: '' })) : null,
    h('div', { class: 'ch-head' },
      ch.avatar ? h('img', { src: ch.avatar, alt: '' }) : null,
      h('div', {},
        h('h1', {}, ch.name, ch.verified ? verifiedMark() : null),
        h('div', { class: 'meta', text: fmtSubs(ch.subscriberCount) }),
        h('div', { style: { display: 'flex', gap: '8px' } }, subBtn,
          h('button', { class: 'btn ghost', onclick: () => openExternal(ch.url) }, icon('openNew', 'i sm'), 'Browser')))),
    h('div', { class: 'tabs' },
      tabs.map((t) => h('a', { class: 'tab' + (t === current ? ' on' : ''), href: `#/channel?url=${enc(url)}&tab=${t}` }, TAB_NAMES[t])),
      h('a', { class: 'tab' + (current === 'about' ? ' on' : ''), href: `#/channel?url=${enc(url)}&tab=about` }, 'About')),
  ];
  if (current === 'about') {
    const about = h('div', { class: 'about' }, linkify(ch.description || 'No description.'));
    wireLinks(about);
    mount(ctx, ...head, about);
    return;
  }
  mount(ctx, ...head, spinner());
  const data = await api('channel/tab', { url: ch.url, tab: current });
  if (!ctx.alive()) return;
  $$('.loading', ctx.view).forEach((x) => x.remove());
  const grid = h('div', { class: 'grid' });
  const list = data.items.slice();
  const ctxItem = { grid: true, list, noAvatar: true, noUploader: true, queueName: ch.name };
  for (const it of list) { const el = anyItem(it, ctxItem); if (el) grid.append(el); }
  ctx.view.append(list.length ? grid : h('div', { class: 'empty', text: 'Nothing here.' }));
  pager(grid, grid, data.next, (p) => api('more', { page: p }).then((r) => { list.push(...r.items); return r; }), (it) => anyItem(it, ctxItem));
}

// ---------------------------------------------------------------- Watch

async function viewWatch(ctx, url, t) {
  if (!url) throw new Error('No video given.');
  const slot = h('div', { id: 'player-slot' });
  const main = h('div', { class: 'w-main' }, slot);
  const side = h('div', { class: 'side' });
  const wrap = h('div', { class: 'watch' }, main, side);
  mount(ctx, wrap);
  const same = P.active && P.info && sameVideo(P.info.url, url);
  dockPlayer(slot);
  await ensurePlayer();
  P.wanted++;
  P.askedAt = performance.now();
  let info = P.info;
  if (!same) {
    if (P.video && !P.video.paused) P.video.pause();
    P.active = true;
    playerMsg(h('div', { class: 'spinner' }));
    startsNow();
    try {
      info = await streamInfo(url, false, 'now');
    } catch (e) {
      if (!ctx.alive()) return;
      P.active = false;
      if (skipUnplayable(url, e)) return;
      playerMsg(h('div', { text: e.kind === 'RobotCheck' ? robotTitle(e) : e.message }));
      throw e;
    }
    if (!ctx.alive()) return;
  }
  syncQueue(info.url);
  drawWatchDetails(main, info);
  drawWatchSide(side, info);
  if (!same) {
    const start = t ? parseTime(t) : Q.music ? 0 : resumePoint(info);
    if (!t) resumeToast(info, start);
    const audioOnly = nextAudioOnly ?? !!S.audioOnly;
    nextAudioOnly = null;
    await startPlayback(info, { startAt: start, audioOnly });
  } else if (t) {
    seekTo(parseTime(t));
  }
  if (ctx.alive()) document.title = info.title + ' — NewPipe';
}

function drawWatchDetails(main, info) {
  let subscribed = info.subscribed;
  const subBtn = h('button', { class: 'btn ' + (subscribed ? '' : 'red'), onclick: async () => {
    subBtn.disabled = true;
    try {
      if (subscribed) await post('unsubscribe', { url: info.uploaderUrl });
      else await post('subscribe', { url: info.uploaderUrl, name: info.uploader, avatar: info.uploaderAvatar, subscriberCount: info.uploaderSubscriberCount });
      subscribed = !subscribed;
      subBtn.className = 'btn ' + (subscribed ? '' : 'red');
      subBtn.textContent = subscribed ? 'Subscribed' : 'Subscribe';
      toast(subscribed ? `Subscribed to ${info.uploader}` : `Unsubscribed from ${info.uploader}`);
    } catch (e) { toast(e.message); } finally { subBtn.disabled = false; }
  } }, subscribed ? 'Subscribed' : 'Subscribe');
  const audioBtn = h('button', { class: 'btn', title: 'Keep the sound, drop the picture (uses less data)', onclick: async () => {
    if (!P.info) return;
    const want = !P.audioOnly;
    if (want && !P.info.player.dashAudio && !P.info.player.audio) { toast('This video has no separate sound to play on its own.'); return; }
    audioBtn.classList.toggle('red', want);
    await startPlayback(P.info, { startAt: placeNow(), audioOnly: want });
    audioBtn.classList.toggle('red', P.audioOnly);
  } }, icon('headphones', 'i sm'), 'Audio only');
  if (P.audioOnly) audioBtn.classList.add('red');
  const sources = info.player.sources || [];
  // Home Media, Internet Archive: pick a quality (the original, or a smaller copy the server makes)
  const qualities = () => (info.service === 'home' ? filmQualities(info, (src) => chooseQuality(info, src))
    : sources.map((src) => ({ icon: P.info === info && P.source === src ? 'check' : 'tune', label: src.label, bps: src.bps, run: () => chooseQuality(info, src) })));
  const qualityBtn = sources.length > 1 ? h('button', { class: 'btn', title: 'Quality', onclick: (e) => openMenu(e.currentTarget,
    qualities().map((q) => ({ ...q, label: q.label + (q.bps > 0 ? ' · ' + fmtBitrate(q.bps) : '') }))) },
  icon('tune', 'i sm'), h('span', {}, 'Quality', h('span', { id: 'quality-now', text: P.info === info ? qualityLine() : '' }))) : null;
  const channel = info.uploaderUrl
    ? h('div', { class: 'w-channel' },
      h('a', { href: channelHref(info.uploaderUrl) }, info.uploaderAvatar ? h('img', { src: info.uploaderAvatar, alt: '' }) : null),
      h('div', {}, h('a', { class: 'name', href: channelHref(info.uploaderUrl) }, info.uploader, info.uploaderVerified ? verifiedMark() : null),
        h('div', { class: 'subs', text: fmtSubs(info.uploaderSubscriberCount) })),
      subBtn)
    : h('div', { class: 'w-channel' }, h('div', {}, h('div', { class: 'name', text: info.uploader || '' }),
      h('div', { class: 'subs', text: SERVICE_NAMES[info.service] || '' })));
  const savable = HM.signedIn && info.service !== 'home' && !isLive(info);
  const bar = h('div', { class: 'w-bar' },
    channel,
    info.likeCount >= 0 ? h('span', { class: 'btn', style: { cursor: 'default' } }, icon('like', 'i sm'), compact.format(info.likeCount)) : null,
    info.streamType === 'AUDIO_STREAM' || (info.player.sources && !info.player.audio) ? null : audioBtn,
    qualityBtn,
    h('button', { class: 'btn', onclick: () => addToPlaylistDialog(info.item) }, icon('playlistAdd', 'i sm'), 'Save'),
    savable ? h('button', { class: 'btn', title: 'The laptop downloads it into Home Media', onclick: () => saveToHomeDialog(info.url, info.title, false, info.streamType === 'AUDIO_STREAM') }, icon('saveHome', 'i sm'), 'Save to Home') : null,
    HM.signedIn && info.service === 'home' ? h('button', { class: 'btn', title: 'Move it to Movies, Shows or Saved videos, or add it to a playlist or series',
      onclick: (e) => openMenu(e.currentTarget, homeLibraryMenu(info.item || { url: info.url, title: info.title, streamType: info.streamType })) }, icon('folder', 'i sm'), 'Move or add') : null,
    isLive(info) ? null : h('button', { class: 'btn', onclick: () => downloadDialog(info.item || info) }, icon('download', 'i sm'), 'Download'),
    h('button', { class: 'icon-btn', title: 'More', onclick: (e) => openMenu(e.currentTarget, [
      { icon: 'link', label: 'Copy link', run: () => copyText(info.url) },
      info.service ? null : { icon: 'link', label: 'Copy link at this moment', run: () => copyText(info.url + '&t=' + Math.floor(P.video ? P.video.currentTime : 0)) },
      { icon: 'mini', label: 'Mini player', run: () => minimizePlayer() },
      { icon: 'next', label: 'Play next video', run: () => playNext(false) },
      { icon: 'refresh', label: 'Play from the start', run: () => seekTo(0) },
      { icon: 'openNew', label: 'Open in web browser', run: () => openExternal(info.url) },
    ]) }, icon('more')));
  const stats = [info.viewCount >= 0 ? full.format(info.viewCount) + (isLive(info) ? ' watching' : ' views') : '',
    info.uploadDate ? new Date(info.uploadDate).toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' }) : (info.textualUploadDate || '')].filter(Boolean).join(' · ');
  const body = richText(info.description, info.descriptionType);
  const desc = h('div', { class: 'w-desc clamped' },
    h('div', { class: 'stats', text: stats }), body,
    info.tags && info.tags.length ? h('div', { class: 'muted', style: { marginTop: '10px', fontSize: '12px' } }, info.tags.slice(0, 20).map((tg) => h('a', { href: searchHref(tg, null, info.service), style: { marginRight: '8px' } }, '#' + tg))) : null,
    h('div', { class: 'muted', style: { marginTop: '10px', fontSize: '12px' } }, [info.category, info.license].filter(Boolean).join(' · ')));
  const toggle = h('button', { class: 'linkish', onclick: () => { desc.classList.toggle('clamped'); toggle.textContent = desc.classList.contains('clamped') ? 'Show more' : 'Show less'; } }, 'Show more');
  desc.append(toggle);
  wireLinks(desc);
  const chapters = info.segments.length ? h('div', { class: 'chapters' }, info.segments.map((s) =>
    h('div', { class: 'chapter', onclick: () => seekTo(s.start) },
      s.preview ? h('img', { src: s.preview, loading: 'lazy', alt: '' }) : h('img', { src: info.thumbnail, alt: '' }),
      h('div', { class: 't', text: s.title }), h('div', { class: 's', text: fmtDuration(s.start) })))) : null;
  main.append(...[h('h1', { class: 'w-title', text: info.title }), bar, desc, chapters].filter(Boolean));
  if (S.showComments && !info.service) main.append(commentsSection(info));
}

function fmtBitrate(bps) {
  return bps >= 1e6 ? (bps / 1e6).toFixed(bps < 1e7 ? 1 : 0) + ' Mbit/s' : Math.round(bps / 1000) + ' kbit/s';
}

// A quality picked from the menu: plays on from the same moment, and is kept for the next ones.
function chooseQuality(info, src) {
  if (!P.info || P.info !== info) return;
  if (info.service === 'home') P.homeQuality = src.id === 'auto' ? 'auto' : src.kind === 'original' || src.kind === 'remux' ? 'original' : String(src.height);
  startPlayback(info, { startAt: placeNow(), sourceId: src.id === 'auto' ? null : src.id, audioOnly: false });
}

function commentsSection(info) {
  const box = h('div', { class: 'comments' }, h('h3', { text: 'Comments' }));
  const io = new IntersectionObserver(async (entries) => {
    if (!entries.some((e) => e.isIntersecting)) return;
    io.disconnect();
    const list = h('div');
    box.append(list, spinner());
    try {
      const data = await api('comments', { url: info.url });
      $$('.loading', box).forEach((x) => x.remove());
      if (data.disabled) { list.append(h('div', { class: 'muted', text: 'Comments are turned off for this video.' })); return; }
      if (data.count >= 0) $('h3', box).textContent = `${full.format(data.count)} Comments`;
      for (const c of data.items) list.append(commentEl(c));
      pager(list, list, data.next, (p) => api('comments/more', { page: p }), commentEl);
    } catch (e) {
      $$('.loading', box).forEach((x) => x.remove());
      list.append(h('div', { class: 'muted', text: 'Could not load comments: ' + e.message }));
    }
  }, { root: $('#main'), rootMargin: '300px' });
  io.observe(box);
  return box;
}

function commentEl(c) {
  const text = richText(c.text, c.textType);
  text.className = 'ctext';
  wireLinks(text);
  const replies = h('div', { class: 'replies' });
  let repliesNext = c.replies;
  const moreReplies = c.replies ? h('button', { class: 'linkish', style: { color: '#3ea6ff' }, onclick: async () => {
    moreReplies.disabled = true;
    try {
      const r = await api('comments/more', { page: repliesNext });
      for (const x of r.items) replies.append(commentEl(x));
      repliesNext = r.next;
      if (!repliesNext) moreReplies.remove();
      else { moreReplies.disabled = false; moreReplies.textContent = 'Show more replies'; }
    } catch (e) { toast(e.message); moreReplies.disabled = false; }
  } }, `${c.replyCount > 0 ? full.format(c.replyCount) : ''} ${c.replyCount === 1 ? 'reply' : 'replies'}`.trim()) : null;
  return h('div', { class: 'comment' },
    c.avatar ? h('img', { class: 'av', src: c.avatar, loading: 'lazy', alt: '' }) : h('div', { class: 'av' }),
    h('div', { style: { minWidth: 0, flex: 1 } },
      c.pinned ? h('div', { class: 'pinned' }, icon('pin'), 'Pinned') : null,
      h('div', { class: 'who' }, c.authorUrl ? h('a', { href: channelHref(c.authorUrl) }, c.author) : c.author, c.verified ? verifiedMark() : null, h('span', { class: 'when', text: c.date || '' })),
      text,
      h('div', { class: 'cbar' }, h('span', {}, icon('like'), c.likesText || (c.likes > 0 ? compact.format(c.likes) : '')),
        c.hearted ? h('span', { class: 'hearted', title: 'Hearted by the creator' }, icon('heart')) : null),
      moreReplies, replies));
}

function drawWatchSide(side, info) {
  const autoplay = h('label', { class: 'switch' }, h('input', { type: 'checkbox', checked: !!S.autoplay, onchange: (e) => setSetting('autoplay', e.target.checked) }), 'Autoplay');
  const qbox = h('div', { id: 'queue-box' });
  const related = h('div', { class: 'rows' });
  side.append(qbox, h('div', { class: 'autoplay-line' }, h('h3', { text: 'Up next' }), autoplay), related);
  drawQueue();
  if (info.lean) {
    related.append(spinner());
    untilItPlays().then(() => related.isConnected && completeInfo(info)).then(() => drawRelated(related, info));
  } else drawRelated(related, info);
}

function drawRelated(box, info) {
  box.replaceChildren(...info.related.map((it) => (it.type === 'stream' ? streamRow(it, { compact: true }) : anyItem(it, {}))).filter(Boolean));
}

// The play queue: on the video page above "Up next", and in the mini player's queue panel.
// Videos can be dragged, or moved with the arrows, to change what plays next. keepScroll: the
// list stays where it was scrolled to (after a move); otherwise it shows the playing video.
function drawQueue(keepScroll) {
  loadAhead();
  drawQueueList($('#queue-box'), keepScroll, true);
  const panel = $('#mini-queue');
  if (panel && !panel.hidden) drawQueueList(panel, keepScroll, false);
  updateMiniBar();
}

let queueDrag = -1;

function drawQueueList(box, keepScroll, onWatchPage) {
  if (!box) return;
  const y = box.scrollTop;
  box.replaceChildren();
  if (onWatchPage) {
    box.className = '';
    if (Q.items.length < 2) return;
    box.className = 'queue-box';
  }
  box.append(h('h3', {}, icon('playlist', 'i sm'), `${Q.name || 'Queue'} · ${Q.index + 1}/${Q.items.length}`));
  if (Q.items.length < 2) { box.append(h('div', { class: 'muted', text: 'Nothing is queued after this video. Use “Play next” or “Add to queue” on any video.' })); return; }
  const rows = h('div', { class: 'rows' });
  const last = Q.items.length - 1;
  const clearMarks = () => $$('.drop-above, .drop-below', rows).forEach((x) => x.classList.remove('drop-above', 'drop-below'));
  Q.items.forEach((it, i) => {
    const arrow = (dir, to, label) => h('button', {
      class: 'icon-btn', type: 'button', title: label, disabled: to < 0 || to > last,
      onclick: (e) => { e.preventDefault(); e.stopPropagation(); moveInQueue(i, to); },
    }, icon(dir, 'i sm'));
    const r = streamRow(it, {
      compact: true, queueIndex: i,
      lead: h('span', { class: 'handle', title: 'Drag to move' }, icon('drag', 'i sm')),
      trail: h('div', { class: 'q-move' }, arrow('up', i - 1, 'Move up'), arrow('down', i + 1, 'Move down')),
    });
    r.classList.add('q-row');
    $$('a', r).forEach((a) => {
      a.draggable = false;
      a.addEventListener('click', (e) => {
        if (a.closest('.uploader, .meta')) return; // the channel link
        e.preventDefault();
        Q.index = i;
        if (location.hash.startsWith('#/watch')) { if (Q.music) nextAudioOnly = soundNext(); go(watchHref(it.url)); }
        else playInBackground(it, soundNext(), true);
      });
    });
    $$('img', r).forEach((img) => { img.draggable = false; });
    if (i === Q.index) r.classList.add('playing');
    r.draggable = true;
    // dropped on the top half of a row: goes above it; on the bottom half: below it
    const below = (e) => { const b = r.getBoundingClientRect(); return e.clientY > b.top + b.height / 2; };
    r.addEventListener('dragstart', (e) => { queueDrag = i; r.classList.add('dragging'); e.dataTransfer.effectAllowed = 'move'; e.dataTransfer.setData('text/plain', String(i)); });
    r.addEventListener('dragend', () => { queueDrag = -1; r.classList.remove('dragging'); clearMarks(); });
    r.addEventListener('dragover', (e) => {
      if (queueDrag < 0) return;
      e.preventDefault();
      clearMarks();
      r.classList.add(below(e) ? 'drop-below' : 'drop-above');
    });
    r.addEventListener('drop', (e) => {
      e.preventDefault();
      const from = queueDrag;
      queueDrag = -1;
      clearMarks();
      if (from < 0) return;
      const at = i + (below(e) ? 1 : 0);
      moveInQueue(from, from < at ? at - 1 : at);
    });
    rows.append(r);
  });
  box.append(rows);
  if (keepScroll) { box.scrollTop = y; return; }
  const cur = $('.playing', rows);
  if (cur) setTimeout(() => { box.scrollTop = cur.offsetTop - box.offsetTop - 60; }, 0);
}

function updateQueueHighlight() { drawQueue(); }

// ---------------------------------------------------------------- mini player

// Shrink the video into the corner and go back to the page it was opened from (as Back would,
// with that page scrolled to where it was), so other videos can be browsed while it plays.
function minimizePlayer() {
  if (!P.active || !P.info || !location.hash.startsWith('#/watch')) return;
  // (not while this page's video is still loading: that would leave the previous one in the corner)
  if (!sameVideo(P.info.url, new URLSearchParams(location.hash.split('?')[1] || '').get('url') || '')) return;
  if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
  let steps = 0;
  for (let e = currentEntry; e && steps < 100; steps++) {
    const at = pageTrail.get(e);
    if (!at) break;
    if (!at.hash.startsWith('#/watch')) { history.go(-steps); return; }
    e = at.prev;
  }
  go(lastBrowsePage || '#/feed');
}

function expandPlayer() {
  if (musicBarOn()) go('#/music/playing');
  else if (P.info) go(watchHref(P.info.url));
}

function updateMiniBar() {
  const btn = $('#mini-queue-btn');
  if (!btn) return;
  const n = Q.items.length;
  btn.hidden = n < 2;
  $('.n', btn).textContent = n < 2 ? '' : `${Q.index + 1}/${n}`;
  if (n < 2) toggleMiniQueue(false);
  syncMusic();
}

function toggleMiniQueue(show) {
  const panel = $('#mini-queue');
  if (!panel) return;
  const open = show ?? panel.hidden;
  panel.hidden = !open;
  $('#mini-queue-btn').classList.toggle('on', open);
  if (open) drawQueueList(panel, false, false);
}

// ---------------------------------------------------------------- Settings

// Settings: YouTube's requests around a VPN whose address it refuses, and which way they go now.
function routeRow(row, st) {
  const now = h('div', { class: 'd' });
  const draw = (s) => {
    now.textContent = s.around ? `Right now YouTube goes around your VPN, since ${new Date(s.since).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' })}.`
      : s.vpn ? 'Right now YouTube goes through your VPN.' : 'Right now no VPN is on.';
  };
  const box = h('input', { type: 'checkbox', checked: st.aroundVpn === 'on', onchange: async () => {
    try { draw(await post('route', { aroundVpn: box.checked ? 'on' : 'off' })); } catch (e) { box.checked = !box.checked; toast(e.message); }
  } });
  draw(st);
  const el = row('Go around a VPN that YouTube refuses', 'YouTube doesn’t play videos to the addresses of many VPNs. NewPipe then uses your normal internet connection for YouTube, and for nothing else; YouTube and your internet provider see what it loads there. The VPN gets another try every few hours, and whenever your connection changes.', box);
  el.firstElementChild.append(now);
  return el;
}

async function viewSettings(ctx) {
  const st = await api('stats');
  const way = await api('route');
  S = await api('settings');
  const row = (label, desc, control) => h('div', { class: 'set-row' }, h('div', { class: 'l' }, h('div', { text: label }), desc ? h('div', { class: 'd', text: desc }) : null), control);
  const toggle = (key) => h('input', { type: 'checkbox', checked: !!S[key], onchange: (e) => setSetting(key, e.target.checked) });
  // keep numbers as numbers (the refresh interval came back as text and was read as 0)
  const select = (key, options) => h('select', { onchange: (e) => setSetting(key, typeof options[0][0] === 'number' ? +e.target.value : e.target.value) },
    options.map(([v, l]) => { const o = h('option', { value: v }, l); if (String(S[key]) === String(v)) o.selected = true; return o; }));

  const result = h('div', { class: 'muted', style: { padding: '0 0 12px' } });
  const fileIn = h('input', { type: 'file', accept: '.zip,application/zip', style: { display: 'none' } });
  const modeMerge = h('input', { type: 'radio', name: 'imode', value: 'merge' });
  const modeReplace = h('input', { type: 'radio', name: 'imode', value: 'replace', checked: true });
  fileIn.addEventListener('change', async () => {
    const f = fileIn.files[0];
    if (!f) return;
    const mode = modeMerge.checked ? 'merge' : 'replace';
    if (mode === 'replace' && st.subscriptions > 0 &&
      !await confirmBox('Replace your library?', `Everything in this app (${st.subscriptions} subscriptions, ${st.stream_history} history entries, ${st.playlists} playlists) will be replaced by the backup. A safety copy is kept.`, 'Replace', true)) { fileIn.value = ''; return; }
    result.replaceChildren(h('div', { class: 'spinner', style: { width: '22px', height: '22px', borderWidth: '3px' } }));
    try {
      const r = await api('import', { mode }, f);
      result.replaceChildren(`Imported. You now have ${r.subscriptions} subscriptions, ${r.playlists} playlists, ${r.remote_playlists} saved playlists and ${r.stream_history} history entries.`);
      toast('Backup imported');
      await refreshNav();
      setTimeout(() => refreshFeed(null), 400);
    } catch (e) { result.replaceChildren('Import failed: ' + e.message); }
    fileIn.value = '';
  });
  const exportOut = h('div', { class: 'muted code', style: { padding: '0 0 12px' } });

  const view = h('div', { class: 'settings' },
    h('div', { class: 'page-head' }, h('h1', { text: 'Settings' })),
    h('section', {},
      h('h2', { text: 'Your NewPipe data' }),
      row('Import a NewPipe backup', 'On the phone: NewPipe → Settings → Backup and restore → Export database. Copy the NewPipeData-….zip here and pick it. Subscriptions, feed groups, playlists, saved playlists, watch history and resume points all come across.',
        h('button', { class: 'btn red', onclick: () => fileIn.click() }, icon('upload', 'i sm'), 'Choose backup…')),
      h('div', { class: 'set-row', style: { borderTop: 0, paddingTop: 0 } },
        h('label', { class: 'switch' }, modeReplace, 'Replace everything (like NewPipe does)'),
        h('label', { class: 'switch' }, modeMerge, 'Merge into what is here')),
      result, fileIn,
      row('Export a NewPipe backup', 'Saves a NewPipeData-….zip in your Downloads folder. NewPipe on the phone can import it (Backup and restore → Import database).',
        h('button', { class: 'btn', onclick: async () => {
          try { const r = await post('export'); exportOut.textContent = 'Saved to ' + r.path; toast('Backup saved to Downloads'); } catch (e) { exportOut.textContent = e.message; }
        } }, icon('download', 'i sm'), 'Export')),
      exportOut,
      h('div', { class: 'stats-grid' },
        [['subscriptions', 'subscriptions'], ['playlists', 'playlists'], ['remote_playlists', 'saved playlists'], ['stream_history', 'history entries'], ['feed_group', 'feed groups'], ['search_history', 'searches']]
          .map(([k, l]) => h('div', { class: 'stat' }, h('b', { text: full.format(st[k] || 0) }), h('span', { text: l }))))),
    phoneSyncSection(row),
    homeMediaSection(row),
    h('section', {},
      h('h2', { text: 'Appearance' }),
      row('Theme', null, select('theme', [['black', 'Black'], ['dark', 'Dark'], ['light', 'Light']]))),
    h('section', {},
      h('h2', { text: 'Video and audio' }),
      row('Default resolution', 'The highest picture quality picked on its own. You can still choose any quality from the player’s ⋮ menu.',
        select('quality', [['auto', 'Automatic (adapts to your connection)'], ['2160', '2160p (4K)'], ['1440', '1440p'], ['1080', '1080p'], ['720', '720p'], ['480', '480p'], ['360', '360p'], ['240', '240p']])),
      row('Preferred video format', 'Automatic picks the most compact format your computer decodes in hardware: the least data and power. H.264 uses more data for the same picture and stops at 1080p.',
        select('codec', [['auto', 'Automatic'], ['avc1', 'H.264 (most compatible)'], ['vp9', 'VP9']])),
      row('Audio language', 'For videos with several audio tracks (YouTube’s dubbed versions). When a video has no track in this language, its original audio plays.',
        select('audioLanguage', AUDIO_LANGUAGES)),
      row('Start videos as audio only', 'Like NewPipe’s background player: sound without the picture.', toggle('audioOnly')),
      row('Autoplay', 'Play a related video when one ends (only when no queue is playing).', toggle('autoplay')),
      row('Smart shuffle', 'A playlist’s Shuffle plays songs you haven’t heard lately first and the ones you just heard last, and keeps one artist’s songs apart. Off: plain random.', toggle('smartShuffle')),
      row('New songs on the radio', 'In the music player, a song’s radio and the mixes made for you also play songs like yours that you haven’t saved or downloaded, about one after every two of your own. Off: only your own songs.', toggle('radioNew')),
      row('Resume where you left off', null, toggle('resumePlayback')),
      S.platform === 'linux' ? row('Hardware video decoding', 'Uses the graphics chip, which saves power. If a video plays sound over a black picture, turn this off and reopen NewPipe.', toggle('hardwareDecoding')) : null,
      row('Captions language', 'Show captions in this language when a video has them (two-letter code, e.g. en). Leave empty for off.',
        h('input', { type: 'text', value: S.captions || '', style: { width: '90px', minWidth: '90px' }, onchange: (e) => setSetting('captions', e.target.value.trim()) }))),
    h('section', {},
      h('h2', { text: 'Content' }),
      row('Content country', 'Changes Trending and some search results.', select('country', COUNTRIES)),
      row('YouTube restricted mode', 'Hides videos that may be mature.', toggle('restricted')),
      routeRow(row, way),
      row('Show comments', null, toggle('showComments'))),
    h('section', {},
      h('h2', { text: "What's New" }),
      row('Hide Shorts', 'Leaves YouTube Shorts out of What’s New and your feed groups.', toggle('feedHideShorts')),
      row('Hide watched videos', null, toggle('feedHideWatched')),
      row('Check for new videos when the app opens', null, toggle('feedAutoRefresh')),
      row('…but not more often than every', null, select('feedAutoRefreshMinutes', [[15, '15 minutes'], [30, '30 minutes'], [60, 'hour'], [180, '3 hours'], [720, '12 hours']]))),
    h('section', {},
      h('h2', { text: 'History and privacy' }),
      row('Keep watch history', null, toggle('watchHistory')),
      row('Keep search history', null, toggle('searchHistory')),
      row('Search suggestions from YouTube', null, toggle('remoteSuggestions'))),
    h('section', {},
      h('h2', { text: 'Downloads' }),
      row('Download folder', 'Where downloaded videos, sound and captions are saved. Leave empty for your Downloads folder.',
        h('input', { type: 'text', value: S.downloadFolder || '', placeholder: 'Downloads', style: { minWidth: '260px' }, onchange: (e) => setSetting('downloadFolder', e.target.value.trim()) }))),
    macShell ? updatesSection(row) : null,
    upstreamSection(row),
    h('section', {},
      h('h2', { text: 'About' }),
      row('NewPipe Desktop ' + st.version, 'An unofficial desktop app built on NewPipe Extractor (the engine inside NewPipe). Free software under the GNU GPL v3. Video player: Shaka Player (Apache 2.0).', null),
      row('Library file', null, h('span', { class: 'code', text: st.database })),
      row('Java runtime', null, h('span', { class: 'code', text: st.java }))));
  mount(ctx, view);
}

// ---------------------------------------------------------------- official NewPipe releases

// NewPipe Extractor (this app's engine) and NewPipe (what NewPipe Sync on the phone is built on)
// come out now and then. They need merging by hand, so the notice says to ask Claude.
function upstreamText(st) {
  const parts = [];
  if (st.newpipe.newer) parts.push(`NewPipe ${st.newpipe.latest.replace(/^v/, '')} is out (NewPipe Sync is on ${st.newpipe.current.replace(/^v/, '')})`);
  if (st.extractor.newer) parts.push(`NewPipe Extractor ${st.extractor.latest.replace(/^v/, '')} is out (this app has ${st.extractor.current.replace(/^v/, '')})`);
  return parts.length ? parts.join('. ') + '. Ask Claude to merge it into NewPipe Sync and this app.' : '';
}

let upstreamShown = '';
async function upstreamNotice() {
  let st;
  try { st = await api('upstream'); } catch { return; }
  if (!st.news || st.dismissed || upstreamShown === st.news) return;
  upstreamShown = st.news;
  const box = h('div', { class: 'toast update-prompt', role: 'alertdialog' },
    h('span', { text: upstreamText(st) }),
    h('button', { class: 'toast-act', type: 'button', onclick: () => {
      const u = st.newpipe.newer ? st.newpipe.url : st.extractor.url;
      if (u) openExternal(u);
    } }, 'What’s new'),
    h('button', { class: 'toast-act later', type: 'button', onclick: () => { box.remove(); post('upstream/dismiss').catch(() => {}); } }, 'OK'));
  $('#toast-root').append(box);
}

function upstreamSection(row) {
  const label = h('div');
  const status = h('div', { class: 'd' });
  const draw = (st) => {
    const text = upstreamText(st);
    label.textContent = text ? 'A new official NewPipe release is out' : 'Up to date with the official NewPipe';
    status.textContent = (text || `This app has NewPipe Extractor ${st.extractor.current.replace(/^v/, '')}; NewPipe Sync is built on NewPipe ${st.newpipe.current.replace(/^v/, '')}.`)
      + (st.checked ? ` Checked ${fmtAgo(st.checked)}.` : ' Not checked yet.') + (st.error ? ' ' + st.error : '');
  };
  const btn = h('button', { class: 'btn', onclick: async () => {
    btn.disabled = true;
    try { draw(await post('upstream/check')); } catch (e) { toast(e.message); } finally { btn.disabled = false; }
  } }, 'Check now');
  api('upstream').then(draw).catch(() => {});
  return h('section', {},
    h('h2', { text: 'Official NewPipe releases' }),
    row('Watches NewPipe and NewPipe Extractor for new versions', 'They don’t come into this app or NewPipe Sync by themselves: when one is out, ask Claude to merge it.', null),
    h('div', { class: 'set-row' }, h('div', { class: 'l' }, label, status), btn));
}

// ---------------------------------------------------------------- phone sync

// NewPipe Sync on an Android phone keeps its subscriptions and playlists the same as this Mac's,
// over the home network. The phone does the syncing (when NewPipe opens or goes to the background
// there, and every hour); this Mac only has to be running NewPipe.
function phoneSyncSection(row) {
  const box = h('section', {}, h('h2', { text: 'Sync with your phone' }));
  const body = h('div');
  box.append(body);
  const draw = (st) => {
    const on = h('input', { type: 'checkbox', checked: !!st.enabled, onchange: async (e) => {
      try { draw(await post('sync/enable', { on: e.target.checked })); } catch (err) { toast(err.message); }
    } });
    const rows = [row('Sync with NewPipe Sync on your phone',
      `Subscriptions, playlists and saved playlists stay the same on the phone and here, both ways: add, remove or rearrange on either. The music player’s memory goes along: what played and the genres you chose count on both. The phone syncs over your home Wi-Fi while NewPipe is open on ${here()}.`, on)];
    if (st.error) rows.push(h('div', { class: 'set-row' }, h('div', { class: 'l' }, h('div', { class: 'd', text: st.error }))));
    if (st.enabled) rows.push(localNetworkRow(row, 'Your phone can’t find this Mac when its address changes.'));
    if (st.enabled) {
      rows.push(row('Pair a phone', 'Shows a code to scan with the phone’s camera. NewPipe Sync is the Android app: NewPipe with sync added.',
        h('button', { class: 'btn red', onclick: () => pairPhoneDialog(draw) }, 'Pair a phone…')));
    }
    for (const d of st.devices) {
      const when = d.lastSync ? 'Last synced ' + fmtAgo(d.lastSync) : 'Not synced yet';
      const what = [d.macChanges && d.macChanges !== 'no changes' ? 'here: ' + d.macChanges : '',
        d.phoneChanges && d.phoneChanges !== 'no changes' ? 'on the phone: ' + d.phoneChanges : '',
        d.music ? 'music player: ' + d.music : ''].filter(Boolean).join(' · ');
      rows.push(row(d.name + (d.app ? ' · NewPipe Sync ' + d.app : ''), when + (what ? ' · ' + what : ''),
        h('button', { class: 'btn ghost', onclick: async () => {
          if (!await confirmBox('Unpair this phone?', `${d.name} stops syncing with ${here()}. Nothing is deleted on either; to sync again, pair it again.`, 'Unpair', true)) return;
          try { draw(await post('sync/unpair', { key: d.key })); } catch (err) { toast(err.message); }
        } }, 'Unpair')));
    }
    if (st.enabled && st.running && st.addresses.length) {
      rows.push(h('div', { class: 'set-row' }, h('div', { class: 'l' }, h('div', { class: 'd', text: `${Here()}: ${st.macName} · ${st.addresses.join(', ')} · port ${st.port}` }))));
    }
    body.replaceChildren(...rows);
  };
  api('sync').then(draw).catch((e) => body.replaceChildren(h('div', { class: 'muted', text: e.message })));
  return box;
}

async function pairPhoneDialog(redraw) {
  let offer;
  try { offer = await post('sync/pair'); } catch (e) { toast(e.message); return; }
  const before = (await api('sync')).devices.map((d) => d.key);
  const svg = (markup) => { const d = h('div', { class: 'qr' }); d.innerHTML = markup; return d; };
  const status = h('div', { class: 'muted', text: 'Waiting for the phone…' });
  let paired = false;
  const body = h('div', { class: 'pair-one' },
    svg(offer.qr),
    h('div', {},
      h('h3', { text: 'Scan this with your phone’s camera' }),
      h('div', { class: 'd', text: 'Open the link it shows. The page has two buttons: Open in NewPipe Sync, and Download for when NewPipe Sync isn’t on the phone yet (Android asks once to allow installing from the browser; then go back to the page and tap Open).' }),
      h('div', { class: 'd', text: `NewPipe Sync starts empty and gets everything from ${here()} on the first sync; nothing is removed. The code works once, for 15 minutes.` }),
      h('a', { href: offer.download, class: 'd', text: 'NewPipe Sync download link' }),
      status));
  const dlg = modal({ title: 'Pair a phone', wide: true, body, buttons: [{ label: 'Close', cls: 'ghost' }],
    onclose: () => { clearInterval(timer); if (!paired) post('sync/pair/cancel').catch(() => {}); api('sync').then(redraw).catch(() => {}); } });
  const timer = setInterval(async () => {
    try {
      const st = await api('sync');
      const d = st.devices.find((x) => !before.includes(x.key));
      if (d && !paired) {
        paired = true;
        status.textContent = `Paired with ${d.name}. It syncs now and from now on by itself.`;
        status.className = 'pair-ok';
        redraw(st);
        setTimeout(() => dlg.close(), 4000);
      } else if (!st.pairing && !paired) {
        status.textContent = 'The code expired. Close this and pair again.';
      }
    } catch { /* engine busy: try again */ }
  }, 1500);
}

// ---------------------------------------------------------------- downloads

function fmtBytes(n) {
  if (!(n > 0)) return '';
  const u = ['B', 'KB', 'MB', 'GB'];
  let i = 0;
  while (n >= 1000 && i < u.length - 1) { n /= 1000; i++; }
  return (i ? n.toFixed(n < 10 ? 1 : 0) : n) + ' ' + u[i];
}

// Like NewPipe's download dialog: video (any quality; picture and sound are joined), sound
// only, or captions, with the file name and the audio language.
async function downloadDialog(item) {
  const body = h('div', {}, h('div', { class: 'spinner', style: { margin: '20px auto' } }));
  let kind = 'video';
  let o = null;
  let startFiles = null;
  const m = modal({ title: 'Download', wide: true, body, buttons: [
    { label: 'Cancel', cls: 'ghost' },
    { label: 'Download', cls: 'primary', onclick: (close) => (startFiles ? startFiles(close) : start(close)) },
  ] });
  try {
    o = await api('download/options', { url: item.url });
  } catch (e) {
    body.replaceChildren(h('div', { text: e.message }));
    return;
  }
  if (o.files) {
    // Home Media (the original file) and the Internet Archive (its files): as they are
    if (!o.files.length) { body.replaceChildren(h('div', { text: 'There is no file to download here.' })); return; }
    const fileSel = h('select', {}, o.files.map((f) => h('option', { value: f.id }, f.label + (f.size > 0 ? ' · ' + fmtBytes(f.size) : ''))));
    const fileName = h('input', { type: 'text', value: o.title });
    const fieldF = (label, control) => h('label', { class: 'dl-field' }, h('span', { text: label }), control);
    body.replaceChildren(fieldF('File', fileSel), fieldF('File name', fileName),
      h('div', { class: 'muted', style: { fontSize: '12px', marginTop: '8px' }, text: 'Saved to ' + o.folder }));
    startFiles = async (close) => {
      try {
        await post('downloads/add', { url: o.url, name: fileName.value.trim(), kind: 'file', choice: fileSel.value,
          label: fileSel.options[fileSel.selectedIndex].textContent.split(' · ')[0] });
        close();
        toast(`Downloading “${o.title}”`, 5000, { label: 'Show', run: () => go('#/downloads') });
        watchDownloads();
      } catch (e) { toast(e.message); }
    };
    return;
  }
  if (o.live || (!o.videos.length && !o.audios.length && !o.captions.length)) {
    body.replaceChildren(h('div', { text: o.live
      ? 'A live stream can’t be downloaded while it is live. When it has ended, YouTube usually keeps a recording that you can download.'
      : 'YouTube offers nothing to download for this video.' }));
    return;
  }
  const opt = (v, l, size) => h('option', { value: v }, l + (size > 0 ? ' · ' + fmtBytes(size) : ''));
  const maxH = parseInt(S.quality, 10) || 1080;
  const video = h('select', {}, o.videos.map((v) => opt(v.id, v.label, v.size)));
  const pick = o.videos.find((v) => v.codec === 'H.264' && v.height <= maxH && v.id.startsWith('v:')) || o.videos[0];
  if (pick) video.value = pick.id;
  const audio = h('select', {}, o.audios.map((a) => opt(a.id, a.label, a.size)));
  const track = h('select', {}, o.tracks.map((t) => h('option', { value: t.id }, t.name)));
  if (o.track) track.value = o.track;
  const caption = h('select', {}, o.captions.map((c) => h('option', { value: c.index }, c.label)));
  const capFormat = h('select', {}, h('option', { value: 'srt' }, 'SRT (works with most players)'), h('option', { value: 'vtt' }, 'WebVTT'));
  const name = h('input', { type: 'text', value: o.title });
  const field = (label, control, hint) => h('label', { class: 'dl-field' }, h('span', { text: label }), control, hint ? h('div', { class: 'muted', text: hint }) : null);
  // built when shown: the audio language picker moves between the Video and Audio tabs
  const panes = {
    video: () => o.videos.length ? [field('Quality', video, 'MP4 (H.264) plays everywhere, QuickTime included. WebM and AV1 are smaller but need a player such as VLC or IINA, or a web browser.'),
      o.tracks.length > 1 ? field('Audio language', track) : null]
      : [h('div', { class: 'muted', text: 'This video cannot be downloaded as a video.' })],
    audio: () => o.audios.length ? [field('Format', audio, 'M4A plays everywhere. Opus sounds the same at a smaller size.'),
      o.tracks.length > 1 ? field('Audio language', track) : null]
      : [h('div', { class: 'muted', text: 'This video has no sound to download on its own.' })],
    captions: () => o.captions.length ? [field('Language', caption), field('Format', capFormat)]
      : [h('div', { class: 'muted', text: 'This video has no captions.' })],
  };
  const pane = h('div', { class: 'dl-pane' });
  const tabs = h('div', { class: 'tabs' }, [['video', 'Video'], ['audio', 'Audio'], ['captions', 'Captions']].map(([k, l]) =>
    h('button', { class: 'tab', type: 'button', 'data-k': k, onclick: () => show(k) }, l)));
  const show = (k) => {
    kind = k;
    for (const b of $$('.tab', tabs)) b.classList.toggle('on', b.dataset.k === k);
    pane.replaceChildren(...panes[k]().filter(Boolean));
  };
  body.replaceChildren(tabs, pane, field('File name', name), h('div', { class: 'muted', style: { fontSize: '12px', marginTop: '8px' }, text: 'Saved to ' + o.folder }));
  show(o.videos.length ? 'video' : 'audio');

  async function start(close) {
    if (!o) { close(); return; }   // still loading, or YouTube said no
    const sel = (el) => el.options[el.selectedIndex];
    let spec;
    if (kind === 'video' && o.videos.length) spec = { kind, choice: video.value, label: sel(video).textContent.split(' · ').slice(0, 2).join(' · ') };
    else if (kind === 'audio' && o.audios.length) spec = { kind, choice: audio.value, label: sel(audio).textContent.split(' · ')[0] };
    else if (kind === 'captions' && o.captions.length) spec = { kind, choice: capFormat.value, caption: +caption.value, label: sel(caption).textContent + ' · ' + capFormat.value.toUpperCase() };
    else { close(); return; }
    if (kind !== 'captions' && o.tracks.length > 1) { spec.track = track.value; spec.label += ' · ' + sel(track).textContent; }
    try {
      await post('downloads/add', { url: o.url, name: name.value.trim(), ...spec });
      close();
      toast(`Downloading “${o.title}”`, 5000, { label: 'Show', run: () => go('#/downloads') });
      watchDownloads();
    } catch (e) { toast(e.message); }
  }
}

// While something downloads: keep the sidebar count and an open Downloads page up to date.
let dlTimer = null;
async function watchDownloads() {
  if (dlTimer) return;
  const tick = async () => {
    let d = null;
    try { d = await api('downloads'); } catch { /* engine busy */ }
    const link = $('#nav a[data-path="#/downloads"]');
    if (link && d) {
      let badge = $('.badge', link);
      if (!badge) { badge = h('b', { class: 'badge' }); link.append(badge); }
      badge.textContent = d.active ? String(d.active) : '';
      badge.hidden = !d.active;
    }
    if (d && dlPage && dlPage.isConnected) drawDownloads(d);
    dlTimer = d && (d.active || (dlPage && dlPage.isConnected)) ? setTimeout(tick, 1000) : null;
  };
  dlTimer = setTimeout(tick, 0);
}

let dlPage = null;
async function viewDownloads(ctx) {
  const d = await api('downloads');
  dlPage = h('div', { class: 'dl-list' });
  const head = h('div', { class: 'page-head' }, h('h1', { text: 'Downloads' }),
    h('button', { class: 'btn', onclick: () => post('downloads/folder').catch((e) => toast(e.message)) }, icon('group', 'i sm'), 'Open folder'),
    h('button', { class: 'btn ghost', onclick: async () => drawDownloads(await post('downloads/clear')) }, 'Clear finished'));
  if (!mount(ctx, head, dlPage)) return;
  drawDownloads(d);
  watchDownloads();
}

const DL_STATUS = { queued: 'Waiting', running: 'Downloading', paused: 'Paused', failed: 'Failed', done: 'Done' };
function drawDownloads(d) {
  if (!dlPage) return;
  if (!d.items.length) {
    dlPage.replaceChildren(h('div', { class: 'empty' }, 'Nothing downloaded yet.', h('br'), 'Use Download on any video, or Download… in its ⋮ menu.'));
    return;
  }
  const act = (path, j) => async () => { try { drawDownloads(await post('downloads/' + path, { id: j.id })); } catch (e) { toast(e.message); } };
  const rows = d.items.map((j) => {
    const live = j.status === 'running' || j.status === 'queued' || j.status === 'paused';
    const pct = j.total > 0 ? Math.min(100, Math.round(j.done * 100 / j.total)) : 0;
    const amount = j.status === 'done' ? fmtBytes(j.total)
      : j.total > 0 ? `${fmtBytes(j.done) || '0 B'} of ${fmtBytes(j.total)}` : fmtBytes(j.done);
    const phase = j.phase === 'joining' ? 'Joining picture and sound…' : j.phase === 'converting' ? 'Finishing…' : '';
    const info = phase || [DL_STATUS[j.status] || j.status, amount, j.status === 'running' && j.speed > 0 ? fmtBytes(j.speed) + '/s' : ''].filter(Boolean).join(' · ');
    const buttons = [];
    if (j.status === 'running' || j.status === 'queued') buttons.push(h('button', { class: 'btn', onclick: act('pause', j) }, 'Pause'));
    if (j.status === 'paused' || j.status === 'failed') buttons.push(h('button', { class: 'btn', onclick: act('resume', j) }, j.status === 'failed' ? 'Try again' : 'Resume'));
    if (j.status === 'done') {
      buttons.push(h('button', { class: 'btn', onclick: () => post('downloads/show', { id: j.id, open: true }).catch((e) => toast(e.message)) }, 'Open'));
      buttons.push(h('button', { class: 'btn ghost', onclick: () => post('downloads/show', { id: j.id }).catch((e) => toast(e.message)) }, S.platform === 'mac' ? 'Show in Finder' : S.platform === 'windows' ? 'Show in File Explorer' : 'Show in folder'));
    }
    buttons.push(h('button', { class: 'icon-btn', title: live || j.status === 'failed' ? 'Cancel and remove' : 'Remove from the list (the file stays)', onclick: async () => {
      if (j.status !== 'done' && !await confirmBox('Cancel this download?', `“${j.title}” will stop, and what was downloaded so far is deleted.`, 'Cancel download', true)) return;
      act('remove', j)();
    } }, icon('close', 'i sm')));
    return h('div', { class: 'dl-row' + (j.status === 'failed' ? ' failed' : '') },
      h('a', { class: 'dl-thumb', href: watchHref(j.url) }, j.thumbnail ? h('img', { src: j.thumbnail, alt: '', loading: 'lazy' }) : null),
      h('div', { class: 'dl-text' },
        h('a', { class: 'dl-title', href: watchHref(j.url), text: j.title }),
        h('div', { class: 'muted', text: [j.fileName, j.label].filter(Boolean).join(' · ') }),
        live ? h('div', { class: 'dl-bar' }, h('div', { style: { width: pct + '%' } })) : null,
        h('div', { class: 'muted dl-info', text: j.status === 'failed' && j.error ? `${info}: ${j.error}` : info })),
      h('div', { class: 'dl-buttons' }, buttons));
  });
  dlPage.replaceChildren(...rows);
}

// ---------------------------------------------------------------- updates (Mac and Windows apps)

// The Mac app's window answers through this, and the Windows app's (windows/Shell.js) in the same
// way; it is not there in the Linux app.
const macShell = (window.webkit && window.webkit.messageHandlers && window.webkit.messageHandlers.npdMac) || window.npdShell;
const mac = (action, value) => macShell.postMessage({ action, value });

// The window calls these with news about an update and when its state changes.
window.npdMacNews = (n) => (n.restart ? updatePrompt(n.text) : toast(n.text, 6000));

// "NewPipe x is ready": stays until answered. Later leaves it to install when NewPipe quits (and
// keeps it away for the rest of this run, also when the page reloads).
let updatePromptBox = null;
function updatePrompt(text) {
  if (updatePromptBox) updatePromptBox.remove();
  const close = () => { box.remove(); if (updatePromptBox === box) updatePromptBox = null; };
  const box = h('div', { class: 'toast update-prompt', role: 'alertdialog' },
    h('span', { text }),
    h('button', { class: 'toast-act', type: 'button', onclick: () => { close(); mac('restart').catch((e) => toast(e.message || String(e))); } }, 'Restart now'),
    h('button', { class: 'toast-act later', type: 'button', onclick: () => { close(); sessionStorage.setItem('npdUpdateLater', '1'); } }, 'Later'));
  updatePromptBox = box;
  $('#toast-root').append(box);
}

// An update that became ready before this page loaded (the page was reloaded): ask again.
async function askIfUpdateReady() {
  if (!macShell || sessionStorage.getItem('npdUpdateLater')) return;
  try {
    const st = await mac('state');
    if (st && st.ready) updatePrompt(st.status || 'A new version of NewPipe is ready. It installs when you quit NewPipe.');
  } catch { /* an older Mac app */ }
}
window.npdMacUpdate = (st) => showUpdateState(st);

let updateUi = null;
function updatesSection(row) {
  const auto = h('input', { type: 'checkbox', onchange: async (e) => showUpdateState(await mac('setAutomatic', e.target.checked)) });
  const label = h('div');
  const status = h('div', { class: 'd' });
  const btn = h('button', { class: 'btn', onclick: async () => {
    btn.disabled = true;
    try { showUpdateState(await mac(updateUi.ready ? 'restart' : 'check')); } catch (e) { toast(e.message || String(e)); } finally { btn.disabled = false; }
  } }, 'Check now');
  updateUi = { auto, label, status, btn, ready: false };
  mac('state').then(showUpdateState).catch(() => {});
  return h('section', {},
    h('h2', { text: 'Updates' }),
    row('Update NewPipe automatically', 'Looks for a new version when NewPipe opens and every few hours, downloads it in the background and installs it when you quit NewPipe.', auto),
    h('div', { class: 'set-row' }, h('div', { class: 'l' }, label, status), btn));
}

function showUpdateState(st) {
  if (!st || !updateUi || !updateUi.btn.isConnected) return;
  updateUi.ready = !!st.ready;
  updateUi.auto.checked = !!st.automatic;
  updateUi.label.textContent = 'NewPipe ' + st.version;
  updateUi.status.textContent = st.status || '';
  updateUi.status.hidden = !st.status;
  updateUi.btn.textContent = st.ready ? 'Restart now' : 'Check now';
  updateUi.btn.className = st.ready ? 'btn red' : 'btn';
}

const AUDIO_LANGUAGES = [['en', 'English'], ['original', 'The video’s original language'], ['es', 'Spanish'], ['pt', 'Portuguese'], ['fr', 'French'], ['de', 'German'], ['it', 'Italian'], ['nl', 'Dutch'], ['pl', 'Polish'], ['ru', 'Russian'], ['uk', 'Ukrainian'], ['tr', 'Turkish'], ['ar', 'Arabic'], ['hi', 'Hindi'], ['id', 'Indonesian'], ['vi', 'Vietnamese'], ['th', 'Thai'], ['ja', 'Japanese'], ['ko', 'Korean'], ['zh', 'Chinese']];

const COUNTRIES = [['US', 'United States'], ['GB', 'United Kingdom'], ['CA', 'Canada'], ['AU', 'Australia'], ['IE', 'Ireland'], ['NZ', 'New Zealand'], ['IN', 'India'], ['DE', 'Germany'], ['FR', 'France'], ['ES', 'Spain'], ['IT', 'Italy'], ['NL', 'Netherlands'], ['BR', 'Brazil'], ['MX', 'Mexico'], ['JP', 'Japan'], ['KR', 'South Korea'], ['PH', 'Philippines'], ['ZA', 'South Africa']];

// ==================================================================== search box

let sugTimer = null, sugIndex = -1, sugItems = [];
function hideSuggest() { const s = $('#suggest'); if (s) s.hidden = true; sugIndex = -1; }

async function showSuggest() {
  const input = $('#search-input');
  const q = input.value;
  if (/^https?:\/\//i.test(q.trim())) { hideSuggest(); return; }
  let data;
  try { data = await api('suggest', { q }); } catch { return; }
  if (input.value !== q || document.activeElement !== input) return;
  sugItems = [...data.local.map((t) => ({ t, local: true })), ...data.remote.filter((t) => !data.local.includes(t)).slice(0, 8).map((t) => ({ t }))];
  const box = $('#suggest');
  sugIndex = -1;
  if (!sugItems.length) { box.hidden = true; return; }
  box.replaceChildren(...sugItems.map((s, i) => h('div', { class: 'sug', 'data-i': i, onmousedown: (e) => { e.preventDefault(); submitSearch(s.t); } },
    icon(s.local ? 'history' : 'search', 'i sm'), h('span', { class: 't', text: s.t }),
    s.local ? h('span', { class: 'x', title: 'Remove', onmousedown: async (e) => { e.preventDefault(); e.stopPropagation(); await post('search-history/delete', { search: s.t }); showSuggest(); } }, icon('close', 'i sm')) : null)));
  box.hidden = false;
}

function moveSuggest(d) {
  const box = $('#suggest');
  if (box.hidden || !sugItems.length) return;
  // positions -1 (the typed text) .. n-1, wrapping around in both directions
  const n = sugItems.length + 1;
  sugIndex = ((sugIndex + 1 + d) % n + n) % n - 1;
  $$('.sug', box).forEach((el, i) => el.classList.toggle('on', i === sugIndex));
  if (sugIndex >= 0) $('#search-input').value = sugItems[sugIndex].t;
}

async function submitSearch(text) {
  const q = (text ?? $('#search-input').value).trim();
  hideSuggest();
  $('#search-input').blur();
  if (!q) return;
  if (/^magnet:\?/i.test(q) || /^https?:\/\/\S+\.torrent([?#]\S*)?$/i.test(q)) { saveToHomeDialog(q, null, false); return; }
  if (/^https?:\/\//i.test(q) && serviceOf(q) !== 'youtube') {
    try {
      const r = await api('resolve', { url: q });
      if (r.kind === 'stream') return go(watchHref(r.url));
      if (r.kind === 'playlist') return go(playlistHref(r.url));
    } catch (e) { toast(e.message); return; }
  }
  const yt = parseYouTube(q);
  if (yt && /youtu/i.test(q)) {
    if (yt.kind === 'stream') return go(watchHref(yt.url, yt.t));
    if (yt.kind === 'channel') return go(channelHref(yt.url));
    if (yt.kind === 'playlist') return go(playlistHref(yt.url));
    if (yt.kind === 'search') return go(searchHref(yt.q));
  }
  go(searchHref(q, null, searchServiceHere()));
}

// ==================================================================== keyboard

function onKey(e) {
  if (modalCount) return;
  const t = e.target;
  const typing = t && (t.tagName === 'INPUT' || t.tagName === 'TEXTAREA' || t.tagName === 'SELECT' || t.isContentEditable);
  if (e.altKey && e.key === 'ArrowLeft') { history.back(); e.preventDefault(); return; }
  if (e.altKey && e.key === 'ArrowRight') { history.forward(); e.preventDefault(); return; }
  if ((e.ctrlKey || e.metaKey) && (e.key === 'l' || e.key === 'k' || e.key === 'f')) { $('#search-input').focus(); $('#search-input').select(); e.preventDefault(); return; }
  if (e.key === 'Escape') { closeMenu(); hideSuggest(); if (typing) t.blur(); return; }
  if (typing || e.ctrlKey || e.metaKey || e.altKey) return;
  if (e.key === '/') { $('#search-input').focus(); e.preventDefault(); return; }
  if (!P.active || !P.video) return;
  const v = P.video;
  const onWatch = location.hash.startsWith('#/watch');
  switch (e.key) {
    case ' ': if ((!onWatch && !musicBarOn()) || t.closest('button, a')) return; togglePlay(); break;
    case 'k': case 'K': togglePlay(); break;
    case 'j': case 'J': v.currentTime = Math.max(0, v.currentTime - 10); break;
    case 'l': case 'L': v.currentTime += 10; break;
    case 'ArrowLeft': if (!onWatch) return; v.currentTime = Math.max(0, v.currentTime - 5); break;
    case 'ArrowRight': if (!onWatch) return; v.currentTime += 5; break;
    case 'm': case 'M': v.muted = !v.muted; break;
    case 'f': case 'F': if (!onWatch) return; if (document.fullscreenElement) document.exitFullscreen(); else $('#shaka-box').requestFullscreen().catch(() => {}); break;
    case 'i': case 'I': if (onWatch) minimizePlayer(); else expandPlayer(); break;
    case 'N': playNext(false); break;
    case 'P': playPrevious(); break;
    case '>': v.playbackRate = Math.min(4, v.playbackRate + 0.25); toast(`Speed ${v.playbackRate}×`, 1200); break;
    case '<': v.playbackRate = Math.max(0.25, v.playbackRate - 0.25); toast(`Speed ${v.playbackRate}×`, 1200); break;
    default:
      if (/^[0-9]$/.test(e.key) && onWatch && v.duration) { v.currentTime = v.duration * (+e.key) / 10; break; }
      return;
  }
  e.preventDefault();
}

// ==================================================================== start

async function boot() {
  try {
    S = await api('settings');
  } catch (e) {
    document.body.replaceChildren(errorCard(e));
    return;
  }
  applyTheme();
  $('#nav-back').append(icon('back'));
  $('#nav-back').addEventListener('click', () => history.back());
  $('#nav-fwd').append(icon('fwd'));
  $('#nav-fwd').addEventListener('click', () => history.forward());
  $('#search-go').append(icon('search'));
  $('#mini-queue-btn').prepend(icon('playlist', 'i sm'));
  $('#mini-next').append(icon('next'));
  $('#mini-expand').append(icon('expand'));
  $('#mini-close').append(icon('close'));
  $('#mini-queue-btn').addEventListener('click', () => toggleMiniQueue());
  $('#mini-next').addEventListener('click', () => playNext(false));
  $('#mini-expand').addEventListener('click', () => expandPlayer());
  $('#mini-title').addEventListener('click', () => expandPlayer());
  $('#mini-close').addEventListener('click', () => closePlayer());

  const input = $('#search-input');
  $('#search-form').addEventListener('submit', (e) => { e.preventDefault(); submitSearch(); });
  input.addEventListener('input', () => { clearTimeout(sugTimer); sugTimer = setTimeout(showSuggest, 140); });
  input.addEventListener('focus', () => { clearTimeout(sugTimer); sugTimer = setTimeout(showSuggest, 60); });
  input.addEventListener('blur', () => setTimeout(hideSuggest, 120));
  input.addEventListener('keydown', (e) => {
    if (e.key === 'ArrowDown') { moveSuggest(1); e.preventDefault(); } else if (e.key === 'ArrowUp') { moveSuggest(-1); e.preventDefault(); }
  });
  document.addEventListener('keydown', onKey);
  document.addEventListener('click', (e) => {
    // links with an outside address open in the normal web browser
    const a = e.target.closest('a[href]');
    if (a && /^https?:/i.test(a.getAttribute('href')) && !a.closest('.w-desc, .ctext, .about')) { e.preventDefault(); openExternal(a.href); }
  });
  window.addEventListener('beforeunload', () => saveProgress());
  window.addEventListener('online', () => checkInternet());
  window.addEventListener('offline', () => checkInternet());
  document.addEventListener('visibilitychange', () => {
    if (!document.hidden && Date.now() - NET.checkedAt > 60000) checkInternet();
  });
  buildMusicBar();
  await refreshNav();
  watchFeed();
  if (!location.hash) history.replaceState(null, '', '#/feed');
  render();
  if (HM.signedIn) await askLocalNetwork();     // first: it may be why the server can't be found
  checkInternet();
  askIfUpdateReady();
  // the engine asks GitHub a minute after it starts, then twice a day
  setTimeout(upstreamNotice, 90000);
  setInterval(upstreamNotice, 3600000);
}

boot();
