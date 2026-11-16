$script:CdcInfraRoot = Split-Path -Parent $PSScriptRoot
$script:CdcSourcesPath = Join-Path $script:CdcInfraRoot 'connectors\sources.json'

function Get-RequiredEnvironmentValue {
    param([Parameter(Mandatory)][string]$Name)

    $value = [Environment]::GetEnvironmentVariable($Name)
    if ([string]::IsNullOrWhiteSpace($value)) {
        throw "Missing environment variable: $Name"
    }
    return $value
}

function Get-CdcSources {
    param([string[]]$SourceId)

    $sources = Get-Content -LiteralPath $script:CdcSourcesPath -Raw -Encoding utf8 | ConvertFrom-Json
    if (-not $SourceId) {
        return $sources
    }

    $unknownSourceIds = $SourceId | Where-Object { $_ -notin $sources.sourceId }
    if ($unknownSourceIds) {
        throw "Unknown sourceId: $($unknownSourceIds -join ', ')"
    }
    return @($sources | Where-Object { $_.sourceId -in $SourceId })
}

function Assert-SafeSqlIdentifier {
    param(
        [Parameter(Mandatory)][string]$Name,
        [Parameter(Mandatory)][string]$Value
    )

    if ($Value -notmatch '^[A-Za-z0-9_.@-]+$') {
        throw "$Name contains unsupported characters."
    }
}

function Invoke-CdcSqlFile {
    param(
        [Parameter(Mandatory)]$Source,
        [Parameter(Mandatory)][ValidateSet('ADMIN', 'DB', 'PROBE')][string]$CredentialRole,
        [Parameter(Mandatory)][string]$SqlFile,
        [hashtable]$Variables = @{}
    )

    $prefix = $Source.credentialPrefix
    $connectorHostName = [Environment]::GetEnvironmentVariable("${prefix}_DB_HOST")
    if ([string]::IsNullOrWhiteSpace($connectorHostName)) { $connectorHostName = $Source.databaseHost }
    if ([string]::IsNullOrWhiteSpace($connectorHostName)) {
        throw "Missing environment variable: ${prefix}_DB_HOST (and no databaseHost in sources.json)"
    }
    $hostName = [Environment]::GetEnvironmentVariable("${prefix}_SQLCMD_HOST")
    if ([string]::IsNullOrWhiteSpace($hostName)) { $hostName = $connectorHostName }
    $port = [Environment]::GetEnvironmentVariable("${prefix}_SQLCMD_PORT")
    if ([string]::IsNullOrWhiteSpace($port)) { $port = [Environment]::GetEnvironmentVariable("${prefix}_DB_PORT") }
    if ([string]::IsNullOrWhiteSpace($port)) { $port = '1433' }

    $userSuffix = if ($CredentialRole -eq 'DB') { 'DB_USER' } else { "${CredentialRole}_USER" }
    $passwordSuffix = if ($CredentialRole -eq 'DB') { 'DB_PASSWORD' } else { "${CredentialRole}_PASSWORD" }
    $userName = Get-RequiredEnvironmentValue "${prefix}_${userSuffix}"
    $password = Get-RequiredEnvironmentValue "${prefix}_${passwordSuffix}"

    Assert-SafeSqlIdentifier -Name 'databaseName' -Value $Source.databaseName
    Assert-SafeSqlIdentifier -Name 'database user' -Value $userName
    foreach ($entry in $Variables.GetEnumerator()) {
        Assert-SafeSqlIdentifier -Name $entry.Key -Value ([string]$entry.Value)
    }

    $sqlcmd = Get-Command sqlcmd -ErrorAction Stop
    $arguments = @(
        '-b', '-r', '1', '-C',
        '-S', "${hostName},${port}",
        '-U', $userName,
        '-d', 'master',
        '-i', $SqlFile,
        '-v', "DatabaseName=$($Source.databaseName)"
    )
    foreach ($entry in $Variables.GetEnumerator()) {
        $arguments += "$($entry.Key)=$($entry.Value)"
    }

    $previousPassword = [Environment]::GetEnvironmentVariable('SQLCMDPASSWORD')
    try {
        [Environment]::SetEnvironmentVariable('SQLCMDPASSWORD', $password)
        & $sqlcmd.Source @arguments
        if ($LASTEXITCODE -ne 0) {
            throw "sqlcmd failed for source $($Source.sourceId), file $SqlFile."
        }
    } finally {
        [Environment]::SetEnvironmentVariable('SQLCMDPASSWORD', $previousPassword)
    }
}
