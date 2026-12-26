<#
.SYNOPSIS
  Builds and starts PostgreSQL, Merchant Service and Payment Service locally, without Docker.
.PARAMETER SkipBuild
  Use the jars from the previous build.
#>
[CmdletBinding()]
param([switch]$SkipBuild)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot\..\..").Path
$local = Join-Path $root '.local'
$logs = Join-Path $local 'logs'
$pidFile = Join-Path $local 'processes.json'
$databasePort = 15432

if (Test-Path $pidFile) {
    throw 'Already started. Run platform\scripts\stop-local.ps1 first.'
}
$busy = Get-NetTCPConnection -State Listen -ErrorAction SilentlyContinue |
    Where-Object { $_.LocalPort -in $databasePort, 8081, 8082, 9081, 9082 } |
    Select-Object -ExpandProperty LocalPort -Unique
if ($busy) { throw "These ports are in use: $($busy -join ', ')" }
New-Item -ItemType Directory -Force $logs | Out-Null

# "java" on the PATH can be a launcher that runs the JVM as a child process, which stop-local.ps1
# could not then stop. Use the JDK's own executable.
$settings = cmd /c 'java -XshowSettings:properties -version 2>&1'
$javaHome = ($settings | Select-String '^\s*java\.home = (.+)$').Matches[0].Groups[1].Value.Trim()
$java = Join-Path $javaHome 'bin\java.exe'
if (-not ($settings | Select-String '^\s*java\.specification\.version = 21\s*$')) {
    throw "JDK 21 is required, but the PATH provides $javaHome"
}

if (-not $SkipBuild) {
    Push-Location $root
    try {
        & .\mvnw.cmd -q -B -ntp package '-DskipTests'
        if ($LASTEXITCODE -ne 0) { throw 'The build failed.' }
    } finally { Pop-Location }
}

# Random per-machine passwords, kept out of source control.
$secretsFile = Join-Path $local 'secrets.json'
if (-not (Test-Path $secretsFile)) {
    $generator = [Security.Cryptography.RandomNumberGenerator]::Create()
    $secrets = [ordered]@{}
    foreach ($name in 'MERCHANT_DB_PASSWORD', 'PAYMENT_DB_PASSWORD', 'PLATFORM_ADMIN_PASSWORD',
        'OPS_ANALYST_PASSWORD', 'PAYMENT_SERVICE_PASSWORD') {
        $bytes = New-Object byte[] 24
        $generator.GetBytes($bytes)
        $secrets[$name] = -join ($bytes | ForEach-Object { $_.ToString('x2') })
    }
    $secrets | ConvertTo-Json | Out-File $secretsFile -Encoding ascii
}
$secrets = Get-Content $secretsFile -Raw | ConvertFrom-Json

$started = @()
function Start-Jar([string]$name, [string]$jar, [int]$heapMb, [hashtable]$settings) {
    # Each process receives only its own settings.
    foreach ($key in $settings.Keys) { Set-Item "env:$key" $settings[$key] }
    try {
        $process = Start-Process $java -PassThru -WindowStyle Hidden `
            -ArgumentList "-Xmx${heapMb}m", '-jar', "`"$(Join-Path $root $jar)`"" `
            -RedirectStandardOutput (Join-Path $logs "$name.log") `
            -RedirectStandardError (Join-Path $logs "$name.err.log")
    } finally {
        foreach ($key in $settings.Keys) { Remove-Item "env:$key" }
    }
    $script:started += @{ name = $name; id = $process.Id; startedAt = $process.StartTime.ToString('o') }
    ConvertTo-Json @($script:started) | Out-File $pidFile -Encoding ascii
    return $process
}

function Wait-Until([string]$name, $process, [scriptblock]$ready) {
    $deadline = (Get-Date).AddSeconds(120)
    while (-not (& $ready)) {
        if ($process.HasExited) { throw "$name stopped during startup. See .local\logs\$name.log" }
        if ((Get-Date) -gt $deadline) { throw "$name was not ready in time. See .local\logs\$name.log" }
        Start-Sleep -Milliseconds 500
    }
    Write-Host "$name is ready"
}

function Test-Ready([int]$port) {
    try {
        $uri = "http://localhost:$port/actuator/health/readiness"
        return (Invoke-WebRequest $uri -UseBasicParsing -TimeoutSec 2).StatusCode -eq 200
    } catch { return $false }
}

$database = Start-Jar 'local-db' 'platform\local-db\target\local-db.jar' 64 @{
    LOCAL_DB_DATA_DIR    = Join-Path $local 'postgres'
    LOCAL_DB_PORT        = "$databasePort"
    LOCAL_DB_STOP_FILE   = Join-Path $local 'stop-db'
    MERCHANT_DB_PASSWORD = $secrets.MERCHANT_DB_PASSWORD
    PAYMENT_DB_PASSWORD  = $secrets.PAYMENT_DB_PASSWORD
}
Wait-Until 'local-db' $database {
    (Get-Content (Join-Path $logs 'local-db.log') -Raw -ErrorAction SilentlyContinue) -match 'is ready'
}

$merchant = Start-Jar 'merchant-service' 'services\merchant-service\target\merchant-service.jar' 192 @{
    MERCHANT_DB_URL          = "jdbc:postgresql://localhost:$databasePort/merchant"
    MERCHANT_DB_USERNAME     = 'merchant'
    MERCHANT_DB_PASSWORD     = $secrets.MERCHANT_DB_PASSWORD
    PLATFORM_ADMIN_PASSWORD  = $secrets.PLATFORM_ADMIN_PASSWORD
    OPS_ANALYST_PASSWORD     = $secrets.OPS_ANALYST_PASSWORD
    PAYMENT_SERVICE_PASSWORD = $secrets.PAYMENT_SERVICE_PASSWORD
}
$payment = Start-Jar 'payment-service' 'services\payment-service\target\payment-service.jar' 192 @{
    PAYMENT_DB_URL           = "jdbc:postgresql://localhost:$databasePort/payment"
    PAYMENT_DB_USERNAME      = 'payment'
    PAYMENT_DB_PASSWORD      = $secrets.PAYMENT_DB_PASSWORD
    MERCHANT_SERVICE_URL     = 'http://localhost:8081'
    PAYMENT_SERVICE_PASSWORD = $secrets.PAYMENT_SERVICE_PASSWORD
}
Wait-Until 'merchant-service' $merchant { Test-Ready 9081 }
Wait-Until 'payment-service' $payment { Test-Ready 9082 }
Write-Host 'Merchant API: http://localhost:8081   Payment API: http://localhost:8082'
