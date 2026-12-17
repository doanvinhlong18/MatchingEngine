param(
    [string]$ElasticsearchUrl = 'http://localhost:9200',
    [string]$IndexName = 'material-goods-v1-000001',
    [string]$WriteAlias = 'material-goods-write-v1'
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'es-common.ps1')
# Engine account (role material_matching_app: all on material-goods-*).
$auth = Get-LocalEsAuthHeader -Account app
$root = Split-Path -Parent $PSScriptRoot
$mappingPath = Join-Path $root 'index/material-goods-v1.json'
try {
    Invoke-RestMethod -Headers $auth -Method Head -Uri "$ElasticsearchUrl/$IndexName" | Out-Null
    Write-Host "Index already exists: $IndexName"
} catch {
    $mapping = Get-Content -Raw -Encoding UTF8 $mappingPath
    Invoke-RestMethod -Headers $auth -Method Put -Uri "$ElasticsearchUrl/$IndexName" -ContentType 'application/json' -Body $mapping | Out-Null
    Write-Host "Created index: $IndexName"
}
$body = @{
    actions = @(
        @{ remove = @{ index = '*'; alias = $WriteAlias; must_exist = $false } },
        @{ add = @{ index = $IndexName; alias = $WriteAlias; is_write_index = $true } }
    )
} | ConvertTo-Json -Depth 8
Invoke-RestMethod -Headers $auth -Method Post -Uri "$ElasticsearchUrl/_aliases" -ContentType 'application/json' -Body $body | Out-Null
Write-Host "Write alias ready: $WriteAlias -> $IndexName"
Write-Host 'Read alias is intentionally not created until full reindex reaches its L1 barrier.'
