# Runs JVM unit tests (Kotlin) and the Python simulator tests. Non-zero exit on any failure.
param([switch]$KotlinOnly, [switch]$PythonOnly)
. "$PSScriptRoot\common.ps1"
$failed = 0
if (-not $PythonOnly) {
    $rc = Invoke-Gradle @(':app:testDebugUnitTest')
    Write-Host "Kotlin unit tests: exit $rc  (report: app\build\reports\tests\testDebugUnitTest\index.html)"
    if ($rc -ne 0) { $failed++ }
}
if (-not $KotlinOnly) {
    Push-Location (Join-Path $Root 'simulator')
    try {
        & python -W ignore -m unittest discover -s tests -v
        $rc = $LASTEXITCODE
    } finally { Pop-Location }
    Write-Host "Python simulator tests: exit $rc"
    if ($rc -ne 0) { $failed++ }
}
if ($failed) { Fail "$failed test suite(s) failed" }
Write-Host 'All selected test suites passed.' -ForegroundColor Green
exit 0
