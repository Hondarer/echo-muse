# Lets an Echo Show 5 (2nd generation, cronos) take the contacts, call history and messages of an iPhone, and with
# -Calls also its calls. See docs/phone-calls.md.
# Based on https://github.com/muserooms/echo (MIT License), see THIRD_PARTY_NOTICES.md.
#
#   powershell.exe -ExecutionPolicy Bypass -File .\scripts\setup-phone-calls.ps1 -Check   only looks
#   powershell.exe -ExecutionPolicy Bypass -File .\scripts\setup-phone-calls.ps1          sets it up
#   powershell.exe -ExecutionPolicy Bypass -File .\scripts\setup-phone-calls.ps1 -Calls   sets up the calls as well
#   powershell.exe -ExecutionPolicy Bypass -File .\scripts\setup-phone-calls.ps1 -Undo    puts everything back
#   powershell.exe -ExecutionPolicy Bypass -File .\scripts\setup-phone-calls.ps1 -Rescue  takes out the calls from TWRP,
#                                                                    for a device that no longer starts
#
# Nobody has tried it on the 1st generation (checkers). There it only goes on with -Untested, also for -Check.
#
# Setting up and putting back restart the Echo Show. -Yes does not ask before. Needs USB debugging and
# Rooted debugging. scripts/phone-calls-device.sh does the part on the device.
#
# Works over USB, or over Wi-Fi after 'adb connect <address>:5555'. With both, set ANDROID_SERIAL to one of them.
# -Rescue needs the USB cable.
#
# Written for Windows PowerShell 5.1: ASCII only, and no double quotes in what is passed to adb.
param([switch]$Check, [switch]$Calls, [switch]$Undo, [switch]$Rescue, [switch]$Untested, [switch]$Yes, [string]$Backup = '')

$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
$DeviceTmp = '/data/local/tmp/echomuse-phone-calls'
$Files = [ordered]@{
    'phone-calls-device.sh'      = 'scripts/phone-calls-device.sh'
    'EchoMusePhonebook.apk'      = 'phone-calls/contacts-helper/build/outputs/apk/debug/contacts-helper-debug.apk'
    'EchoMusePhoneData.apk'      = 'phone-calls/data-overlay/build/outputs/apk/debug/data-overlay-debug.apk'
}
if ($Calls) {
    $Files['callaudio'] = 'phone-calls/callaudio/prebuilt/callaudio'
    $Files['callaudio.rc'] = 'phone-calls/callaudio/callaudio.rc'
    $Files['EchoMusePhoneBluetooth.apk'] = 'phone-calls/bluetooth-overlay/build/outputs/apk/debug/bluetooth-overlay-debug.apk'
    $Files['EchoMusePhoneAndroid.apk'] = 'phone-calls/android-overlay/build/outputs/apk/debug/android-overlay-debug.apk'
}
$Part = $(if ($Calls) { '-calls' } else { '' })
$Word = $(if ($Untested) { ' untested' } else { '' })   # for the part on the device
$Originals = '/system/vendor/lib/modules/mt76x8_bt.ko', '/system/lib/libbluetooth.so'
$script:AdbCode = 0
$script:Pushed = $false
$SerialBefore = $env:ANDROID_SERIAL
$script:Address = ''   # of a device on the network; empty over USB
$rc = 0
$tmp = $null

# Runs adb and returns its output as one string; the exit code is left in $script:AdbCode.
function Invoke-Adb {
    $ErrorActionPreference = 'Continue'   # 5.1 turns what a program writes to stderr into errors
    $out = & $script:AdbExe @args 2>$null
    $script:AdbCode = $LASTEXITCODE
    return ((@($out) | ForEach-Object { "$_" }) -join "`n").Replace("`r", '').Trim()
}
# -n: adb must not read the answer typed for this script.
function Invoke-Shell([string]$command) { return Invoke-Adb shell -n $command }

# Over Wi-Fi the connection breaks when adb changes to root and when the device restarts, and adb does not connect again by itself.
function Restore-Connection {
    if (-not $script:Address -or (Invoke-Adb get-state) -eq 'device') { return }
    $null = Invoke-Adb disconnect $script:Address   # otherwise adb may keep the dead connection
    $null = Invoke-Adb connect $script:Address
}

function Get-Root {
    $null = Invoke-Adb root
    for ($i = 0; $i -lt 10; $i++) {
        Start-Sleep -Seconds 1
        Restore-Connection
        if ((Invoke-Shell 'id -u') -eq '0') { return $true }
    }
    return $false
}

# Like Test-OnDevice, for what changes the system: it goes on when the connection breaks. Its words are read afterwards.
function Test-Change([string]$what) {
    $said = "$DeviceTmp/said"
    $null = Invoke-Shell "cd $DeviceTmp && rm -f said && (setsid sh -c 'sh phone-calls-device.sh $what > said 2>&1; echo exit=`$? >> said' < /dev/null > /dev/null 2>&1 &)"
    $until = (Get-Date).AddMinutes(5)
    do {
        Start-Sleep -Seconds 2
        Restore-Connection
        $lines = @((Invoke-Shell "cat $said") -split "`n")
        if ($lines[-1] -match '^exit=\d+$') {
            $script:Said = ($lines | Where-Object { $_ -notmatch '^exit=\d+$' }) -join "`n"
            return $lines[-1] -ceq 'exit=0'
        }
    } while ((Get-Date) -lt $until)
    $script:Pushed = $false   # It may still be at work with these files.
    throw "The Echo Show did not say whether it is finished. Do not restart it. Connect again and look at $said on it."
}

