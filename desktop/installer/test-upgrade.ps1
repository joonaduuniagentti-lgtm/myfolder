# Checks, on a real Windows, that a new installer can be run while MyFolder is running:
# the old version is installed and started, the new installer is run over it, and then
# the app must be the new one, running again, with no restart of Windows asked for.
# Also checks an orderly close on request, that uninstalling closes the app, and the
# right-click entry for sending a file to the phone: it is written when the app starts, a file sent
# through it reaches the app's queue (starting the app if needed), and uninstalling removes it.
param(
    [Parameter(Mandatory = $true)][string]$OldMsi,
    [Parameter(Mandatory = $true)][string]$NewMsi,
    [Parameter(Mandatory = $true)][string]$NewVersion,
    [string]$LogPrefix = ''
)
$ErrorActionPreference = 'Stop'
$exe = Join-Path $env:LOCALAPPDATA 'MyFolder\MyFolder.exe'
$data = Join-Path $env:LOCALAPPDATA 'MyFolder-data'
$helper = Join-Path $env:LOCALAPPDATA 'MyFolder\app\resources\MyFolderSend.exe'
$verb = 'HKCU:\Software\Classes\*\shell\MyFolder.Send'   # always used with -LiteralPath: the * is part of the name
$link = Join-Path ([Environment]::GetFolderPath('SendTo')) 'Puhelimeen (MyFolder).lnk'
$queue = Join-Path $data 'send\outbox.txt'

function QueueLength { if (Test-Path -LiteralPath $queue) { @(Get-Content -LiteralPath $queue | Where-Object { $_ }).Count } else { 0 } }
# Asks for a new file to be sent the way the right-click menu does, and waits until it is in the queue.
function SendThroughTheMenu([string]$what) {
    $before = QueueLength
    $sample = Join-Path $PWD ("send test " + [guid]::NewGuid().ToString('N') + ".txt")
    Set-Content -LiteralPath $sample -Value 'sent from the right-click menu'
    # Not Start-Process -Wait: that also waits for every program the helper starts, and the
    # helper starts MyFolder itself when it is not running.
    $run = Start-Process $helper -ArgumentList "`"$sample`"" -PassThru
    $null = $run.Handle   # without this the exit code is not available afterwards
    if (-not $run.WaitForExit(30000)) { throw 'The helper did not end in 30 seconds.' }
    if ($run.ExitCode -ne 0) { throw "The helper ended with code $($run.ExitCode)" }
    WaitFor $what 60 { (QueueLength) -gt $before }
    $left = @(Get-ChildItem (Join-Path $data 'send-requests') -Filter *.txt -ErrorAction SilentlyContinue)
    if ($left.Count -gt 0) { throw 'A request was left unread.' }
}

function Running { @(Get-CimInstance Win32_Process -Filter "Name = 'MyFolder.exe'" | Where-Object { $_.ExecutablePath -eq $exe }) }
function WaitFor([string]$what, [int]$seconds, [scriptblock]$condition) {
    $deadline = (Get-Date).AddSeconds($seconds)
    while ((Get-Date) -lt $deadline) {
        if (& $condition) { return }
        Start-Sleep -Milliseconds 500
    }
    throw "Timed out waiting for: $what"
}
function Install([string]$msi, [string]$log, [string]$verb = '/i') {
    $process = Start-Process msiexec.exe -ArgumentList @($verb, "`"$msi`"", '/qn', '/norestart', '/l*v', "`"$log`"") -Wait -PassThru
    Write-Host "msiexec $verb $(Split-Path $msi -Leaf) ended with code $($process.ExitCode)"
    if ($process.ExitCode -ne 0) {
        # The log cannot be fetched from here afterwards, so what matters is printed.
        if (Test-Path $log) {
            Select-String -Path $log -Pattern 'MyFolderClose|MyFolderRestart|RESTART MANAGER|Doing action|Return value 3|in use|being held|Windows Installer requires|Note: 1: 13|Error 1' |
                ForEach-Object { $_.Line } | Select-Object -First 70
            $pending = @(Select-String -Path $log -Pattern 'Scheduling reboot operation')
            Write-Host "Files left to be replaced at a restart: $($pending.Count)"
        }
        throw "The installer ended with code $($process.ExitCode) (3010 would mean it wants Windows restarted)."
    }
}
# The version of the files that are installed, from the app's own start-up settings.
function InstalledVersion {
    $settings = Join-Path $env:LOCALAPPDATA 'MyFolder\app\MyFolder.cfg'
    if (-not (Test-Path $settings)) { return $null }
    $match = Select-String -Path $settings -Pattern 'jpackage\.app-version=([0-9.]+)' | Select-Object -First 1
    if ($null -eq $match) { return $null }
    return $match.Matches[0].Groups[1].Value
}

