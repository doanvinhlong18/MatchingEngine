[CmdletBinding(SupportsShouldProcess)]
param([string[]]$SourceId)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'cdc-source-common.ps1')

$enableSql = Join-Path $script:CdcInfraRoot 'sql\enable-material-goods-cdc.sql'
$grantSql = Join-Path $script:CdcInfraRoot 'sql\grant-material-goods-cdc-reader.sql'
$preflightSql = Join-Path $script:CdcInfraRoot 'sql\preflight-material-goods-cdc.sql'
$verifyReaderSql = Join-Path $script:CdcInfraRoot 'sql\verify-material-goods-cdc-reader.sql'

foreach ($source in Get-CdcSources -SourceId $SourceId) {
    $prefix = $source.credentialPrefix
    $cdcUserName = Get-RequiredEnvironmentValue "${prefix}_DB_USER"
    $cdcLoginName = [Environment]::GetEnvironmentVariable("${prefix}_DB_LOGIN")
    if ([string]::IsNullOrWhiteSpace($cdcLoginName)) { $cdcLoginName = $cdcUserName }

    if ($PSCmdlet.ShouldProcess("$($source.sourceId)/$($source.databaseName)", 'Enable table CDC and grant dedicated reader permissions')) {
        Invoke-CdcSqlFile -Source $source -CredentialRole ADMIN -SqlFile $enableSql
        Invoke-CdcSqlFile -Source $source -CredentialRole ADMIN -SqlFile $grantSql -Variables @{
            CdcLoginName = $cdcLoginName
            CdcUserName = $cdcUserName
        }
        Invoke-CdcSqlFile -Source $source -CredentialRole ADMIN -SqlFile $preflightSql
        Invoke-CdcSqlFile -Source $source -CredentialRole DB -SqlFile $verifyReaderSql
        Write-Host "PASS: CDC configured and verified for $($source.sourceId)/$($source.databaseName)."
    }
}
