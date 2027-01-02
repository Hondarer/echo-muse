# Echo Show の静止画 (スクリーンショット) を .captures\yyyy-MM-dd に保存します。
#   powershell.exe -ExecutionPolicy Bypass -File .\scripts\capture-screenshot.ps1
#   powershell.exe -ExecutionPolicy Bypass -File .\scripts\capture-screenshot.ps1 -Out .\sample.png
param([string]$Out = '', [string]$AdbPath = '')

. "$PSScriptRoot\capture-common.ps1"
Assert-CaptureDevice $AdbPath
$outFile = if ($Out) {
    $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Out)
} else {
    Get-CapturePath 'png'
}
$tmp = '/data/local/tmp/' + [IO.Path]::GetFileName($outFile)
try {
    $null = Invoke-CaptureAdb shell -n screencap -p $tmp
    if ($adbExit -ne 0) { throw '画面を取得できませんでした。Echo の接続と空き容量を確認してください。' }
    Receive-CaptureFile $tmp $outFile
} finally {
    Remove-CaptureTemp $tmp
}
