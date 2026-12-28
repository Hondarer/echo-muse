param(
    [switch]$Status,

    [string]$AdbPath
)

# Sends the AXIS access token from the clipboard to Echo Muse. The token is never shown, saved on the PC, or put in a command line.

$ErrorActionPreference = 'Stop'
# The names of the reports are Japanese, and the device writes UTF-8.
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$adb = $AdbPath
if (-not $adb) {
    $adb = @(
        'D:\echo-unlock\platform-tools\adb.exe',
        'C:\echo-unlock\platform-tools\adb.exe',
        $(if ($env:LOCALAPPDATA) { Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe' })
    ) | Where-Object { $_ -and (Test-Path -LiteralPath $_) } | Select-Object -First 1
    if (-not $adb) {
        $command = Get-Command adb -ErrorAction SilentlyContinue
        if ($command) { $adb = $command.Source }
    }
}
if (-not $adb -or -not (Test-Path -LiteralPath $adb)) {
    throw "adb.exe was not found. Specify its path with -AdbPath."
}

$send = 'am broadcast --include-stopped-packages -n jp.nuits.echomuse/.service.AdminCommandReceiver -a jp.nuits.echomuse.'
function Show-Status {
    $out = (& $adb shell ($send + 'ACTION_AXIS_STATUS')) -join "`n"
    if (-not ($out -match 'data="(phase=[^"]*)"')) {
        throw "Echo Muse did not answer. Check the connection, and that the installed version supports AXIS: $out"
    }
    $Matches[1]
}

if ($Status) {
    Show-Status
    return
}

$token = "$(Get-Clipboard -Raw)".Trim()
if ($token -notmatch '^[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+$') {
    throw "The clipboard has no AXIS token. Copy the whole token from the access token page of AXIS, and run this again."
}
# The device reads it from the standard input, so that it is not in the process list of the PC.
$out = ($token | & $adb shell ('read -r t; ' + $send + 'ACTION_SET_AXIS_TOKEN --es token $t')) -join "`n"
$token = $null
if (-not ($out -match 'data="OK: (expires [^"]*)"')) {
    throw "Failed to set the token. The clipboard still has it: $out"
}
Write-Host "The token is set. It $($Matches[1]) (UTC)."
Set-Clipboard -Value ' '
Write-Host "The clipboard is cleared. If the clipboard history of Windows (Win+V) is on, delete the token there, too."
Start-Sleep -Seconds 15
Show-Status
