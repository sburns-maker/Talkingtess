$ErrorActionPreference='Stop'
Set-Location $PSScriptRoot
function Refresh-Path { $env:Path=[Environment]::GetEnvironmentVariable('Path','Machine')+';'+[Environment]::GetEnvironmentVariable('Path','User')+';'+$env:Path }
function Install-Dependency($id) {
    if (-not (Get-Command winget -ErrorAction SilentlyContinue)) { throw "Install $id manually; winget is missing." }
    $answer=Read-Host "Install $id from Windows Package Manager? (y/N)"
    if ($answer -notmatch '^[yY]$') { throw "Missing dependency: $id" }
    winget install --id $id --exact --source winget
    if ($LASTEXITCODE -ne 0) { throw "Install failed: $id" }
    Refresh-Path
}
if (-not (Get-Command py -ErrorAction SilentlyContinue)) { Install-Dependency 'Python.Python.3.11' }
py -3.11 -c "import sys; print(sys.version)"
if ($LASTEXITCODE -ne 0) { Install-Dependency 'Python.Python.3.11' }
py -3.11 -c "import sys; assert sys.version_info[:2]==(3,11)"
if ($LASTEXITCODE -ne 0) { throw 'Python 3.11 is required; restart the installer after installation.' }
if (-not (Get-Command ollama -ErrorAction SilentlyContinue)) { Install-Dependency 'Ollama.Ollama' }
if (-not (Get-Command ollama -ErrorAction SilentlyContinue)) { throw 'Restart installer after Ollama installation.' }
try { Invoke-RestMethod http://127.0.0.1:11434/api/tags -TimeoutSec 5 | Out-Null } catch {
    Start-Process ollama -ArgumentList 'serve'
    $ready=$false
    for ($i=0;$i -lt 30;$i++) {
        try { Invoke-RestMethod http://127.0.0.1:11434/api/tags -TimeoutSec 2 | Out-Null; $ready=$true; break } catch { Start-Sleep -Seconds 1 }
    }
    if (-not $ready) { throw 'Ollama service did not become ready.' }
}
$archive=Join-Path $PSScriptRoot 'TalkingTess-local-assets.zip'
if ((Test-Path $archive) -and -not (Test-Path private/tess-portrait.webp) -and -not (Test-Path private/tess-reference.wav)) {
    py -3.11 import_assets.py $archive
    if ($LASTEXITCODE -ne 0) { throw 'Asset import failed' }
}
py -3.11 preflight.py
if ($LASTEXITCODE -ne 0) { throw 'Canonical assets missing or invalid. Put TalkingTess-local-assets.zip beside install.cmd, or restore the expected files in private.' }
$model=if ($env:TESS_MODEL) {$env:TESS_MODEL} else {'qwen2.5:7b'}
ollama pull $model
if ($LASTEXITCODE -ne 0) { throw 'Model download failed.' }
py -3.11 -m unittest discover -s tests -v
if ($LASTEXITCODE -ne 0) { throw 'Application regression checks failed.' }
py -3.11 benchmark.py
if ($LASTEXITCODE -ne 0) { throw 'Local inference benchmark failed.' }
py -3.11 diagnostics.py
Write-Host 'Base setup complete.'
