// Tries the built Windows app for real, on Windows: installs it, opens it on a library of its own
// (in a folder with a space and letters outside English), talks to its page through WebView2's
// debugging port, lets it update itself from a feed on this computer, closes it and uninstalls it.
//   node packaging/windows/test-windows.cjs        (after build-windows.sh; Node 22 or newer)
// It uninstalls NewPipe at the end, so don't run it on a PC where you use the app.
const { execFileSync, spawn, spawnSync } = require('node:child_process');
const crypto = require('node:crypto');
const fs = require('node:fs');
const http = require('node:http');
const os = require('node:os');
const path = require('node:path');

const ROOT = path.resolve(__dirname, '..', '..');
const DIST = path.join(ROOT, 'dist');
const VERSION = /VERSION = "(.*)";/.exec(fs.readFileSync(path.join(ROOT, 'backend/src/main/java/npd/Server.java'), 'utf8'))[1];
const SETUP = path.join(DIST, `NewPipe-${VERSION}-windows-setup.exe`);
const INSTALLED = path.join(process.env.LOCALAPPDATA, 'Programs', 'NewPipe');
const EXE = path.join(INSTALLED, 'NewPipe.exe');
const DATA = fs.mkdtempSync(path.join(os.tmpdir(), 'NewPipe tëst '));
const CDP = 9333, FEED = 8099, FAMILY = 8098, FILMS = 8097, NEXT = '99.0.0';
const LIST = 'ab'.repeat(16);
const env = {
  ...process.env, NPD_DATA_DIR: DATA, NPD_UPDATE_FEED: `http://127.0.0.1:${FEED}/latest.json`,
  NPD_DEVTOOLS_PORT: String(CDP),
};
const QUIET = ['/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', '/SP-'];

let failed = 0;
const check = (name, ok, detail) => {
  console.log(`${ok ? 'ok   ' : 'FAIL '} ${name}${detail === undefined ? '' : ': ' + JSON.stringify(detail)}`);
  if (!ok) failed++;
  return ok;
};
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
async function until(seconds, what) {
  const end = Date.now() + seconds * 1000;
  for (;;) {
    let v;
    try { v = await what(); } catch { v = null; }
    if (v || Date.now() > end) return v;
    await sleep(300);
  }
}
const running = (exe) => {
  const list = spawnSync('powershell', ['-NoProfile', '-Command',
    `@(Get-CimInstance Win32_Process -Filter "Name='${exe}'" | Where-Object { $_.ExecutablePath -like '${INSTALLED}*' }).Count`], { encoding: 'utf8' });
  return parseInt(list.stdout, 10) || 0;
};
const installedVersion = () => spawnSync('powershell', ['-NoProfile', '-Command',
  "(Get-ItemProperty HKCU:\\Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\* | Where-Object { $_.DisplayName -like 'NewPipe*' }).DisplayVersion"],
{ encoding: 'utf8' }).stdout.trim();
const screenshot = (name) => spawnSync('powershell', ['-NoProfile', '-Command',
  'Add-Type -AssemblyName System.Windows.Forms,System.Drawing; $b=[System.Windows.Forms.Screen]::PrimaryScreen.Bounds;'
  + '$i=New-Object System.Drawing.Bitmap $b.Width,$b.Height; [System.Drawing.Graphics]::FromImage($i).CopyFromScreen($b.Location,[System.Drawing.Point]::Empty,$b.Size);'
  + `$i.Save('${path.join(DIST, name)}')`]);

