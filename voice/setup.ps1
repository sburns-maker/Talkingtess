$ErrorActionPreference = 'Stop'
Set-Location (Split-Path -Parent $PSScriptRoot)
if (-not (Get-Command py -ErrorAction SilentlyContinue)) { throw 'Install Python 3.11 with Windows launcher.' }
py -3.11 -m venv .venv-voice
if ($LASTEXITCODE -ne 0) { throw 'Voice environment creation failed' }
& .\.venv-voice\Scripts\python.exe -m pip install chatterbox-tts faster-whisper
if ($LASTEXITCODE -ne 0) { throw 'Voice dependency installation failed' }
Write-Host 'Voice dependencies installed. Model weights download on first synthesis. See docs/voice.md.'
