[CmdletBinding(SupportsShouldProcess)]
param(
    [string]$ConnectUrl = 'http://localhost:8083'
)

$ErrorActionPreference = 'Stop'
$requiredVariables = @(
    'MATERIAL_CDC_DB_HOST',
    'MATERIAL_CDC_DB_NAME',
    'MATERIAL_CDC_DB_USER',
    'MATERIAL_CDC_DB_PASSWORD'
)

$missingVariables = $requiredVariables | Where-Object { [string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($_)) }
if ($missingVariables) {
    throw "Missing environment variables: $($missingVariables -join ', ')"
}

$InfraRoot = Split-Path -Parent $PSScriptRoot
$TemplatePath = Join-Path $InfraRoot 'connectors\sqlserver-material-goods.template.json'
$connector = Get-Content -LiteralPath $TemplatePath -Raw -Encoding utf8 | ConvertFrom-Json

$connector.name = if ($env:MATERIAL_CDC_CONNECTOR_NAME) { $env:MATERIAL_CDC_CONNECTOR_NAME } else { 'material-goods-sqlserver-local' }
$connector.config.'database.hostname' = $env:MATERIAL_CDC_DB_HOST
$connector.config.'database.port' = if ($env:MATERIAL_CDC_DB_PORT) { $env:MATERIAL_CDC_DB_PORT } else { '1433' }
$connector.config.'database.names' = $env:MATERIAL_CDC_DB_NAME
$connector.config.'database.user' = $env:MATERIAL_CDC_DB_USER
$connector.config.'database.password' = $env:MATERIAL_CDC_DB_PASSWORD
$connector.config.'topic.prefix' = if ($env:MATERIAL_CDC_TOPIC_PREFIX) { $env:MATERIAL_CDC_TOPIC_PREFIX } else { 'cdc.local' }
$connector.config.'schema.history.internal.kafka.topic' = if ($env:MATERIAL_CDC_SCHEMA_HISTORY_TOPIC) { $env:MATERIAL_CDC_SCHEMA_HISTORY_TOPIC } else { 'schemahistory.material-goods-local' }

$plugins = Invoke-RestMethod -Method Get -Uri "$ConnectUrl/connector-plugins"
if (-not ($plugins | Where-Object { $_.class -eq $connector.config.'connector.class' })) {
    throw 'Kafka Connect is reachable, but the Debezium SQL Server connector plugin is missing.'
}

$encodedName = [Uri]::EscapeDataString($connector.name)
$body = $connector.config | ConvertTo-Json -Depth 20
if ($PSCmdlet.ShouldProcess($connector.name, 'Create or update Kafka Connect connector')) {
    $request = @{
        Method = 'Put'
        Uri = "$ConnectUrl/connectors/$encodedName/config"
        ContentType = 'application/json'
        Body = $body
    }
    Invoke-RestMethod @request | Out-Null

    $status = Invoke-RestMethod -Method Get -Uri "$ConnectUrl/connectors/$encodedName/status"
    Write-Host "Connector: $($connector.name)"
    Write-Host "State:     $($status.connector.state)"
    $status.tasks | ForEach-Object { Write-Host "Task $($_.id):   $($_.state)" }
}

