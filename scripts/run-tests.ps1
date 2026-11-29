param(
    [ValidateSet("mock", "adb", "wifi")]
    [string]$Mode = "mock",
    [ValidateRange(0, 7)]
    [int]$SmokeSet = 0,
    [string]$PhoneHost = "",
    [int]$Port = 8765,
    [string]$Token = ""
)

$ErrorActionPreference = "Stop"

$repoRoot = Split-Path -Parent $PSScriptRoot
$hostDir = Join-Path $repoRoot "host-mcp"
$python = Join-Path $hostDir ".venv\Scripts\python.exe"
if (-not (Test-Path $python)) {
    $python = "python"
}

Push-Location $hostDir
try {
    if ($SmokeSet -eq 0) {
        & $python -m pytest -v
        exit $LASTEXITCODE
    }

    $argsList = @("scripts\manual_test.py", "--mode", $Mode, "--smoke-set$SmokeSet")
    if ($PhoneHost) { $argsList += @("--host", $PhoneHost) }
    if ($Port -ne 8765) { $argsList += @("--port", "$Port") }
    if ($Token) { $argsList += @("--token", $Token) }

    & $python @argsList
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
