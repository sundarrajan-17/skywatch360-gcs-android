# Integration tests:
#  1. GcsCore (Kotlin, JVM) against the Python simulator over loopback UDP/TCP (always).
#  2. Instrumented Compose UI tests on a connected device/emulator (-Device).
param([switch]$Device)
. "$PSScriptRoot\common.ps1"
$failed = 0
$rc = Invoke-Gradle @(':app:testDebugUnitTest', '-PwithSimIT', '--tests', '*SimulatorIntegrationTest*')  # includes ViewproSimulatorIntegrationTest
Write-Host "Simulator end-to-end test: exit $rc (simulator log: $env:TEMP\skywatch_sim_it.log)"
if ($rc -ne 0) { $failed++ }
if ($Device) {
    $sdk = Find-AndroidSdk
    $adb = "$sdk\platform-tools\adb.exe"
    $devs = & $adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\tdevice$' }
    if (-not $devs) { Fail 'No device/emulator in "adb devices" state. Start an emulator or connect the controller.' }
    $rc = Invoke-Gradle @(':app:connectedDebugAndroidTest')
    Write-Host "Instrumented UI tests: exit $rc (report: app\build\reports\androidTests\connected\index.html)"
    if ($rc -ne 0) { $failed++ }
}
if ($failed) { Fail "$failed integration suite(s) failed" }
Write-Host 'Integration tests passed.' -ForegroundColor Green
exit 0
