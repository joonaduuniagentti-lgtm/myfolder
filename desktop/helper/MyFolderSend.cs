// The small program behind "Lähetä puhelimeen" in the right-click menu of Windows and behind
// the entry in the "Lähetä kohteeseen" menu. Windows starts it with the chosen files; it
// writes their paths where the running MyFolder looks for them and ends at once. MyFolder
// itself would take a second or more to start, once for every file chosen.
//
//   MyFolderSend.exe <file> [<file> ...]   ask MyFolder to send these files to the phone
//   MyFolderSend.exe --install <MyFolder.exe>   add the two menu entries for this user
//   MyFolderSend.exe --check                    do nothing (the packaged app's self-test)
//
// The entries are removed by the uninstaller (desktop/installer/close-running.js), which
// knows the same names.
//
// Built in the pipeline with the C# compiler that is part of Windows, so it must stay within
// what that compiler knows (C# 5) and what every Windows 11 has (.NET Framework 4.8).

using System;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Text;
using Microsoft.Win32;

internal static class Program
{
    private const string VerbKey = @"Software\Classes\*\shell\MyFolder.Send";
    private const string AppKey = @"Software\MyFolder";
    private const string LinkName = "Puhelimeen (MyFolder).lnk";

    [STAThread]
    private static int Main(string[] args)
    {
        try
        {
            if (args.Length == 1 && args[0] == "--check") return 0;
            if (args.Length == 2 && args[0] == "--install")
            {
                Install(args[1]);
                return 0;
            }
            return Send(args);
        }
        catch (Exception e)
        {
            Log(e.ToString());
            return 1;
        }
    }

    private static string DataDir()
    {
        return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "MyFolder-data");
    }

    private static void Log(string text)
    {
        try
        {
            Directory.CreateDirectory(DataDir());
            File.AppendAllText(Path.Combine(DataDir(), "send-helper.log"), DateTime.Now.ToString("s") + " " + text + Environment.NewLine);
        }
        catch (Exception)
        {
        }
    }

    private static int Send(string[] args)
    {
        StringBuilder text = new StringBuilder();
        foreach (string arg in args)
        {
            if (arg.Length == 0) continue;
            string full;
            try
            {
                full = Path.GetFullPath(arg);
            }
            catch (Exception)
            {
                full = arg;
            }
            text.Append(full).Append('\n');
        }
        if (text.Length == 0) return 0;
        string spool = Path.Combine(DataDir(), "send-requests");
        Directory.CreateDirectory(spool);
        // Written under another name first, so that MyFolder never reads a half-written request.
        string name = Guid.NewGuid().ToString("N");
        string temp = Path.Combine(spool, name + ".tmp");
        File.WriteAllText(temp, text.ToString(), new UTF8Encoding(false));
        File.Move(temp, Path.Combine(spool, name + ".txt"));
        StartAppIfNeeded();
        return 0;
    }

    private static string AppExe()
    {
        try
        {
            using (RegistryKey key = Registry.CurrentUser.OpenSubKey(AppKey))
            {
                if (key != null)
                {
                    string stored = key.GetValue("Exe") as string;
                    if (!string.IsNullOrEmpty(stored) && File.Exists(stored)) return stored;
                }
            }
        }
        catch (Exception)
        {
        }
        // Installed as <folder>\app\resources\MyFolderSend.exe next to <folder>\MyFolder.exe.
        string here = Path.GetDirectoryName(Assembly.GetExecutingAssembly().Location);
        string guess = Path.GetFullPath(Path.Combine(here, @"..\..\MyFolder.exe"));
        return File.Exists(guess) ? guess : null;
    }

    private static void StartAppIfNeeded()
    {
        string exe = AppExe();
        if (exe == null) return;
        foreach (Process process in Process.GetProcessesByName("MyFolder"))
        {
            try
            {
                if (string.Equals(process.MainModule.FileName, exe, StringComparison.OrdinalIgnoreCase)) return;
            }
            catch (Exception)
            {
                // a process of another user: not ours
            }
        }
        ProcessStartInfo start = new ProcessStartInfo(exe, "--background");
        start.UseShellExecute = false;
        Process.Start(start);
    }

    private static void Install(string appExe)
    {
        string self = Assembly.GetExecutingAssembly().Location;
        using (RegistryKey key = Registry.CurrentUser.CreateSubKey(VerbKey))
        {
            key.SetValue("", "L\u00e4het\u00e4 puhelimeen");
            key.SetValue("Icon", appExe);
            // Without this Windows hides the entry when more than 15 files are selected.
            key.SetValue("MultiSelectModel", "Player");
            using (RegistryKey command = key.CreateSubKey("command"))
            {
                command.SetValue("", "\"" + self + "\" \"%1\"");
            }
        }
        using (RegistryKey key = Registry.CurrentUser.CreateSubKey(AppKey))
        {
            key.SetValue("Exe", appExe);
        }

        string link = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.SendTo), LinkName);
        Type shellType = Type.GetTypeFromProgID("WScript.Shell");
        object shell = Activator.CreateInstance(shellType);
        object shortcut = shellType.InvokeMember("CreateShortcut", BindingFlags.InvokeMethod, null, shell, new object[] { link });
        Type type = shortcut.GetType();
        type.InvokeMember("TargetPath", BindingFlags.SetProperty, null, shortcut, new object[] { self });
        type.InvokeMember("IconLocation", BindingFlags.SetProperty, null, shortcut, new object[] { appExe + ",0" });
        type.InvokeMember("Description", BindingFlags.SetProperty, null, shortcut, new object[] { "L\u00e4hett\u00e4\u00e4 tiedoston puhelimeen MyFolderilla" });
        type.InvokeMember("Save", BindingFlags.InvokeMethod, null, shortcut, null);
    }
}
