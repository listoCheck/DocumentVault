param(
    [ValidateSet('check', 'vocab', 'query', 'update')][string]$Action = 'check',
    [string]$Question = '',
    [ValidateRange(250, 12000)][int]$Budget = 1200
)
$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path $PSScriptRoot -Parent
$graphifyBin = Join-Path $env:USERPROFILE '.local/bin/graphify.exe'
if (-not (Test-Path -LiteralPath $graphifyBin)) {
    $graphifyBin = (Get-Command graphify -ErrorAction Stop).Source
}
Push-Location $repoRoot
try {
    $pythonMarker = Join-Path $repoRoot 'graphify-out/.graphify_python'
    $graphPython = if (Test-Path -LiteralPath $pythonMarker) { (Get-Content -LiteralPath $pythonMarker -Raw).Trim() } else { '' }
    if (-not $graphPython -or -not (Test-Path -LiteralPath $graphPython)) {
        $graphPython = (& python -m uv tool run --from graphifyy python -c 'import sys; print(sys.executable)').Trim()
        if ($LASTEXITCODE -ne 0) { throw 'Cannot locate Graphify Python. Install uv and graphifyy first.' }
    }
    if ($Action -eq 'query') {
        if (-not $Question.Trim()) { throw 'Supply -Question with terms selected from the graph vocabulary.' }
        & $graphifyBin query $Question --budget $Budget
    } else {
        & $graphPython (Join-Path $PSScriptRoot 'knowledge_graph.py') $Action $Question
    }
    if ($LASTEXITCODE -ne 0) { throw "Knowledge graph command returned $LASTEXITCODE" }
} finally { Pop-Location }
