<#
.SYNOPSIS
  Stops what start-local.ps1 started. Data in .local is kept.
#>
$ErrorActionPreference = 'Stop'
$local = Join-Path (Resolve-Path "$PSScriptRoot\..\..").Path '.local'
$pidFile = Join-Path $local 'processes.json'
if (-not (Test-Path $pidFile)) { Write-Host 'Nothing to stop.'; return }

$entries = @((Get-Content $pidFile -Raw | ConvertFrom-Json) | ForEach-Object { $_ })
[array]::Reverse($entries)
foreach ($entry in $entries) {
    $process = Get-Process -Id $entry.id -ErrorAction SilentlyContinue
    # A matching start time proves Windows has not reused the ID for another program.
    $expected = ([datetime]$entry.startedAt).ToUniversalTime()
    if (-not $process -or
        [math]::Abs(($process.StartTime.ToUniversalTime() - $expected).TotalSeconds) -gt 1) {
        Write-Host "$($entry.name) was not running"
        continue
    }
    if ($entry.stopFile) {
        New-Item -ItemType File -Force $entry.stopFile | Out-Null
        if (-not $process.WaitForExit(30000)) { throw "$($entry.name) did not stop within 30 seconds." }
    } else {
        # A hard stop is safe: every state change is one database transaction.
        Stop-Process -InputObject $process -Force
        $process.WaitForExit()
    }
    Write-Host "$($entry.name) stopped"
}
Remove-Item $pidFile

$busy = Get-NetTCPConnection -State Listen -ErrorAction SilentlyContinue |
    Where-Object { $_.LocalPort -in 15432, 19092, 19093, 18080, 8081, 8082, 8083, 8085, 8086, 8087, 9081, 9082, 9083, 9084, 9085, 9086, 9087 } |
    Select-Object -ExpandProperty LocalPort -Unique
if ($busy) { throw "Still listening on ports: $($busy -join ', ')" }
