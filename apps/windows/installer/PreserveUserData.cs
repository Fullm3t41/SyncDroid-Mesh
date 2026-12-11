using System;
using System.Diagnostics;
using System.IO;
using System.Management;
using System.Net;
using System.Net.Sockets;
using System.Reflection;
using System.Text;
using System.Threading;
using System.Windows.Forms;
using Microsoft.Win32;

[assembly: AssemblyTitle("SyncDows data migration")]
[assembly: AssemblyProduct("SyncDows")]
[assembly: AssemblyCompany("Fullm3t41")]
[assembly: AssemblyVersion("1.0.0.0")]

internal static class PreserveUserData
{
    private static readonly string[] PersistentFiles =
    {
        "syncdows.db",
        "syncdows.db-wal",
        "syncdows.db-shm",
        "syncdows.db-journal",
        "identity.p12"
    };

    private enum UiMode { Interactive, Auto, Quiet }

    // Process name of the running app; overridable only so tests never touch a real SyncDows.
    private static string processName = "SyncDows";
    private static UiMode uiMode = UiMode.Interactive;
    private static bool interactive;

    [STAThread]
    private static int Main(string[] arguments)
    {
        // Until the UI mode is resolved, never risk a modal dialog in an unattended install.
        interactive = Array.IndexOf(arguments, "--quiet") < 0 && Array.IndexOf(arguments, "--ui-auto") < 0;
        string logPath = Path.Combine(Path.GetTempPath(), "SyncDows-preflight-" + Guid.NewGuid().ToString("N") + ".log");
        try
        {
            string localAppData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            string source = Path.Combine(localAppData, "SyncDows");
            string destination = Path.Combine(localAppData, "Fullm3t41", "SyncDows");
            string installPath = null;
            string workerEndpoint = null;
            bool skipProcessWait = false;
            bool machineInstall = false;

            for (int index = 0; index < arguments.Length; index++)
            {
                if (arguments[index] == "--source" && index + 1 < arguments.Length)
                    source = Path.GetFullPath(arguments[++index]);
                else if (arguments[index] == "--destination" && index + 1 < arguments.Length)
                    destination = Path.GetFullPath(arguments[++index]);
                else if (arguments[index] == "--install-path" && index + 1 < arguments.Length)
                    installPath = arguments[++index];
                else if (arguments[index] == "--skip-process-wait")
                    skipProcessWait = true;
                else if (arguments[index] == "--machine-install")
                    machineInstall = true;
                else if (arguments[index] == "--log" && index + 1 < arguments.Length)
                    logPath = Path.GetFullPath(arguments[++index]);
                else if (arguments[index] == "--worker-endpoint" && index + 1 < arguments.Length)
                    workerEndpoint = Path.GetFullPath(arguments[++index]);
                else if (arguments[index] == "--process-name" && index + 1 < arguments.Length)
                    processName = arguments[++index];
                else if (arguments[index] == "--ui-auto")
                    uiMode = UiMode.Auto;
                else if (arguments[index] == "--quiet")
                    uiMode = UiMode.Quiet;
            }

            Directory.CreateDirectory(Path.GetDirectoryName(logPath));
            File.AppendAllText(logPath, "SyncDows install preflight\r\nWindows: " + Environment.OSVersion +
                "\r\n64-bit OS: " + Environment.Is64BitOperatingSystem + "\r\nInstall path: " + installPath + "\r\n");
            interactive = ResolveInteractive(uiMode, logPath);
            if (!string.IsNullOrWhiteSpace(installPath))
                ValidateInstallPath(installPath, localAppData, source, destination);
            if (!skipProcessWait)
                CloseRunningSyncDows(workerEndpoint ?? Path.Combine(destination, "worker.endpoint"), logPath);
            if (!Directory.Exists(source) || PathsEqual(source, destination))
            {
                File.AppendAllText(logPath, "No legacy data migration needed.\r\n");
                if (machineInstall) CheckForPerUserInstallation();
                File.AppendAllText(logPath, "Preflight passed.\r\n");
                return 0;
            }

            Directory.CreateDirectory(destination);
            bool currentDatabaseExists = File.Exists(Path.Combine(destination, "syncdows.db"));
            if (!currentDatabaseExists)
            {
                foreach (string sidecar in new[] { "syncdows.db-wal", "syncdows.db-shm", "syncdows.db-journal" })
                    if (File.Exists(Path.Combine(destination, sidecar)))
                        throw new IOException("The current data folder contains SQLite sidecars without a database. Resolve these files before migrating legacy data.");
            }
            foreach (string fileName in PersistentFiles)
            {
                // Never attach an old database's WAL/journal to an existing current database.
                if (currentDatabaseExists && fileName.StartsWith("syncdows.db", StringComparison.Ordinal)) continue;
                CopyMissingFile(source, destination, fileName);
            }
            File.AppendAllText(logPath, "Legacy data preserved.\r\n");
            if (machineInstall) CheckForPerUserInstallation();
            File.AppendAllText(logPath, "Preflight passed.\r\n");
            return 0;
        }
        catch (Exception error)
        {
            try { File.AppendAllText(logPath, error.ToString() + "\r\n"); } catch { }
            if (interactive)
            {
                ShowOnTop(
                    "Setup stopped before changing application files.\n\n" + error.Message + "\n\nLog: " + logPath,
                    "SyncDows setup",
                    MessageBoxButtons.OK,
                    MessageBoxIcon.Error
                );
            }
            return 20;
        }
    }