/** A made-up family server for Home Media, with one list of 150 songs; {@code asked}: for what. */
function familyServer(asked) {
  const b = fs.readFileSync(path.join(ROOT, 'android', 'home-test', 'song.m4a'));
  // as songs saved from YouTube are: the index ("moov") after the sound
  const boxes = {};
  for (let i = 0; i < b.length; i += b.readUInt32BE(i)) boxes[b.toString('latin1', i + 4, i + 8)] = [i, i + b.readUInt32BE(i)];
  const moov = Buffer.from(b.subarray(...boxes.moov)), chunks = moov.indexOf('stco');
  for (let i = 0, at = chunks + 12; i < moov.readUInt32BE(chunks + 8); i++, at += 4) moov.writeUInt32BE(moov.readUInt32BE(at) - moov.length, at);
  // ... and the cover at the end of that
  const box = (type, ...inside) => {
    const d = Buffer.concat(inside), h = Buffer.alloc(8);
    h.writeUInt32BE(d.length + 8);
    h.write(type, 4, 'latin1');
    return Buffer.concat([h, d]);
  };
  const cover = box('udta', box('meta', Buffer.alloc(4), box('ilst', box('covr', box('data', Buffer.from([0, 0, 0, 13, 0, 0, 0, 0]), Buffer.alloc(90000, 7))))));
  moov.writeUInt32BE(moov.length + cover.length);
  const song = Buffer.concat([b.subarray(0, boxes.moov[0]), b.subarray(boxes.moov[1]), moov, cover]);
  const gif = Buffer.from('R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7', 'base64');
  const item = (i) => {
    const Id = (i + 1).toString(16).padStart(32, '0');
    return { Id, Name: 'Song ' + i, Type: 'Audio', MediaType: 'Audio', RunTimeTicks: 1500000000, ImageTags: { Primary: 't' },
      MediaSources: [{ Id, Container: 'm4a', Size: song.length, MediaStreams: [{ Type: 'Audio', Index: 0, Codec: 'aac', BitRate: 23000 }] }] };
  };
  return http.createServer(async (q, r) => {
    const u = new URL(q.url, 'http://family'), p = u.pathname;
    asked.push(p);
    q.resume();
    const send = (type, body) => { r.setHeader('Content-Type', type); r.end(body); };
    const json = (o) => send('application/json', JSON.stringify(o));
    if (p.startsWith('/Audio/')) {
      await sleep(300);
      const [, from, to] = /bytes=(\d+)-(\d*)/.exec(q.headers.range || 'bytes=0-');
      const part = song.subarray(+from, to ? +to + 1 : song.length);
      if (q.headers.range) {
        r.statusCode = 206;
        r.setHeader('Content-Range', `bytes ${from}-${+from + part.length - 1}/${song.length}`);
      }
      r.setHeader('Content-Length', part.length);
      send('audio/mp4', part);
    } else if (p.includes('/Images/')) send('image/gif', gif);
    else if (p === '/System/Info/Public') json({ Id: 'f'.repeat(32), ProductName: 'Jellyfin Server' });
    else if (p === '/Users/AuthenticateByName') json({ AccessToken: 't', ServerId: 'f'.repeat(32), User: { Id: 'e'.repeat(32), Name: 'tester' } });
    else if (p === '/Items/' + LIST) json({ Id: LIST, Name: 'A long list', Type: 'Playlist', IsFolder: true });
    else if (p === `/Playlists/${LIST}/Items`) {
      const from = +u.searchParams.get('StartIndex'), count = Math.min(150 - from, +(u.searchParams.get('Limit') ?? 150));
      json({ TotalRecordCount: 150, Items: Array.from({ length: count }, (_, i) => item(from + i)) });
    } else if (/^\/Items\/0/.test(p)) json(item(parseInt(p.slice(7), 16) - 1));
    else json({ Items: [], TotalRecordCount: 0 });
  }).listen(FAMILY, '127.0.0.1');
}

/** The app's page: run something in it and get the answer. */
async function page() {
  let seen = 'nothing yet';
  const target = await until(45, async () => {
    try { seen = await (await fetch(`http://127.0.0.1:${CDP}/json`)).json(); } catch (e) { seen = String(e.cause || e); throw e; }
    return seen.find((t) => t.webSocketDebuggerUrl && t.url.startsWith('http://127.0.0.1:'));
  });
  if (!target) {
    console.log('      the debugging port says', JSON.stringify(seen));
    console.log('      web view:', spawnSync('powershell', ['-NoProfile', '-Command',
      "(Get-CimInstance Win32_Process -Filter \"Name='msedgewebview2.exe'\" | Select-Object -First 1).CommandLine"], { encoding: 'utf8' }).stdout.trim());
    return null;
  }
  const ws = new WebSocket(target.webSocketDebuggerUrl);
  await new Promise((ok, no) => { ws.onopen = ok; ws.onerror = () => no(new Error('no debugging connection')); });
  const waiting = new Map();
  let id = 0;
  ws.onmessage = (e) => { const m = JSON.parse(e.data); if (waiting.has(m.id)) { waiting.get(m.id)(m); waiting.delete(m.id); } };
  return {
    url: target.url,
    async run(expression) {
      const answer = await Promise.race([sleep(30000).then(() => ({ error: { message: 'no answer in 30 s' } })), new Promise((ok) => {
        waiting.set(++id, ok);
        ws.send(JSON.stringify({ id, method: 'Runtime.evaluate',
          params: { expression: `(async () => (${expression}))()`, awaitPromise: true, returnByValue: true, userGesture: true } }));
      })]);
      if (answer.error) throw new Error(answer.error.message);
      if (answer.result.exceptionDetails) throw new Error(answer.result.exceptionDetails.exception?.description || 'the page threw an error');
      return answer.result.result.value;
    },
    close: () => ws.close(),
  };
}

