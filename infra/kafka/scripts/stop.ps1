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

docker compose --env-file $EnvFile -f $ComposeFile down --remove-orphans
if ($LASTEXITCODE -ne 0) {
    throw 'Unable to stop the Kafka local stack.'
}

Write-Host 'Containers and network stopped. The kafka-data volume was preserved.'

