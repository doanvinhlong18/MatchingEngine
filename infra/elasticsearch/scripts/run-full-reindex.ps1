[CmdletBinding(SupportsShouldProcess)]
param(
    [string]$PhysicalIndex = 'material-goods-v1-000001',
    # local: ES/TEI/Kafka tren localhost. dev: ES/TEI tren VM 10.100.120.67, Kafka TEST (application-dev.yml).
    # prod: theo cau hinh profile prod - chi nguoi phu trach prod chay, tren may co quyen prod.
    # Ten bien khong dung $Profile vi trung bien tu dong cua PowerShell; goi bang -Profile qua alias.
    [Alias('Profile')]
    [ValidateSet('local', 'dev', 'prod', 'do-an')]
    [string]$SpringProfile = 'local',
    [string]$ModelDirectory,
    # Application UUID, as sent in the gRPC request (SQL Server byte order is handled by Java).
    [guid]$CompanyId,
    [string]$SourceId,
    [switch]$Execute
)
$ErrorActionPreference = 'Stop'
$companyScoped = $PSBoundParameters.ContainsKey('CompanyId')
if ($companyScoped -ne (-not [string]::IsNullOrWhiteSpace($SourceId))) {
    throw 'Company snapshot requires both -CompanyId and -SourceId.'
}
if ($companyScoped -and $CompanyId -eq [guid]::Empty) { throw '-CompanyId must not be empty.' }
if ($companyScoped -and $SpringProfile -ne 'do-an') {
    throw 'Use -Profile do-an for the local company snapshot.'
}
if ($SpringProfile -eq 'prod') {
    # Prod luon reindex vao generation MOI chua phuc vu (khong de mac dinh 000001 vo tinh ghi de generation dang dung).
    if (-not $PSBoundParameters.ContainsKey('PhysicalIndex')) {
        throw 'Profile prod bat buoc truyen -PhysicalIndex (generation moi, chua phuc vu).'
    }
    if ($Execute -and -not $WhatIfPreference) {
        $typed = Read-Host "Reindex PROD vao '$PhysicalIndex' va chuyen read alias. Go lai ten index de xac nhan"
        if ($typed -ne $PhysicalIndex) { throw 'Huy: ten index xac nhan khong khop.' }
    }
}
$repositoryRoot = Resolve-Path (Join-Path $PSScriptRoot '..\..\..')
if ($companyScoped -and -not $PSBoundParameters.ContainsKey('PhysicalIndex')) {
    # Match the index the IDE uses with dev,do-an instead of restoring an obsolete generation.
    $devConfiguration = Get-Content -LiteralPath (Join-Path $repositoryRoot 'src\main\resources\config\application-dev.yml') -Raw
    $indexSetting = [regex]::Match($devConfiguration, '(?m)^    physical-index:\s*([a-z0-9_-]+)\s*$')
    $thesisConfiguration = Get-Content -LiteralPath (Join-Path $repositoryRoot 'src\main\resources\config\application-do-an.yml') -Raw
    $thesisIndexSetting = [regex]::Match($thesisConfiguration, '(?m)^    physical-index:\s*([a-z0-9_-]+)\s*$')
    if ($thesisIndexSetting.Success) { $indexSetting = $thesisIndexSetting }
    if (-not $indexSetting.Success) { throw 'Cannot resolve thesis physical index; pass -PhysicalIndex explicitly.' }
    $PhysicalIndex = $indexSetting.Groups[1].Value
}
if (-not $ModelDirectory) {
    $ModelDirectory = Join-Path $repositoryRoot 'models\multilingual-e5-small\919cfbe11fbf4f1b9bb321007c46c14feaf84227'
}
$executeValue = $Execute.IsPresent.ToString().ToLowerInvariant()
$indexerValue = ($Execute.IsPresent -and -not $companyScoped).ToString().ToLowerInvariant()
$activeProfiles = if ($SpringProfile -eq 'do-an') { 'dev,do-an' } else { $SpringProfile }
$arguments = @(
    "--spring.profiles.active=$activeProfiles",
    '--spring.devtools.restart.enabled=false',
    '--server.port=0',
    '--grpc.server.port=0',
    '--material-matching.search.enabled=true',
    '--material-matching.search.mode=LEGACY',
    '--material-matching.search.embedding.enabled=true',
    "--material-matching.search.embedding.model-directory=$ModelDirectory",
    '--material-matching.cdc.normalizer.enabled=false',
    "--material-matching.search.indexer.enabled=$indexerValue",
    "--material-matching.search.indexer.workers-enabled=$indexerValue",
    '--material-matching.search.reindex.enabled=true',
    "--material-matching.search.reindex.execute=$executeValue",
    '--material-matching.search.reindex.exit-after-run=true',
    "--material-matching.search.physical-index=$PhysicalIndex"
)
if ($companyScoped) {
    $arguments += "--material-matching.search.reindex.company-id=$($CompanyId.ToString())"
    $arguments += "--material-matching.search.reindex.source-id=$SourceId"
    Write-Host "Company snapshot only: source=$SourceId company=$CompanyId index=$PhysicalIndex (global CDC disabled)"
}
$mode = if ($Execute) { 'EXECUTE and switch read alias after L1' } else { 'DRY RUN' }
if ($Execute -and $companyScoped) { $mode = 'COMPANY SNAPSHOT and switch read alias after tenant validation' }
if ($PSCmdlet.ShouldProcess("$PhysicalIndex (profile $SpringProfile)", $mode)) {
    Push-Location $repositoryRoot
    try {
        # Compile first so protobuf-generated gRPC classes are always available after a clean build.
        # spring-boot:run keo theo test-compile; reindex khong can test nen bo qua de giam rui ro build.
        # Dung app dang chay trong IDE truoc: IDE build cung target/ song song se lam mat class (protobuf).
        & mvn -q '-Dmaven.test.skip=true' '-Dspring-boot.run.jvmArguments=-Dspring.devtools.restart.enabled=false' `
            "-Dspring-boot.run.arguments=$($arguments -join ' ')" compile spring-boot:run
        if ($LASTEXITCODE -ne 0) { throw "Full reindex failed with exit code $LASTEXITCODE." }
    } finally { Pop-Location }
}
