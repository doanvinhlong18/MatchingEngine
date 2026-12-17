[CmdletBinding(SupportsShouldProcess)]
param(
    [string]$SourceId,
    [string]$Topic,
    [Nullable[int]]$Partition,
    [Nullable[long]]$Offset,
    [ValidateRange(1, 10000)][int]$MaxMessages = 100,
    [switch]$Execute
)
$ErrorActionPreference = 'Stop'
$repositoryRoot = Resolve-Path (Join-Path $PSScriptRoot '..\..\..')
$arguments = @(
    '--spring.profiles.active=local', '--spring.devtools.restart.enabled=false', '--server.port=0', '--grpc.server.port=0',
    '--material-matching.search.enabled=true', '--material-matching.search.embedding.enabled=false',
    '--material-matching.search.indexer.enabled=true', '--material-matching.search.indexer.workers-enabled=false',
    '--material-matching.search.indexer.dlq-replay.enabled=true',
    "--material-matching.search.indexer.dlq-replay.execute=$($Execute.IsPresent.ToString().ToLowerInvariant())",
    "--material-matching.search.indexer.dlq-replay.max-messages=$MaxMessages"
)
if ($SourceId) { $arguments += "--material-matching.search.indexer.dlq-replay.source-id=$SourceId" }
if ($Topic) { $arguments += "--material-matching.search.indexer.dlq-replay.topic=$Topic" }
if ($null -ne $Partition) { $arguments += "--material-matching.search.indexer.dlq-replay.partition=$Partition" }
if ($null -ne $Offset) { $arguments += "--material-matching.search.indexer.dlq-replay.offset=$Offset" }
$mode = if ($Execute) { 'REPUBLISH to retry-1m' } else { 'DRY RUN' }
if ($PSCmdlet.ShouldProcess('material-goods-index-dlq-v1', "$mode, max $MaxMessages messages")) {
    Push-Location $repositoryRoot
    try {
        & mvn -q '-Dspring-boot.run.jvmArguments=-Dspring.devtools.restart.enabled=false' `
            "-Dspring-boot.run.arguments=$($arguments -join ' ')" spring-boot:run
        if ($LASTEXITCODE -ne 0) { throw "Index DLQ replay failed with exit code $LASTEXITCODE." }
    } finally { Pop-Location }
}
