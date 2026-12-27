<#
.SYNOPSIS
  Exercises the running system through its public APIs. Start it first with start-local.ps1.
#>
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot\..\..").Path
$secrets = Get-Content (Join-Path $root '.local\secrets.json') -Raw | ConvertFrom-Json
$merchants = 'http://localhost:8081/api/v1/merchants'
$payments = 'http://localhost:8082/api/v1/payments'
$risk = 'http://localhost:8083/api/v1/risk'
$ledger = 'http://localhost:8085/api/v1/ledger'
$webhooks = 'http://localhost:8086/api/v1'
$run = [guid]::NewGuid().ToString('N').Substring(0, 8)
function New-Basic([string]$user, [string]$password) {
    $bytes = [Text.Encoding]::ASCII.GetBytes("${user}:$password")
    return @{ Authorization = "Basic $([Convert]::ToBase64String($bytes))" }
}
$admin = New-Basic 'platform-admin' $secrets.PLATFORM_ADMIN_PASSWORD
$analyst = New-Basic 'risk-analyst' $secrets.RISK_ANALYST_PASSWORD
$finance = New-Basic 'finance-analyst' $secrets.FINANCE_ANALYST_PASSWORD
$script:failures = 0

function Invoke-Api([string]$method, [string]$uri, [hashtable]$headers, $body) {
    $request = @{ Method = $method; Uri = $uri; Headers = $headers; UseBasicParsing = $true; TimeoutSec = 15 }
    if ($null -ne $body) {
        $request.Body = $body | ConvertTo-Json -Depth 5
        $request.ContentType = 'application/json'
    }
    try {
        $response = Invoke-WebRequest @request
        return @{ status = [int]$response.StatusCode; json = ($response.Content | ConvertFrom-Json) }
    } catch [Net.WebException] {
        if (-not $_.Exception.Response) { throw }
        $reader = New-Object IO.StreamReader($_.Exception.Response.GetResponseStream())
        return @{ status = [int]$_.Exception.Response.StatusCode; json = ($reader.ReadToEnd() | ConvertFrom-Json) }
    }
}

function Assert-That([string]$what, $actual, $expected) {
    if ($null -ne $actual -and $actual -eq $expected) { Write-Host "PASS  $what" }
    else { $script:failures++; Write-Host "FAIL  $what (expected '$expected', got '$actual')" }
}

function New-Merchant([string]$name) {
    $created = Invoke-Api POST $merchants $admin @{
        externalReference = "$name-$run"; legalName = "$name Ltd"; displayName = $name
        defaultCurrency = 'INR'; perTransactionLimitMinor = 1000000; dailyLimitMinor = 5000000
    }
    Assert-That "register $name" $created.status 201
    return $created.json.merchantId
}

function New-ApiKey([string]$merchantId) {
    return (Invoke-Api POST "$merchants/$merchantId/credentials" $admin).json.apiKey
}

function New-Payment([string]$apiKey, [string]$key, [long]$amount, [string]$token = 'tok_test_visa_approved') {
    return Invoke-Api POST $payments @{ Authorization = "ApiKey $apiKey"; 'Idempotency-Key' = $key } @{
        merchantReference = "$key-$run"; amount = $amount; currency = 'INR'
        paymentMethodToken = $token; captureMode = 'AUTOMATIC'
    }
}

function Get-Metric([int]$port, [string]$pattern) {
    $text = (Invoke-WebRequest "http://localhost:$port/actuator/prometheus" -UseBasicParsing).Content
    $line = $text -split "`n" | Where-Object { $_ -match "^$pattern " } | Select-Object -First 1
    if ($line) { return [double]($line -split ' ')[-1] }
    return 0
}

function Read-Payment([string]$apiKey, [string]$id) {
    return (Invoke-Api GET "$payments/$id" @{ Authorization = "ApiKey $apiKey" }).json
}

# Polls until the payment reaches the status, and returns it as it then is.
function Wait-Payment([string]$apiKey, [string]$id, [string]$status, [int]$seconds = 60) {
    $deadline = (Get-Date).AddSeconds($seconds)
    do {
        Start-Sleep -Milliseconds 250
        $payment = Read-Payment $apiKey $id
    } until ($payment.status -eq $status -or (Get-Date) -gt $deadline)
    return $payment
}

$a = New-Merchant 'merchant-a'
$keyA = New-ApiKey $a
$b = New-Merchant 'merchant-b'
$keyB = New-ApiKey $b

