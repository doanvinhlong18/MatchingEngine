[CmdletBinding()]
param([string[]]$SourceId)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'cdc-source-common.ps1')

$preflightSql = Join-Path $script:CdcInfraRoot 'sql\preflight-material-goods-cdc.sql'
$verifyReaderSql = Join-Path $script:CdcInfraRoot 'sql\verify-material-goods-cdc-reader.sql'

foreach ($source in Get-CdcSources -SourceId $SourceId) {
    Invoke-CdcSqlFile -Source $source -CredentialRole DB -SqlFile $preflightSql
    Invoke-CdcSqlFile -Source $source -CredentialRole DB -SqlFile $verifyReaderSql
    Write-Host "PASS: SQL Server Agent, table CDC, primary keys and reader permissions are valid for $($source.sourceId)."
}
