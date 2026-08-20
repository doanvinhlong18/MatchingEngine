[CmdletBinding()]
param(
    [switch]$Start
)

$ErrorActionPreference = 'Stop'
$InfraRoot = Split-Path -Parent $PSScriptRoot
$ComposeFile = Join-Path $InfraRoot 'docker-compose.yml'
$EnvFile = if (Test-Path (Join-Path $InfraRoot '.env')) {
    Join-Path $InfraRoot '.env'
} else {
    Join-Path $InfraRoot '.env.example'
}

if ($Start) {
    & (Join-Path $PSScriptRoot 'start.ps1')
}

$images = docker compose --env-file $EnvFile -f $ComposeFile config --images
if ($LASTEXITCODE -ne 0) {
    throw 'docker compose config failed.'
}
if ($images -notcontains 'apache/kafka:4.0.2') {
    throw "Expected apache/kafka:4.0.2, got: $($images -join ', ')"
}
if ($images -notcontains 'material-goods-kafka-connect:3.2.6.Final-kafka-4.0.2') {
    throw "Expected custom Kafka Connect 4.0.2 image with Debezium 3.2.6.Final, got: $($images -join ', ')"
}
if ($images -notcontains 'ghcr.io/kafbat/kafka-ui:v1.5.0') {
    throw "Expected ghcr.io/kafbat/kafka-ui:v1.5.0, got: $($images -join ', ')"
}

$uiHealth = Invoke-RestMethod -Method Get -Uri 'http://localhost:8081/actuator/health'
if ($uiHealth.status -ne 'UP') {
    throw "Kafka UI health is $($uiHealth.status), expected UP."
}

$plugins = Invoke-RestMethod -Method Get -Uri 'http://localhost:8083/connector-plugins'
$sqlServerPlugin = $plugins | Where-Object { $_.class -eq 'io.debezium.connector.sqlserver.SqlServerConnector' }
if (-not $sqlServerPlugin) {
    throw 'Debezium SQL Server connector plugin is not installed.'
}

$expectedTopics = @(
    '__material_goods_connect_configs',
    '__material_goods_connect_offsets',
    '__material_goods_connect_status',
    'schemahistory.material-goods-local',
    'cdc.local.dbo.MaterialGoods',
    'cdc.local.dbo.MaterialGoodsConvertUnit',
    'cdc.local.dbo.Unit',
    'material-goods-dirty-v1',
    'material-goods-index-retry-1m-v1',
    'material-goods-index-retry-10m-v1',
    'material-goods-index-dlq-v1',
    'material-goods-infra-smoke-v1'
)

$actualTopics = docker compose --env-file $EnvFile -f $ComposeFile exec -T kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:29092 --list
if ($LASTEXITCODE -ne 0) {
    throw 'Unable to list Kafka topics.'
}
$missingTopics = $expectedTopics | Where-Object { $_ -notin $actualTopics }
if ($missingTopics) {
    throw "Missing Kafka topics: $($missingTopics -join ', ')"
}

$offsetOutput = docker compose --env-file $EnvFile -f $ComposeFile exec -T kafka /opt/kafka/bin/kafka-get-offsets.sh --bootstrap-server kafka:29092 --topic material-goods-infra-smoke-v1 --time -1
if ($LASTEXITCODE -ne 0 -or ($offsetOutput -join "`n") -notmatch 'material-goods-infra-smoke-v1:0:(\d+)') {
    throw "Unable to determine the latest smoke topic offset: $($offsetOutput -join ', ')"
}
$nextOffset = $Matches[1]

$correlationId = [Guid]::NewGuid().ToString('N')
$payload = "{`"probe`":`"material-goods-kafka`",`"correlationId`":`"$correlationId`"}"
$payload | docker compose --env-file $EnvFile -f $ComposeFile exec -T kafka /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server kafka:29092 --topic material-goods-infra-smoke-v1
if ($LASTEXITCODE -ne 0) {
    throw 'Kafka smoke-test produce failed.'
}

$consumeOutput = docker compose --env-file $EnvFile -f $ComposeFile exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server kafka:29092 --topic material-goods-infra-smoke-v1 --partition 0 --offset $nextOffset --max-messages 1
if ($LASTEXITCODE -ne 0 -or ($consumeOutput -join "`n") -notmatch [Regex]::Escape($correlationId)) {
    throw "Kafka smoke-test did not consume correlationId $correlationId from offset $nextOffset."
}

Write-Host 'PASS: Broker and Connect runtime are Kafka 4.0.2; Debezium SQL Server plugin is 3.2.6.Final.'
Write-Host 'PASS: Debezium SQL Server connector plugin is available.'
Write-Host 'PASS: Kafka UI v1.5.0 is healthy on http://localhost:8081.'
Write-Host 'PASS: All required topics exist.'
Write-Host "PASS: Produced and consumed correlationId $correlationId."

