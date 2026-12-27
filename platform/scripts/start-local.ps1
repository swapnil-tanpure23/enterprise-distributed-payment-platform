<#
.SYNOPSIS
  Builds and starts PostgreSQL, Kafka and all services locally, without Docker.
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
$kafkaPort = 19092
$providerPort = 18080

if (Test-Path $pidFile) {
    throw 'Already started. Run platform\scripts\stop-local.ps1 first.'
}
$busy = Get-NetTCPConnection -State Listen -ErrorAction SilentlyContinue |
    Where-Object { $_.LocalPort -in $databasePort, $kafkaPort, ($kafkaPort + 1), $providerPort, 8081, 8082, 8083, 8085, 8086, 8087, 9081, 9082, 9083, 9084, 9085, 9086, 9087 } |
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
$secrets = New-Object psobject
if (Test-Path $secretsFile) { $secrets = Get-Content $secretsFile -Raw | ConvertFrom-Json }
$generator = [Security.Cryptography.RandomNumberGenerator]::Create()
foreach ($name in 'MERCHANT_DB_PASSWORD', 'PAYMENT_DB_PASSWORD', 'RISK_DB_PASSWORD',
    'PROCESSOR_DB_PASSWORD', 'LEDGER_DB_PASSWORD', 'PLATFORM_ADMIN_PASSWORD', 'OPS_ANALYST_PASSWORD',
    'PAYMENT_SERVICE_PASSWORD', 'RISK_ANALYST_PASSWORD', 'FINANCE_ANALYST_PASSWORD',
    'NOTIFICATION_DB_PASSWORD', 'NOTIFICATION_SERVICE_PASSWORD', 'RECONCILIATION_DB_PASSWORD') {
    if (-not $secrets.$name) {
        $bytes = New-Object byte[] 24
        $generator.GetBytes($bytes)
        $value = -join ($bytes | ForEach-Object { $_.ToString('x2') })
        $secrets | Add-Member -NotePropertyName $name -NotePropertyValue $value
    }
}
if (-not $secrets.WEBHOOK_SECRETS_KEY) {
    $bytes = New-Object byte[] 32
    $generator.GetBytes($bytes)
    $secrets | Add-Member -NotePropertyName 'WEBHOOK_SECRETS_KEY' -NotePropertyValue ([Convert]::ToBase64String($bytes))
}
$secrets | ConvertTo-Json | Out-File $secretsFile -Encoding ascii

