$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
if (-not (Get-Command python -ErrorAction SilentlyContinue)) { throw 'Install Python 3.11+ from python.org, then rerun setup.' }
if (-not (Get-Command ollama -ErrorAction SilentlyContinue)) { throw 'Install Ollama from https://ollama.com/download, then rerun setup.' }
try { Invoke-RestMethod http://127.0.0.1:11434/api/tags -TimeoutSec 5 | Out-Null } catch { Start-Process ollama -ArgumentList 'serve'; Start-Sleep -Seconds 5; Invoke-RestMethod http://127.0.0.1:11434/api/tags -TimeoutSec 10 | Out-Null }
$model = if ($env:TESS_MODEL) { $env:TESS_MODEL } else { 'qwen2.5:7b' }
ollama pull $model
if ($LASTEXITCODE -ne 0) { throw 'Model download failed.' }
python benchmark.py
if ($LASTEXITCODE -ne 0) { throw 'Local inference check failed.' }
Write-Host 'Setup complete. Run start.ps1 to launch Tess.'