# Runs the device's part. Its words are left in $script:Said; true when it succeeded.
function Test-OnDevice([string]$what) {
    $lines = @((Invoke-Shell "sh $DeviceTmp/phone-calls-device.sh $what; echo exit=`$?") -split "`n")
    $script:Said = ($lines | Where-Object { $_ -notmatch '^exit=\d+$' }) -join "`n"
    return $lines[-1] -ceq 'exit=0'
}

function Push-Files {
    $null = Invoke-Shell "rm -rf $DeviceTmp && mkdir -p $DeviceTmp"
    if ($script:AdbCode -ne 0) { throw 'Could not copy to the device.' }
    $script:Pushed = $true
    foreach ($name in $Files.Keys) {
        $file = Join-Path $Root $Files[$name]
        if (-not (Test-Path -LiteralPath $file)) {
            if ($Undo -and $name -ne 'phone-calls-device.sh') { continue }
            throw "$file is missing. Build it first: see docs/phone-calls.md."
        }
        if ($name -match '\.(sh|rc)$') {
            # Git for Windows may have given these the line ends of Windows, which the device cannot read.
            $text = [IO.File]::ReadAllText($file).Replace("`r`n", "`n")
            $file = Join-Path $tmp $name
            [IO.File]::WriteAllText($file, $text, (New-Object Text.UTF8Encoding $false))
        }
        $null = Invoke-Adb push $file "$DeviceTmp/$name"
        if ($script:AdbCode -ne 0) { throw "Could not copy $name to the device." }
    }
}

