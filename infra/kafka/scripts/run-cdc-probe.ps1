[CmdletBinding(SupportsShouldProcess)]
param(
    [string[]]$SourceId,
    [ValidateRange(0, 300)][int]$HoldSeconds = 0,
    [switch]$VerifyEvents,
    [switch]$VerifyNormalizerEvents
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'cdc-source-common.ps1')

$companyIdText = Get-RequiredEnvironmentValue 'CDC_TEST_COMPANY_ID'
$companyId = [Guid]::Empty
if (-not [Guid]::TryParse($companyIdText, [ref]$companyId) -or $companyId -eq [Guid]::Empty) {
    throw 'CDC_TEST_COMPANY_ID must be a non-empty UUID reserved for CDC tests.'
}

$probeSql = Join-Path $script:CdcInfraRoot 'sql\probe-material-goods-cdc.sql'
$cleanupSql = Join-Path $script:CdcInfraRoot 'sql\cleanup-material-goods-cdc-probe.sql'

foreach ($source in Get-CdcSources -SourceId $SourceId) {
    $variables = @{
        CdcTestCompanyId = $companyId.ToString()
        RunToken = [Guid]::NewGuid().ToString('N').Substring(0, 12)
        UnitId = [Guid]::NewGuid().ToString()
        MaterialGoodsId = [Guid]::NewGuid().ToString()
        ConvertUnitId = [Guid]::NewGuid().ToString()
        AliasId = [Guid]::NewGuid().ToString()
        HoldSeconds = $HoldSeconds
    }

    if ($PSCmdlet.ShouldProcess("$($source.sourceId)/$($source.databaseName)", "Commit CDC create/update/delete probe $($variables.RunToken)")) {
        try {
            Invoke-CdcSqlFile -Source $source -CredentialRole PROBE -SqlFile $probeSql -Variables $variables
        } catch {
            Write-Warning "Probe failed for $($source.sourceId); attempting exact-ID cleanup."
            try {
                Invoke-CdcSqlFile -Source $source -CredentialRole PROBE -SqlFile $cleanupSql -Variables @{
                    UnitId = $variables.UnitId
                    MaterialGoodsId = $variables.MaterialGoodsId
                    ConvertUnitId = $variables.ConvertUnitId
                    AliasId = $variables.AliasId
                }
            } catch {
                Write-Warning "Exact-ID cleanup also failed for $($source.sourceId): $($_.Exception.Message)"
            }
            throw
        }

        [PSCustomObject]@{
            SourceId = $source.sourceId
            DatabaseName = $source.databaseName
            RunToken = $variables.RunToken
            UnitId = $variables.UnitId
            MaterialGoodsId = $variables.MaterialGoodsId
            ConvertUnitId = $variables.ConvertUnitId
            AliasId = $variables.AliasId
            CleanupComplete = $true
        }

        if ($VerifyEvents) {
            & (Join-Path $PSScriptRoot 'verify-cdc-probe-events.ps1') `
                -SourceId $source.sourceId `
                -UnitId $variables.UnitId `
                -MaterialGoodsId $variables.MaterialGoodsId `
                -ConvertUnitId $variables.ConvertUnitId `
                -AliasId $variables.AliasId
        }
        if ($VerifyNormalizerEvents) {
            & (Join-Path $PSScriptRoot 'verify-normalizer-probe-events.ps1') `
                -SourceId $source.sourceId `
                -MaterialGoodsId $variables.MaterialGoodsId `
                -AliasId $variables.AliasId
        }
    }
}