    private static void CheckForPerUserInstallation()
    {
        // Windows Installer cannot major-upgrade a per-user product into a per-machine product.
        // Run as the original user so both this check and data migration use the correct profile.
        foreach (RegistryView view in new[] { RegistryView.Registry64, RegistryView.Registry32 })
        {
            using (RegistryKey user = RegistryKey.OpenBaseKey(RegistryHive.CurrentUser, view))
            using (RegistryKey uninstall = user.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Uninstall"))
            {
                if (uninstall == null) continue;
                foreach (string name in uninstall.GetSubKeyNames())
                {
                    using (RegistryKey product = uninstall.OpenSubKey(name))
                    {
                        if (product == null) continue;
                        string displayName = product.GetValue("DisplayName") as string;
                        string publisher = product.GetValue("Publisher") as string;
                        // Burn registers this mixed-scope bundle for the initiating user before
                        // running preflight. Only a per-user MSI prevents a machine-wide upgrade;
                        // treating the bundle itself as an installed MSI blocks every fresh install.
                        if (object.Equals(product.GetValue("WindowsInstaller"), 1) &&
                            string.Equals(publisher, "Fullm3t41", StringComparison.OrdinalIgnoreCase) &&
                            (string.Equals(displayName, "SyncDows", StringComparison.OrdinalIgnoreCase) ||
                             string.Equals(displayName, "SyncDows Uninstaller", StringComparison.OrdinalIgnoreCase)))
                        {
                            throw new IOException("A per-user SyncDows installation is already registered. " +
                                "Uninstall it from Windows Settings > Apps (or run Uninstall-SyncDows.ps1), " +
                                "then run this installer again. Your mesh data and synced folders are retained.");
                        }
                    }
                }
            }
        }
    }

    private static void ValidateInstallPath(string requestedPath, string localAppData, string legacyData, string persistentData)
    {
        if (!Path.IsPathRooted(requestedPath))
            throw new IOException("Choose a complete, absolute installation path.");
        string installPath = Path.GetFullPath(requestedPath)
            .TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
        string root = Path.GetPathRoot(installPath).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
        if (string.Equals(installPath, root, StringComparison.OrdinalIgnoreCase) ||
            PathsEqual(installPath, localAppData) ||
            IsSameOrChild(installPath, legacyData) || IsSameOrChild(legacyData, installPath) ||
            IsSameOrChild(installPath, persistentData) || IsSameOrChild(persistentData, installPath))
        {
            throw new IOException("The selected installation path overlaps a protected Windows or SyncDows data folder.");
        }
        if (File.Exists(installPath))
            throw new IOException("The selected installation path is an existing file.");
        if (Directory.Exists(installPath) && Directory.GetFileSystemEntries(installPath).Length > 0 &&
            !File.Exists(Path.Combine(installPath, "SyncDows.exe")))
        {
            throw new IOException("Choose an empty folder or the folder containing an existing SyncDows installation.");
        }

        // This helper deliberately stays unelevated to preserve the initiating user's data.
        // The per-machine MSI checks write access after UAC elevation; probing Program Files
        // here would reject a valid installation before Windows can request administrator access.
    }

    private static bool IsSameOrChild(string candidate, string protectedPath)
    {
        string value = Path.GetFullPath(candidate).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
        string boundary = Path.GetFullPath(protectedPath).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
        return string.Equals(value, boundary, StringComparison.OrdinalIgnoreCase) ||
            value.StartsWith(boundary + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase);
    }

    private static void CloseRunningSyncDows(string endpointPath, string logPath)
    {
        if (CountRunningSyncDows() == 0)
            return;

        // The app keeps running in the notification area after its window closes, so ask the
        // background worker to quit (it also closes the UI) instead of waiting for the user.
        bool acknowledged = RequestWorkerQuit(endpointPath, logPath);
        File.AppendAllText(logPath, "SyncDows is running; quit request " +
            (acknowledged ? "acknowledged" : "not acknowledged") + ".\r\n");
        // A worker that accepted QUIT may need time to finish its current transfer.
        TimeSpan timeout = acknowledged ? TimeSpan.FromSeconds(120) : TimeSpan.FromSeconds(10);
        while (!WaitForSyncDowsToExit(timeout))
        {
            const string message = "SyncDows is still running. Quit it from the notification area " +
                "(right-click the SyncDows icon, then Quit) and run the installer again.";
            if (!interactive)
                throw new TimeoutException(message);
            DialogResult choice = ShowOnTop(
                "SyncDows is still running.\n\nRight-click the SyncDows icon in the notification area and choose Quit, then click Retry.",
                "SyncDows setup",
                MessageBoxButtons.RetryCancel,
                MessageBoxIcon.Warning);
            if (choice != DialogResult.Retry)
            {
                interactive = false; // The user already saw why setup is stopping.
                throw new OperationCanceledException(message);
            }
            RequestWorkerQuit(endpointPath, logPath);
            timeout = TimeSpan.FromSeconds(15);
        }
        File.AppendAllText(logPath, "SyncDows closed.\r\n");
    }

    private static DialogResult ShowOnTop(string text, string caption, MessageBoxButtons buttons, MessageBoxIcon icon)
    {
        // Setup's own window is in front; an unowned message box can open behind it.
        using (Form owner = new Form { TopMost = true, ShowInTaskbar = false, Opacity = 0,
            StartPosition = FormStartPosition.CenterScreen, FormBorderStyle = FormBorderStyle.None, Size = new System.Drawing.Size(1, 1) })
        {
            owner.Show();
            owner.Activate();
            return MessageBox.Show(owner, text, caption, buttons, icon);
        }
    }

    private static bool RequestWorkerQuit(string endpointPath, string logPath)
    {
        try
        {
            if (!File.Exists(endpointPath))
                return false;
            string[] lines = File.ReadAllLines(endpointPath);
            int port;
            if (lines.Length < 2 || !int.TryParse(lines[0].Trim(), out port) || port < 1 || port > 65535)
                return false;
            string token = lines[1].Trim();
            if (token.Length < 32 || token.Length > 128)
                return false;
            foreach (char character in token)
                if (!(char.IsLetterOrDigit(character) && character < 128) && character != '-' && character != '_')
                    return false;

            using (TcpClient client = new TcpClient())
            {
                IAsyncResult connecting = client.BeginConnect(IPAddress.Loopback, port, null, null);
                if (!connecting.AsyncWaitHandle.WaitOne(TimeSpan.FromSeconds(2)))
                    return false;
                client.EndConnect(connecting);
                client.ReceiveTimeout = 5000;
                client.SendTimeout = 2000;
                NetworkStream stream = client.GetStream();
                byte[] request = Encoding.ASCII.GetBytes(token + " QUIT\n");
                stream.Write(request, 0, request.Length);
                stream.Flush();
                using (StreamReader reader = new StreamReader(stream, Encoding.ASCII))
                    return reader.ReadLine() == "OK";
            }
        }
        catch (Exception error)
        {
            try { File.AppendAllText(logPath, "Quit request failed: " + error.Message + "\r\n"); } catch { }
            return false;
        }
    }

    private static bool WaitForSyncDowsToExit(TimeSpan timeout)
    {
        Stopwatch timer = Stopwatch.StartNew();
        while (timer.Elapsed < timeout)
        {
            if (CountRunningSyncDows() == 0)
                return true;
            Thread.Sleep(250);
        }
        return CountRunningSyncDows() == 0;
    }

    private static int CountRunningSyncDows()
    {
        // Only this user's session matters: another signed-in user's copy runs from its own
        // per-user data and must not block (or time out) this installation.
        int session = Process.GetCurrentProcess().SessionId;
        int count = 0;
        foreach (Process process in Process.GetProcessesByName(processName))
        {
            try { if (process.SessionId == session) count++; }
            catch { count++; }
            finally { process.Dispose(); }
        }
        return count;
    }

    private static bool ResolveInteractive(UiMode mode, string logPath)
    {
        if (mode != UiMode.Auto)
            return mode == UiMode.Interactive;
        // Burn does not pass its display level to EXE packages, so read the setup command line
        // of the Burn processes above this helper. Any doubt is treated as unattended.
        try
        {
            int processId = Process.GetCurrentProcess().Id;
            for (int depth = 0; depth < 4; depth++)
            {
                int parentId, unused;
                string commandLine;
                if (!TryGetProcessInfo(processId, out parentId, out commandLine) || parentId <= 0)
                    break;
                if (!TryGetProcessInfo(parentId, out unused, out commandLine) || commandLine == null)
                    break;
                processId = parentId;
                if (HasSilentSwitch(commandLine))
                {
                    File.AppendAllText(logPath, "Setup UI: unattended.\r\n");
                    return false;
                }
                if (commandLine.IndexOf("-burn.clean.room", StringComparison.OrdinalIgnoreCase) >= 0)
                {
                    File.AppendAllText(logPath, "Setup UI: interactive.\r\n");
                    return true;
                }
            }
        }
        catch (Exception error)
        {
            try { File.AppendAllText(logPath, "Setup UI detection failed: " + error.Message + "\r\n"); } catch { }
        }
        File.AppendAllText(logPath, "Setup UI: unknown, treated as unattended.\r\n");
        return false;
    }

    internal static bool HasSilentSwitch(string commandLine)
    {
        foreach (string raw in commandLine.Split(new[] { ' ', '\t' }, StringSplitOptions.RemoveEmptyEntries))
        {
            string token = raw.Trim('"');
            if (token.Length < 2 || (token[0] != '/' && token[0] != '-'))
                continue;
            string name = token.Substring(1);
            if (name.Equals("q", StringComparison.OrdinalIgnoreCase) ||
                name.Equals("quiet", StringComparison.OrdinalIgnoreCase) ||
                name.Equals("silent", StringComparison.OrdinalIgnoreCase) ||
                name.Equals("passive", StringComparison.OrdinalIgnoreCase))
                return true;
        }
        return false;
    }

    private static bool TryGetProcessInfo(int processId, out int parentId, out string commandLine)
    {
        parentId = 0;
        commandLine = null;
        using (ManagementObjectSearcher searcher = new ManagementObjectSearcher(
            "SELECT ParentProcessId, CommandLine FROM Win32_Process WHERE ProcessId = " + processId))
        using (ManagementObjectCollection results = searcher.Get())
        {
            foreach (ManagementObject result in results)
            {
                using (result)
                {
                    parentId = Convert.ToInt32(result["ParentProcessId"]);
                    commandLine = result["CommandLine"] as string;
                    return true;
                }
            }
        }
        return false;
    }

    private static void CopyMissingFile(string sourceDirectory, string destinationDirectory, string fileName)
    {
        string source = Path.Combine(sourceDirectory, fileName);
        string destination = Path.Combine(destinationDirectory, fileName);
        if (!File.Exists(source) || File.Exists(destination))
            return;

        string temporary = destination + ".migrating";
        Exception lastError = null;
        for (int attempt = 0; attempt < 20; attempt++)
        {
            try
            {
                File.Copy(source, temporary, true);
                if (new FileInfo(source).Length != new FileInfo(temporary).Length)
                    throw new IOException("The preserved file has the wrong size.");
                File.Move(temporary, destination);
                return;
            }
            catch (Exception error)
            {
                lastError = error;
                try { if (File.Exists(temporary)) File.Delete(temporary); } catch { }
                Thread.Sleep(250);
            }
        }
        throw new IOException("Could not preserve " + fileName + ".", lastError);
    }

    private static bool PathsEqual(string first, string second)
    {
        string left = Path.GetFullPath(first).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
        string right = Path.GetFullPath(second).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
        return string.Equals(left, right, StringComparison.OrdinalIgnoreCase);
    }
}
