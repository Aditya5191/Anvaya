param(
    [switch]$Install,
    [switch]$Forward
)

$ErrorActionPreference = "Stop"

$repoRoot = Split-Path -Parent $PSScriptRoot
$companionDir = Join-Path $repoRoot "android-companion"
$buildDir = Join-Path $repoRoot "build"
$latestApk = Join-Path $buildDir "android-mcp-companion-latest.apk"

# Resolve JAVA_HOME if not already set
if (-not $env:JAVA_HOME -or -not (Test-Path $env:JAVA_HOME)) {
    $jdkCandidates = @(
        "C:\Program Files\Java\jdk-21",
        "C:\Program Files\Eclipse Adoptium\jdk-21*"
    )
    foreach ($candidate in $jdkCandidates) {
        $resolved = Get-Item -Path $candidate -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($resolved) {
            $env:JAVA_HOME = $resolved.FullName
            break
        }
    }
}

# Resolve ANDROID_HOME if not already set
if (-not $env:ANDROID_HOME -or -not (Test-Path $env:ANDROID_HOME)) {
    $sdkCandidates = @(
        (Join-Path $env:LOCALAPPDATA "Android\Sdk"),
        "C:\android-sdk"
    )
    foreach ($candidate in $sdkCandidates) {
        if ($candidate -and (Test-Path $candidate)) {
            $env:ANDROID_HOME = $candidate
            break
        }
    }
}

# Resolve Gradle binary (PATH, wrapper, or cached Gradle distribution)
$gradleCmd = Get-Command gradle -ErrorAction SilentlyContinue
if ($gradleCmd) {
    $gradle = $gradleCmd.Source
} elseif (Test-Path (Join-Path $companionDir "gradlew.bat")) {
    $gradle = Join-Path $companionDir "gradlew.bat"
} else {
    $gradleDist = Get-ChildItem -Path (Join-Path $env:USERPROFILE ".gradle\wrapper\dists\gradle-*") -Recurse -Filter "gradle.bat" -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $gradleDist) {
        throw "Could not find Gradle on PATH or under $env:USERPROFILE\.gradle\wrapper\dists."
    }
    $gradle = $gradleDist.FullName
}

$adb = if ($env:ANDROID_HOME -and (Test-Path (Join-Path $env:ANDROID_HOME "platform-tools\adb.exe"))) {
    Join-Path $env:ANDROID_HOME "platform-tools\adb.exe"
} else {
    "adb"
}

Push-Location $companionDir
try {
    & $gradle assembleDebug
    if ($LASTEXITCODE -ne 0) {
        exit $LASTEXITCODE
    }
} finally {
    Pop-Location
}

if (Test-Path $buildDir) {
    Write-Host "`nArchived APK builds in ${buildDir}:" -ForegroundColor Cyan
    Get-ChildItem $buildDir -Filter "*.apk" | Sort-Object LastWriteTime -Descending | Select-Object Name, Length, LastWriteTime | Format-Table -AutoSize
}

if ($Install) {
    Write-Host "Installing $latestApk onto connected device..." -ForegroundColor Cyan
    & $adb install -r $latestApk
}

if ($Forward) {
    Write-Host "Forwarding tcp:8765 -> tcp:8765..." -ForegroundColor Cyan
    & $adb forward tcp:8765 tcp:8765
}
