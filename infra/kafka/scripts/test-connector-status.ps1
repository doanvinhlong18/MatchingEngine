[CmdletBinding()]
param(
    [string[]]$SourceId,
    [string]$ConnectUrl = 'http://localhost:8083'
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'cdc-source-common.ps1')

foreach ($source in Get-CdcSources -SourceId $SourceId) {
    $encodedName = [Uri]::EscapeDataString($source.connectorName)
    $status = Invoke-RestMethod -Method Get -Uri "$ConnectUrl/connectors/$encodedName/status"
    if ($status.connector.state -ne 'RUNNING') {
        throw "Connector $($source.connectorName) is $($status.connector.state), expected RUNNING."
    }
    $failedTasks = @($status.tasks | Where-Object { $_.state -ne 'RUNNING' })
    if (@($status.tasks).Count -eq 0 -or $failedTasks) {
        $details = @($failedTasks | ForEach-Object { "task $($_.id)=$($_.state): $($_.trace)" }) -join "`n"
        throw "Connector $($source.connectorName) has no tasks or a non-running task. $details"
    }
    Write-Host "PASS: $($source.connectorName) connector and $(@($status.tasks).Count) task(s) are RUNNING."
}