# --- Requests ---
$first = New-Payment $keyA 'create-1' 12550
Assert-That 'payment is accepted' $first.status 202
Assert-That 'payment awaits risk evaluation' $first.json.status 'PENDING_RISK'
$again = New-Payment $keyA 'create-1' 12550
Assert-That 'identical retry returns the same payment' $again.json.paymentId $first.json.paymentId
Assert-That 'same key with another amount conflicts' (New-Payment $keyA 'create-1' 99).json.code 'IDEMPOTENCY_KEY_REUSED'
$url = "$payments/$($first.json.paymentId)"
Assert-That 'another merchant cannot read the payment' (Invoke-Api GET $url @{ Authorization = "ApiKey $keyB" }).status 404
Assert-That 'an invalid key is refused' (Invoke-Api GET $url @{ Authorization = "ApiKey $($keyA)x" }).status 401

# --- Every outcome. All start together, because the slow ones wait for provider timeouts. ---
$outcomes = @(
    @('tok_test_visa_approved', 'CAPTURED', $null),
    @('tok_test_blocked', 'DECLINED', 'RISK_DECLINED'),
    @('tok_test_visa_declined', 'DECLINED', 'INSUFFICIENT_FUNDS'),
    @('tok_test_transient_error', 'CAPTURED', $null),
    @('tok_test_provider_unavailable', 'DECLINED', 'PROVIDER_UNAVAILABLE'),
    @('tok_test_response_lost', 'CAPTURED', $null),
    @('tok_test_request_lost', 'CAPTURED', $null),
    @('tok_test_unresolvable', 'FAILED_REQUIRES_REVIEW', $null)
)
$ids = @{}
foreach ($outcome in $outcomes) {
    $ids[$outcome[0]] = (New-Payment $keyA $outcome[0] 5000 $outcome[0]).json.paymentId
}
foreach ($outcome in $outcomes) {
    $payment = Wait-Payment $keyA $ids[$outcome[0]] $outcome[1]
    Assert-That "$($outcome[0]) ends as expected" "$($payment.status) $($payment.failureCode)".Trim() "$($outcome[1]) $($outcome[2])".Trim()
}
$history = Invoke-Api GET "$payments/$($ids['tok_test_response_lost'])/transitions" @{ Authorization = "ApiKey $keyA" }
Assert-That 'a lost answer is recorded as an unknown outcome' (($history.json | ConvertTo-Json -Depth 5) -match 'PROCESSING_UNKNOWN') $true

# --- Review ---
$level = Invoke-Api PUT "$risk/merchants/$b/level" $analyst @{ level = 'HIGH'; note = 'Smoke test' }
Assert-That 'analyst raises the merchant risk level' $level.status 204
$held = 1..3 | ForEach-Object { (New-Payment $keyB "held-$_" (100 + $_)).json.paymentId }
foreach ($id in $held) { $null = Wait-Payment $keyB $id 'PENDING_REVIEW' }
Assert-That 'payment is held for review' (Read-Payment $keyB $held[0]).status 'PENDING_REVIEW'
Assert-That 'a merchant cannot review' (Invoke-Api GET "$risk/reviews" @{ Authorization = "ApiKey $keyB" }).status 401
$queue = (Invoke-Api GET "$risk/reviews?limit=200" $analyst).json.items
Assert-That 'analyst sees the held payment and why' ($queue | Where-Object { $_.paymentId -eq $held[0] }).reasonCodes[0] 'MERCHANT_RISK_LEVEL'
$null = Invoke-Api PUT "$risk/reviews/$($held[0])" $analyst @{ decision = 'APPROVE'; note = 'Smoke test' }
$null = Invoke-Api PUT "$risk/reviews/$($held[1])" $analyst @{ decision = 'DECLINE'; note = 'Smoke test' }
Assert-That 'approved payment is captured' (Wait-Payment $keyB $held[0] 'CAPTURED').status 'CAPTURED'
Assert-That 'refused payment is declined' (Wait-Payment $keyB $held[1] 'DECLINED').status 'DECLINED'
$cancelled = Invoke-Api POST "$payments/$($held[2])/cancel" @{ Authorization = "ApiKey $keyB"; 'Idempotency-Key' = 'cancel-1' }
Assert-That 'held payment can be cancelled' $cancelled.json.status 'CANCELLED'

