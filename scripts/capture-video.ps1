# Echo Show の画面を録画し、.captures\yyyy-MM-dd に MP4 で保存します。
# Enter で途中停止できます (最長 180 秒)。
#   powershell.exe -ExecutionPolicy Bypass -File .\scripts\capture-video.ps1                    音声なし録画
#   powershell.exe -ExecutionPolicy Bypass -File .\scripts\capture-video.ps1 -Seconds 30        30 秒上限
#   powershell.exe -ExecutionPolicy Bypass -File .\scripts\capture-video.ps1 -WithSound         音声あり録画
param(
    [ValidateRange(1, 180)][int]$Seconds = 180,
    [switch]$WithSound,
    [string]$Out = '',
    [string]$AdbPath = '',
    [string]$FfmpegPath = ''
)

. "$PSScriptRoot\capture-common.ps1"
Assert-CaptureDevice $AdbPath
$outFile = if ($Out) {
    $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Out)
} else {
    Get-CapturePath 'mp4'
}

if ($WithSound) {
    $runner = Join-Path $PSScriptRoot 'record-screen.ps1'
    if (-not (Test-Path -LiteralPath $runner -PathType Leaf)) {
        throw '音声付き録画には scripts\record-screen.ps1 が必要です。'
    }
    $params = @{
        Seconds = $Seconds
        Out     = $outFile
        AdbPath = $script:adb
    }
    if ($FfmpegPath) { $params.FfmpegPath = $FfmpegPath }
    try {
        & $runner @params *>&1 | ForEach-Object {
            if ($_ -is [Management.Automation.WarningRecord]) {
                Write-CaptureStatus '注意' 'Echo に一時音声が残っている可能性があります。' Yellow
            } else {
                switch -Regex ("$_") {
                    '^Recording for ' { Show-Recording $Seconds }
                    '^Stopping recording' { Write-CaptureStatus '停止中' '録画を終了しています…' Yellow }
                    '^Pulling video and sound' { Write-CaptureStatus '転送中' '動画と音声を取得しています…' }
                    '^The microphone was made ' { Write-CaptureStatus '保存中' '映像と音声を結合しています…' }
                }
            }
        }
    } catch {
        switch -Regex ($_.Exception.Message) {
            'ffmpeg was not found' { throw 'FFmpeg が見つかりません。インストールしてから再起動してください。' }
            'already|being recorded' { throw '別の録画または同名のファイルがあります。録画状況と保存先を確認してください。' }
            'not connected' { throw 'Echo との接続が切れました。ADB を再接続してください。' }
            'Echo Muse' { throw '音声を取得できませんでした。Echo Muse の起動状態と録音権限を確認してください。' }
            'copied' { throw '転送できませんでした。接続と保存先の空き容量を確認してください。' }
            'parts are in (.+)\.$' { throw "映像と音声を結合できませんでした。元ファイルの保存先は $($Matches[1]) です。" }
            default { throw "音声付き録画に失敗しました。詳細: $($_.Exception.Message)" }
        }
    }
    Show-SavedFile $outFile
    return
}

if (Invoke-CaptureAdb shell -n pidof screenrecord) {
    throw '別の録画が進行中です。停止してから再試行してください。'
}
$tmp = '/data/local/tmp/' + [IO.Path]::GetFileName($outFile)
$recorder = Start-Process -FilePath $script:adb -PassThru -NoNewWindow -ArgumentList "shell -n screenrecord --time-limit $Seconds $tmp"
$null = $recorder.Handle   # PowerShell 5.1 で終了コードを読むため
try {
    Show-Recording $Seconds
    $asked = $false
    while (-not $recorder.HasExited) {
        Start-Sleep -Milliseconds 100
        if (-not $asked -and -not [Console]::IsInputRedirected -and [Console]::KeyAvailable -and [Console]::ReadKey($true).Key -eq 'Enter') {
            Write-CaptureStatus '停止中' '録画を終了しています…' Yellow
            $null = Invoke-CaptureAdb shell -n pkill -INT screenrecord
            $asked = $true
        }
    }
    $recorder.WaitForExit()
    if ($recorder.ExitCode -ne 0) { throw '画面を録画できませんでした。' }

    Write-CaptureStatus '転送中' '動画を保存しています…'
    Receive-CaptureFile $tmp $outFile
} finally {
    # Ctrl+C で止めたときも、Echo に残さない。
    if (-not $recorder.HasExited) {
        $null = Invoke-CaptureAdb shell -n pkill -INT screenrecord
        $null = $recorder.WaitForExit(5000)
    }
    Remove-CaptureTemp $tmp
}
