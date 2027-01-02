# Echo Show の静止画・録画 (音声なし / 音声あり) を対話式に操作します。
#   powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\capture.ps1
param([string]$AdbPath = '', [string]$FfmpegPath = '')

. "$PSScriptRoot\capture-common.ps1"
$seconds = 180
$menu = $true
while ($true) {
    if ($menu) {
        Write-Host "`n  Echo Show   |   画面キャプチャ" -ForegroundColor Cyan
        Write-Host '  --------------------------------------------------------'
        Write-Host '  [Space] スクリーンショット      [O] 今日の保存先を開く'
        Write-Host '  [R]     録画（音声なし）        [T] 録画時間の上限を変更'
        Write-Host '  [A]     録画（音声あり）        [Q] 終了'
        Write-Host '  --------------------------------------------------------'
        $menu = $false
    }
    Write-Host "`n  操作待ち  [Space] 撮影  [R / A] 録画（上限 $seconds 秒）  [H] 一覧  [Q] 終了" -ForegroundColor Cyan
    try {
        $key = [Console]::ReadKey($true).Key.ToString()
    } catch {
        Write-CaptureStatus 'エラー' 'キー入力を受け取れません。scripts\capture.cmd を端末で開いてください。' Red
        exit 1
    }
    try {
        switch ($key) {
            'Spacebar' {
                Write-CaptureStatus '撮影中' 'スクリーンショットを取得しています…' Yellow
                $params = @{}
                if ($AdbPath) { $params.AdbPath = $AdbPath }
                & "$PSScriptRoot\capture-screenshot.ps1" @params
            }
            'R' {
                Write-CaptureStatus '準備中' '録画（音声なし）を開始します…' Yellow
                $params = @{ Seconds = $seconds }
                if ($AdbPath) { $params.AdbPath = $AdbPath }
                & "$PSScriptRoot\capture-video.ps1" @params
            }
            'A' {
                Write-CaptureStatus '準備中' '録画（音声あり）を開始します…' Yellow
                $params = @{ Seconds = $seconds; WithSound = $true }
                if ($AdbPath) { $params.AdbPath = $AdbPath }
                if ($FfmpegPath) { $params.FfmpegPath = $FfmpegPath }
                & "$PSScriptRoot\capture-video.ps1" @params
            }
            'T' {
                $value = Read-Host '  録画上限を秒数で入力してください（1～180、空欄でキャンセル）'
                if ($value) {
                    if ($value -notmatch '^[0-9]{1,3}$' -or [int]$value -lt 1 -or [int]$value -gt 180) {
                        throw '録画上限は 1～180 の整数で指定してください。'
                    }
                    $seconds = [int]$value
                    Write-CaptureStatus '設定完了' "録画上限を $seconds 秒に変更しました。" Green
                }
            }
            'O' {
                $folder = Get-CapturePath
                Write-CaptureStatus '保存先' $folder
                Invoke-Item -LiteralPath $folder
            }
            'Q' { return }
            default { $menu = $true }
        }
    } catch {
        Write-CaptureStatus 'エラー' $_.Exception.Message Red
    }
}
