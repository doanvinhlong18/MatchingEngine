$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$envFile = Join-Path $root '.env'
if (-not (Test-Path $envFile)) { $envFile = Join-Path $root '.env.example' }
docker compose --env-file $envFile -f (Join-Path $root 'docker-compose.yml') stop
if ($LASTEXITCODE -ne 0) { throw 'Unable to stop TEI embedding.' }
Write-Host 'TEI container stopped; model cache volume retained.'
