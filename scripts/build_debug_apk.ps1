# Builds app/build/outputs/apk/debug/app-debug.apk and writes its SHA-256.
. "$PSScriptRoot\common.ps1"
if (-not (Find-AndroidSdk)) { Fail 'Android SDK not found. Run scripts\check_environment.ps1.' }
$rc = Invoke-Gradle @(':app:assembleDebug')
if ($rc -ne 0) { Fail "Gradle assembleDebug failed (exit $rc)" $rc }
$apk = Join-Path $Root 'app\build\outputs\apk\debug\app-debug.apk'
if (-not (Test-Path $apk)) { Fail "APK not found at $apk" }
Write-Sha256 $apk
exit 0
