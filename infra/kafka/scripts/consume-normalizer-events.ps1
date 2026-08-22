[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidateSet('material-goods-dirty-v1', 'material-alias-dirty-v1', 'material-change-normalizer-dlq-v1')]
    [string]$Topic,
    [ValidateRange(1000, 120000)][int]$TimeoutMs = 10000,
    [ValidateRange(1, 10000)][int]$MaxMessages = 1000,
    [switch]$FromBeginning
)

$ErrorActionPreference = 'Stop'
$infraRoot = Split-Path -Parent $PSScriptRoot
$composeFile = Join-Path $infraRoot 'docker-compose.yml'
$envFile = if (Test-Path (Join-Path $infraRoot '.env')) { Join-Path $infraRoot '.env' } else { Join-Path $infraRoot '.env.example' }
$arguments = @(
    'compose', '--env-file', $envFile, '-f', $composeFile, 'exec', '-T', 'kafka',
    '/opt/kafka/bin/kafka-console-consumer.sh', '--bootstrap-server', 'kafka:29092',
    '--topic', $Topic, '--timeout-ms', $TimeoutMs, '--max-messages', $MaxMessages
)
if ($FromBeginning) { $arguments += '--from-beginning' }

$previous = $ErrorActionPreference
try {
    $ErrorActionPreference = 'Continue'
    $lines = & docker @arguments 2>$null
    $exitCode = $LASTEXITCODE
} finally {
    $ErrorActionPreference = $previous
}
if ($exitCode -notin @(0, 1)) { throw "Kafka console consumer failed for $Topic with exit code $exitCode." }
foreach ($line in $lines) {
    try { $line | ConvertFrom-Json -ErrorAction Stop } catch { continue }
}