# --- Ledger. Merchant B has one captured payment, of 101. ---
$deadline = (Get-Date).AddSeconds(30)
do {
    Start-Sleep -Milliseconds 250
    $account = (Invoke-Api GET "$ledger/accounts?merchantId=$b" $finance).json.items | Select-Object -First 1
} until ($account -or (Get-Date) -gt $deadline)
Assert-That 'ledger owes the merchant exactly the captured payment' $account.balance 101
$journals = @((Invoke-Api GET "$ledger/journals?paymentId=$($held[0])" $finance).json.items)
Assert-That 'captured payment has one journal' $journals.Count 1
$debits = ($journals[0].lines | Measure-Object debit -Sum).Sum
Assert-That 'its debits equal its credits' $debits ($journals[0].lines | Measure-Object credit -Sum).Sum
Assert-That 'declined payment has no journal' @((Invoke-Api GET "$ledger/journals?paymentId=$($held[1])" $finance).json.items).Count 0
$unbalanced = Invoke-Api PUT "$ledger/adjustments/$([guid]::NewGuid())" $finance @{
    description = 'Smoke test'
    entries     = @(@{ account = $account.code; side = 'DEBIT'; amount = 100 },
        @{ account = 'PROCESSOR_CLEARING:INR'; side = 'CREDIT'; amount = 99 })
}
Assert-That 'unbalanced journal is refused' $unbalanced.json.code 'JOURNAL_UNBALANCED'
Assert-That 'ledger check passes' (Invoke-Api GET "$ledger/check" $finance).json.passed $true

# --- Refunds and webhooks. Merchant C's server fails on the first webhook. ---
$c = New-Merchant 'merchant-c'
$keyC = New-ApiKey $c
$asC = @{ Authorization = "ApiKey $keyC" }
$receiverPort = 18090
$record = Join-Path ([IO.Path]::GetTempPath()) "webhooks-$run.jsonl"

function New-Refund([string]$paymentId, [string]$key, [long]$amount) {
    return Invoke-Api POST "$payments/$paymentId/refunds" @{ Authorization = "ApiKey $keyC"; 'Idempotency-Key' = $key } @{
        amount = $amount; reason = 'CUSTOMER_REQUEST'
    }
}

function Wait-Refund($refund, [string]$status) {
    $deadline = (Get-Date).AddSeconds(60)
    do {
        Start-Sleep -Milliseconds 250
        $current = (Invoke-Api GET "http://localhost:8082$($refund.json.statusUrl)" $asC).json
    } until ($current.status -eq $status -or (Get-Date) -gt $deadline)
    return "$($current.status) $($current.failureCode)".Trim()
}

function Read-Webhooks {
    if (-not (Test-Path $record)) { return @() }
    return @(Get-Content $record -Encoding utf8 | ForEach-Object { $_ | ConvertFrom-Json })
}

function Wait-Webhooks([int]$count) {
    $deadline = (Get-Date).AddSeconds(30)
    while ((Read-Webhooks).Count -lt $count -and (Get-Date) -lt $deadline) { Start-Sleep -Milliseconds 250 }
    return Read-Webhooks
}

$receiver = Start-Job -FilePath (Join-Path $PSScriptRoot 'webhook-receiver.ps1') -ArgumentList $receiverPort, $record
try {
    $endpoint = (Invoke-Api POST "$webhooks/webhook-endpoints" $asC @{ url = "http://localhost:$receiverPort/hooks" }).json
    Assert-That 'new webhook endpoint waits for verification' $endpoint.status 'PENDING_VERIFICATION'
    # The job needs a moment to listen, and verifications are limited to one in 10 seconds.
    $deadline = (Get-Date).AddSeconds(30)
    while (-not (Get-NetTCPConnection -State Listen -LocalPort $receiverPort -ErrorAction SilentlyContinue) -and (Get-Date) -lt $deadline) { Start-Sleep -Milliseconds 250 }
    Assert-That 'endpoint is verified by its answer' (Invoke-Api POST "$webhooks/webhook-endpoints/$($endpoint.endpointId)/verify" $asC).json.status 'ACTIVE'

    $sale = (New-Payment $keyC 'sale' 10000).json.paymentId
    $null = Wait-Payment $keyC $sale 'CAPTURED'
    $part = New-Refund $sale 'refund-1' 2500
    Assert-That 'refund is accepted' $part.status 202
    Assert-That 'identical refund request returns the same refund' (New-Refund $sale 'refund-1' 2500).json.refundId $part.json.refundId
    Assert-That 'refunding more than is left is refused' (New-Refund $sale 'refund-2' 7501).json.code 'AMOUNT_EXCEEDS_REFUNDABLE'
    Assert-That 'partial refund succeeds' (Wait-Refund $part 'SUCCEEDED') 'SUCCEEDED'
    $refunded = Read-Payment $keyC $sale
    Assert-That 'payment stays captured and shows the refund' "$($refunded.status) $($refunded.refundedAmount)" 'CAPTURED 2500'

    $received = Wait-Webhooks 3
    Assert-That 'the refused webhook was repeated with the same ID' $received[0].id ($received | Where-Object { $_.status -eq 200 -and $_.body -match 'payment.captured' }).id
    Assert-That 'refund webhook arrived' @($received | Where-Object { $_.body -match '"refund.succeeded"' }).Count 1
    $hmac = New-Object Security.Cryptography.HMACSHA256 (, [Convert]::FromBase64String($endpoint.secret.Substring(6)))
    $genuine = @($received | Where-Object {
            $signed = [Text.Encoding]::UTF8.GetBytes("$($_.id).$($_.timestamp).$($_.body)")
            $_.signature -ceq "v1,$([Convert]::ToBase64String($hmac.ComputeHash($signed)))"
        })
    Assert-That 'every webhook is correctly signed' $genuine.Count $received.Count

    $delivery = (Invoke-Api GET "$webhooks/webhook-deliveries" $asC).json.items | Where-Object { $_.eventType -eq 'refund.succeeded' }
    $replay = "$webhooks/webhook-deliveries/$($delivery.deliveryId)/replay"
    Assert-That 'another merchant cannot replay it' (Invoke-Api POST $replay @{ Authorization = "ApiKey $keyB" }).status 404
    Assert-That 'its owner can' (Invoke-Api POST $replay $asC).status 202
    Assert-That 'replayed webhook has the same ID' (Wait-Webhooks 4)[3].id $delivery.eventId
} finally {
    Stop-Job $receiver
    Remove-Job $receiver -Force
    Remove-Item $record -ErrorAction SilentlyContinue
}

