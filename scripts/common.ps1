# Shared helpers for XAG SKYWATCH GCS Windows scripts. Dot-source: . "$PSScriptRoot\common.ps1"
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot

function Fail([string]$msg, [int]$code = 1) {
    Write-Host "ERROR: $msg" -ForegroundColor Red
    exit $code
}

function Find-AndroidSdk {
    foreach ($p in @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, "$env:LOCALAPPDATA\Android\Sdk")) {
        if ($p -and (Test-Path "$p\platform-tools")) { return $p }
    }
    $lp = Join-Path $Root 'local.properties'
    if (Test-Path $lp) {
        $line = Get-Content $lp | Where-Object { $_ -match '^sdk\.dir=' } | Select-Object -First 1
        if ($line) { $d = ($line -replace '^sdk\.dir=', '') -replace '\\\\', '\' -replace '\\:', ':'; if (Test-Path $d) { return $d } }
    }
    return $null
}

# A PATH entry containing a double quote breaks the java.library.path Gradle passes to test
# JVMs ("Could not find or load main class Files"). Drop such entries for this process only.
function Use-CleanPath {
    $bad = ($env:Path -split ';') | Where-Object { $_ -match '"' }
    if ($bad) {
        Write-Host "Note: ignoring PATH entries containing quotes for this build: $($bad -join ' | ')" -ForegroundColor Yellow
        $env:Path = (($env:Path -split ';') | Where-Object { $_ -and $_ -notmatch '"' }) -join ';'
    }
}

function Invoke-Gradle([string[]]$GradleArgs) {
    Use-CleanPath
    $gw = Join-Path $Root 'gradlew.bat'
    if (-not (Test-Path $gw)) { Fail "gradlew.bat not found in $Root" }
    if (-not (Test-Path (Join-Path $Root 'gradle\wrapper\gradle-wrapper.jar'))) { Fail 'gradle-wrapper.jar missing. Open the project once in Android Studio or run scripts\check_environment.ps1.' }
    Push-Location $Root
    try {
        & $gw @GradleArgs --console=plain | Out-Host
        return [int]$LASTEXITCODE
    } finally {
        Pop-Location
    }
}

function Write-Sha256([string]$path) {
    $h = (Get-FileHash -Algorithm SHA256 $path).Hash.ToLower()
    "$h  $(Split-Path -Leaf $path)" | Set-Content -Encoding ascii "$path.sha256"
    Write-Host "SHA-256 $h  $path"
}
