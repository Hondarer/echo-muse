# Records the screen of the Echo Show with sound, as one MP4: the microphone is on the left channel, and Muse's voice
# and the sounds of the app are on the right. Nothing has to be touched on the device.
#
#   powershell.exe -ExecutionPolicy Bypass -File .\scripts\record-screen.ps1               until Enter, at most 3 minutes
#   powershell.exe -ExecutionPolicy Bypass -File .\scripts\record-screen.ps1 -Seconds 30   for 30 seconds
#   powershell.exe -ExecutionPolicy Bypass -File .\scripts\record-screen.ps1 -Out talk.mp4
#   powershell.exe -ExecutionPolicy Bypass -File .\scripts\record-screen.ps1 -MicGain 12   the microphone 12 dB louder
#
# Needs ffmpeg: in the PATH, or its path in -FfmpegPath. adb is found like in setup-phone-calls.ps1.
# With several devices, set ANDROID_SERIAL to one of them.
#
# adb records the picture and Echo Muse the sound. Both say when they began on the clock of the device.
#
# Written for Windows PowerShell 5.1: ASCII only, and no double quotes in what is passed to adb.
#
# -MicGain is in dB. Without it, each recording is measured, and the microphone becomes as loud as Muse.
# -MicLate is how many ms the microphone is behind the app and the picture. 114 was measured on an Echo Show 5
# (2nd generation), as the time between Muse's voice in the app and the same voice in the microphone.
param([ValidateRange(1, 180)][int]$Seconds = 180, [string]$Out = '',
    [ValidateRange(0, 60)][double]$MicGain, [ValidateRange(0, 1000)][int]$MicLate = 114,
    [string]$AdbPath = '', [string]$FfmpegPath = '')

$ErrorActionPreference = 'Stop'
$DeviceVideo = '/sdcard/echo-muse-screen.mp4'
$DeviceSound = '/sdcard/Android/data/jp.nuits.echomuse/files/screen-sound.wav'
$script:AdbCode = 0

# Runs adb and returns its output as one string; the exit code is left in $script:AdbCode.
function Invoke-Adb {
    $ErrorActionPreference = 'Continue'   # 5.1 turns what a program writes to stderr into errors
    $said = & $script:AdbExe @args 2>$null
    $script:AdbCode = $LASTEXITCODE
    return ((@($said) | ForEach-Object { "$_" }) -join "`n").Replace("`r", '').Trim()
}

# Returns what Echo Muse answers after OK.
function Invoke-Sound([string]$what) {
    $said = Invoke-Adb shell -n "am broadcast -n jp.nuits.echomuse/.service.AdminCommandReceiver -a jp.nuits.echomuse.ACTION_RECORD_SOUND --es do $what"
    if ($said -match 'data="OK: ([^"]*)"') { return $Matches[1] }
    if ($said -match 'data="ERROR: ([^"]*)"') { throw "Echo Muse could not $what the recording of the sound: $($Matches[1])" }
    throw "Echo Muse did not answer. Is it installed, and new enough to record sound? $said"
}

function Find-Program([string]$given, [string]$name, [string[]]$places) {
    if ($given) {
        if (-not (Test-Path -LiteralPath $given -PathType Leaf)) { throw "$given was not found." }
        return (Resolve-Path -LiteralPath $given).ProviderPath
    }
    $found = Get-Command $name -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($found) { return $found.Source }
    return $places | Where-Object { $_ -and (Test-Path -LiteralPath $_) } | Select-Object -First 1
}

# When the first picture was shown, in ms. screenrecord leaves the times of all pictures in the file.
function Get-VideoStart([string]$path) {
    $bytes = [IO.File]::ReadAllBytes($path)
    $mark = '#VV1NSC0PET1ME!#'
    $at = [Text.Encoding]::GetEncoding(28591).GetString($bytes).IndexOf($mark, [StringComparison]::Ordinal)
    if ($at -lt 0) { throw 'The video does not say when it began.' }
    return [BitConverter]::ToInt64($bytes, $at + $mark.Length + 4) / 1000
}

# How loud one channel is, in LUFS. Pauses do not count. -70 is silence.
function Get-Loudness([int]$channel) {
    $ErrorActionPreference = 'Continue'
    $said = (& $ffmpeg -hide_banner -nostdin -ss $skip -i $sound -af "pan=mono|c0=c$channel,ebur128" -f null - 2>&1 | ForEach-Object { "$_" }) -join "`n"
    $found = [regex]::Matches($said, 'I:\s*(-?[\d.]+) LUFS')
    if ($found.Count -eq 0) { return -70.0 }
    return [double]::Parse($found[$found.Count - 1].Groups[1].Value, [Globalization.CultureInfo]::InvariantCulture)
}

