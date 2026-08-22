[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$SourceId,
    [Parameter(Mandatory)][ValidateSet('MaterialGoods', 'MaterialGoodsConvertUnit', 'Unit', 'MaterialAlias')][string]$Table,
    [ValidateRange(1000, 120000)][int]$TimeoutMs = 10000,
    [ValidateRange(1, 10000)][int]$MaxMessages = 100,
    [switch]$FromBeginning
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'cdc-source-common.ps1')
$source = @(Get-CdcSources -SourceId @($SourceId))[0]
$topic = "$($source.topicPrefix).$($source.databaseName).dbo.$Table"
$composeFile = Join-Path $script:CdcInfraRoot 'docker-compose.yml'
$envFile = if (Test-Path (Join-Path $script:CdcInfraRoot '.env')) {
    Join-Path $script:CdcInfraRoot '.env'
} else {
    Join-Path $script:CdcInfraRoot '.env.example'
}

$consumerArguments = @(
    'compose', '--env-file', $envFile, '-f', $composeFile,
    'exec', '-T', 'kafka',
    '/opt/kafka/bin/kafka-console-consumer.sh',
    '--bootstrap-server', 'kafka:29092',
    '--topic', $topic,
    '--timeout-ms', $TimeoutMs,
    '--max-messages', $MaxMessages
)
if ($FromBeginning) { $consumerArguments += '--from-beginning' }

$previousErrorActionPreference = $ErrorActionPreference
try {
    # kafka-console-consumer returns 1 when --timeout-ms expires, including after it
    # has emitted valid records. PowerShell otherwise promotes Docker's stderr line
    # to a terminating NativeCommandError and discards the records we need to parse.
    $ErrorActionPreference = 'Continue'
    $lines = & docker @consumerArguments 2>$null
    $consumerExitCode = $LASTEXITCODE
} finally {
    $ErrorActionPreference = $previousErrorActionPreference
}
if ($consumerExitCode -notin @(0, 1)) {
    throw "Kafka console consumer failed for $topic with exit code $consumerExitCode."
}

foreach ($line in $lines) {
    try { $event = $line | ConvertFrom-Json -ErrorAction Stop } catch { continue }
    $row = if ($null -ne $event.after) { $event.after } else { $event.before }
    [PSCustomObject]@{
        Topic = $topic
        Operation = $event.op
        PrimaryKey = if ($null -ne $row.ID) { $row.ID } else { $row.id }
        HasBefore = $null -ne $event.before
        HasAfter = $null -ne $event.after
        ChangeLsn = $event.source.change_lsn
        CommitLsn = $event.source.commit_lsn
        TransactionId = $event.transaction.id
        CommitTimestamp = $event.source.ts_ms
    }
}
