# Shared helpers for the local Elasticsearch scripts. Credentials have ONE source of truth:
# the x-local-credentials block of infra/elasticsearch/docker-compose.yml.

$script:EsRoot = Split-Path -Parent $PSScriptRoot
$script:EsComposeFile = Join-Path $script:EsRoot 'docker-compose.yml'

function Get-LocalEsSetting {
    param([Parameter(Mandatory)][string]$Name)
    $compose = Get-Content -LiteralPath $script:EsComposeFile -Raw -Encoding utf8
    $match = [regex]::Match($compose, "(?m)^\s+$([regex]::Escape($Name)):\s*`"([^`"]+)`"")
    if (-not $match.Success) { throw "$Name not found in $script:EsComposeFile" }
    return $match.Groups[1].Value
}

# -Account admin -> elastic superuser; app -> material_matching_app (Engine); kibana -> kibana_system.
function Get-LocalEsCredential {
    param([ValidateSet('admin', 'app', 'kibana')][string]$Account = 'admin')
    switch ($Account) {
        'admin'  { return @{ User = 'elastic'; Password = Get-LocalEsSetting 'ELASTIC_PASSWORD' } }
        'app'    { return @{ User = Get-LocalEsSetting 'MATERIAL_SEARCH_ES_USERNAME'; Password = Get-LocalEsSetting 'MATERIAL_SEARCH_ES_PASSWORD' } }
        'kibana' { return @{ User = 'kibana_system'; Password = Get-LocalEsSetting 'KIBANA_PASSWORD' } }
    }
}

function Get-LocalEsAuthHeader {
    param([ValidateSet('admin', 'app', 'kibana')][string]$Account = 'admin')
    $credential = Get-LocalEsCredential -Account $Account
    $token = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes("$($credential.User):$($credential.Password)"))
    return @{ Authorization = "Basic $token" }
}

# HTTP status of GET $Url with the given account (0 = not reachable). Never throws.
function Get-LocalEsStatusCode {
    param([Parameter(Mandatory)][string]$Url, [ValidateSet('admin', 'app', 'kibana')][string]$Account = 'admin')
    try {
        $response = Invoke-WebRequest -Uri $Url -Headers (Get-LocalEsAuthHeader -Account $Account) -UseBasicParsing -TimeoutSec 10
        return [int]$response.StatusCode
    } catch {
        if ($_.Exception.Response) { return [int]$_.Exception.Response.StatusCode }
        return 0
    }
}

# Plain function on purpose (no param block): an advanced function would bind `-d` to the common
# parameter -Debug and run `docker compose up` attached (hangs). $args passes every token through as-is.
function Invoke-LocalCompose {
    $envFile = Join-Path $script:EsRoot '.env'
    if (-not (Test-Path $envFile)) { $envFile = Join-Path $script:EsRoot '.env.example' }
    & docker compose --env-file $envFile -f $script:EsComposeFile @args
    if ($LASTEXITCODE -ne 0) { throw "docker compose $($args -join ' ') failed ($LASTEXITCODE)" }
}
