# Checks the Windows build/test prerequisites. Exit code = number of missing required items.
. "$PSScriptRoot\common.ps1"
$ErrorActionPreference = 'Continue'
$missing = 0

function Check([string]$name, [bool]$ok, [string]$detail, [bool]$required = $true) {
    $tag = if ($ok) { 'OK  ' } elseif ($required) { 'MISS' } else { 'opt ' }
    $color = if ($ok) { 'Green' } elseif ($required) { 'Red' } else { 'Yellow' }
    Write-Host ("[{0}] {1,-28} {2}" -f $tag, $name, $detail) -ForegroundColor $color
    if (-not $ok -and $required) { $script:missing++ }
}

$os = [Environment]::OSVersion.Version
Check 'Windows 10/11' ($os.Major -ge 10) "$([Environment]::OSVersion.VersionString)"

$java = Get-Command java -ErrorAction SilentlyContinue
$jv = if ($java) { (& java -version 2>&1 | Select-Object -First 1) -join '' } else { '' }
$jmaj = if ($jv -match '"(\d+)') { [int]$Matches[1] } else { 0 }
Check 'JDK 17-21' ($jmaj -ge 17 -and $jmaj -le 21) ($(if ($jv) { $jv } else { 'java not on PATH (Android Studio bundles one: set JAVA_HOME to <Studio>\jbr)' }))

$sdk = Find-AndroidSdk
Check 'Android SDK' ($null -ne $sdk) ($(if ($sdk) { $sdk } else { 'install via Android Studio SDK Manager' }))
if ($sdk) {
    Check 'platform android-35' (Test-Path "$sdk\platforms\android-35") 'sdkmanager "platforms;android-35"'
    Check 'build-tools' ((Get-ChildItem "$sdk\build-tools" -ErrorAction SilentlyContinue | Measure-Object).Count -gt 0) 'sdkmanager "build-tools;35.0.0"'
    Check 'platform-tools (adb)' (Test-Path "$sdk\platform-tools\adb.exe") 'sdkmanager "platform-tools"'
    Check 'emulator' (Test-Path "$sdk\emulator\emulator.exe") 'needed only for emulator tests' $false
}
Check 'local.properties' (Test-Path (Join-Path $Root 'local.properties')) 'sdk.dir=... (Android Studio writes it)'
Check 'Gradle wrapper jar' (Test-Path (Join-Path $Root 'gradle\wrapper\gradle-wrapper.jar')) 'gradle\wrapper\gradle-wrapper.jar'

$py = Get-Command python -ErrorAction SilentlyContinue
$pv = if ($py) { (& python --version 2>&1) -join '' } else { '' }
Check 'Python 3.9+ (simulator)' ($pv -match 'Python 3\.(9|1\d)') ($(if ($pv) { $pv } else { 'install from python.org' }))
if ($py) {
    & python -c "import tkinter" 2>$null
    Check 'tkinter (simulator GUI)' ($LASTEXITCODE -eq 0) 'headless mode works without it' $false
}
Check 'Git' ($null -ne (Get-Command git -ErrorAction SilentlyContinue)) 'optional' $false
Check 'Android Studio' ((Test-Path "${env:ProgramFiles}\Android\Android Studio\bin\studio64.exe") -or (Test-Path "$env:LOCALAPPDATA\Programs\Android Studio\bin\studio64.exe")) 'optional for CLI builds' $false
$quoted = ($env:Path -split ';') | Where-Object { $_ -match '"' }
Check 'PATH has no quoted entries' (-not $quoted) ($(if ($quoted) { "scripts work around it; fix: $($quoted -join ' | ')" } else { 'ok' })) $false

if ($missing -gt 0) { Write-Host "$missing required item(s) missing." -ForegroundColor Red } else { Write-Host 'Environment OK.' -ForegroundColor Green }
exit $missing
