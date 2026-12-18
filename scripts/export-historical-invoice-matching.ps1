[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][guid]$CompanyId,
    [Parameter(Mandatory = $true)][string]$SourceId,
    [string]$DataSourceKey = 'datasource200Group1',
    [string]$ConfigurationFile,
    [datetime]$CreatedBefore = (Get-Date),
    [string]$OutputDirectory
)
$ErrorActionPreference = 'Stop'
$repositoryRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
if ((& git -C $repositoryRoot branch --show-current) -ne 'do-an') {
    throw 'Historical thesis exports must run from branch do-an.'
}
if ($CompanyId -eq [guid]::Empty) { throw 'CompanyId must be the nonempty application UUID.' }
if (-not $ConfigurationFile) {
    $ConfigurationFile = Join-Path $repositoryRoot 'src\main\resources\config\application-dev.yml'
}
if (-not $OutputDirectory) {
    $OutputDirectory = Join-Path $repositoryRoot ('benchmark\reports\historical-invoices-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
}
if (Test-Path -LiteralPath $OutputDirectory) { throw 'Use a new output directory; historical artifacts are immutable.' }
$configText = Get-Content -LiteralPath $ConfigurationFile -Raw
function Read-YamlScalar([string]$block, [string]$key, [int]$indent) {
    $pattern = '(?m)^' + (' ' * $indent) + [regex]::Escape($key) + ':\s*([^\r\n]+)'
    $value = [regex]::Match($block, $pattern).Groups[1].Value.Trim()
    if ($value.StartsWith('${')) { throw "Resolve the environment setting for $key before export." }
    return $value.Trim([char]39, [char]34)
}
$blockPattern = '(?ms)^  ' + [regex]::Escape($DataSourceKey) + ':\r?\n(.*?)(?=^  [A-Za-z]|\z)'
$dsBlock = [regex]::Match($configText, $blockPattern).Groups[1].Value
if (-not $dsBlock) { throw 'Datasource configuration not found.' }
$jdbc = Read-YamlScalar $dsBlock 'url' 4
$dbUser = Read-YamlScalar $dsBlock 'username' 4
$dbPassword = Read-YamlScalar $dsBlock 'password' 4
$jdbcParts = [regex]::Match($jdbc, '^jdbc:sqlserver://([^:;]+):(\d+);database(?:Name)?=([^;]+)')
if (-not $jdbcParts.Success) { throw 'Unsupported JDBC URL format.' }
$databaseName = $jdbcParts.Groups[3].Value
$sourcePattern = '(?ms)^        ' + [regex]::Escape($SourceId) + ':\r?\n(.*?)(?=^        [A-Za-z]|\z)'
$sourceBlock = [regex]::Match($configText, $sourcePattern).Groups[1].Value
if ((Read-YamlScalar $sourceBlock 'database' 10) -ne $databaseName) {
    throw 'SourceId does not identify the configured datasource database.'
}
# SQL Server UUID text order swaps the first three fields relative to API IDs.
$uuidBytes = $CompanyId.ToByteArray()
[array]::Reverse($uuidBytes, 0, 4)
[array]::Reverse($uuidBytes, 4, 2)
[array]::Reverse($uuidBytes, 6, 2)
$databaseCompanyId = [guid]::new($uuidBytes)
$builder = New-Object System.Data.SqlClient.SqlConnectionStringBuilder
$builder['Data Source'] = $jdbcParts.Groups[1].Value + ',' + $jdbcParts.Groups[2].Value
$builder['Initial Catalog'] = $databaseName
$builder['User ID'] = $dbUser
$builder['Password'] = $dbPassword
$builder['Connect Timeout'] = 8
$builder['TrustServerCertificate'] = $true
$builder['Application Name'] = 'ThesisHistoricalMatchingReadOnly'
$connection = New-Object System.Data.SqlClient.SqlConnection $builder.ConnectionString
$sqlFile = Join-Path $PSScriptRoot 'sql\historical_invoice_matching.sql'
$sql = Get-Content -LiteralPath $sqlFile -Raw
$catalogSql = @'
SELECT m.ID AS material_id_db, m.CompanyID AS company_id_db,
    m.MaterialGoodsCode AS code, m.MaterialGoodsName AS name,
    m.IsActive AS active, m.UnitID AS unit_id_db, u.UnitName AS unit
FROM dbo.MaterialGoods m LEFT JOIN dbo.Unit u ON u.ID = m.UnitID
WHERE m.CompanyID = @CompanyId ORDER BY m.ID;
'@
function Read-HistoricalRows([string]$statement) {
    $command = $connection.CreateCommand()
    $command.CommandText = $statement
    $command.CommandTimeout = 60
    [void]$command.Parameters.Add('@CompanyId', [System.Data.SqlDbType]::UniqueIdentifier)
    $command.Parameters['@CompanyId'].Value = $databaseCompanyId
    [void]$command.Parameters.Add('@CreatedBefore', [System.Data.SqlDbType]::DateTime)
    $command.Parameters['@CreatedBefore'].Value = $CreatedBefore
    $reader = $null
    $rows = [System.Collections.Generic.List[object]]::new()
    try {
        $reader = $command.ExecuteReader()
        while ($reader.Read()) {
            $row = [ordered]@{}
            for ($i = 0; $i -lt $reader.FieldCount; $i++) {
                $value = if ($reader.IsDBNull($i)) { $null } else { $reader.GetValue($i) }
                if ($value -is [guid]) { $value = $value.ToString() }
                if ($value -is [datetime]) { $value = $value.ToString('yyyy-MM-ddTHH:mm:ss.fffffff') }
                $row[$reader.GetName($i)] = $value
            }
            $rows.Add([pscustomobject]$row)
        }
    } finally {
        if ($reader) { $reader.Dispose() }
        $command.Dispose()
    }
    return ,$rows.ToArray()
}
$started = [datetime]::UtcNow.ToString('o')
try {
    $connection.Open()
    $rows = Read-HistoricalRows $sql
    $catalog = Read-HistoricalRows $catalogSql
} catch {
    # SQL/connection exceptions may contain host details; do not print config or credentials.
    throw ('Read-only extraction failed (' + $_.Exception.GetType().Name + '). No database writes were requested.')
} finally { $connection.Dispose() }
[void][System.IO.Directory]::CreateDirectory($OutputDirectory)
$utf8 = New-Object System.Text.UTF8Encoding $false
$snapshot = [ordered]@{
    schema_version = 'historical-invoice-snapshot.v1'
    source_id = $SourceId
    company_id = $CompanyId.ToString()
    company_id_db = $databaseCompanyId.ToString()
    database = $databaseName
    extraction_started_utc = $started
    extraction_finished_utc = [datetime]::UtcNow.ToString('o')
    voucher_created_before_local = $CreatedBefore.ToString('o')
    database_timestamp_timezone = 'not encoded in SQL datetime; retained without conversion'
    consistency = 'sequential read-committed SELECTs; not a transactionally frozen database backup'
    mapping_method = 'SAInvoiceDetail.SABillDetailID -> SABillDetail.ID'
    sql_sha256 = (Get-FileHash -LiteralPath $sqlFile -Algorithm SHA256).Hash.ToLowerInvariant()
    rows = @($rows)
    catalog = @($catalog)
}
$rawFile = Join-Path $OutputDirectory 'source-snapshot.json'
[System.IO.File]::WriteAllText($rawFile, ($snapshot | ConvertTo-Json -Depth 15), $utf8)
Copy-Item -LiteralPath $sqlFile -Destination (Join-Path $OutputDirectory 'extraction.sql')
& python (Join-Path $PSScriptRoot 'prepare_historical_invoice_matching.py') build --snapshot $rawFile --output (Join-Path $OutputDirectory 'dataset')
if ($LASTEXITCODE -ne 0) { throw 'Dataset build failed; raw snapshot was preserved.' }
Write-Host "Read-only historical export saved: $OutputDirectory"
