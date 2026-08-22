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
$RepositoryRoot = Resolve-Path (Join-Path $PSScriptRoot '..\..\..')
$appArgs = @(
    '--spring.profiles.active=dev',
    '--spring.devtools.restart.enabled=false',
    '--debug=false',
    '--logging.level.root=WARN',
    '--logging.level.vn.softdreams.materialmatchingservice.cdc.CdcDlqReplayRunner=INFO',
    '--server.port=0',
    '--grpc.server.port=0',
    '--material-matching.cdc.normalizer.enabled=true',
    '--material-matching.cdc.normalizer.workers-enabled=false',
    '--material-matching.cdc.normalizer.dlq-replay.enabled=true',
    "--material-matching.cdc.normalizer.dlq-replay.execute=$($Execute.IsPresent.ToString().ToLowerInvariant())",
    "--material-matching.cdc.normalizer.dlq-replay.max-messages=$MaxMessages"
)
if ($SourceId) { $appArgs += "--material-matching.cdc.normalizer.dlq-replay.source-id=$SourceId" }
if ($Topic) { $appArgs += "--material-matching.cdc.normalizer.dlq-replay.topic=$Topic" }
if ($null -ne $Partition) { $appArgs += "--material-matching.cdc.normalizer.dlq-replay.partition=$Partition" }
if ($null -ne $Offset) { $appArgs += "--material-matching.cdc.normalizer.dlq-replay.offset=$Offset" }

$mode = if ($Execute) { 'REPUBLISH to retry-1m' } else { 'DRY RUN' }
if ($PSCmdlet.ShouldProcess('material-change-normalizer-dlq-v1', "$mode, max $MaxMessages messages")) {
    Push-Location $RepositoryRoot
    try {
        & mvn -q '-Dspring-boot.run.jvmArguments=-Dspring.devtools.restart.enabled=false' `
            "-Dspring-boot.run.arguments=$($appArgs -join ' ')" spring-boot:run
        if ($LASTEXITCODE -ne 0) { throw "DLQ replay process failed with exit code $LASTEXITCODE." }
    } finally {
        Pop-Location
    }
}
