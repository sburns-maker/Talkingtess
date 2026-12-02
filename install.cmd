@echo off
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy RemoteSigned -File "%~dp0setup.ps1"
if errorlevel 1 (pause & exit /b 1)
choice /M "Install optional local voice engine"
if errorlevel 2 goto cloud
powershell -NoProfile -ExecutionPolicy RemoteSigned -File "%~dp0voice\setup.ps1"
if errorlevel 1 (pause & exit /b 1)
:cloud
choice /M "Install experimental official ChatGPT personal plan integration (requires Node 22.12 and Git)"
if errorlevel 2 goto launch
powershell -NoProfile -ExecutionPolicy RemoteSigned -File "%~dp0chatgpt\setup.ps1"
if errorlevel 1 (echo Optional ChatGPT setup failed. Local mode remains available. & pause)
:launch
if not exist private mkdir private
echo Place the canonical asset ZIP beside install.cmd before setup, or use import_assets.py.
powershell -NoProfile -ExecutionPolicy RemoteSigned -File "%~dp0start.ps1"
pause
