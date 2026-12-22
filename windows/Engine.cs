using System;
using System.Diagnostics;
using System.IO;
using System.Text;

namespace NewPipeDesktop
{
    /// <summary>The Java program behind the window. Its events come on other threads.</summary>
    internal sealed class Engine
    {
        /// <summary>The address to show, once the engine answers there.</summary>
        internal event Action<string> Ready;
        /// <summary>It ended without being asked to (its exit code).</summary>
        internal event Action<int> Stopped;

        internal static readonly string LogFile = Path.Combine(Program.DataDir, "engine.log");

        private readonly object logLock = new object();
        private Process process;
        private StreamWriter log;
        private volatile bool stopping;

        internal static bool Complete
        {
            get { return File.Exists(JavaExe) && File.Exists(Path.Combine(Program.AppDir, "newpipe-desktop.jar")); }
        }

        private static string JavaExe
        {
            get { return Path.Combine(Program.AppDir, "runtime", "bin", "java.exe"); }
        }

        internal void Start()
        {
            OpenLog();
            var start = new ProcessStartInfo
            {
                FileName = JavaExe,
                // Folders go through the environment and the jar by its bare name: Java reads its
                // command line in the system's old code page, which not every user name fits.
                WorkingDirectory = Program.AppDir,
                Arguments = "-Xss2m -Xmx768m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Djava.awt.headless=true"
                    + " -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -jar newpipe-desktop.jar",
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardInput = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                StandardOutputEncoding = Encoding.UTF8,
                StandardErrorEncoding = Encoding.UTF8,
            };
            start.EnvironmentVariables["NPD_DATA_DIR"] = Program.DataDir;
            var downloads = Native.DownloadsFolder();
            if (!string.IsNullOrEmpty(downloads)) start.EnvironmentVariables["NPD_DOWNLOADS"] = downloads;
            var dev = Environment.GetEnvironmentVariable("NPD_DEV_WEB");
            if (!string.IsNullOrEmpty(dev)) start.Arguments += " --dev-web \"" + dev + "\"";

            var p = new Process { StartInfo = start, EnableRaisingEvents = true };
            p.OutputDataReceived += (s, e) =>
            {
                if (e.Data != null && e.Data.StartsWith("NPD_READY ", StringComparison.Ordinal))
                {
                    Ready?.Invoke(e.Data.Substring("NPD_READY ".Length).Trim());
                }
            };
            p.ErrorDataReceived += (s, e) => { if (e.Data != null) Write(e.Data); };
            p.Exited += (s, e) => { if (!stopping) Stopped?.Invoke(p.ExitCode); };
            process = p;
            p.Start();
            p.BeginOutputReadLine();
            p.BeginErrorReadLine();
        }

        /// <summary>The engine stops when its input closes (also when this window crashes).</summary>
        internal void Stop()
        {
            stopping = true;
            var p = process;
            process = null;
            if (p == null) return;
            try
            {
                if (!p.HasExited)
                {
                    p.StandardInput.Close();
                    if (!p.WaitForExit(5000)) p.Kill();
                    p.WaitForExit(2000);
                }
            }
            catch (Exception e) when (e is InvalidOperationException || e is IOException || e is System.ComponentModel.Win32Exception)
            {
                // it never started, or it is gone already
            }
            lock (logLock)
            {
                log?.Dispose();
                log = null;
            }
        }

        private void OpenLog()
        {
            try
            {
                // keep the log small: start a new one past 2 MB, keeping the previous one
                var f = new FileInfo(LogFile);
                if (f.Exists && f.Length > 2000000)
                {
                    File.Delete(LogFile + ".1");
                    File.Move(LogFile, LogFile + ".1");
                }
                log = new StreamWriter(new FileStream(LogFile, FileMode.Append, FileAccess.Write, FileShare.ReadWrite),
                    new UTF8Encoding(false)) { AutoFlush = true };
            }
            catch (Exception e) when (e is IOException || e is UnauthorizedAccessException)
            {
                log = null;   // it runs without a log
            }
            Write("");
            Write("--- starting " + DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss") + " (NewPipe " + Program.Version + ")");
        }

        private void Write(string line)
        {
            lock (logLock)
            {
                try { log?.WriteLine(line); }
                catch (IOException) { /* a full disk: nothing to be done here */ }
            }
        }
    }
}