$places = @('C:\echo-unlock\platform-tools\adb.exe')
if ($env:LOCALAPPDATA) { $places += "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" }
$script:AdbExe = Find-Program $(if ($AdbPath) { $AdbPath } else { $env:ADB }) 'adb' $places
if (-not $script:AdbExe) { throw 'adb was not found. Give its path with -AdbPath, or set the ADB environment variable to it.' }
$ffmpeg = Find-Program $FfmpegPath 'ffmpeg' @()
if (-not $ffmpeg) { throw 'ffmpeg was not found. Install it, for example with: winget install Gyan.FFmpeg. Or give its path with -FfmpegPath.' }
if (-not $Out) { $Out = "echo-muse-$(Get-Date -Format yyyyMMdd-HHmmss).mp4" }
$Out = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Out)
if (Test-Path -LiteralPath $Out) { throw "$Out exists already." }
if (-not (Test-Path -LiteralPath (Split-Path -Parent $Out))) { throw "The folder of $Out does not exist." }

if ((Invoke-Adb get-state) -ne 'device') { throw 'The Echo Show is not connected over adb.' }
if (Invoke-Adb shell -n 'pidof screenrecord') { throw 'The screen is being recorded already.' }

$tmp = Join-Path ([IO.Path]::GetTempPath()) "echo-muse-$([Guid]::NewGuid())"
$null = New-Item -ItemType Directory -Path $tmp
$video = Join-Path $tmp 'screen.mp4'
$sound = Join-Path $tmp 'sound.wav'
$recorder = $null
$began = $false
$fetched = $false
try {
    $null = Invoke-Sound 'start'
    $began = $true
    $recorder = Start-Process -FilePath $script:AdbExe -PassThru -NoNewWindow -ArgumentList "shell -n screenrecord --time-limit $Seconds $DeviceVideo"
    $null = $recorder.Handle   # otherwise 5.1 does not keep the exit code
    Write-Host "Recording for $Seconds seconds. Press Enter to stop earlier."
    $asked = $false
    while (-not $recorder.HasExited) {
        Start-Sleep -Milliseconds 100
        # There are no keys to read when the input is not a console.
        if (-not $asked -and -not [Console]::IsInputRedirected -and [Console]::KeyAvailable -and [Console]::ReadKey($true).Key -eq 'Enter') {
            $null = Invoke-Adb shell -n 'pkill -INT screenrecord'
            $asked = $true
        }
    }
    $recorder.WaitForExit()
    if ($recorder.ExitCode -ne 0) { throw 'The screen could not be recorded.' }

    $said = Invoke-Sound 'stop'
    if ($said -notmatch 'start_ms=(\d+)') { throw "Echo Muse did not say when the sound began: $said" }
    $soundStart = [long]$Matches[1]
    $null = Invoke-Adb pull $DeviceVideo $video
    if ($script:AdbCode -ne 0) { throw 'The video could not be copied from the device.' }
    $null = Invoke-Adb pull $DeviceSound $sound
    if ($script:AdbCode -ne 0) { throw 'The sound could not be copied from the device.' }
    $fetched = $true

    # The sound begins first. What was before the first picture is left out.
    $before = (Get-VideoStart $video) - $soundStart
    $skip = ($before / 1000).ToString('0.000000', [Globalization.CultureInfo]::InvariantCulture)
    $skipMic = (($before + $MicLate) / 1000).ToString('0.000000', [Globalization.CultureInfo]::InvariantCulture)
    # The microphone is far quieter than what the app plays. It becomes as loud as that, but at most 30 dB louder.
    if ($PSBoundParameters.ContainsKey('MicGain')) { $lift = $MicGain } else {
        $left = Get-Loudness 0
        $right = Get-Loudness 1
        if ($right -le -50) { $right = -23.0 }
        $lift = $(if ($left -le -69) { 0.0 } else { [Math]::Max(0.0, [Math]::Min(30.0, $right - $left)) })
    }
    $gain = [Math]::Pow(10, $lift / 20).ToString('0.000', [Globalization.CultureInfo]::InvariantCulture)
    Write-Host ('The microphone was made {0:0} dB louder.' -f $lift)
    & $ffmpeg -hide_banner -loglevel error -nostdin -i $video -ss $skipMic -i $sound -ss $skip -i $sound -filter_complex "[1:a]aformat=sample_fmts=fltp,pan=mono|c0=$gain*c0[l];[2:a]aformat=sample_fmts=fltp,pan=mono|c0=c1[r];[l][r]join=inputs=2:channel_layout=stereo[a]" -map 0:v:0 -map '[a]' -c:v copy -c:a aac -b:a 192k -movflags +faststart $Out
    if ($LASTEXITCODE -ne 0) { throw "ffmpeg could not put the video together. The parts are in $tmp." }
    Remove-Item -LiteralPath $tmp -Recurse
    Write-Host "Saved: $Out"
} finally {
    # Also after Ctrl+C. Nothing stays on the device.
    if ($recorder -and -not $recorder.HasExited) {
        $null = Invoke-Adb shell -n 'pkill -INT screenrecord'
        $null = $recorder.WaitForExit(5000)
    }
    if ($began) { try { $null = Invoke-Sound 'delete' } catch { Write-Warning $_.Exception.Message } }
    if ($recorder) { $null = Invoke-Adb shell -n "rm -f $DeviceVideo" }
    if (-not $fetched -and (Test-Path -LiteralPath $tmp)) { Remove-Item -LiteralPath $tmp -Recurse }
}
