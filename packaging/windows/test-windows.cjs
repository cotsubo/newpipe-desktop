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
const CDP = 9333, FEED = 8099, NEXT = '99.0.0';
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
