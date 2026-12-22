using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Net;
using System.Threading.Tasks;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

namespace NewPipeDesktop
{
    internal sealed class MainWindow : Form
    {
        private const string PageStyle = "<!doctype html><meta charset=utf-8><style>"
            + "html,body{margin:0;height:100%;background:#000;color:#eee;font:15px 'Segoe UI',system-ui,sans-serif}"
            + ".c{height:100%;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:18px;text-align:center;padding:24px;box-sizing:border-box}"
            + "p{max-width:560px;line-height:1.5;color:#bbb}code{background:#1b1b1b;padding:2px 6px;border-radius:4px}</style>";

        /// <summary>The right-click menu keeps what makes sense in an app (not "Save as", "Print"…).</summary>
        private static readonly HashSet<string> MenuItems = new HashSet<string>
        {
            "undo", "redo", "cut", "copy", "paste", "pasteAndMatchStyle", "selectAll", "copyLinkLocation",
            "copyImageLocation", "inspectElement",
        };

        private readonly Prefs prefs = new Prefs();
        private readonly WebView2 view;
        private readonly Label cover;      // "Starting NewPipe…", and errors before there is a page
        private readonly Engine engine = new Engine();
        private readonly Updater updater;
        private readonly Queue<string> pendingLinks = new Queue<string>();

        private Uri home;                  // http://127.0.0.1:PORT/TOKEN/
        private bool webReady;             // the web view is set up
        private bool pageShown;            // the app's page has loaded
        private bool closing, closed;
        private bool keyFullScreen, videoFullScreen, isFullScreen, wasMaximized;
        private Rectangle normalBounds;

        internal MainWindow(string[] links)
        {
            foreach (var l in links) pendingLinks.Enqueue(l);
            Text = "NewPipe";
            BackColor = Color.Black;
            AutoScaleMode = AutoScaleMode.Dpi;
            try { Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath); }
            catch (Exception e) when (e is ArgumentException || e is IOException) { /* the default icon */ }
            view = new WebView2 { Dock = DockStyle.Fill, DefaultBackgroundColor = Color.Black };
            cover = new Label
            {
                Dock = DockStyle.Fill, TextAlign = ContentAlignment.MiddleCenter, BackColor = Color.Black,
                ForeColor = Color.FromArgb(238, 238, 238), Font = new Font("Segoe UI", 11f), Text = "Starting NewPipe…",
                Padding = new Padding(24),
            };
            Controls.Add(cover);   // the first one is in front
            Controls.Add(view);
            PlaceWindow();

            updater = new Updater(prefs);
            updater.News += ShowUpdateNews;
            updater.Changed += TellPageAboutUpdate;
            engine.Ready += url => OnWindow(() => EngineReady(url));
            engine.Stopped += code => OnWindow(() => EngineStopped(code));
            view.KeyDown += OnViewKey;
        }

        // ------------------------------------------------------------ starting

        protected override void OnHandleCreated(EventArgs e)
        {
            base.OnHandleCreated(e);
            Native.DarkTitleBar(Handle);
        }

        protected override async void OnLoad(EventArgs e)
        {
            base.OnLoad(e);
            if (!Engine.Complete)
            {
                ShowCover("NewPipe is incomplete: its engine is missing.\n\nInstall NewPipe again.");
                return;
            }
            try
            {
                engine.Start();
            }
            catch (Exception x) when (x is System.ComponentModel.Win32Exception || x is IOException)
            {
                ShowCover("NewPipe could not start its engine.\n\n" + x.Message);
                return;
            }
            try
            {
                await SetUpWebView();
            }
            catch (WebView2RuntimeNotFoundException)
            {
                ShowCover("NewPipe needs Microsoft’s WebView2, which is missing on this PC.\n\n"
                    + "Click here to download it from Microsoft, install it, and open NewPipe again.");
                cover.Cursor = Cursors.Hand;
                cover.Click += (s, a) => OpenOutside("https://go.microsoft.com/fwlink/p/?LinkId=2124703");
                return;
            }
            catch (Exception x)
            {
                if (closing) return;
                ShowCover("NewPipe could not open its page.\n\n" + x.Message);
                return;
            }
            if (closing) return;
            webReady = true;
            ShowApp();
            updater.Start();
        }

