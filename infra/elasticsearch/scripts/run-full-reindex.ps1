[CmdletBinding(SupportsShouldProcess)]
param(
    [string]$PhysicalIndex = 'material-goods-v1-000001',
    [string]$ModelDirectory,
    [switch]$Execute
)
$ErrorActionPreference = 'Stop'
$repositoryRoot = Resolve-Path (Join-Path $PSScriptRoot '..\..\..')
if (-not $ModelDirectory) {
    $ModelDirectory = Join-Path $repositoryRoot 'models\multilingual-e5-small\919cfbe11fbf4f1b9bb321007c46c14feaf84227'
}
$executeValue = $Execute.IsPresent.ToString().ToLowerInvariant()
$arguments = @(
    '--spring.profiles.active=dev',
    '--spring.devtools.restart.enabled=false',
    '--server.port=0',
    '--grpc.server.port=0',
    '--material-matching.search.enabled=true',
    '--material-matching.search.mode=LEGACY',
    '--material-matching.search.embedding.enabled=true',
    "--material-matching.search.embedding.model-directory=$ModelDirectory",
    '--material-matching.cdc.normalizer.enabled=false',
    "--material-matching.search.indexer.enabled=$executeValue",
    "--material-matching.search.indexer.workers-enabled=$executeValue",
    '--material-matching.search.reindex.enabled=true',
    "--material-matching.search.reindex.execute=$executeValue",
    '--material-matching.search.reindex.exit-after-run=true',
    "--material-matching.search.physical-index=$PhysicalIndex"
)
$mode = if ($Execute) { 'EXECUTE and switch read alias after L1' } else { 'DRY RUN' }
if ($PSCmdlet.ShouldProcess($PhysicalIndex, $mode)) {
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
