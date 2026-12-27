<#
.SYNOPSIS
  A merchant's server for local tests. Runs until it is stopped.
.DESCRIPTION
  Listens on http://localhost:<Port>/<Name>. Answers the verification challenge, refuses the first webhook with 500, accepts all others, and
  writes each one as a line of JSON.
#>
param([Parameter(Mandatory)][int]$Port, [Parameter(Mandatory)][string]$Name, [Parameter(Mandatory)][string]$Record)

$ErrorActionPreference = 'Stop'
$listener = New-Object Net.HttpListener
$listener.Prefixes.Add("http://localhost:$Port/$Name/")
$listener.Start()
$count = 0
while ($true) {
    $context = $listener.GetContext()
    $reader = New-Object IO.StreamReader($context.Request.InputStream, [Text.Encoding]::UTF8)
    $body = $reader.ReadToEnd()
    $answer = '{}'
    if ($body -match '"type":"webhook\.verification"') {
        $answer = @{ challenge = ($body | ConvertFrom-Json).data.challenge } | ConvertTo-Json -Compress
    } else {
        $count++
        if ($count -eq 1) { $context.Response.StatusCode = 500 }
        @{
            status    = $context.Response.StatusCode
            id        = $context.Request.Headers['webhook-id']
            timestamp = $context.Request.Headers['webhook-timestamp']
            signature = $context.Request.Headers['webhook-signature']
            body      = $body
        } | ConvertTo-Json -Compress | Out-File $Record -Append -Encoding utf8
    }
    $bytes = [Text.Encoding]::UTF8.GetBytes($answer)
    $context.Response.ContentType = 'application/json'
    $context.Response.OutputStream.Write($bytes, 0, $bytes.Length)
    $context.Response.Close()
}