        private async Task SetUpWebView()
        {
            // videos start by themselves (the click was in the list, or the queue moved on)
            var arguments = "--autoplay-policy=no-user-gesture-required";
            // for testing (packaging/windows/test-windows.cjs): lets a program on this PC drive the page
            if (int.TryParse(Environment.GetEnvironmentVariable("NPD_DEVTOOLS_PORT"), out var port))
            {
                arguments += " --remote-debugging-port=" + port + " --remote-allow-origins=http://127.0.0.1:" + port;
            }
            var options = new CoreWebView2EnvironmentOptions(arguments);
            var env = await CoreWebView2Environment.CreateAsync(null, Path.Combine(Program.DataDir, "webview"), options);
            await view.EnsureCoreWebView2Async(env);
            var web = view.CoreWebView2;
            var s = web.Settings;
            var tools = Environment.GetEnvironmentVariable("NPD_DEVTOOLS") != null;
            s.AreDevToolsEnabled = tools;
            s.AreBrowserAcceleratorKeysEnabled = tools;   // no Ctrl+P, Ctrl+S…: the page has its own keys
            s.IsStatusBarEnabled = false;
            s.IsPasswordAutosaveEnabled = false;
            s.IsGeneralAutofillEnabled = false;
            s.IsSwipeNavigationEnabled = true;
            var zoom = prefs.Get("zoom", 1.0);
            if (zoom >= 0.5 && zoom <= 3) view.ZoomFactor = zoom;

            web.NavigationStarting += (o, e) =>
            {
                if (IsOwn(e.Uri)) return;
                e.Cancel = true;
                OpenOutside(e.Uri);
            };
            web.NewWindowRequested += (o, e) =>
            {
                e.Handled = true;
                if (!IsOwn(e.Uri)) OpenOutside(e.Uri);
            };
            web.NavigationCompleted += (o, e) =>
            {
                if (home == null || !e.IsSuccess || !IsHome(web.Source)) return;
                pageShown = true;
                cover.Visible = false;
                view.Focus();
                Later(1200, FlushLinks);
            };
            web.DocumentTitleChanged += (o, e) =>
            {
                var t = web.DocumentTitle;
                Text = string.IsNullOrEmpty(t) || !pageShown ? "NewPipe" : t.EndsWith("NewPipe") ? t : t + " — NewPipe";
            };
            web.ContainsFullScreenElementChanged += (o, e) =>
            {
                videoFullScreen = web.ContainsFullScreenElement;
                ApplyFullScreen();
            };
            web.ContextMenuRequested += (o, e) =>
            {
                for (var i = e.MenuItems.Count - 1; i >= 0; i--)
                {
                    if (!MenuItems.Contains(e.MenuItems[i].Name)) e.MenuItems.RemoveAt(i);
                }
                if (e.MenuItems.Count == 0) e.Handled = true;
            };
            web.PermissionRequested += (o, e) =>
            {
                var fine = IsHome(e.Uri) && (e.PermissionKind == CoreWebView2PermissionKind.ClipboardRead
                    || e.PermissionKind == CoreWebView2PermissionKind.Autoplay);
                e.State = fine ? CoreWebView2PermissionState.Allow : CoreWebView2PermissionState.Deny;
            };
            web.ProcessFailed += (o, e) => OnWindow(() => WebFailed(e.ProcessFailedKind));
            web.WebMessageReceived += PageAsked;
            await web.AddScriptToExecuteOnDocumentCreatedAsync(Resource("Shell.js"));
        }

        private static string Resource(string name)
        {
            using (var r = new StreamReader(typeof(MainWindow).Assembly.GetManifestResourceStream(name)))
            {
                return r.ReadToEnd();
            }
        }

