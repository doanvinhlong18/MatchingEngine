[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$InfraRoot = Split-Path -Parent $PSScriptRoot
$ComposeFile = Join-Path $InfraRoot 'docker-compose.yml'
$EnvFile = if (Test-Path (Join-Path $InfraRoot '.env')) {
    Join-Path $InfraRoot '.env'
} else {
    Join-Path $InfraRoot '.env.example'
}

docker info --format '{{.ServerVersion}}' | Out-Null
if ($LASTEXITCODE -ne 0) {
    throw 'Docker Engine is not available. Start Docker Desktop and retry.'
}

docker compose --env-file $EnvFile -f $ComposeFile up -d --wait
if ($LASTEXITCODE -ne 0) {
    throw 'Kafka local stack did not become healthy.'
}

Write-Host 'Kafka:        localhost:9092'
Write-Host 'Kafka Connect: http://localhost:8083'
Write-Host 'Kafka UI:      http://localhost:8081'

