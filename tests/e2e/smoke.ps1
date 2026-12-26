<#
.SYNOPSIS
  Exercises the running system through its public APIs. Start it first with start-local.ps1.
#>
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot\..\..").Path
$secrets = Get-Content (Join-Path $root '.local\secrets.json') -Raw | ConvertFrom-Json
$merchants = 'http://localhost:8081/api/v1/merchants'
$payments = 'http://localhost:8082/api/v1/payments'
$run = [guid]::NewGuid().ToString('N').Substring(0, 8)
$basic = [Convert]::ToBase64String(
    [Text.Encoding]::ASCII.GetBytes("platform-admin:$($secrets.PLATFORM_ADMIN_PASSWORD)"))
$admin = @{ Authorization = "Basic $basic" }
$script:failures = 0

function Invoke-Api([string]$method, [string]$uri, [hashtable]$headers, $body) {
    $request = @{ Method = $method; Uri = $uri; Headers = $headers; UseBasicParsing = $true; TimeoutSec = 15 }
    if ($null -ne $body) {
        $request.Body = $body | ConvertTo-Json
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

function New-Payment([string]$apiKey, [string]$key, [long]$amount) {
    return Invoke-Api POST $payments @{ Authorization = "ApiKey $apiKey"; 'Idempotency-Key' = $key } @{
        merchantReference = "ORDER-$run"; amount = $amount; currency = 'INR'
        paymentMethodToken = 'tok_test_visa_approved'; captureMode = 'AUTOMATIC'
    }
}

$a = New-Merchant 'merchant-a'
$keyA = New-ApiKey $a
$keyB = New-ApiKey (New-Merchant 'merchant-b')

$first = New-Payment $keyA 'create-1' 12550
Assert-That 'payment is accepted' $first.status 202
Assert-That 'payment awaits risk evaluation' $first.json.status 'PENDING_RISK'
$again = New-Payment $keyA 'create-1' 12550
Assert-That 'identical retry returns the same payment' $again.json.paymentId $first.json.paymentId
Assert-That 'same key with another amount conflicts' (New-Payment $keyA 'create-1' 99).json.code 'IDEMPOTENCY_KEY_REUSED'

$url = "$payments/$($first.json.paymentId)"
Assert-That 'owner can read the payment' (Invoke-Api GET $url @{ Authorization = "ApiKey $keyA" }).status 200
Assert-That 'another merchant cannot' (Invoke-Api GET $url @{ Authorization = "ApiKey $keyB" }).status 404
Assert-That 'an invalid key is refused' (Invoke-Api GET $url @{ Authorization = "ApiKey $($keyA)x" }).status 401

$cancelled = Invoke-Api POST "$url/cancel" @{ Authorization = "ApiKey $keyA"; 'Idempotency-Key' = 'cancel-1' }
Assert-That 'payment can be cancelled' $cancelled.json.status 'CANCELLED'

$suspended = Invoke-Api PUT "$merchants/$a/status" $admin @{ status = 'SUSPENDED' }
Assert-That 'merchant is suspended' $suspended.json.status 'SUSPENDED'
# A fresh key avoids waiting out the 30-second credential cache.
Assert-That 'suspended merchant cannot create payments' (New-Payment (New-ApiKey $a) 'create-2' 1).json.code 'MERCHANT_SUSPENDED'

if ($script:failures) { Write-Host "$($script:failures) check(s) failed"; exit 1 }
Write-Host 'All checks passed'