        private void EngineReady(string url)
        {
            home = new Uri(url);
            ShowApp();
        }

        private void ShowApp()
        {
            if (webReady && home != null) view.CoreWebView2.Navigate(home.AbsoluteUri);
        }

        private void EngineStopped(int code)
        {
            if (closing) return;
            home = null;
            pageShown = false;
            if (webReady)
            {
                cover.Visible = false;
                view.CoreWebView2.NavigateToString(PageStyle + "<div class=c><h2>NewPipe’s engine stopped</h2><p>It exited with code "
                    + code + ". Details are in <code>" + WebUtility.HtmlEncode(Engine.LogFile)
                    + "</code>. Close NewPipe and open it again.</p></div>");
            }
            else
            {
                ShowCover("NewPipe’s engine stopped (code " + code + ").\n\nDetails are in " + Engine.LogFile);
            }
        }

        private void WebFailed(CoreWebView2ProcessFailedKind kind)
        {
            if (closing) return;
            if (kind == CoreWebView2ProcessFailedKind.BrowserProcessExited)
            {
                webReady = false;
                ShowCover("The page NewPipe is shown in stopped working.\n\nClose NewPipe and open it again.");
            }
            else if (kind == CoreWebView2ProcessFailedKind.RenderProcessExited)
            {
                ShowApp();
            }
        }

        private void ShowCover(string text)
        {
            cover.Text = text;
            cover.Visible = true;
            cover.BringToFront();
        }

        // ------------------------------------------------------------ links and navigation

        private bool IsHome(string uri)
        {
            return home != null && Uri.TryCreate(uri, UriKind.Absolute, out var u)
                && u.Scheme == home.Scheme && u.Host == home.Host && u.Port == home.Port;
        }

        private bool IsOwn(string uri)
        {
            // (data: is how the web view shows a page given to it as text, such as an error)
            return uri.StartsWith("about:", StringComparison.OrdinalIgnoreCase)
                || uri.StartsWith("data:", StringComparison.OrdinalIgnoreCase)
                || uri.StartsWith("blob:", StringComparison.OrdinalIgnoreCase) || IsHome(uri);
        }

        private static void OpenOutside(string uri)
        {
            if (!Uri.TryCreate(uri, UriKind.Absolute, out var u)
                || (u.Scheme != "http" && u.Scheme != "https" && u.Scheme != "mailto")) return;
            try { Process.Start(new ProcessStartInfo(u.AbsoluteUri) { UseShellExecute = true })?.Dispose(); }
            catch (System.ComponentModel.Win32Exception) { /* no browser or mail app set */ }
        }

        /// <summary>NewPipe was started again: come to the front, and open any links it was given.</summary>
        internal void OpenFromOutside(string[] links)
        {
            if (closing) return;
            if (WindowState == FormWindowState.Minimized) WindowState = FormWindowState.Normal;
            Activate();
            Native.SetForegroundWindow(Handle);
            foreach (var l in links) pendingLinks.Enqueue(l);
            if (pageShown) FlushLinks();
        }

        private void FlushLinks()
        {
            while (pageShown && !closing && pendingLinks.Count > 0) RunScript("submitSearch(" + Json.Text(pendingLinks.Dequeue()) + ")");
        }

        private async void RunScript(string script)
        {
            try { await view.CoreWebView2.ExecuteScriptAsync(script); }
            catch (Exception e) when (e is InvalidOperationException || e is System.Runtime.InteropServices.COMException) { /* the page is going away */ }
        }

        // ------------------------------------------------------------ keys, zoom, full screen

