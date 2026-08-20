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

docker compose --env-file $EnvFile -f $ComposeFile run --rm topic-init
if ($LASTEXITCODE -ne 0) {
    throw 'Topic bootstrap failed.'
}