$rest = New-Refund $sale 'refund-3' 7500
$others = @{}
$refundOutcomes = @(
    @('tok_test_refund_declined', 'DECLINED REFUND_REFUSED'),
    @('tok_test_refund_transient_error', 'SUCCEEDED'),
    @('tok_test_refund_provider_unavailable', 'DECLINED PROVIDER_UNAVAILABLE'),
    @('tok_test_refund_response_lost', 'SUCCEEDED'),
    @('tok_test_refund_request_lost', 'SUCCEEDED'),
    @('tok_test_refund_unresolvable', 'FAILED_REQUIRES_REVIEW')
)
foreach ($outcome in $refundOutcomes) { $others[$outcome[0]] = (New-Payment $keyC $outcome[0] 1000 $outcome[0]).json.paymentId }
$pending = @{}
foreach ($outcome in $refundOutcomes) {
    $null = Wait-Payment $keyC $others[$outcome[0]] 'CAPTURED'
    $pending[$outcome[0]] = New-Refund $others[$outcome[0]] "refund-$($outcome[0])" 400
}
Assert-That 'the rest can be refunded too' (Wait-Refund $rest 'SUCCEEDED') 'SUCCEEDED'
foreach ($outcome in $refundOutcomes) {
    Assert-That "$($outcome[0]) ends as expected" (Wait-Refund $pending[$outcome[0]] ($outcome[1] -split ' ')[0]) $outcome[1]
}
# Seven captures, 10000 and six of 1000, minus the refunds of 2500, 7500 and three of 400.
$deadline = (Get-Date).AddSeconds(30)
do {
    Start-Sleep -Milliseconds 250
    $owed = ((Invoke-Api GET "$ledger/accounts?merchantId=$c" $finance).json.items | Select-Object -First 1).balance
} until ($owed -eq 4800 -or (Get-Date) -gt $deadline)
Assert-That 'ledger owes what was captured minus what was refunded' $owed 4800
Assert-That 'ledger check still passes' (Invoke-Api GET "$ledger/check" $finance).json.passed $true

# --- Suspension ---
$suspended = Invoke-Api PUT "$merchants/$a/status" $admin @{ status = 'SUSPENDED' }
Assert-That 'merchant is suspended' $suspended.json.status 'SUSPENDED'
# A fresh key avoids waiting out the 30-second credential cache.
Assert-That 'suspended merchant cannot create payments' (New-Payment (New-ApiKey $a) 'create-2' 1).json.code 'MERCHANT_SUSPENDED'

foreach ($port in 9082, 9083, 9084, 9085) {
    $deadline = (Get-Date).AddSeconds(10)
    while ((Get-Metric $port 'outbox_unpublished') -gt 0 -and (Get-Date) -lt $deadline) { Start-Sleep -Milliseconds 500 }
    Assert-That "no event is left in the outbox behind port $port" (Get-Metric $port 'outbox_unpublished') 0
}

if ($script:failures) { Write-Host "$($script:failures) check(s) failed"; exit 1 }
Write-Host 'All checks passed'
