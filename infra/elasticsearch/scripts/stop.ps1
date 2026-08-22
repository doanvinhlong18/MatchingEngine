$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$envFile = Join-Path $root '.env'
if (-not (Test-Path $envFile)) { $envFile = Join-Path $root '.env.example' }
docker compose --env-file $envFile -f (Join-Path $root 'docker-compose.yml') down
Write-Host 'Elasticsearch containers stopped; persistent volume retained.'