        private void OnViewKey(object sender, KeyEventArgs e)
        {
            var ctrl = (ModifierKeys & Keys.Control) != 0;
            if ((ModifierKeys & Keys.Alt) != 0) return;
            Action act = null;
            switch (e.KeyCode)
            {
                case Keys.F11: act = () => { keyFullScreen = !keyFullScreen; ApplyFullScreen(); }; break;
                case Keys.F5: act = ReloadPage; break;
                case Keys.R when ctrl: act = ReloadPage; break;
                case Keys.Oemplus when ctrl: case Keys.Add when ctrl: act = () => Zoom(view.ZoomFactor + 0.1); break;
                case Keys.OemMinus when ctrl: case Keys.Subtract when ctrl: act = () => Zoom(view.ZoomFactor - 0.1); break;
                case Keys.D0 when ctrl: case Keys.NumPad0 when ctrl: act = () => Zoom(1); break;
                case Keys.Oemcomma when ctrl: act = () => RunScript("location.hash = '#/settings'"); break;
                case Keys.Q when ctrl: case Keys.W when ctrl: act = Close; break;
            }
            if (act == null) return;
            e.Handled = true;
            OnWindow(act);   // not inside the web view's own event
        }

        private void ReloadPage()
        {
            if (webReady && home != null) view.CoreWebView2.Reload();
        }

        private void Zoom(double level)
        {
            view.ZoomFactor = Math.Round(Math.Min(3, Math.Max(0.5, level)), 2);
        }

        /// <summary>A video (or F11) takes the whole screen, over the taskbar.</summary>
        private void ApplyFullScreen()
        {
            var on = keyFullScreen || videoFullScreen;
            if (on == isFullScreen) return;
            isFullScreen = on;
            if (on)
            {
                wasMaximized = WindowState == FormWindowState.Maximized;
                normalBounds = wasMaximized ? RestoreBounds : Bounds;
                var screen = Screen.FromControl(this).Bounds;
                WindowState = FormWindowState.Normal;
                FormBorderStyle = FormBorderStyle.None;
                Bounds = screen;
            }
            else
            {
                FormBorderStyle = FormBorderStyle.Sizable;
                Bounds = normalBounds;
                if (wasMaximized) WindowState = FormWindowState.Maximized;
            }
        }

        private void PlaceWindow()
        {
            StartPosition = FormStartPosition.Manual;
            MinimumSize = new Size(640, 420);
            var area = Screen.PrimaryScreen.WorkingArea;
            var scale = DeviceDpi / 96.0;
            var size = new Size(Math.Min(area.Width, (int)(1280 * scale)), Math.Min(area.Height, (int)(820 * scale)));
            var place = new Rectangle(area.X + (area.Width - size.Width) / 2, area.Y + (area.Height - size.Height) / 2, size.Width, size.Height);
            var last = new Rectangle(prefs.Get("x", int.MinValue), prefs.Get("y", int.MinValue), prefs.Get("width", 0), prefs.Get("height", 0));
            // only where a screen still is (a second one may be gone): its title bar has to be reachable
            var bar = new Rectangle(last.X + 60, last.Y + 5, Math.Max(1, last.Width - 200), 20);
            if (last.Width >= 300 && last.Height >= 200 && Screen.AllScreens.Any(s => s.WorkingArea.IntersectsWith(bar))) place = last;
            Bounds = place;
            if (prefs.Get("maximized", false)) WindowState = FormWindowState.Maximized;
        }

        private void RememberWindow()
        {
            var maximized = isFullScreen ? wasMaximized : WindowState == FormWindowState.Maximized;
            var b = isFullScreen ? normalBounds : WindowState == FormWindowState.Normal ? Bounds : RestoreBounds;
            prefs.Set("x", b.X);
            prefs.Set("y", b.Y);
            prefs.Set("width", b.Width);
            prefs.Set("height", b.Height);
            prefs.Set("maximized", maximized);
            if (webReady) prefs.Set("zoom", view.ZoomFactor);
            prefs.Save();
        }

        // ------------------------------------------------------------ updates

        private Dictionary<string, object> UpdateState()
        {
            return new Dictionary<string, object>
            {
                ["version"] = Program.Version, ["automatic"] = updater.Automatic, ["status"] = updater.StatusText,
                ["ready"] = updater.IsReady, ["canUpdate"] = Updater.CanInstall,
            };
        }

