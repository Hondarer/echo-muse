$ErrorActionPreference = 'Stop'

function Resolve-CaptureAdb([string]$Given = '') {
    $candidates = @()
    if ($Given) {
        if (-not (Test-Path -LiteralPath $Given -PathType Leaf)) {
            throw "ADB が見つかりません。配置先を確認してください。$Given"
        }
        return (Resolve-Path -LiteralPath $Given).ProviderPath
    }
    if ($env:ADB -and (Test-Path -LiteralPath $env:ADB -PathType Leaf)) {
        return (Resolve-Path -LiteralPath $env:ADB).ProviderPath
    }
    $found = Get-Command 'adb' -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($found) { return $found.Source }
    $candidates += 'D:\echo-unlock\platform-tools\adb.exe'
    $candidates += 'C:\echo-unlock\platform-tools\adb.exe'
    if ($env:LOCALAPPDATA) {
        $candidates += "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
    }
    $hit = $candidates | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } | Select-Object -First 1
    if ($hit) { return $hit }
    throw 'ADB が見つかりません。環境変数 ADB または -AdbPath で adb.exe の場所を指定してください。'
}

function Get-CapturePath([ValidateSet('', 'png', 'mp4')][string]$Extension = '') {
    $now = Get-Date
    $repoRoot = Split-Path -Parent $PSScriptRoot
    $root = Join-Path $repoRoot '.captures'
    $folder = Join-Path $root $now.ToString('yyyy-MM-dd')
    [void][IO.Directory]::CreateDirectory($folder)
    if (-not $Extension) { return $folder }

    $stem = 'echo-' + $now.ToString('yyyyMMdd-HHmmss-fff')
    $path = Join-Path $folder "$stem.$Extension"
    for ($i = 2; Test-Path -LiteralPath $path; $i++) {
        $path = Join-Path $folder "$stem-$i.$Extension"
    }
    return $path
}

function Write-CaptureStatus($Label, $Message, $Color = 'Cyan') {
    Write-Host "  $(Get-Date -Format HH:mm:ss)  " -ForegroundColor DarkGray -NoNewline
    Write-Host "$Label  " -ForegroundColor $Color -NoNewline
    Write-Host $Message
}

function Show-Recording($Limit) {
    Write-CaptureStatus '録画中' "[Enter] で停止　$Limit 秒後に自動停止" Yellow
}

function Show-SavedFile($Path) {
    $item = Get-Item -LiteralPath $Path -ErrorAction SilentlyContinue
    if (!$item -or !$item.Length) { throw '保存を確認できませんでした。保存先の空き容量を確認してください。' }
    $size = if ($item.Length -ge 1MB) { '{0:N1} MB' -f ($item.Length / 1MB) } else { '{0:N0} KB' -f ([Math]::Ceiling($item.Length / 1KB)) }
    Write-CaptureStatus '保存完了' "$($item.Name)  ($size)" Green
    Write-Host "            $($item.DirectoryName)" -ForegroundColor Gray
}

function Invoke-CaptureAdb {
    # Windows PowerShell では標準エラーに出る転送状況も ErrorRecord になる。
    $ErrorActionPreference = 'Continue'
    $response = & $script:adb @args 2>&1
    $script:adbExit = $LASTEXITCODE
    return ($response -join "`n").Trim()
}

function Assert-CaptureDevice([string]$AdbPath = '') {
    $script:adb = Resolve-CaptureAdb $AdbPath
    $state = Invoke-CaptureAdb get-state
    if ($script:adbExit -eq 0 -and $state -match '(?m)^device\s*$') { return }
    if ($state -match 'unauthorized') { throw 'Echo でデバッグ接続を許可してください。' }
    if ($state -match 'more than one') { throw '複数の端末が接続されています。ANDROID_SERIAL を指定するか、撮影する Echo だけを接続してください。' }
    throw 'Echo に接続できません。ADB の接続を確認して再試行してください。'
}

function Receive-CaptureFile($Remote, $Local) {
    $null = Invoke-CaptureAdb pull $Remote $Local
    if ($script:adbExit -ne 0) { throw '転送できませんでした。Echo との接続と保存先の空き容量を確認してください。' }
    Show-SavedFile $Local
}

function Remove-CaptureTemp($Remote) {
    $null = Invoke-CaptureAdb shell -n rm -f $Remote
    if ($script:adbExit -ne 0) { Write-CaptureStatus '注意' 'Echo に一時ファイルが残っている可能性があります。' Yellow }
}
