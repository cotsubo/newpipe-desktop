// In-app updates for the Windows app, as the Mac app has them. NewPipe asks GitHub for the newest
// release, downloads the Windows installer in the background and checks it against the SHA-256
// digest GitHub publishes for every release file. The installer runs only once NewPipe has closed
// (when you close it, or from "Restart now"): silently, over the old version. If anything goes
// wrong before that, the old version stays.

using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net.Http;
using System.Security.Cryptography;
using System.Threading;
using System.Threading.Tasks;

namespace NewPipeDesktop
{
    internal sealed class Updater
    {
        private const string Feed = "https://api.github.com/repos/cotsubo/newpipe-desktop/releases/latest";
        private const string AssetEnd = "-windows-setup.exe";

        private enum Step { Idle, Checking, Downloading, Ready, Failed }

        /// <summary>Something to tell the person, and whether to offer "Restart now".</summary>
        internal event Action<string, bool> News;
        internal event Action Changed;
        /// <summary>Open the new version once it is in place (set by "Restart now").</summary>
        internal bool OpenAfterInstall;

        private readonly Prefs prefs;
        private readonly string workDir = Path.Combine(Program.DataDir, "update");
        private readonly string logFile = Path.Combine(Program.DataDir, "update.log");
        private readonly string feed;
        /// <summary>NPD_UPDATE_FEED points at a test feed: then plain http on this computer is allowed too.</summary>
        private readonly bool testing;
        private readonly HttpClient http = new HttpClient { Timeout = TimeSpan.FromSeconds(60) };
        private readonly System.Windows.Forms.Timer timer = new System.Windows.Forms.Timer();

        private Step step = Step.Idle;
        private string stepVersion = "", failure = "";
        private string readyFile, readySha;

        internal Updater(Prefs prefs)
        {
            this.prefs = prefs;
            var test = Environment.GetEnvironmentVariable("NPD_UPDATE_FEED");
            testing = !string.IsNullOrEmpty(test);
            feed = testing ? test : Feed;
            http.DefaultRequestHeaders.TryAddWithoutValidation("User-Agent", "NewPipe-Desktop/" + Program.Version + " (Windows)");
            timer.Tick += (s, e) =>
            {
                Schedule(6 * 3600);
                Check(false);
            };
        }

        /// <summary>Only a copy the installer put there can be replaced by it.</summary>
        internal static bool CanInstall
        {
            get { return File.Exists(Path.Combine(Program.AppDir, "unins000.exe")); }
        }

        internal bool Automatic
        {
            get { return prefs.Get("updateAutomatically", true); }
            set
            {
                prefs.Set("updateAutomatically", value);
                prefs.Save();
                Schedule(value ? 20 : 0);
            }
        }

        internal bool IsReady { get { return step == Step.Ready; } }

        /// <summary>One line for the Settings page.</summary>
        internal string StatusText
        {
            get
            {
                switch (step)
                {
                    case Step.Checking: return "Checking for a new version…";
                    case Step.Downloading: return "Downloading NewPipe " + stepVersion + "…";
                    case Step.Ready: return "NewPipe " + stepVersion + " is ready. It installs when you close NewPipe.";
                    case Step.Failed: return failure;
                }
                if (!DateTime.TryParse(prefs.Get("updateLastCheck", ""), null, System.Globalization.DateTimeStyles.RoundtripKind, out var last)) return "";
                last = last.ToLocalTime();
                var day = last.Date == DateTime.Today ? "today" : last.Date == DateTime.Today.AddDays(-1) ? "yesterday" : last.ToString("d MMM yyyy");
                return "Up to date. Last checked " + day + " at " + last.ToShortTimeString() + ".";
            }
        }

        /// <summary>First look 20 seconds after opening (not while NewPipe is starting), then every 6 hours.</summary>
        internal void Start()
        {
            CleanUp();
            if (Automatic) Schedule(20);
        }

        private void Schedule(int seconds)
        {
            timer.Stop();
            if (seconds <= 0) return;
            timer.Interval = seconds * 1000;
            timer.Start();
        }

        // ------------------------------------------------------------ checking and downloading

