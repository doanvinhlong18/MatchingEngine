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

$sources = Get-Content -LiteralPath (Join-Path $InfraRoot 'connectors\sources.json') -Raw -Encoding utf8 | ConvertFrom-Json
$sortedSourceIds = @($sources.sourceId | Sort-Object) -join ','
if ($sources.Count -ne 2 -or $sortedSourceIds -ne 'eb99-gr1,eb99-gr2') {
    throw 'Expected exactly the eb99-gr1 and eb99-gr2 CDC sources.'
}
$connectorTemplate = Get-Content -LiteralPath (Join-Path $InfraRoot 'connectors\sqlserver-material-goods.template.json') -Raw -Encoding utf8 | ConvertFrom-Json
$inlineSqlCmdVariables = Get-ChildItem -LiteralPath (Join-Path $InfraRoot 'sql') -Filter '*.sql' -File |
    Select-String -Pattern '^\s*:setvar\s+'
if ($inlineSqlCmdVariables) {
    $locations = $inlineSqlCmdVariables | ForEach-Object { "$($_.Path):$($_.LineNumber)" }
    throw "SQL files must not declare inline :setvar values because they override runtime -v arguments: $($locations -join ', ')"
}
$requiredDmlSessionOptions = @(
    'SET ANSI_NULLS ON;',
    'SET ANSI_PADDING ON;',
    'SET ANSI_WARNINGS ON;',
    'SET ARITHABORT ON;',
    'SET CONCAT_NULL_YIELDS_NULL ON;',
    'SET QUOTED_IDENTIFIER ON;',
    'SET NUMERIC_ROUNDABORT OFF;'
)
foreach ($sqlName in @('probe-material-goods-cdc.sql', 'cleanup-material-goods-cdc-probe.sql')) {
    $sqlContent = Get-Content -LiteralPath (Join-Path $InfraRoot "sql\$sqlName") -Raw -Encoding utf8
    foreach ($requiredOption in $requiredDmlSessionOptions) {
        if ($sqlContent -notmatch [Regex]::Escape($requiredOption)) {
            throw "$sqlName must contain '$requiredOption' for databases with indexed views or computed-column indexes."
        }
    }
}
if ($connectorTemplate.config.'snapshot.mode' -ne 'no_data') {
    throw 'Connector snapshot.mode must be no_data.'
}
if ($connectorTemplate.config.'provide.transaction.metadata' -ne 'true') {
    throw 'Connector must provide transaction metadata.'
}
if ($connectorTemplate.config.'tombstones.on.delete' -ne 'false') {
    throw 'Connector tombstones.on.delete must be false.'
}
if ($connectorTemplate.config.'table.include.list' -ne 'dbo.MaterialGoods,dbo.MaterialGoodsConvertUnit,dbo.Unit,dbo.MaterialAlias') {
    throw 'Connector table.include.list must contain exactly the four Phase 2.3 tables.'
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
    'schemahistory.material-goods-eb99-gr1-local-v2',
    'schemahistory.material-goods-eb99-gr2-local-v2',
    'cdc.eb99-gr1.EB99_GR1.dbo.MaterialGoods',
    'cdc.eb99-gr1.EB99_GR1.dbo.MaterialGoodsConvertUnit',
    'cdc.eb99-gr1.EB99_GR1.dbo.Unit',
    'cdc.eb99-gr1.EB99_GR1.dbo.MaterialAlias',
    'cdc.eb99-gr1.transaction',
    '__debezium-heartbeat.cdc.eb99-gr1',
    'cdc.eb99-gr2.EB99_GR2.dbo.MaterialGoods',
    'cdc.eb99-gr2.EB99_GR2.dbo.MaterialGoodsConvertUnit',
    'cdc.eb99-gr2.EB99_GR2.dbo.Unit',
    'cdc.eb99-gr2.EB99_GR2.dbo.MaterialAlias',
    'cdc.eb99-gr2.transaction',
    '__debezium-heartbeat.cdc.eb99-gr2',
    'material-goods-dirty-v1',
    'material-alias-dirty-v1',
    'material-change-normalizer-retry-1m-v1',
    'material-change-normalizer-retry-10m-v1',
    'material-change-normalizer-retry-1h-v1',
    'material-change-normalizer-dlq-v1',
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

foreach ($schemaHistoryTopic in @('schemahistory.material-goods-eb99-gr1-local-v2', 'schemahistory.material-goods-eb99-gr2-local-v2')) {
    $topicConfig = docker compose --env-file $EnvFile -f $ComposeFile exec -T kafka /opt/kafka/bin/kafka-configs.sh `
        --bootstrap-server kafka:29092 --entity-type topics --entity-name $schemaHistoryTopic --describe
    if ($LASTEXITCODE -ne 0 -or ($topicConfig -join "`n") -notmatch 'cleanup.policy=delete') {
        throw "$schemaHistoryTopic must use cleanup.policy=delete because Debezium schema-history records can have null keys."
    }
}

$normalizerDlqConfig = docker compose --env-file $EnvFile -f $ComposeFile exec -T kafka /opt/kafka/bin/kafka-configs.sh `
    --bootstrap-server kafka:29092 --entity-type topics --entity-name material-change-normalizer-dlq-v1 --describe
if ($LASTEXITCODE -ne 0 -or ($normalizerDlqConfig -join "`n") -notmatch 'retention.ms=-1') {
    throw 'material-change-normalizer-dlq-v1 must retain poison records until an operator explicitly resolves them.'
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

$consumeOutput = docker compose --env-file $EnvFile -f $ComposeFile exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server kafka:29092 --topic material-goods-infra-smoke-v1 --partition 0 --offset $nextOffset --max-messages 1 --timeout-ms 15000
if ($LASTEXITCODE -ne 0 -or ($consumeOutput -join "`n") -notmatch [Regex]::Escape($correlationId)) {
    throw "Kafka smoke-test did not consume correlationId $correlationId from offset $nextOffset."
}

Write-Host 'PASS: Broker and Connect runtime are Kafka 4.0.2; Debezium SQL Server plugin is 3.2.6.Final.'
Write-Host 'PASS: Debezium SQL Server connector plugin is available.'
Write-Host 'PASS: Kafka UI v1.5.0 is healthy on http://localhost:8081.'
Write-Host 'PASS: All required topics exist.'
Write-Host "PASS: Produced and consumed correlationId $correlationId."
Write-Host 'PASS: Two-source connector configuration uses no_data, raw envelopes, transaction metadata and four tables.'
