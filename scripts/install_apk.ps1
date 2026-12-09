# Installs an APK with adb (default: debug APK). Use -Serial when several devices are attached.
param([string]$Apk = '', [string]$Serial = '', [switch]$Launch)
. "$PSScriptRoot\common.ps1"
$sdk = Find-AndroidSdk
if (-not $sdk) { Fail 'Android SDK not found.' }
$adb = "$sdk\platform-tools\adb.exe"
if (-not (Test-Path $adb)) { Fail "adb not found at $adb" }
if (-not $Apk) { $Apk = Join-Path $Root 'app\build\outputs\apk\debug\app-debug.apk' }
if (-not (Test-Path $Apk)) { Fail "APK not found: $Apk (run scripts\build_debug_apk.ps1)" }
if ($Apk -match 'unsigned') { Fail 'Unsigned APKs cannot be installed. Configure release signing or install the debug APK.' }

$devs = & $adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\tdevice$' }
if (-not $devs) {
    & $adb devices -l
    Fail 'No authorised device. Enable USB debugging, accept the RSA prompt on the controller, or start an emulator.'
}
$sel = @()
if ($Serial) { $sel = @('-s', $Serial) } elseif (@($devs).Count -gt 1) { Fail 'Several devices attached; pass -Serial <id>.' }

Write-Sha256 $Apk
& $adb @sel install -r $Apk
if ($LASTEXITCODE -ne 0) { Fail 'adb install failed (see docs\APK_INSTALL.md troubleshooting)' $LASTEXITCODE }
if ($Launch) { & $adb @sel shell am start -n com.skywatch360.gcs/.MainActivity | Out-Null }
Write-Host 'Installed.' -ForegroundColor Green
exit 0
