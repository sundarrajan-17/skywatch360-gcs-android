# Starts the Windows simulator (GUI by default). Examples:
#   scripts\run_simulator.ps1                       # GUI, FC udp/14560, camera tcp/5760, video http/8090
#   scripts\run_simulator.ps1 -Headless -Scenario link-loss -Duration 60 -Export sim.csv
#   scripts\run_simulator.ps1 -ArmedGuided -VideoFile C:\clips\sample.mp4
param(
    [switch]$Headless, [string]$Scenario = 'nominal', [double]$Duration = 0, [string]$Export = '',
    [int]$FcPort = 14560, [int]$CamPort = 5760, [int]$VideoPort = 8090, [string]$VideoFile = '',
    [string]$Bind = '0.0.0.0', [string]$GcsAddr = '', [switch]$ArmedGuided,
    [ValidateSet('skysim', 'viewpro')][string]$CamProtocol = 'skysim'
)
. "$PSScriptRoot\common.ps1"
if (-not (Get-Command python -ErrorAction SilentlyContinue)) { Fail 'python not found on PATH' }
$a = @('-m', 'skywatch_sim', '--fc-port', $FcPort, '--cam-port', $CamPort, '--video-port', $VideoPort, '--bind', $Bind, '--scenario', $Scenario, '--cam-protocol', $CamProtocol)
if ($Headless) { $a += '--headless' }
if ($Duration -gt 0) { $a += @('--duration', $Duration) }
if ($Export) { $a += @('--export', $Export) }
if ($VideoFile) { $a += @('--video-file', $VideoFile) }
if ($GcsAddr) { $a += @('--gcs-addr', $GcsAddr) }
if ($ArmedGuided) { $a += '--armed-guided' }
Write-Host 'SIMULATION ONLY - keep the controller on the SIMULATION profile.' -ForegroundColor Magenta
Push-Location (Join-Path $Root 'simulator')
try { & python @a; $rc = $LASTEXITCODE } finally { Pop-Location }
exit $rc
