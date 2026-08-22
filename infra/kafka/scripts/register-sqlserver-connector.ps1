[CmdletBinding(SupportsShouldProcess)]
param(
    [string[]]$SourceId,
    [string]$ConnectUrl = 'http://localhost:8083',
    [ValidateRange(0, 300)]
    [int]$WaitSeconds = 60
)

$ErrorActionPreference = 'Stop'
$InfraRoot = Split-Path -Parent $PSScriptRoot
$TemplatePath = Join-Path $InfraRoot 'connectors\sqlserver-material-goods.template.json'
$SourcesPath = Join-Path $InfraRoot 'connectors\sources.json'

function Get-RequiredEnvironmentValue {
    param([Parameter(Mandatory)][string]$Name)

    $value = [Environment]::GetEnvironmentVariable($Name)
    if ([string]::IsNullOrWhiteSpace($value)) {
        throw "Missing environment variable: $Name"
    }
    return $value
}

function Wait-ConnectorRunning {
    param(
        [Parameter(Mandatory)][string]$Name,
        [Parameter(Mandatory)][int]$TimeoutSeconds
    )

    $encodedName = [Uri]::EscapeDataString($Name)
    $deadline = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
    do {
        try {
            $status = Invoke-RestMethod -Method Get -Uri "$ConnectUrl/connectors/$encodedName/status"
        } catch {
            $statusCode = if ($_.Exception.Response) { [int]$_.Exception.Response.StatusCode } else { 0 }
            if ($statusCode -eq 404 -and [DateTime]::UtcNow -lt $deadline) {
                Start-Sleep -Milliseconds 500
                continue
            }
            throw
        }
        $connectorRunning = $status.connector.state -eq 'RUNNING'
        $tasksRunning = @($status.tasks).Count -gt 0 -and @($status.tasks | Where-Object { $_.state -ne 'RUNNING' }).Count -eq 0
        if ($connectorRunning -and $tasksRunning) {
            return $status
        }
        $failedTasks = @($status.tasks | Where-Object { $_.state -eq 'FAILED' })
        if ($status.connector.state -eq 'FAILED' -or $failedTasks) {
            $taskDetails = @($status.tasks | ForEach-Object { "task $($_.id)=$($_.state): $($_.trace)" }) -join "`n"
            throw "Connector $Name failed. Connector=$($status.connector.state). $taskDetails"
        }
        if ($TimeoutSeconds -eq 0 -or [DateTime]::UtcNow -ge $deadline) {
            $taskDetails = @($status.tasks | ForEach-Object { "task $($_.id)=$($_.state): $($_.trace)" }) -join "`n"
            throw "Connector $Name did not reach RUNNING. Connector=$($status.connector.state). $taskDetails"
        }
        Start-Sleep -Seconds 2
    } while ($true)
}

$sources = Get-Content -LiteralPath $SourcesPath -Raw -Encoding utf8 | ConvertFrom-Json
if ($SourceId) {
    $unknownSourceIds = $SourceId | Where-Object { $_ -notin $sources.sourceId }
    if ($unknownSourceIds) {
        throw "Unknown sourceId: $($unknownSourceIds -join ', ')"
    }
    $sources = @($sources | Where-Object { $_.sourceId -in $SourceId })
}

$plugins = Invoke-RestMethod -Method Get -Uri "$ConnectUrl/connector-plugins"
if (-not ($plugins | Where-Object { $_.class -eq 'io.debezium.connector.sqlserver.SqlServerConnector' })) {
    throw 'Kafka Connect is reachable, but the Debezium SQL Server connector plugin is missing.'
}

foreach ($source in $sources) {
    $prefix = $source.credentialPrefix
    $connector = Get-Content -LiteralPath $TemplatePath -Raw -Encoding utf8 | ConvertFrom-Json
    $connector.name = $source.connectorName
    $connector.config.'database.hostname' = Get-RequiredEnvironmentValue "${prefix}_DB_HOST"
    $connector.config.'database.port' = if ([Environment]::GetEnvironmentVariable("${prefix}_DB_PORT")) {
        [Environment]::GetEnvironmentVariable("${prefix}_DB_PORT")
    } else {
        '1433'
    }
    $connector.config.'database.names' = $source.databaseName
    $connector.config.'database.user' = Get-RequiredEnvironmentValue "${prefix}_DB_USER"
    $connector.config.'database.password' = Get-RequiredEnvironmentValue "${prefix}_DB_PASSWORD"
    $connector.config.'topic.prefix' = $source.topicPrefix
    $connector.config.'schema.history.internal.kafka.topic' = $source.schemaHistoryTopic

    $encodedName = [Uri]::EscapeDataString($connector.name)
    if ($PSCmdlet.ShouldProcess($connector.name, "Create or update connector for $($source.databaseName)")) {
        Invoke-RestMethod -Method Put `
            -Uri "$ConnectUrl/connectors/$encodedName/config" `
            -ContentType 'application/json' `
            -Body ($connector.config | ConvertTo-Json -Depth 20) | Out-Null

        $status = Wait-ConnectorRunning -Name $connector.name -TimeoutSeconds $WaitSeconds
        Write-Host "PASS: $($source.sourceId) connector=$($status.connector.state), tasks=$(@($status.tasks).state -join ',')"
    }
}
