param([string]$Destination)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent (Split-Path -Parent $PSScriptRoot))
if (-not $Destination) { $Destination = Join-Path $root 'models/multilingual-e5-small/919cfbe11fbf4f1b9bb321007c46c14feaf84227' }
$revision = '919cfbe11fbf4f1b9bb321007c46c14feaf84227'
$base = "https://huggingface.co/intfloat/multilingual-e5-small/resolve/$revision/onnx"
$files = @{
    'model.onnx' = 'ca456c06b3a9505ddfd9131408916dd79290368331e7d76bb621f1cba6bc8665'
    'tokenizer.json' = '0b44a9d7b51c3c62626640cda0e2c2f70fdacdc25bbbd68038369d14ebdf4c39'
}
New-Item -ItemType Directory -Force -Path $Destination | Out-Null
foreach ($entry in $files.GetEnumerator()) {
    $target = Join-Path $Destination $entry.Key
    if (-not (Test-Path $target) -or (Get-FileHash -Algorithm SHA256 $target).Hash.ToLowerInvariant() -ne $entry.Value) {
        Invoke-WebRequest -UseBasicParsing -Uri "$base/$($entry.Key)?download=true" -OutFile $target
    }
    $actual = (Get-FileHash -Algorithm SHA256 $target).Hash.ToLowerInvariant()
    if ($actual -ne $entry.Value) { throw "Checksum mismatch for $($entry.Key): $actual" }
}
Write-Host "Pinned multilingual-e5-small model ready at $Destination"
