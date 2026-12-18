# Starts the local Elasticsearch + Kibana stack with security on. Safe to run repeatedly; never touches the data volume.
# 1. start Elasticsearch, 2. repair the elastic password if it drifted from docker-compose.yml,
# 3. start setup (idempotent users/roles) + Kibana, 4. verify everything with real logins.
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'es-common.ps1')

$EsUrl = 'http://localhost:9200'

$securityScript = Join-Path $PSScriptRoot 'setup-security.sh'
if (-not (Test-Path -LiteralPath $securityScript -PathType Leaf)) {
    throw "Missing security bootstrap file: $securityScript. Restore it from Git before starting the stack."
}

Invoke-LocalCompose up -d elasticsearch

Write-Host 'Waiting for Elasticsearch to answer HTTP ...'
$deadline = (Get-Date).AddMinutes(5)
do {
    $code = Get-LocalEsStatusCode -Url "$EsUrl/_security/_authenticate" -Account admin
    if ($code -in 200, 401) { break }
    Start-Sleep -Seconds 3
} while ((Get-Date) -lt $deadline)
if ($code -notin 200, 401) { throw "Elasticsearch did not answer on $EsUrl (last HTTP $code). Check: docker compose logs elasticsearch" }

if ($code -eq 401) {
    # The .security index holds another elastic password (manual change, old volume, ...).
    # Reset it with the node-local tool, then set it back to the value in docker-compose.yml.
    Write-Host 'elastic password differs from docker-compose.yml: repairing ...'
    $temporary = (& docker compose -f $script:EsComposeFile exec -T elasticsearch `
        bin/elasticsearch-reset-password -u elastic -b -s --url http://localhost:9200 2>$null | Select-Object -Last 1).Trim()
    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($temporary)) { throw 'elasticsearch-reset-password failed; see SECURITY_SETUP.md (troubleshooting).' }
    $target = Get-LocalEsSetting 'ELASTIC_PASSWORD'
    $token = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes("elastic:$temporary"))
    Invoke-RestMethod -Method Post -Uri "$EsUrl/_security/user/elastic/_password" -Headers @{ Authorization = "Basic $token" } `
        -ContentType 'application/json' -Body (@{ password = $target } | ConvertTo-Json) | Out-Null
    if ((Get-LocalEsStatusCode -Url "$EsUrl/_security/_authenticate" -Account admin) -ne 200) { throw 'elastic password repair did not take effect.' }
    Write-Host 'elastic password restored to the docker-compose.yml value.'
}

# setup runs again on every up (idempotent) and Kibana waits for it.
Invoke-LocalCompose up -d
# A running Kibana can retain the security state from before Elasticsearch was recreated.
Invoke-LocalCompose restart kibana
& (Join-Path $PSScriptRoot 'test-infrastructure.ps1')