Write-Host '--- 1. install the old version and start it'
Install (Resolve-Path $OldMsi).Path "$PWD\${LogPrefix}install-old.log"
if (-not (Test-Path $exe)) { throw "The old version was not installed to $exe" }
$oldVersion = InstalledVersion
Write-Host "Installed version: $oldVersion"
Start-Process $exe -ArgumentList '--background'
WaitFor 'the old version to be running' 60 { (Running).Count -ge 1 -and (Test-Path (Join-Path $data 'instance.lock')) }
Start-Sleep -Seconds 5
$oldIds = @((Running) | ForEach-Object { $_.ProcessId })
Write-Host "Old version runs as process $($oldIds -join ', ')"

Write-Host '--- 2. run the new installer over the running app'
Install (Resolve-Path $NewMsi).Path "$PWD\${LogPrefix}install-new.log"
$version = InstalledVersion
Write-Host "Installed version now: $version"
if ($version -ne $NewVersion) { throw "Expected version $NewVersion to be installed, found $version" }
$stillOld = @(Get-Process -Id $oldIds -ErrorAction SilentlyContinue)
if ($stillOld.Count -gt 0) { throw 'The old process is still running after the update.' }
WaitFor 'the new version to start by itself after the update' 60 { (Running).Count -ge 1 }
Write-Host "New version runs as process $(((Running) | ForEach-Object { $_.ProcessId }) -join ', ')"
if (-not (Select-String -Path "$PWD\${LogPrefix}install-new.log" -Pattern 'MyFolderClose' -Quiet)) { throw 'The close step did not run.' }

Write-Host '--- 3. the right-click entries are there and a file sent through them reaches the queue'
if (-not (Test-Path -LiteralPath $helper)) { throw "The helper is not in the installed app: $helper" }
WaitFor 'the right-click entry to be written' 60 { Test-Path -LiteralPath "$verb\command" }
$command = (Get-ItemProperty -LiteralPath "$verb\command").'(default)'
Write-Host "Right-click command: $command"
if ($command -ne "`"$helper`" `"%1`"") { throw "Unexpected right-click command: $command" }
WaitFor 'the Send to entry to be written' 60 { Test-Path -LiteralPath $link }
SendThroughTheMenu 'the file to be in the queue of the running app'
Write-Host 'A file sent from the menu is in the queue.'

Write-Host '--- 3b. starting MyFolder again asks the running app to show its window'
# One running app can be two processes of the same program: the launcher runs the app in a
# copy of itself. So the test compares the whole set of processes: after the second start has
# handed over its request and ended, exactly the processes of the running app are left. A
# second start that is not answered shows a message box and stays, which fails the wait.
function RunningIds { @((Running) | ForEach-Object { $_.ProcessId } | Sort-Object) -join ',' }
$before = RunningIds
if (-not $before) { throw 'The app is not running before the second start.' }
Start-Process $exe | Out-Null
Start-Sleep -Seconds 2
try {
    WaitFor 'the second start to hand over and end' 30 { (RunningIds) -eq $before }
} catch {
    $keep = $before -split ','
    $extra = @((Running) | Where-Object { $keep -notcontains [string]$_.ProcessId })
    foreach ($process in $extra) { Stop-Process -Id $process.ProcessId -Force -ErrorAction SilentlyContinue }
    throw "The second start did not end (running before: $before, now: $(RunningIds)): the running app did not take the request to show its window."
}
if (Test-Path (Join-Path $data 'show-request')) { throw 'The request to show the window was left unread.' }
Write-Host 'The running app took the request and kept running.'

Write-Host '--- 4. the new version closes in an orderly way when asked'
Start-Sleep -Seconds 5
Set-Content -Path (Join-Path $data 'quit-request') -Value 'test'
WaitFor 'the app to close on request' 20 { (Running).Count -eq 0 }
Write-Host 'Closed on request.'

Write-Host '--- 5. sending from the menu starts the app when it is not running'
SendThroughTheMenu 'the app to start and take the file into its queue'
if ((Running).Count -lt 1) { throw 'The app was not started by the menu entry.' }
Write-Host 'The app started and took the file.'

Write-Host '--- 6. uninstalling closes a running app and removes the menu entries'
Start-Sleep -Seconds 5
Install (Resolve-Path $NewMsi).Path "$PWD\${LogPrefix}uninstall.log" '/x'
if ((Running).Count -gt 0) { throw 'The app is still running after uninstalling.' }
if (Test-Path $exe) { throw 'The program file is still there after uninstalling.' }
if (-not (Test-Path (Join-Path $data 'settings.properties'))) { throw 'The settings must survive an uninstall.' }
if (Test-Path -LiteralPath $verb) { throw 'The right-click entry is still there after uninstalling.' }
if (Test-Path -LiteralPath $link) { throw 'The Send to entry is still there after uninstalling.' }
Write-Host 'OK: update over a running app, the menu entries, orderly close and uninstall all work.'
