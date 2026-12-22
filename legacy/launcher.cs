using System;
using System.Diagnostics;
using System.IO;
using System.Net.Sockets;
using System.Threading;
using System.Windows.Forms;

namespace BiliWave
{
    internal static class Launcher
    {
        private const int Port = 18790;
        private static readonly string Url = "http://127.0.0.1:" + Port;

        private static bool IsPortOpen(string host, int port)
        {
            try
            {
                using (var client = new TcpClient())
                {
                    var ar = client.BeginConnect(host, port, null, null);
                    if (!ar.AsyncWaitHandle.WaitOne(TimeSpan.FromMilliseconds(220)))
                    {
                        return false;
                    }
                    client.EndConnect(ar);
                    return true;
                }
            }
            catch
            {
                return false;
            }
        }

        private static string FindPython(string baseDir)
        {
            string[] localCandidates = new[]
            {
                Path.Combine(baseDir, ".venv", "Scripts", "pythonw.exe"),
                Path.Combine(baseDir, ".venv", "Scripts", "python.exe"),
                Path.Combine(baseDir, "venv", "Scripts", "pythonw.exe"),
                Path.Combine(baseDir, "venv", "Scripts", "python.exe"),
            };
            foreach (var p in localCandidates)
            {
                if (File.Exists(p)) return p;
            }

            string pathEnv = Environment.GetEnvironmentVariable("PATH") ?? "";
            foreach (string exeName in new[] { "pythonw.exe", "python.exe" })
            {
                foreach (var dir in pathEnv.Split(Path.PathSeparator))
                {
                    if (string.IsNullOrWhiteSpace(dir)) continue;
                    try
                    {
                        string full = Path.Combine(dir.Trim(), exeName);
                        if (File.Exists(full) && !full.ToLowerInvariant().Contains("windowsapps"))
                        {
                            return full;
                        }
                    }
                    catch { }
                }
            }
            return "python.exe";
        }

        private static string FindAppBrowser()
        {
            string[] candidates = new[]
            {
                @"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
                @"C:\Program Files\Microsoft\Edge\Application\msedge.exe",
                @"C:\Program Files\Google\Chrome\Application\chrome.exe",
                @"C:\Program Files (x86)\Google\Chrome\Application\chrome.exe",
            };
            foreach (var p in candidates)
            {
                if (File.Exists(p)) return p;
            }
            return null;
        }

        [STAThread]
        private static void Main()
        {
            try
            {
                string baseDir = AppDomain.CurrentDomain.BaseDirectory.TrimEnd('\\', '/');
                string serverScript = Path.Combine(baseDir, "server.py");
                if (!File.Exists(serverScript))
                {
                    MessageBox.Show(
                        "未在当前目录找到 server.py：\n" + serverScript,
                        "BiliWave",
                        MessageBoxButtons.OK,
                        MessageBoxIcon.Error
                    );
                    return;
                }

                if (!IsPortOpen("127.0.0.1", Port))
                {
                    string py = FindPython(baseDir);
                    var pyInfo = new ProcessStartInfo
                    {
                        FileName = py,
                        Arguments = "\"" + serverScript + "\"",
                        WorkingDirectory = baseDir,
                        UseShellExecute = false,
                        CreateNoWindow = true,
                        WindowStyle = ProcessWindowStyle.Hidden
                    };
                    pyInfo.EnvironmentVariables["PYTHONIOENCODING"] = "utf-8";
                    Process.Start(pyInfo);

                    bool ready = false;
                    for (int i = 0; i < 60; i++)
                    {
                        if (IsPortOpen("127.0.0.1", Port))
                        {
                            ready = true;
                            break;
                        }
                        Thread.Sleep(200);
                    }

                    if (!ready)
                    {
                        MessageBox.Show(
                            "BiliWave 本地音频服务启动超时。\n请确认已安装 Python 3.10+ 并执行：pip install -r requirements.txt",
                            "BiliWave",
                            MessageBoxButtons.OK,
                            MessageBoxIcon.Warning
                        );
                        return;
                    }
                }

                string oldProfileDir = Path.Combine(baseDir, "data", ".app_profile");
                if (Directory.Exists(oldProfileDir))
                {
                    try { Directory.Delete(oldProfileDir, true); } catch { }
                }

                string browser = FindAppBrowser();
                if (browser != null)
                {
                    // Reuse system Edge/Chrome shell in --app mode (0 MB extra disk profile bloat)
                    var appInfo = new ProcessStartInfo
                    {
                        FileName = browser,
                        Arguments = string.Format("--app={0} --window-size=1280,820", Url),
                        UseShellExecute = false
                    };
                    Process.Start(appInfo);
                }
                else
                {
                    Process.Start(new ProcessStartInfo { FileName = Url, UseShellExecute = true });
                }
            }
            catch (Exception ex)
            {
                MessageBox.Show("启动 BiliWave 失败：\n" + ex.Message, "BiliWave", MessageBoxButtons.OK, MessageBoxIcon.Error);
            }
        }
    }
}
