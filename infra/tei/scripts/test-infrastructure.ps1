param(
    [string]$TeiUrl = 'http://localhost:8093',
    [string]$RerankerUrl = 'http://localhost:8094',
    [int]$ExpectedDimensions = 384,
    [switch]$EmbeddingOnly
)
$ErrorActionPreference = 'Stop'
Invoke-RestMethod -Method Get -Uri "$TeiUrl/health" | Out-Null
$info = Invoke-RestMethod -Method Get -Uri "$TeiUrl/info"
$payload = @{
    inputs = @('query: but bi xanh', 'passage: But bi xanh | BBX | Cay')
    truncate = $true
} | ConvertTo-Json -Depth 4
$vectors = Invoke-RestMethod -Method Post -Uri "$TeiUrl/embed" -ContentType 'application/json' -Body $payload
if ($vectors.Count -ne 2) { throw "Expected 2 vectors, got $($vectors.Count)." }
foreach ($vector in $vectors) {
    if ($vector.Count -ne $ExpectedDimensions) { throw "Expected $ExpectedDimensions dimensions, got $($vector.Count)." }
    $sum = 0.0
    foreach ($value in $vector) { $sum += [double]$value * [double]$value }
    $norm = [Math]::Sqrt($sum)
    if ($norm -lt 0.99 -or $norm -gt 1.01) { throw "Expected normalized embedding, got norm $norm." }
}
Write-Host "TEI healthy at $TeiUrl; model=$($info.model_id); dimensions=$ExpectedDimensions"
if ($EmbeddingOnly) { return }

Invoke-RestMethod -Method Get -Uri "$RerankerUrl/health" | Out-Null
$rerankerInfo = Invoke-RestMethod -Method Get -Uri "$RerankerUrl/info"
$rerankerPayload = @{
    query = 'but bi xanh'
    texts = @('but bi mau xanh | BB-XANH | cay', 'vo ke ngang | VO-01 | quyen')
    raw_scores = $false
    return_text = $false
    truncate = $true
} | ConvertTo-Json -Depth 4
$ranks = Invoke-RestMethod -Method Post -Uri "$RerankerUrl/rerank" -ContentType 'application/json' -Body $rerankerPayload
if ($ranks.Count -ne 2) { throw "Expected 2 reranker results, got $($ranks.Count)." }
if ([int]$ranks[0].index -ne 0) { throw "Expected relevant Vietnamese text at rank 1, got index $($ranks[0].index)." }
Write-Host "TEI reranker healthy at $RerankerUrl; model=$($rerankerInfo.model_id); topIndex=$($ranks[0].index)"