try {
    $script:AdbExe = $env:ADB
    if (-not $script:AdbExe) {
        $found = Get-Command adb -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($found) { $script:AdbExe = $found.Source }
        else {
            foreach ($place in 'C:\echo-unlock\platform-tools\adb.exe', "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe") {
                if (-not $script:AdbExe -and (Test-Path -LiteralPath $place)) { $script:AdbExe = $place }
            }
        }
    }
    if (-not $script:AdbExe) { throw 'adb was not found. Set the ADB environment variable to its path.' }

    if ($Rescue) {
        if ((Invoke-Adb get-state) -ne 'recovery') { throw 'Start TWRP on the Echo Show and connect the USB cable first. If the Echo Show starts normally, use -Undo.' }
        if (-not $Backup) { $Backup = Join-Path $Root 'phone-calls/backup' }
        $tmp = Join-Path ([IO.Path]::GetTempPath()) ('echomuse-' + [guid]::NewGuid().ToString('N'))
        $null = New-Item -ItemType Directory -Path $tmp
        $DeviceTmp = '/tmp/echomuse-phone-calls'
        $Files = [ordered]@{ 'phone-calls-device.sh' = 'scripts/phone-calls-device.sh' }
        Push-Files
        foreach ($path in $Originals) {
            $name = ($path -split '/')[-1]
            $null = Invoke-Adb push (Join-Path $Backup $name) "$DeviceTmp/$name"
            if ($script:AdbCode -ne 0) { throw "Could not copy $name from $Backup. Nothing was changed." }
        }
        $mounted = Invoke-Shell ('umount /system_root 2>/dev/null; umount /system 2>/dev/null; mkdir -p /tmp/sysmnt; ' +
            'for p in /dev/block/by-name/system /dev/block/bootdevice/by-name/system /dev/block/platform/*/by-name/system; do ' +
            '[ -e $p ] && mount -t ext4 -o rw $p /tmp/sysmnt && break; done; [ -d /tmp/sysmnt/system/lib ] && echo mounted')
        if ($mounted -notmatch 'mounted$') { throw 'The system area could not be opened. Nothing was changed.' }
        $lines = @((Invoke-Shell "SYS=/tmp/sysmnt sh $DeviceTmp/phone-calls-device.sh rescue; echo exit=`$?") -split "`n")
        Write-Host (($lines | Where-Object { $_ -notmatch '^exit=\d+$' }) -join "`n")
        $null = Invoke-Shell 'sync; umount /tmp/sysmnt'
        if ($lines[-1] -cne 'exit=0') { throw 'See above. The Echo Show was not restarted.' }
        $null = Invoke-Adb reboot
        Write-Host 'Done. The Echo Show restarts now. This takes a minute or two.'
        exit 0
    }

    if ((Invoke-Adb get-state) -ne 'device') { throw 'Connect one Echo Show with USB debugging allowed, or set ANDROID_SERIAL.' }
    $serial = Invoke-Adb get-serialno
    if ($serial -match ':\d+$') { $script:Address = $serial }
    $env:ANDROID_SERIAL = $serial   # Also when another device or the cable comes meanwhile.
    $model = Invoke-Shell 'getprop ro.product.device'
    if ($model -ceq 'checkers') {
        if (-not $Untested -and -not $Undo) { throw 'This is an Echo Show 5, 1st generation (checkers). Nobody has tried this on it, and it may not start afterwards. Read docs/phone-calls.md first. To go on all the same, add -Untested.' }
        Write-Host 'WARNING: NOT TESTED on the 1st generation (checkers).' -ForegroundColor Yellow
    }
    elseif ($model -cne 'cronos') { throw 'This is not an Echo Show 5, 1st or 2nd generation (checkers or cronos).' }
    if ((Invoke-Shell 'getprop sys.boot_completed') -ne '1') { throw 'The device is still starting: wait a little.' }
    if (-not (Get-Root)) { throw 'Turn on Rooted debugging in Settings > System > Advanced > Developer options.' }

    $tmp = Join-Path ([IO.Path]::GetTempPath()) ('echomuse-' + [guid]::NewGuid().ToString('N'))
    $null = New-Item -ItemType Directory -Path $tmp
    Write-Host '== Checking'
    Push-Files
    $good = Test-OnDevice $(if ($Undo) { 'check-undo' } else { "check$Part$Word" })
    Write-Host $script:Said
    if (-not $good) { throw 'See NG above. Nothing was changed.' }

    if ($Check) { Write-Host 'Nothing was changed.' }
    else {
        if (-not $Yes) {
            Write-Host 'This changes the Bluetooth of the Echo Show and restarts it. A conversation or a phone call would end.'
            if ((Read-Host 'Go on? [y/N]') -notmatch '^\s*y') { throw 'Stopped. Nothing was changed.' }
        }
        if ($Calls -and -not $Undo -and $script:Said -notmatch 'already set') {
            # -Undo does not need these copies. They are for a device that no longer starts.
            if (-not $Backup) { $Backup = Join-Path $Root 'phone-calls/backup' }
            $null = New-Item -ItemType Directory -Path $Backup -Force
            foreach ($path in $Originals) {
                $copy = Join-Path $Backup ($path -split '/')[-1]
                if (Test-Path -LiteralPath $copy) { continue }   # From the first time, when it was the original.
                $null = Invoke-Adb pull $path $copy
                if ($script:AdbCode -ne 0) { throw "Could not save $path. Nothing was changed." }
            }
            Write-Host "Copies of the two files to be changed are in $Backup"
        }
        Write-Host $(if ($Undo) { '== Putting everything back' } else { '== Setting up' })
        $good = Test-Change $(if ($Undo) { 'undo' } else { "install$Part$Word" })
        Write-Host $script:Said
        if (-not $good) { throw 'See above. The Echo Show was not restarted.' }

        Write-Host '== Restarting the Echo Show. This takes a minute or two...'
        $boot = Invoke-Shell 'cat /proc/sys/kernel/random/boot_id'   # another one after each start
        $null = Invoke-Adb reboot
        if ($script:Address) { $null = Invoke-Adb disconnect $script:Address }
        Start-Sleep -Seconds 10
        $until = (Get-Date).AddMinutes(4)
        while ($true) {
            Restore-Connection
            $now = Invoke-Shell 'getprop sys.boot_completed; cat /proc/sys/kernel/random/boot_id'
            if ($now -match '^1\n(.+)$' -and $Matches[1] -cne $boot) { break }
            if ((Get-Date) -ge $until) {
                if ($script:Address) { throw 'The Echo Show did not come back over Wi-Fi. Look at its screen. If it runs, its address may have changed: find it with adb mdns services, connect, and run this again.' }
                throw 'The Echo Show did not come back over USB. Look at its screen, and see docs/phone-calls.md.'
            }
            Start-Sleep -Seconds 3
        }
        if ($Undo) { Write-Host 'Done. The Echo Show takes nothing but music and notifications from the iPhone again.' }
        else {
            # Only now does Android know the helper. Installed once more, it may be given a permission for messages.
            $null = Invoke-Adb install -r (Join-Path $Root $Files['EchoMusePhonebook.apk'])
            $null = Invoke-Shell 'pm grant jp.nuits.echomuse.phonebook android.permission.READ_SMS'
            $null = Get-Root   # The folder outlasts a restart, but not everything can be read without root.
            for ($i = 1; -not (Test-OnDevice "status$Part"); $i++) {
                if ($i -ge 10) { Write-Host $script:Said; throw 'It is not ready. Run this with -Undo to put everything back.' }
                Start-Sleep -Seconds 6
            }
            Write-Host $script:Said
            Write-Host 'Done. In the Bluetooth settings of the iPhone, turn on Sync Contacts and Show Message Notifications for the Echo Show.'
        }
    }
} catch {
    Write-Host "ERROR: $($_.Exception.Message)" -ForegroundColor Red
    $rc = 1
} finally {
    if ($tmp -and (Test-Path -LiteralPath $tmp)) { Remove-Item -LiteralPath $tmp -Recurse -Force -ErrorAction SilentlyContinue }
    if ($script:Pushed) { $null = Invoke-Shell "rm -rf $DeviceTmp" }
    $env:ANDROID_SERIAL = $SerialBefore
}
exit $rc
