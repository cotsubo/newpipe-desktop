// NewPipe Desktop for Windows: a window holding a WebView2 view of the app. The app's engine
// (NewPipe Extractor, the library and a local server) is a bundled Java program this starts.

using System;
using System.IO;
using System.IO.Pipes;
using System.Linq;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Windows.Forms;

namespace NewPipeDesktop
{
    internal static class Program
    {
        internal const string AppId = "io.github.npdesktop.NewPipe";
        /// <summary>Held while NewPipe runs; the installer waits for it (packaging/windows/newpipe.iss).</summary>
        private const string RunningMutex = "Local\\io.github.npdesktop.NewPipe.running";

        internal static readonly string AppDir = AppDomain.CurrentDomain.BaseDirectory;
        internal static readonly string DataDir = FindDataDir();
        internal static readonly string Version = Application.ProductVersion;

        private static string FindDataDir()
        {
            // for development and testing: run on another library than your own
            var other = Environment.GetEnvironmentVariable("NPD_DATA_DIR");
            return !string.IsNullOrWhiteSpace(other)
                ? Path.GetFullPath(other)
                : Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "NewPipe Desktop");
        }

        [STAThread]
        private static void Main(string[] args)
        {
            Directory.CreateDirectory(DataDir);
            var links = args.Where(IsWebLink).ToArray();

            // one window per library: a second start hands its links to the first and leaves
            var name = AppId + "." + ShortHash(DataDir.ToLowerInvariant());
            using (var single = new Mutex(false, "Local\\" + name))
            {
                bool first;
                try { first = single.WaitOne(0); }
                catch (AbandonedMutexException) { first = true; }   // the last one crashed
                if (!first)
                {
                    HandOver(name, links);
                    return;
                }
                using (new Mutex(false, RunningMutex))
                {
                    Native.SetCurrentProcessExplicitAppUserModelID(AppId);
                    Application.EnableVisualStyles();
                    Application.SetCompatibleTextRenderingDefault(false);
                    var window = new MainWindow(links);
                    var listener = new Thread(() => Listen(name, window)) { IsBackground = true };
                    window.Shown += (s, e) => listener.Start();
                    Application.Run(window);
                }
                single.ReleaseMutex();
            }
        }

        internal static bool IsWebLink(string s)
        {
            return Uri.TryCreate(s, UriKind.Absolute, out var u) && (u.Scheme == "http" || u.Scheme == "https");
        }

        private static string ShortHash(string s)
        {
            using (var sha = SHA256.Create())
            {
                return BitConverter.ToString(sha.ComputeHash(Encoding.UTF8.GetBytes(s)), 0, 8).Replace("-", "");
            }
        }

        private static void HandOver(string name, string[] links)
        {
            try
            {
                using (var pipe = new NamedPipeClientStream(".", name, PipeDirection.Out))
                {
                    pipe.Connect(3000);
                    Native.AllowSetForegroundWindow(-1);   // so the other one may come to the front
                    using (var w = new StreamWriter(pipe, new UTF8Encoding(false)))
                    {
                        w.WriteLine("show");
                        foreach (var l in links) w.WriteLine(l);
                    }
                }
            }
            catch (Exception e) when (e is IOException || e is TimeoutException || e is UnauthorizedAccessException)
            {
                // it is closing, or still starting: nothing to hand over to
            }
        }

        private static void Listen(string name, MainWindow window)
        {
            while (true)
            {
                try
                {
                    using (var pipe = new NamedPipeServerStream(name, PipeDirection.In, 1))
                    {
                        pipe.WaitForConnection();
                        using (var r = new StreamReader(pipe, Encoding.UTF8))
                        {
                            var lines = r.ReadToEnd().Split(new[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries);
                            window.BeginInvoke(new Action(() => window.OpenFromOutside(lines.Where(IsWebLink).ToArray())));
                        }
                    }
                }
                catch (IOException) { Thread.Sleep(200); }
                catch (InvalidOperationException) { return; }   // the window is gone
            }
        }
    }

    internal static class Native
    {
        [DllImport("shell32.dll", CharSet = CharSet.Unicode)]
        internal static extern int SetCurrentProcessExplicitAppUserModelID(string id);

        [DllImport("user32.dll")]
        internal static extern bool AllowSetForegroundWindow(int processId);

        [DllImport("user32.dll")]
        internal static extern bool SetForegroundWindow(IntPtr window);

        [DllImport("dwmapi.dll")]
        private static extern int DwmSetWindowAttribute(IntPtr window, int attribute, ref int value, int size);

        [DllImport("shell32.dll", CharSet = CharSet.Unicode)]
        private static extern int SHGetKnownFolderPath([MarshalAs(UnmanagedType.LPStruct)] Guid id, uint flags,
            IntPtr token, out IntPtr path);

        /// <summary>A dark title bar, to go with the app's black pages (Windows 10 20H1 and newer).</summary>
        internal static void DarkTitleBar(IntPtr window)
        {
            var on = 1;
            DwmSetWindowAttribute(window, 20, ref on, sizeof(int));   // refused (and harmless) on older ones
        }

        /// <summary>The Downloads folder, wherever the person keeps it.</summary>
        internal static string DownloadsFolder()
        {
            var p = IntPtr.Zero;
            try
            {
                return SHGetKnownFolderPath(new Guid("374DE290-123F-4565-9164-39C4925E467B"), 0, IntPtr.Zero, out p) == 0
                    ? Marshal.PtrToStringUni(p) : null;
            }
            finally
            {
                Marshal.FreeCoTaskMem(p);
            }
        }
    }
}
