# Adds two steps to the installer that jpackage built:
#   1. before the installer removes the old version, a running MyFolder is closed
#      (close-running.js), so an update needs no manual quitting and no restart of Windows;
#   2. after the installation, MyFolder is started again if it was running.
# jpackage offers no setting for this, so the finished installer's tables are edited.
param(
    [Parameter(Mandatory = $true)][string]$Msi,
    [Parameter(Mandatory = $true)][string]$Script
)
$ErrorActionPreference = 'Stop'
$msiPath = (Resolve-Path $Msi).Path
$scriptPath = (Resolve-Path $Script).Path

$installer = New-Object -ComObject WindowsInstaller.Installer

function Call($object, [string]$name, $arguments) {
    return $object.GetType().InvokeMember($name, 'InvokeMethod', $null, $object, $arguments)
}
function Get($object, [string]$name, $arguments) {
    return $object.GetType().InvokeMember($name, 'GetProperty', $null, $object, $arguments)
}

$database = Call $installer 'OpenDatabase' @($msiPath, 1)  # 1 = change the file in place, on Commit

function Run([string]$sql, $record) {
    $view = Call $database 'OpenView' @($sql)
    if ($null -ne $record) { Call $view 'Execute' @($record) | Out-Null } else { Call $view 'Execute' $null | Out-Null }
    Call $view 'Close' $null | Out-Null
}
function First([string]$sql) {
    $view = Call $database 'OpenView' @($sql)
    Call $view 'Execute' $null | Out-Null
    $row = Call $view 'Fetch' $null
    $value = $null
    if ($null -ne $row) { $value = Get $row 'StringData' @(1) }
    Call $view 'Close' $null | Out-Null
    return $value
}
function Column([string]$sql) {
    $view = Call $database 'OpenView' @($sql)
    Call $view 'Execute' $null | Out-Null
    $values = @()
    while ($true) {
        $row = Call $view 'Fetch' $null
        if ($null -eq $row) { break }
        $values += (Get $row 'StringData' @(1))
    }
    Call $view 'Close' $null | Out-Null
    return $values
}
function HasTable([string]$name) {
    return $null -ne (First ('SELECT `Name` FROM `_Tables` WHERE `Name` = ''' + $name + ''''))
}

if ($null -eq (First 'SELECT `Directory` FROM `Directory` WHERE `Directory` = ''INSTALLDIR''')) {
    throw 'The installer has no INSTALLDIR folder; its layout is not the expected one.'
}
if ($null -ne (First 'SELECT `Action` FROM `InstallExecuteSequence` WHERE `Action` = ''MyFolderClose''')) {
    Write-Host 'The installer already has the steps; nothing to do.'
    exit 0
}
$validate = [int](First 'SELECT `Sequence` FROM `InstallExecuteSequence` WHERE `Action` = ''InstallValidate''')
# In an update the old version is removed early, by the step RemoveExistingProducts. The
# app has to be closed before that, or the removal finds the files in use and Windows asks
# for a restart. The app is started again as the very last step.
$remove = First 'SELECT `Sequence` FROM `InstallExecuteSequence` WHERE `Action` = ''RemoveExistingProducts'''
$closeAt = $validate - 1
if ($null -ne $remove -and [int]$remove -le $closeAt) { $closeAt = [int]$remove - 1 }
if ($closeAt -lt 1) { throw "No room for the close step before sequence $remove" }
$last = (Column 'SELECT `Sequence` FROM `InstallExecuteSequence`' | ForEach-Object { [int]$_ } | Measure-Object -Maximum).Maximum
if ($validate -le 1 -or $last -le $validate) { throw "Unexpected sequence numbers: validate=$validate last=$last" }

if (-not (HasTable 'Binary')) {
    Run 'CREATE TABLE `Binary` (`Name` CHAR(72) NOT NULL, `Data` OBJECT NOT NULL PRIMARY KEY `Name`)' $null
}
if (-not (HasTable 'CustomAction')) {
    Run 'CREATE TABLE `CustomAction` (`Action` CHAR(72) NOT NULL, `Type` SHORT NOT NULL, `Source` CHAR(72), `Target` CHAR(255), `ExtendedType` LONG PRIMARY KEY `Action`)' $null
}

$record = Call $installer 'CreateRecord' @(1)
Call $record 'SetStream' @(1, $scriptPath) | Out-Null
Run 'INSERT INTO `Binary` (`Name`, `Data`) VALUES (''MyFolderCloseJs'', ?)' $record

# Type 69 = a JScript function from the Binary table (5), and the installation goes on even if it fails (64).
Run 'INSERT INTO `CustomAction` (`Action`, `Type`, `Source`, `Target`) VALUES (''MyFolderClose'', 69, ''MyFolderCloseJs'', ''CloseRunningMyFolder'')' $null
# Type 226 = a program in a folder of the installation (34), started without waiting for it (192).
Run 'INSERT INTO `CustomAction` (`Action`, `Type`, `Source`, `Target`) VALUES (''MyFolderRestart'', 226, ''INSTALLDIR'', ''"[INSTALLDIR]MyFolder.exe" --background'')' $null

Run ('INSERT INTO `InstallExecuteSequence` (`Action`, `Sequence`) VALUES (''MyFolderClose'', ' + $closeAt + ')') $null
Run ('INSERT INTO `InstallExecuteSequence` (`Action`, `Condition`, `Sequence`) VALUES (''MyFolderRestart'', ''MYFOLDER_WAS_RUNNING AND NOT REMOVE'', ' + ($last + 1) + ')') $null

Call $database 'Commit' $null | Out-Null
[System.Runtime.InteropServices.Marshal]::ReleaseComObject($record) | Out-Null
[System.Runtime.InteropServices.Marshal]::ReleaseComObject($database) | Out-Null
[System.Runtime.InteropServices.Marshal]::ReleaseComObject($installer) | Out-Null
[GC]::Collect()
Write-Host "Added the close and restart steps to $msiPath (close at sequence $closeAt, start at $($last + 1))."
