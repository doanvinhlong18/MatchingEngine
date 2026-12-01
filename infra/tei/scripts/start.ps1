param([switch]$EmbeddingOnly)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$envFile = Join-Path $root '.env'
if (-not (Test-Path $envFile)) { $envFile = Join-Path $root '.env.example' }
$teiServices = @('tei-embedding')
if (-not $EmbeddingOnly) { $teiServices += 'tei-reranker' }
docker compose --env-file $envFile -f (Join-Path $root 'docker-compose.yml') up -d --wait @teiServices
if ($LASTEXITCODE -ne 0) { throw 'Unable to start TEI embedding and reranker.' }
& (Join-Path $PSScriptRoot 'test-infrastructure.ps1') -EmbeddingOnly:$EmbeddingOnly
