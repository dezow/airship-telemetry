param(
    [Parameter(Mandatory = $true)]
    [string]$Source,

    [Parameter(Mandatory = $true)]
    [uri]$Endpoint,

    [string]$Token = $env:TELEMETRY_INGEST_TOKEN,

    [ValidateRange(100, 60000)]
    [int]$MinimumIntervalMs = 250
)

$ErrorActionPreference = 'Stop'
$lastWriteTicks = 0L
$lastSentAt = [DateTime]::MinValue

if (-not $Endpoint.Scheme.Equals('https', [StringComparison]::OrdinalIgnoreCase) -and
    -not $Endpoint.IsLoopback) {
    throw 'Le relais refuse d’envoyer un jeton sur une connexion non HTTPS distante.'
}

if (-not $Endpoint.IsLoopback -and [string]::IsNullOrWhiteSpace($Token)) {
    throw 'TELEMETRY_INGEST_TOKEN est obligatoire pour un endpoint distant.'
}

$headers = @{}
if (-not [string]::IsNullOrWhiteSpace($Token)) {
    $headers['X-Telemetry-Token'] = $Token
}

Write-Host "Source   : $Source"
Write-Host "Endpoint : $Endpoint"
Write-Host "Fréquence maximale : $([Math]::Round(1000 / $MinimumIntervalMs, 1)) Hz"

while ($true) {
    if (Test-Path -LiteralPath $Source -PathType Leaf) {
        $item = Get-Item -LiteralPath $Source
        $elapsedMs = ([DateTime]::UtcNow - $lastSentAt).TotalMilliseconds
        if ($item.LastWriteTimeUtc.Ticks -ne $lastWriteTicks -and $elapsedMs -ge $MinimumIntervalMs) {
            $json = Get-Content -LiteralPath $Source -Raw -Encoding UTF8
            if ($json.TrimStart().StartsWith('{') -and $json.TrimEnd().EndsWith('}')) {
                Invoke-RestMethod -Method Post -Uri $Endpoint -Headers $headers -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($json)) | Out-Null
                $lastWriteTicks = $item.LastWriteTimeUtc.Ticks
                $lastSentAt = [DateTime]::UtcNow
            }
        }
    }
    Start-Sleep -Milliseconds 50
}
