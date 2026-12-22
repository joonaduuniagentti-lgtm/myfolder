// Runs inside the MyFolder installer (as a custom action), before the installer removes
// the old version and checks which files are in use. If MyFolder is running, it is
// closed first, so that an update never needs the user to quit the app by hand and
// never asks for a restart of Windows. The property MYFOLDER_WAS_RUNNING tells the
// installer to start the new version afterwards.
//
// It first asks the app to close in an orderly way (versions from 0.3.0 on watch for the
// file "quit-request" in their data folder). An app that has not closed after a few
// seconds, such as an older version, is ended directly; MyFolder's index is written so
// that this loses nothing.

// When MyFolder is uninstalled (and not merely replaced by a newer version), its entries in
// the right-click menu and in the "Send to" menu are removed. MyFolder adds them
// itself each time it starts (see desktop/helper/MyFolderSend.cs, which knows the same names).
function RemoveMenuEntries() {
    try {
        if (Session.Property("REMOVE") != "ALL" || Session.Property("UPGRADINGPRODUCTCODE")) return;
        var shell = new ActiveXObject("WScript.Shell");
        var keys = [
            "HKCU\\Software\\Classes\\*\\shell\\MyFolder.Send\\command\\",
            "HKCU\\Software\\Classes\\*\\shell\\MyFolder.Send\\",
            "HKCU\\Software\\MyFolder\\"
        ];
        for (var i = 0; i < keys.length; i++) {
            try {
                shell.RegDelete(keys[i]);
            } catch (notThere) {
            }
        }
        try {
            var fso = new ActiveXObject("Scripting.FileSystemObject");
            var link = shell.SpecialFolders("SendTo") + "\\Puhelimeen (MyFolder).lnk";
            if (fso.FileExists(link)) fso.DeleteFile(link, true);
        } catch (noLink) {
        }
    } catch (e) {
    }
}

function CloseRunningMyFolder() {
    RemoveMenuEntries();
    try {
        // MyFolder is installed for one user, always in the same place. (The installer's own
        // name for that folder is not known yet this early in the installation.)
        var local = Session.Property("LocalAppDataFolder");
        if (!local) return 1;
        if (local.charAt(local.length - 1) != "\\") local += "\\";
        var exe = (local + "MyFolder\\MyFolder.exe").toLowerCase();
        var wmi = GetObject("winmgmts:\\\\.\\root\\cimv2");
        var shell = null;
        try {
            shell = new ActiveXObject("WScript.Shell");
        } catch (noShell) {
        }

        function running() {
            var found = [];
            var all = new Enumerator(wmi.ExecQuery("SELECT * FROM Win32_Process WHERE Name = 'MyFolder.exe'"));
            for (; !all.atEnd(); all.moveNext()) {
                var path = all.item().ExecutablePath;
                // Only the app installed here; never a MyFolder of another user or in another place.
                if (path != null && String(path).toLowerCase() == exe) found.push(all.item());
            }
            return found;
        }

        // About one second, without showing a window.
        function pause() {
            if (shell) {
                try {
                    shell.Run("\"" + shell.ExpandEnvironmentStrings("%SystemRoot%") + "\\System32\\ping.exe\" -n 2 127.0.0.1", 0, true);
                    return;
                } catch (noRun) {
                }
            }
            var until = new Date().getTime() + 1000;
            while (new Date().getTime() < until) {
            }
        }

        if (running().length == 0) return 1;
        Session.Property("MYFOLDER_WAS_RUNNING") = "1";

        try {
            var fso = new ActiveXObject("Scripting.FileSystemObject");
            var data = local + "MyFolder-data";
            if (fso.FolderExists(data)) {
                var request = fso.CreateTextFile(data + "\\quit-request", true);
                request.WriteLine("installer");
                request.Close();
            }
        } catch (ignored) {
        }

        for (var i = 0; i < 5 && running().length > 0; i++) pause();

        var left = running();
        for (var k = 0; k < left.length; k++) {
            try {
                left[k].Terminate();
            } catch (ignored2) {
            }
        }
        for (var j = 0; j < 5 && running().length > 0; j++) pause();
    } catch (e) {
        // Whatever goes wrong here, the installation itself goes on as it would without this step.
    }
    return 1;
}