        internal async void Check(bool manual)
        {
            if (step == Step.Checking) { if (manual) Say("NewPipe is already looking for a new version."); return; }
            if (step == Step.Downloading) { if (manual) Say("NewPipe " + stepVersion + " is downloading. It installs when you close NewPipe."); return; }
            if (step == Step.Ready) { if (manual) Say("NewPipe " + stepVersion + " is ready. It installs when you close NewPipe.", true); return; }
            if (!CanInstall)
            {
                Fail("This copy of NewPipe can’t update itself. Download the installer from GitHub and run it once.", manual);
                return;
            }
            Become(Step.Checking);
            try
            {
                await Look(manual);
            }
            catch (UpdateException e)
            {
                Fail(e.Message, manual);
            }
            catch (Exception e)
            {
                Log(e.ToString());
                var why = e is TaskCanceledException ? "GitHub took too long to answer" : (e.InnerException ?? e).Message.TrimEnd('.');
                Fail("Could not get the new version: " + why + ".", manual);
            }
        }

        private async Task Look(bool manual)
        {
            var release = Json.Object(await Get(feed));
            if (release == null) throw new UpdateException("Could not check for a new version: GitHub’s answer makes no sense.");
            prefs.Set("updateLastCheck", DateTime.UtcNow.ToString("o"));
            prefs.Save();
            var version = Str(release, "tag_name");
            if (version.StartsWith("v")) version = version.Substring(1);
            if (Yes(release, "draft") || Yes(release, "prerelease") || !IsNewer(version, Program.Version))
            {
                Become(Step.Idle);
                if (manual) Say("NewPipe " + Program.Version + " is the newest version.");
                return;
            }
            var assets = release.TryGetValue("assets", out var a) && a is object[] list ? list.OfType<Dictionary<string, object>>() : new Dictionary<string, object>[0];
            var asset = assets.FirstOrDefault(x => Str(x, "name").EndsWith(AssetEnd, StringComparison.Ordinal));
            var link = asset == null ? "" : Str(asset, "browser_download_url");
            var digest = asset == null ? "" : Str(asset, "digest").ToLowerInvariant();
            if (!Allowed(link) || !digest.StartsWith("sha256:", StringComparison.Ordinal))
            {
                throw new UpdateException("NewPipe " + version + " is out, but without a Windows installer NewPipe can check. Download it from GitHub instead.");
            }
            var sha = digest.Substring("sha256:".Length);
            var file = Path.Combine(workDir, "NewPipe-" + version + AssetEnd);
            // one downloaded earlier (Windows shut down before it went in) can be used as it is
            if (!File.Exists(file) || await Task.Run(() => Sha256(file)) != sha)
            {
                Become(Step.Downloading, version);
                Log("downloading " + version + " from " + link);
                if (manual) Say("Downloading NewPipe " + version + "… It installs when you close NewPipe.");
                await Download(link, file, sha);
            }
            var inside = (FileVersionInfo.GetVersionInfo(file).ProductVersion ?? "").Trim();
            if (inside != version)
            {
                File.Delete(file);
                throw new UpdateException("The installer in the download is not NewPipe " + version + ", so it was thrown away.");
            }
            readyFile = file;
            readySha = sha;
            Log("NewPipe " + version + " downloaded and checked");
            Become(Step.Ready, version);
            Say("NewPipe " + version + " is ready. It installs when you close NewPipe.", true);
        }

        private async Task<string> Get(string url)
        {
            if (!Allowed(url)) throw new UpdateException("This copy of NewPipe has no place to look for updates.");
            using (var req = new HttpRequestMessage(HttpMethod.Get, url))
            {
                req.Headers.TryAddWithoutValidation("Accept", "application/vnd.github+json");
                using (var r = await http.SendAsync(req))
                {
                    if (r.IsSuccessStatusCode) return await r.Content.ReadAsStringAsync();
                    var code = (int)r.StatusCode;
                    throw new UpdateException("Could not check for a new version: " + (code == 404 ? "GitHub shows no published version."
                        : code == 403 || code == 429 ? "GitHub is limiting how often this network can ask. NewPipe tries again later."
                        : "GitHub answered with error " + code + "."));
                }
            }
        }

        private async Task Download(string link, string file, string sha)
        {
            Directory.CreateDirectory(workDir);
            var part = file + ".part";
            using (var stop = new CancellationTokenSource(TimeSpan.FromMinutes(60)))
            using (var r = await http.GetAsync(link, HttpCompletionOption.ResponseHeadersRead, stop.Token))
            {
                if (!r.IsSuccessStatusCode) throw new UpdateException("Could not download the new version: GitHub answered with error " + (int)r.StatusCode + ".");
                using (var from = await r.Content.ReadAsStreamAsync())
                using (var to = new FileStream(part, FileMode.Create, FileAccess.Write, FileShare.None))
                {
                    await from.CopyToAsync(to, 1 << 16, stop.Token);
                }
            }
            var actual = await Task.Run(() => Sha256(part));
            if (actual != sha)
            {
                File.Delete(part);
                Log("SHA-256 of the download: " + actual + "; GitHub published: " + sha);
                throw new UpdateException("The download was damaged or changed on the way (it does not match what GitHub published), so it was thrown away.");
            }
            File.Delete(file);
            File.Move(part, file);
        }

