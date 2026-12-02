$ErrorActionPreference = 'Stop'
Set-Location (Split-Path -Parent $PSScriptRoot)
if (-not (Get-Command py -ErrorAction SilentlyContinue)) { throw 'Install Python 3.11 with Windows launcher.' }
if (Test-Path private/voice-ready.json) { Remove-Item private/voice-ready.json }
py -3.11 -m venv .venv-voice
if ($LASTEXITCODE -ne 0) { throw 'Voice environment creation failed' }
& .\.venv-voice\Scripts\python.exe -m pip install -r voice/requirements.txt
if ($LASTEXITCODE -ne 0) { throw 'Voice dependency installation failed' }
& .\.venv-voice\Scripts\python.exe -m pip check
if ($LASTEXITCODE -ne 0) { throw 'Voice dependency compatibility check failed' }
Write-Host 'Testing actual local voice and transcription. First use downloads models.'
$report = py -3.11 preflight.py --speech
if ($LASTEXITCODE -ne 0) { throw 'Speech benchmark failed; voice will remain disabled.' }
$report | Out-Host
$report | Set-Content -Encoding UTF8 private/voice-ready.json
Write-Host 'Speech preflight passed. Listen to the actual voice in the app.'
