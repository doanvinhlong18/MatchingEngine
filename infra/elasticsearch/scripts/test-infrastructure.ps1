param([string]$ElasticsearchUrl = 'http://localhost:9200', [string]$KibanaUrl = 'http://localhost:5601')
$ErrorActionPreference = 'Stop'
$deadline = (Get-Date).AddMinutes(5)
do {
    try {
        $health = Invoke-RestMethod -Uri "$ElasticsearchUrl/_cluster/health?wait_for_status=yellow&timeout=5s"
        if ($health.status -in @('yellow', 'green')) { break }
    } catch {}
    Start-Sleep -Seconds 3
} while ((Get-Date) -lt $deadline)
if (-not $health -or $health.status -notin @('yellow', 'green')) { throw 'Elasticsearch did not become healthy.' }
$version = (Invoke-RestMethod -Uri $ElasticsearchUrl).version.number
if ($version -notlike '8.19.*') { throw "Expected Elasticsearch 8.19.x, got $version" }
$kibanaReady = $false
do {
    try {
        $status = Invoke-RestMethod -Uri "$KibanaUrl/api/status"
        $kibanaReady = $status.status.overall.level -in @('available', 'degraded')
    } catch { $kibanaReady = $false }
    if (-not $kibanaReady) { Start-Sleep -Seconds 3 }
} while (-not $kibanaReady -and (Get-Date) -lt $deadline)
if (-not $kibanaReady) { throw 'Kibana did not become available.' }
Write-Host "Elasticsearch $version healthy at $ElasticsearchUrl"
Write-Host "Kibana healthy at $KibanaUrl"
