[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$SourceId,
    [Parameter(Mandatory)][Guid]$MaterialGoodsId,
    [Parameter(Mandatory)][Guid]$AliasId
)

$ErrorActionPreference = 'Stop'
$materialEvents = @(& (Join-Path $PSScriptRoot 'consume-normalizer-events.ps1') `
    -Topic material-goods-dirty-v1 -FromBeginning -TimeoutMs 15000 -MaxMessages 10000) |
    Where-Object { $_.sourceId -eq $SourceId -and $_.materialGoodsId -eq $MaterialGoodsId.ToString() }
$reasons = @($materialEvents.reason | Sort-Object -Unique)
foreach ($reason in @('MATERIAL_GOODS_CHANGED', 'CONVERT_UNIT_CHANGED', 'UNIT_CHANGED')) {
    if ($reason -notin $reasons) { throw "$SourceId/$MaterialGoodsId is missing dirty reason $reason." }
}

$aliasEvents = @(& (Join-Path $PSScriptRoot 'consume-normalizer-events.ps1') `
    -Topic material-alias-dirty-v1 -FromBeginning -TimeoutMs 15000 -MaxMessages 10000) |
    Where-Object { $_.sourceId -eq $SourceId -and $_.aliasId -eq $AliasId.ToString() }
if (-not $aliasEvents) { throw "$SourceId/$AliasId has no alias dirty event." }

$all = @($materialEvents) + @($aliasEvents)
if ($all | Where-Object {
    $_.schemaVersion -ne 1 -or [string]::IsNullOrWhiteSpace($_.eventId) -or
    [string]::IsNullOrWhiteSpace($_.sourcePosition.changeLsn) -or
    [string]::IsNullOrWhiteSpace($_.sourcePosition.commitLsn) -or
    [string]::IsNullOrWhiteSpace($_.sourcePosition.transactionId)
}) { throw 'A normalized probe event is missing schemaVersion, eventId, LSN or transaction metadata.' }

Write-Host "PASS: $SourceId normalizer emitted material/convert-unit/unit/alias dirty events with source position."
