// Runs in the app's pages before their own code: gives them the window's update messages in the
// shape the Mac window has (a postMessage that answers with a promise). See web/app.js, macShell.
(() => {
  if (window !== window.top || !window.chrome || !window.chrome.webview) return;
  const waiting = new Map();
  let last = 0;
  window.chrome.webview.addEventListener('message', (e) => {
    const m = e.data;
    const w = m && waiting.get(m.reply);
    if (!w) return;
    waiting.delete(m.reply);
    if (m.error) w.no(new Error(m.error)); else w.ok(m.value);
  });
  window.npdShell = {
    postMessage: (msg) => new Promise((ok, no) => {
      waiting.set(++last, { ok, no });
      window.chrome.webview.postMessage({ id: last, action: msg.action, value: msg.value });
    }),
  };
})();
