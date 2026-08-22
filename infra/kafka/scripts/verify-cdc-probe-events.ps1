[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$SourceId,
    [Parameter(Mandatory)][Guid]$UnitId,
    [Parameter(Mandatory)][Guid]$MaterialGoodsId,
    [Parameter(Mandatory)][Guid]$ConvertUnitId,
    [Parameter(Mandatory)][Guid]$AliasId
)

$ErrorActionPreference = 'Stop'
$expected = [ordered]@{
    Unit = $UnitId.ToString()
    MaterialGoods = $MaterialGoodsId.ToString()
    MaterialGoodsConvertUnit = $ConvertUnitId.ToString()
    MaterialAlias = $AliasId.ToString()
}

foreach ($entry in $expected.GetEnumerator()) {
    $events = @(& (Join-Path $PSScriptRoot 'consume-cdc-events.ps1') `
        -SourceId $SourceId -Table $entry.Key -FromBeginning -TimeoutMs 15000 -MaxMessages 10000)
    $probeEvents = @($events | Where-Object { $_.PrimaryKey -eq $entry.Value })
    $operations = @($probeEvents.Operation | Sort-Object -Unique)
    $missingOperations = @('c', 'u', 'd') | Where-Object { $_ -notin $operations }
    if ($missingOperations) {
        throw "$SourceId/$($entry.Key) is missing probe operations: $($missingOperations -join ', ')."
    }

    $create = @($probeEvents | Where-Object Operation -eq 'c')[0]
    $update = @($probeEvents | Where-Object Operation -eq 'u')[0]
    $delete = @($probeEvents | Where-Object Operation -eq 'd')[0]
    if ($create.HasBefore -or -not $create.HasAfter) { throw "$SourceId/$($entry.Key) create envelope is invalid." }
    if (-not $update.HasBefore -or -not $update.HasAfter) { throw "$SourceId/$($entry.Key) update envelope is invalid." }
    if (-not $delete.HasBefore -or $delete.HasAfter) { throw "$SourceId/$($entry.Key) delete envelope is invalid." }
    if ($probeEvents | Where-Object { [string]::IsNullOrWhiteSpace($_.ChangeLsn) -or [string]::IsNullOrWhiteSpace($_.CommitLsn) }) {
        throw "$SourceId/$($entry.Key) has an event without change_lsn or commit_lsn."
    }
    if ($probeEvents | Where-Object { [string]::IsNullOrWhiteSpace($_.TransactionId) }) {
        throw "$SourceId/$($entry.Key) has an event without transaction metadata."
    }
    Write-Host "PASS: $SourceId/$($entry.Key) contains c/u/d, valid before/after, LSN and transaction metadata."
}