$started = @()
function Start-Jar([string]$name, [string]$jar, [int]$heapMb, [hashtable]$settings) {
    # Each process receives only its own settings. The JVM flags save memory, not time.
    foreach ($key in $settings.Keys) { Set-Item "env:$key" $settings[$key] }
    try {
        $process = Start-Process $java -PassThru -WindowStyle Hidden `
            -ArgumentList "-Xmx${heapMb}m", '-XX:+UseSerialGC', '-XX:TieredStopAtLevel=1', '-jar', "`"$(Join-Path $root $jar)`"" `
            -RedirectStandardOutput (Join-Path $logs "$name.log") `
            -RedirectStandardError (Join-Path $logs "$name.err.log")
    } finally {
        foreach ($key in $settings.Keys) { Remove-Item "env:$key" }
    }
    $script:started += @{
        name      = $name
        id        = $process.Id
        startedAt = $process.StartTime.ToString('o')
        stopFile  = [string]($settings.Values | Where-Object { $_ -like '*\stop-*' } | Select-Object -First 1)
    }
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

function Test-Announced([string]$name) {
    $log = Get-Content (Join-Path $logs "$name.log") -Raw -ErrorAction SilentlyContinue
    return $log -match 'is ready on port'
}

$database = Start-Jar 'local-db' 'platform\local-db\target\local-db.jar' 64 @{
    LOCAL_DB_DATA_DIR          = Join-Path $local 'postgres'
    LOCAL_DB_PORT              = "$databasePort"
    LOCAL_DB_STOP_FILE         = Join-Path $local 'stop-db'
    MERCHANT_DB_PASSWORD       = $secrets.MERCHANT_DB_PASSWORD
    PAYMENT_DB_PASSWORD        = $secrets.PAYMENT_DB_PASSWORD
    RISK_DB_PASSWORD           = $secrets.RISK_DB_PASSWORD
    PROCESSOR_DB_PASSWORD      = $secrets.PROCESSOR_DB_PASSWORD
    LEDGER_DB_PASSWORD         = $secrets.LEDGER_DB_PASSWORD
    NOTIFICATION_DB_PASSWORD   = $secrets.NOTIFICATION_DB_PASSWORD
    RECONCILIATION_DB_PASSWORD = $secrets.RECONCILIATION_DB_PASSWORD
}
$kafka = Start-Jar 'local-kafka' 'platform\local-kafka\target\local-kafka.jar' 192 @{
    LOCAL_KAFKA_DATA_DIR    = Join-Path $local 'kafka'
    LOCAL_KAFKA_PORT        = "$kafkaPort"
    LOCAL_KAFKA_STOP_FILE   = Join-Path $local 'stop-kafka'
    LOCAL_KAFKA_TOPICS_FILE = Join-Path $root 'contracts\events\topics.properties'
}
$provider = Start-Jar 'provider-simulator' 'platform\provider-simulator\target\provider-simulator-exec.jar' 48 @{
    PROVIDER_SIMULATOR_PORT    = "$providerPort"
    PROVIDER_SIMULATOR_JOURNAL = Join-Path $local 'provider-charges.jsonl'
}
Wait-Until 'local-db' $database { Test-Announced 'local-db' }
Wait-Until 'local-kafka' $kafka { Test-Announced 'local-kafka' }
Wait-Until 'provider-simulator' $provider { Test-Announced 'provider-simulator' }

# stop-local.ps1 stops services hard, so the next start has to wait this long for the old ones.
$sessionTimeout = '10000'
$merchant = Start-Jar 'merchant-service' 'services\merchant-service\target\merchant-service.jar' 192 @{
    MERCHANT_DB_URL               = "jdbc:postgresql://localhost:$databasePort/merchant"
    MERCHANT_DB_USERNAME          = 'merchant'
    MERCHANT_DB_PASSWORD          = $secrets.MERCHANT_DB_PASSWORD
    PLATFORM_ADMIN_PASSWORD       = $secrets.PLATFORM_ADMIN_PASSWORD
    OPS_ANALYST_PASSWORD          = $secrets.OPS_ANALYST_PASSWORD
    PAYMENT_SERVICE_PASSWORD      = $secrets.PAYMENT_SERVICE_PASSWORD
    NOTIFICATION_SERVICE_PASSWORD = $secrets.NOTIFICATION_SERVICE_PASSWORD
}
$payment = Start-Jar 'payment-service' 'services\payment-service\target\payment-service.jar' 192 @{
    PAYMENT_DB_URL           = "jdbc:postgresql://localhost:$databasePort/payment"
    PAYMENT_DB_USERNAME      = 'payment'
    PAYMENT_DB_PASSWORD      = $secrets.PAYMENT_DB_PASSWORD
    MERCHANT_SERVICE_URL     = 'http://localhost:8081'
    PAYMENT_SERVICE_PASSWORD = $secrets.PAYMENT_SERVICE_PASSWORD
    KAFKA_BOOTSTRAP_SERVERS  = "127.0.0.1:$kafkaPort"
    KAFKA_SESSION_TIMEOUT_MS = $sessionTimeout
}
$risk = Start-Jar 'risk-service' 'services\risk-service\target\risk-service.jar' 160 @{
    RISK_DB_URL              = "jdbc:postgresql://localhost:$databasePort/risk"
    RISK_DB_USERNAME         = 'risk'
    RISK_DB_PASSWORD         = $secrets.RISK_DB_PASSWORD
    KAFKA_BOOTSTRAP_SERVERS  = "127.0.0.1:$kafkaPort"
    KAFKA_SESSION_TIMEOUT_MS = $sessionTimeout
    RISK_ANALYST_PASSWORD    = $secrets.RISK_ANALYST_PASSWORD
}
$processor = Start-Jar 'processor-adapter' 'services\processor-adapter\target\processor-adapter.jar' 160 @{
    PROCESSOR_DB_URL           = "jdbc:postgresql://localhost:$databasePort/processor"
    PROCESSOR_DB_USERNAME      = 'processor'
    PROCESSOR_DB_PASSWORD      = $secrets.PROCESSOR_DB_PASSWORD
    KAFKA_BOOTSTRAP_SERVERS    = "127.0.0.1:$kafkaPort"
    KAFKA_SESSION_TIMEOUT_MS   = $sessionTimeout
    PROVIDER_URL               = "http://localhost:$providerPort"
    # Give up within seconds instead of minutes, to make every outcome easy to watch.
    OPERATIONS_MAX_SUBMISSIONS = '4'
    OPERATIONS_MAX_LOOKUPS     = '4'
}
$ledger = Start-Jar 'ledger-service' 'services\ledger-service\target\ledger-service.jar' 160 @{
    LEDGER_DB_URL            = "jdbc:postgresql://localhost:$databasePort/ledger"
    LEDGER_DB_USERNAME       = 'ledger'
    LEDGER_DB_PASSWORD       = $secrets.LEDGER_DB_PASSWORD
    KAFKA_BOOTSTRAP_SERVERS  = "127.0.0.1:$kafkaPort"
    KAFKA_SESSION_TIMEOUT_MS = $sessionTimeout
    FINANCE_ANALYST_PASSWORD = $secrets.FINANCE_ANALYST_PASSWORD
}
$notification = Start-Jar 'notification-service' 'services\notification-service\target\notification-service.jar' 160 @{
    NOTIFICATION_DB_URL            = "jdbc:postgresql://localhost:$databasePort/notification"
    NOTIFICATION_DB_USERNAME       = 'notification'
    NOTIFICATION_DB_PASSWORD       = $secrets.NOTIFICATION_DB_PASSWORD
    MERCHANT_SERVICE_URL           = 'http://localhost:8081'
    NOTIFICATION_SERVICE_PASSWORD  = $secrets.NOTIFICATION_SERVICE_PASSWORD
    KAFKA_BOOTSTRAP_SERVERS        = "127.0.0.1:$kafkaPort"
    KAFKA_SESSION_TIMEOUT_MS       = $sessionTimeout
    WEBHOOK_SECRETS_KEY            = $secrets.WEBHOOK_SECRETS_KEY
    # Lets webhooks reach a receiver on this machine. Never do this outside local development.
    WEBHOOK_ALLOW_INSECURE_TARGETS = 'true'
    WEBHOOK_INITIAL_BACKOFF        = '1s'
}
$reconciliation = Start-Jar 'reconciliation-service' 'services\reconciliation-service\target\reconciliation-service.jar' 160 @{
    RECONCILIATION_DB_URL          = "jdbc:postgresql://localhost:$databasePort/reconciliation"
    RECONCILIATION_DB_USERNAME     = 'reconciliation'
    RECONCILIATION_DB_PASSWORD     = $secrets.RECONCILIATION_DB_PASSWORD
    KAFKA_BOOTSTRAP_SERVERS        = "127.0.0.1:$kafkaPort"
    KAFKA_SESSION_TIMEOUT_MS       = $sessionTimeout
    FINANCE_ANALYST_PASSWORD       = $secrets.FINANCE_ANALYST_PASSWORD
    RECONCILIATION_FILES_DIRECTORY = Join-Path $local 'reconciliation'
    RECONCILIATION_POLL_INTERVAL   = '1s'
    # Everything runs on one clock here, so files can be imported soon after a payment.
    RECONCILIATION_CLOCK_TOLERANCE = '1s'
}
Wait-Until 'merchant-service' $merchant { Test-Ready 9081 }
Wait-Until 'payment-service' $payment { Test-Ready 9082 }
Wait-Until 'risk-service' $risk { Test-Ready 9083 }
Wait-Until 'processor-adapter' $processor { Test-Ready 9084 }
Wait-Until 'ledger-service' $ledger { Test-Ready 9085 }
Wait-Until 'notification-service' $notification { Test-Ready 9086 }
Wait-Until 'reconciliation-service' $reconciliation { Test-Ready 9087 }
Write-Host 'Merchant API: http://localhost:8081   Payment API: http://localhost:8082   Risk API: http://localhost:8083   Ledger API: http://localhost:8085   Webhook API: http://localhost:8086   Reconciliation API: http://localhost:8087'
