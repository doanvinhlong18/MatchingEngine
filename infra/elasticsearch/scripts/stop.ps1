$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'es-common.ps1')
# `down` without -v: containers go away, the elasticsearch-data volume (indices + users/passwords) stays.
Invoke-LocalCompose down
Write-Host 'Elasticsearch containers stopped; persistent volume retained.'
