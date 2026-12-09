# Runs unit tests, then builds the release APK. Signed only when a keystore is configured via
# SKYWATCH_KEYSTORE / SKYWATCH_KEYSTORE_PASSWORD / SKYWATCH_KEY_ALIAS / SKYWATCH_KEY_PASSWORD
# (or skywatch.* keys in local.properties). Otherwise produces app-release-unsigned.apk.
param([switch]$SkipTests)
. "$PSScriptRoot\common.ps1"
if (-not (Find-AndroidSdk)) { Fail 'Android SDK not found. Run scripts\check_environment.ps1.' }
if (-not $SkipTests) {
    $rc = Invoke-Gradle @(':app:testDebugUnitTest')
    if ($rc -ne 0) { Fail "Unit tests failed (exit $rc); release not built" $rc }
}
$rc = Invoke-Gradle @(':app:assembleRelease')
if ($rc -ne 0) { Fail "Gradle assembleRelease failed (exit $rc)" $rc }
$dir = Join-Path $Root 'app\build\outputs\apk\release'
$signed = Join-Path $dir 'app-release.apk'
$unsigned = Join-Path $dir 'app-release-unsigned.apk'
if (Test-Path $signed) {
    Write-Sha256 $signed
} elseif (Test-Path $unsigned) {
    Write-Host 'No signing keystore configured: built app-release-unsigned.apk (cannot be installed until signed). See docs\APK_INSTALL.md.' -ForegroundColor Yellow
    Write-Sha256 $unsigned
} else {
    Fail "No release APK found in $dir"
}
exit 0
