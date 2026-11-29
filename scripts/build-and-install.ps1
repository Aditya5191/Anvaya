param(
    [switch]$Install,
    [switch]$Forward
)

$ErrorActionPreference = "Stop"

$repoRoot = Split-Path -Parent $PSScriptRoot
$companionDir = Join-Path $repoRoot "android-companion"
$buildDir = Join-Path $repoRoot "build"
$latestApk = Join-Path $buildDir "android-mcp-companion-latest.apk"

$env:JAVA_HOME = "C:\Program Files\Java\jdk-21"
$env:ANDROID_HOME = "C:\android-sdk"
$gradle = "C:\Users\rushi\.gradle\wrapper\dists\gradle-9.8.1-bin\a2l6ltp3k1vth6lwipzm5p2jp\gradle-9.8.1\bin\gradle.bat"
$adb = "C:\android-sdk\platform-tools\adb.exe"

Push-Location $companionDir
try {
    & $gradle assembleDebug
    if ($LASTEXITCODE -ne 0) {
        exit $LASTEXITCODE
    }
} finally {
    Pop-Location
}

Write-Host "`nAll saved builds in ${buildDir}:" -ForegroundColor Cyan
Get-ChildItem $buildDir -Filter "*.apk" | Sort-Object LastWriteTime -Descending | Select-Object Name, Length, LastWriteTime | Format-Table -AutoSize

if ($Install) {
    Write-Host "Installing $latestApk onto connected device..." -ForegroundColor Cyan
    & $adb install -r $latestApk
}

if ($Forward) {
    Write-Host "Forwarding tcp:8765 -> tcp:8765..." -ForegroundColor Cyan
    & $adb forward tcp:8765 tcp:8765
}