async function main() {
  // ---- install
  execFileSync(SETUP, [...QUIET, `/LOG=${path.join(DIST, 'setup.log')}`]);
  if (!check('installs for this person, without asking for rights', fs.existsSync(EXE))) return;
  check('Windows knows its version', installedVersion() === VERSION, installedVersion());

  // ---- open
  spawn(EXE, [], { env, detached: true, stdio: 'ignore' }).unref();
  let p = await page();
  if (!check('the window shows the app', !!p)) return;
  const loaded = () => until(20, () => p.run("typeof S !== 'undefined' && S.platform"));   // (the page's scripts)
  await loaded();
  const s = await p.run('api("settings")');
  check('the engine knows it is on Windows', s.platform === 'windows' && s.version === VERSION, [s.platform, s.version]);
  check('the library is in the folder it was given', fs.realpathSync.native(s.dataDir) === fs.realpathSync.native(DATA) && fs.existsSync(path.join(DATA, 'newpipe.db')), [s.dataDir, DATA]);
  const saved = await p.run('post("export").catch((e) => ({ path: "", error: e.message }))');
  check('a backup is saved in Downloads', fs.existsSync(saved.path) && /NewPipeData-.*\.zip$/.test(saved.path), saved);
  if (saved.path) fs.rmSync(saved.path);
  console.log('      plays', await p.run('CAPS'));
  const st = await p.run('npdShell.postMessage({ action: "state" })');
  check('Settings → Updates reaches the window', st.version === VERSION && st.canUpdate === true, st);
  check('a wrong request is refused', await p.run('npdShell.postMessage({ action: "nope" }).then(() => false, (e) => e.message === "unknown action")'));

  const small = await p.run('[innerWidth, innerHeight]');
  await p.run("document.querySelector('#view').requestFullscreen()");
  const full = await until(8, () => p.run('innerWidth >= screen.width && innerHeight >= screen.height && [innerWidth, innerHeight]'));
  check('full screen covers the screen', !!full, full || await p.run('[innerWidth, innerHeight, screen.width, screen.height]'));
  await p.run('document.exitFullscreen()');
  check('and goes back', !!await until(8, () => p.run(`innerWidth === ${small[0]} && innerHeight === ${small[1]}`)));

  // ---- a second start hands its link over
  const again = spawnSync(EXE, ['https://archive.org/details/TheGoat'], { env, timeout: 15000 });
  check('a second start leaves', again.status === 0, again.status);
  check('and its link opens in the first', !!await until(15, () => p.run("location.hash.includes('TheGoat')")));
  const plays = await until(40, () => p.run('P.video && P.video.currentTime > 1 && [P.video.videoWidth, P.video.currentTime]'));
  // (archive.org is often slow: worth knowing, no reason to call the build broken)
  console.log(plays ? `ok    a film plays: ${JSON.stringify(plays)}` : 'note  the film from archive.org did not start within 40 s');
  screenshot('newpipe-windows-screenshot.png');
  // YouTube often turns GitHub's machines away: worth knowing too, no more than that
  const tube = await p.run(`(async () => {
    try {
      const info = await streamInfo('https://www.youtube.com/watch?v=aqz-KE-bpKQ');
      await startPlayback(info, { startAt: 30 });
      for (let i = 0; i < 40; i++) {
        if (P.video.currentTime > 32) break;
        await new Promise((r) => setTimeout(r, 500));
      }
      const t = P.player.getVariantTracks().find((x) => x.active) || {};
      return { title: info.title, at: P.video.currentTime, size: P.video.videoWidth + 'x' + P.video.videoHeight, picture: t.videoCodec, sound: t.audioCodec };
    } catch (e) { return { error: e.message }; }
  })()`).catch((e) => ({ error: e.message }));
  console.log(`${tube.at > 32 ? 'ok    a YouTube video plays' : 'note  YouTube did not play here'}: ${JSON.stringify(tube)}`);

  // ---- the music player, on made-up songs (silence, so nothing is asked of YouTube)
  const music = await p.run(`(async () => {
    const wait = (ms) => new Promise((r) => setTimeout(r, ms));
    const until = async (what) => { for (let i = 0; i < 80; i++) { if (what()) return true; await wait(100); } return false; };
    await closePlayer();
    const songs = ['Amazing Grace', 'Abide With Me', 'Be Thou My Vision', 'Rock of Ages', 'Blessed Assurance', 'Holy, Holy, Holy',
      'It Is Well With My Soul', 'Nearer, My God, to Thee', 'How Firm a Foundation', 'Come Thou Fount'].map((t, i) => ({ type: 'stream',
      url: 'https://www.youtube.com/watch?v=madeup0000' + i, title: 'Choir ' + (i % 3) + ' - ' + t, uploader: 'Choir ' + (i % 3), duration: 180, streamType: 'VIDEO_STREAM' }));
    const { uid } = await post('playlists/create', { name: 'hymns' });
    for (const item of songs) await post('playlists/add', { uid, item });
    const wav = new Uint8Array(44 + 8000 * 3).fill(128), d = new DataView(wav.buffer), n = 8000 * 3;
    [[0, 'RIFF'], [8, 'WAVEfmt '], [36, 'data']].forEach(([o, t]) => [...t].forEach((c, i) => d.setUint8(o + i, c.charCodeAt(0))));
    [[4, 36 + n], [16, 16], [24, 8000], [28, 8000], [40, n]].forEach(([o, v]) => d.setUint32(o, v, true));
    [[20, 1], [22, 1], [32, 1], [34, 8]].forEach(([o, v]) => d.setUint16(o, v, true));
    const sound = { id: 'a', url: URL.createObjectURL(new Blob([wav], { type: 'audio/wav' })), mime: 'audio/wav', label: 'Original', kind: 'direct' };
    const real = window.fetch;
    window.fetch = (u, o) => {
      const url = /api\\/stream[?]/.test(String(u)) && new URL(String(u), location.href).searchParams.get('url');
      const item = songs.find((x) => x.url === url);
      return item ? Promise.resolve(new Response(JSON.stringify({ ...item, service: 'youtube', item, related: [], subtitles: [],
        player: { sources: [sound], audio: sound, default: 'a', progressive: [] } }), { headers: { 'Content-Type': 'application/json' } })) : real(u, o);
    };
    try {
      location.hash = '#/music';
      const front = await until(() => $('.m-shelf') && $('.m-tile'));
      const shelves = [...document.querySelectorAll('.m-head h2')].map((x) => x.textContent);
      await playList('genre', 'hymns', 'Hymns');
      const first = await until(() => P.video && P.video.currentTime > 0.5 && !P.video.paused);
      const bar = !$('#music-bar').hidden && $('#mb-name').textContent;
      const next = await until(() => Q.index === 1 && P.info.url === Q.items[1].url && P.video.currentTime > 0.3);
      return { front, shelves, first, bar, next, songs: Q.items.length };
    } finally { window.fetch = real; }
  })()`).catch((e) => ({ error: e.message }));
  check('the music player sorts the songs and plays them one after the other',
    music.front && music.first && !!music.bar && music.next && music.songs === 10, music);
  screenshot('newpipe-windows-music.png');
  await p.run('closePlayer()');

  // ---- Home Media: a song that is started goes before its list's pictures, and the list goes on
  // past the server's first hundred
  const asked = [];
  const family = familyServer(asked);
  await new Promise((ok) => family.on('listening', ok));      // (the first server takes a while)
  const tools = `const wait = (ms) => new Promise((r) => setTimeout(r, ms));
    const until = async (what) => { for (let i = 0; i < 100; i++) { if (what()) return true; await wait(100); } return false; };`;
  const inView = await p.run(`(async () => {
    ${tools}
    await post('home/address', { address: 'http://127.0.0.1:${FAMILY}' });
    await post('home/signin', { user: 'tester', password: 'made up' });
    location.hash = '#/playlist?url=' + encodeURIComponent('http://127.0.0.1:${FAMILY}/web/#/list?parentId=${LIST}');
    await until(() => $$('#main img').length >= 100);
    await wait(1000);
    return $$('#main img').filter((x) => x.naturalWidth > 0).length;
  })()`).catch((e) => ({ error: e.message }));
  check('a long list opens with only the pictures near its top', inView > 0 && inView < 60, inView);
  asked.length = 0;
  const song = await p.run(`(async () => {
    ${tools}
    const t = performance.now();
    $$('#main button').find((x) => x.textContent.trim() === 'Background').click();
    await wait(50);
    const far = $$('#main img')[80];
    far.scrollIntoView();
    const plays = await until(() => P.video && P.video.currentTime > 0.3 && !P.video.paused);
    const ms = Math.round(performance.now() - t);
    const picture = await until(() => far.naturalWidth > 0);
    P.video.currentTime = 120;
    const skips = await until(() => P.video.currentTime > 120.3 && P.info.title === 'Song 0');
    $$('#main img').at(-1).scrollIntoView();
    const more = await until(() => $$('#main img').length >= 150);
    return { plays, ms, picture, from: new URL(far.src).hostname, skips, more,
      songs: new Set($$('#main a[href*="details"]').map((x) => x.href)).size };
  })()`).catch((e) => ({ error: e.message }));
  const firstSound = asked.findIndex((x) => x.startsWith('/Audio/')), firstPicture = asked.findIndex((x) => x.includes('/Images/'));
  check('a song of the family server plays, and goes before the pictures',
    song.plays && song.skips && firstSound >= 0 && firstPicture > firstSound, { ...song, firstSound, firstPicture });
  check("the pictures come after it, from this computer's other name", song.picture && song.from === 'localhost', song.from);
  check('a list longer than a hundred goes on to its end', song.more && song.songs === 150, song.songs);
  const skipped = await p.run(`(async () => {
    ${tools}
    const said = new Set();
    const ear = new MutationObserver(() => { const x = ($('.player-msg')?.innerText || '').trim(); if (x) said.add(x); });
    ear.observe(document.body, { subtree: true, childList: true, attributes: true });
    Q.index = 20;                                           // (the next three are here already)
    for (const ms of [0, 200, 10, 40, 3, 90, 20, 150, 60, 5, 120, 30]) { playNext(false); await wait(ms); }
    const plays = await until(() => P.info.title === 'Song 32' && P.video.currentTime > 0.3 && !P.video.paused);
    ear.disconnect();
    return { plays, title: P.info.title, said: [...said] };
  })()`).catch((e) => ({ error: e.message }));
  check('who skips through songs hears the last one, and no word of the others', skipped.plays && !skipped.said.length, skipped);
  screenshot('newpipe-windows-home-media.png');
  await p.run("closePlayer().then(() => post('home/signout', {}))").catch(() => {});
  family.close();
  family.closeAllConnections();

  // ---- Home Media: a film follows its connection. Another made-up server converts it while it
  // plays, over a line as slow as is wanted (android/home-test/server.py)
  const converts = spawn('python', [path.join(ROOT, 'android', 'home-test', 'server.py'), String(FILMS)], { stdio: 'ignore' });
  const line = (bps) => fetch(`http://127.0.0.1:${FILMS}/test/line?bps=${bps}&trip=0.2`).then((x) => x.json());
  await until(30, () => line(2500000));
  const moves = `let was = -1;
    const moves = () => {
      const v = P.video, at = v.seeking || v.paused || P.player.isBuffering() ? -1 : v.currentTime, on = was >= 0 && at > was && at < was + 1;
      was = at;
      return on;
    };`;
  const film = await p.run(`(async () => {
    ${tools} ${moves}
    await post('home/address', { address: 'http://127.0.0.1:${FILMS}' });
    await post('home/signin', { user: 'tester', password: 'made up' });
    location.hash = '#/home/Movies';
    const card = () => $$('#view a').find((x) => x.href.includes('c'.repeat(32)));
    await until(card);
    for (let i = 0; i < 30 && !(await post('home/speed')).known; i++) await wait(300);
    const t = performance.now();
    card().click();
    await until(() => isFilm() && moves());
    const starts = (performance.now() - t) / 1000;
    window.filmStops = 0;
    P.player.addEventListener('buffering', (e) => { if (e.buffering) window.filmStops++; });
    return { starts, width: P.video.videoWidth, says: ($('#quality-now') || {}).textContent };
  })()`).catch((e) => ({ error: e.message }));
  check('a film starts within five seconds, as big as its connection carries', film.starts > 0 && film.starts < 5 && film.width === 854, film);
  const now = '[P.video.videoWidth, Math.round(P.video.currentTime), window.filmStops]';
  await line(800000);
  const slower = await until(70, () => p.run(`P.video.videoWidth < 640 && ${now}`)) || await p.run(now);
  check('the connection gets slower: a smaller picture, and no stop', slower[0] < 640 && slower[2] === 0, slower);
  await line(12000000);
  const faster = await until(70, () => p.run(`P.video.videoWidth > 1200 && ${now}`)) || await p.run(now);
  check('it gets faster: a better one', faster[0] > 1200 && faster[2] === 0, faster);
  screenshot('newpipe-windows-film.png');
  const jump = await p.run(`(async () => {
    ${tools} ${moves}
    const t = performance.now();
    P.video.currentTime = 2700;
    const plays = await until(moves);
    return { plays, takes: (performance.now() - t) / 1000, at: P.video.currentTime };
  })()`).catch((e) => ({ error: e.message }));
  check('a jump to a place that is not loaded takes no longer than a start', jump.plays && jump.takes < 5 && jump.at > 2699 && jump.at < 2710, jump);
  await p.run("closePlayer().then(() => post('home/signout', {}))").catch(() => {});
  converts.kill();

  // ---- update from a feed on this computer
  const next = path.join(ROOT, 'build', 'windows', 'next', `NewPipe-${NEXT}-windows-setup.exe`);
  const sha = crypto.createHash('sha256').update(fs.readFileSync(next)).digest('hex');
  let digest = 'sha256:' + '0'.repeat(64);
  const feed = http.createServer((q, r) => {
    if (q.url !== '/latest.json') { fs.createReadStream(next).pipe(r); return; }
    r.setHeader('Content-Type', 'application/json');
    r.end(JSON.stringify({ tag_name: 'v' + NEXT, draft: false, prerelease: false, assets: [
      { name: 'NewPipe-99.0.0-mac.dmg', browser_download_url: 'https://example.invalid/', digest },
      { name: path.basename(next), browser_download_url: `http://127.0.0.1:${FEED}/setup.exe`, digest }] }));
  }).listen(FEED, '127.0.0.1');
  const state = () => p.run('npdShell.postMessage({ action: "state" })');
  await p.run('npdShell.postMessage({ action: "check" })');
  const bad = await until(40, async () => { const x = await state(); return /thrown away/.test(x.status) && x; });
  check('a download that is not what GitHub published is thrown away', !!bad && !bad.ready, (bad || await state()).status);
  digest = 'sha256:' + sha;
  await p.run('npdShell.postMessage({ action: "check" })');
  const ready = await until(40, async () => { const x = await state(); return x.ready && x; });
  if (check('a new version is downloaded and checked', !!ready, (ready || await state()).status)) {
    await p.run('void npdShell.postMessage({ action: "restart" })').catch(() => {});
    p.close();
    check('Restart now puts it in place', !!await until(90, () => installedVersion() === NEXT), installedVersion());
    p = await page();
    check('and opens it again on the same library', !!p && !!await loaded() && (await p.run('api("settings")')).dataDir === s.dataDir);
  }
  feed.close();
  feed.closeAllConnections();

  // ---- close and uninstall
  spawnSync('powershell', ['-NoProfile', '-Command', '(Get-Process NewPipe).CloseMainWindow()']);
  check('closing the window ends the app', !!await until(20, () => running('NewPipe.exe') === 0));
  check('and its engine', !!await until(10, () => running('java.exe') === 0));
  if (p) p.close();
  spawnSync(path.join(INSTALLED, 'unins000.exe'), QUIET);
  check('uninstalling removes the app', !!await until(30, () => !fs.existsSync(EXE)));
  check('and keeps the library', fs.existsSync(path.join(DATA, 'newpipe.db')));
}

main().catch((e) => { console.error(e); failed++; }).finally(() => {
  for (const f of ['engine.log', 'update.log', 'update-setup.log', 'window.json']) {
    if (fs.existsSync(path.join(DATA, f))) fs.copyFileSync(path.join(DATA, f), path.join(DIST, 'test-' + f));
  }
  if (failed) {
    screenshot('newpipe-windows-failure.png');
    try { console.log('--- engine.log\n' + fs.readFileSync(path.join(DATA, 'engine.log'), 'utf8').slice(-6000)); } catch { /* it never started */ }
  }
  console.log(failed ? `${failed} FAILED` : 'ALL PASSED');
  process.exit(failed ? 1 : 0);
});