        /// <summary>Remove installers that are no newer than this app, and unfinished downloads.</summary>
        private void CleanUp()
        {
            if (!Directory.Exists(workDir)) return;
            foreach (var f in Directory.GetFiles(workDir, "NewPipe-*"))
            {
                var name = Path.GetFileName(f);
                var version = name.EndsWith(AssetEnd, StringComparison.Ordinal)
                    ? name.Substring("NewPipe-".Length, name.Length - "NewPipe-".Length - AssetEnd.Length) : "";
                if (IsNewer(version, Program.Version)) continue;
                try { File.Delete(f); }
                catch (Exception e) when (e is IOException || e is UnauthorizedAccessException) { /* next time */ }
            }
        }

        // ------------------------------------------------------------ installing

        /// <summary>
        /// Called as NewPipe closes, with the engine stopped. The installer waits until this program
        /// has ended (it holds a mutex), puts the new version over the old one and, after "Restart
        /// now", opens it.
        /// </summary>
        internal void InstallIfReady()
        {
            if (step != Step.Ready || !CanInstall) return;
            try
            {
                if (Sha256(readyFile) != readySha)
                {
                    Log("the installer changed since it was checked; not running it");
                    File.Delete(readyFile);
                    return;
                }
                Log("installing " + stepVersion + (OpenAfterInstall ? ", then opening it" : ""));
                Process.Start(new ProcessStartInfo
                {
                    FileName = readyFile,
                    Arguments = "/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /SP- /RELAUNCH=" + (OpenAfterInstall ? "1" : "0")
                        + " /LOG=\"" + Path.Combine(Program.DataDir, "update-setup.log") + "\"",
                    UseShellExecute = false,
                })?.Dispose();
            }
            catch (Exception e) when (e is IOException || e is UnauthorizedAccessException || e is System.ComponentModel.Win32Exception)
            {
                Log("could not start the installer: " + e.Message);
            }
        }

        // ------------------------------------------------------------ helpers

        private bool Allowed(string url)
        {
            return Uri.TryCreate(url, UriKind.Absolute, out var u)
                && (u.Scheme == "https" || (testing && u.Scheme == "http" && u.IsLoopback));
        }

        private void Become(Step s, string version = "")
        {
            step = s;
            stepVersion = version;
            Changed?.Invoke();
        }

        private void Say(string text, bool restart = false)
        {
            News?.Invoke(text, restart);
        }

        private void Fail(string why, bool manual)
        {
            failure = why;
            Log(why);
            Become(Step.Failed);
            if (manual) Say(why);
        }

        private void Log(string line)
        {
            try
            {
                var f = new FileInfo(logFile);
                if (f.Exists && f.Length > 256000) f.Delete();
                File.AppendAllText(logFile, DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss") + ": " + line + Environment.NewLine);
            }
            catch (Exception e) when (e is IOException || e is UnauthorizedAccessException) { /* no log, then */ }
        }

        private static string Str(Dictionary<string, object> o, string key)
        {
            return o.TryGetValue(key, out var v) && v is string s ? s : "";
        }

        private static bool Yes(Dictionary<string, object> o, string key)
        {
            return o.TryGetValue(key, out var v) && v is bool b && b;
        }

        /// <summary>"1.0.10" is newer than "1.0.9"; anything that is not a version number is never newer.</summary>
        internal static bool IsNewer(string a, string b)
        {
            var x = Parts(a);
            var y = Parts(b);
            if (x == null || y == null) return false;
            for (var i = 0; i < Math.Max(x.Length, y.Length); i++)
            {
                var l = i < x.Length ? x[i] : 0;
                var r = i < y.Length ? y[i] : 0;
                if (l != r) return l > r;
            }
            return false;
        }

        private static int[] Parts(string s)
        {
            var all = s.Split('.');
            var n = new int[all.Length];
            for (var i = 0; i < all.Length; i++)
            {
                if (!int.TryParse(all[i], System.Globalization.NumberStyles.None, null, out n[i])) return null;
            }
            return n;
        }

        private static string Sha256(string file)
        {
            using (var sha = SHA256.Create())
            using (var f = File.OpenRead(file))
            {
                return BitConverter.ToString(sha.ComputeHash(f)).Replace("-", "").ToLowerInvariant();
            }
        }
    }

    internal sealed class UpdateException : Exception
    {
        internal UpdateException(string message) : base(message) { }
    }
}
