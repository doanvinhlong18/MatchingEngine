# Verifies the local stack with real logins: elastic (admin), material_matching_app (Engine), kibana_system, Kibana.
param([string]$ElasticsearchUrl = 'http://localhost:9200', [string]$KibanaUrl = 'http://localhost:5601')
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'es-common.ps1')

$admin = Get-LocalEsAuthHeader -Account admin
$deadline = (Get-Date).AddMinutes(5)
do {
    try {
        $health = Invoke-RestMethod -Uri "$ElasticsearchUrl/_cluster/health?wait_for_status=yellow&timeout=5s" -Headers $admin
        if ($health.status -in @('yellow', 'green')) { break }
    } catch {}
    Start-Sleep -Seconds 3
} while ((Get-Date) -lt $deadline)
if (-not $health -or $health.status -notin @('yellow', 'green')) { throw 'Elasticsearch did not become healthy (or elastic login fails).' }
$version = (Invoke-RestMethod -Uri $ElasticsearchUrl -Headers $admin).version.number
if ($version -notlike '8.19.*') { throw "Expected Elasticsearch 8.19.x, got $version" }

$anonymous = 0
try { Invoke-WebRequest -Uri $ElasticsearchUrl -UseBasicParsing -TimeoutSec 10 | Out-Null; $anonymous = 200 }
catch { if ($_.Exception.Response) { $anonymous = [int]$_.Exception.Response.StatusCode } }
if ($anonymous -ne 401) { throw "Anonymous request should be rejected with 401, got $anonymous (is security on?)" }

foreach ($account in 'app', 'kibana') {
    $code = Get-LocalEsStatusCode -Url "$ElasticsearchUrl/_security/_authenticate" -Account $account
    if ($code -ne 200) { throw "Login as $((Get-LocalEsCredential -Account $account).User) failed (HTTP $code). Run start.ps1 to re-run setup." }
}
# The Engine account must reach its indices but nothing else.
if ((Get-LocalEsStatusCode -Url "$ElasticsearchUrl/_cluster/health" -Account app) -ne 200) { throw 'material_matching_app cannot read cluster health (monitor).' }
if ((Get-LocalEsStatusCode -Url "$ElasticsearchUrl/_security/user" -Account app) -ne 403) { throw 'material_matching_app must NOT manage security (expected 403).' }

$kibanaReady = $false
do {
    try {
        $status = Invoke-RestMethod -Uri "$KibanaUrl/api/status" -Headers $admin
        $kibanaReady = $status.status.overall.level -in @('available', 'degraded')
    } catch { $kibanaReady = $false }
    if (-not $kibanaReady) { Start-Sleep -Seconds 3 }
} while (-not $kibanaReady -and (Get-Date) -lt $deadline)
if (-not $kibanaReady) { throw 'Kibana did not become available (check: docker compose logs kibana).' }

Write-Host "Elasticsearch $version healthy at $ElasticsearchUrl (security on, anonymous -> 401)"
Write-Host 'Logins OK: elastic, material_matching_app (monitor + material-goods-*), kibana_system'
Write-Host "Kibana $($status.status.overall.level) at $KibanaUrl (login: elastic)"