        private void TellPageAboutUpdate()
        {
            if (pageShown && !closing) RunScript("window.npdMacUpdate && npdMacUpdate(" + Json.Text(UpdateState()) + ")");
        }

        /// <summary>News about an update: a message in the page (with "Restart now"), or a dialog without one.</summary>
        private async void ShowUpdateNews(string text, bool restart)
        {
            if (closing) return;
            var shown = "false";
            if (pageShown)
            {
                var news = Json.Text(new Dictionary<string, object> { ["text"] = text, ["restart"] = restart });
                try { shown = await view.CoreWebView2.ExecuteScriptAsync("typeof npdMacNews === 'function' ? (npdMacNews(" + news + "), true) : false"); }
                catch (Exception e) when (e is InvalidOperationException || e is System.Runtime.InteropServices.COMException) { /* a dialog, then */ }
            }
            if (shown == "true" || closing) return;
            if (!restart) MessageBox.Show(this, text, "NewPipe");
            else if (MessageBox.Show(this, text + "\n\nRestart NewPipe now?", "NewPipe", MessageBoxButtons.YesNo) == DialogResult.Yes) RestartToUpdate();
        }

        private void RestartToUpdate()
        {
            if (!updater.IsReady) return;
            updater.OpenAfterInstall = true;
            Close();
        }

        /// <summary>Settings → Updates asks through Shell.js.</summary>
        private void PageAsked(object sender, CoreWebView2WebMessageReceivedEventArgs e)
        {
            if (!IsHome(e.Source)) return;   // only the app's own pages may ask
            var m = Json.Object(e.WebMessageAsJson);
            if (m == null || !m.TryGetValue("id", out var id) || !m.TryGetValue("action", out var action)) return;
            m.TryGetValue("value", out var value);
            var reply = new Dictionary<string, object> { ["reply"] = id };
            switch (action as string)
            {
                case "state": break;
                case "setAutomatic": updater.Automatic = !(value is bool on) || on; break;
                case "check": updater.Check(true); break;
                case "restart": OnWindow(RestartToUpdate); break;
                default: reply["error"] = "unknown action"; break;
            }
            if (!reply.ContainsKey("error")) reply["value"] = UpdateState();
            view.CoreWebView2.PostWebMessageAsJson(Json.Text(reply));
        }

        // ------------------------------------------------------------ closing

        protected override async void OnFormClosing(FormClosingEventArgs e)
        {
            base.OnFormClosing(e);
            if (closed || e.Cancel) return;
            var now = e.CloseReason == CloseReason.WindowsShutDown || e.CloseReason == CloseReason.TaskManagerClosing;
            if (closing && !now)
            {
                e.Cancel = true;   // already on its way
                return;
            }
            closing = true;
            RememberWindow();
            if (now)
            {
                closed = true;
                engine.Stop();
                return;            // Windows is shutting down: an update waits for next time
            }
            e.Cancel = true;
            Hide();
            if (pageShown)
            {
                // let the page save the playing position first
                try { await Task.WhenAny(view.CoreWebView2.ExecuteScriptAsync("try{saveProgress();document.getElementById('video').pause()}catch(e){}"), Task.Delay(500)); }
                catch (Exception x) when (x is InvalidOperationException || x is System.Runtime.InteropServices.COMException) { /* nothing to save */ }
                await Task.Delay(250);
            }
            if (closed) return;
            closed = true;
            await Task.Run(() => engine.Stop());
            updater.InstallIfReady();   // a downloaded update goes in now that NewPipe is closing
            Close();
        }

        // ------------------------------------------------------------ helpers

        private void OnWindow(Action a)
        {
            if (IsDisposed || !IsHandleCreated) return;
            try { BeginInvoke(a); }
            catch (InvalidOperationException) { /* the window just closed */ }
        }

        private static void Later(int ms, Action a)
        {
            var t = new Timer { Interval = ms };
            t.Tick += (s, e) => { t.Dispose(); a(); };
            t.Start();
        }
    }
}
