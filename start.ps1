$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
try { Invoke-RestMethod http://127.0.0.1:11434/api/tags -TimeoutSec 5 | Out-Null } catch { throw 'Start Ollama first, then retry.' }
Start-Process 'http://127.0.0.1:8765'
python app.py
