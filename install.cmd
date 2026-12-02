@echo off
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy RemoteSigned -File "%~dp0setup.ps1"
if errorlevel 1 (pause & exit /b 1)
choice /M "Install optional local voice engine (large model download on first use)"
if errorlevel 2 goto launch
powershell -NoProfile -ExecutionPolicy RemoteSigned -File "%~dp0voice\setup.ps1"
if errorlevel 1 (pause & exit /b 1)
:launch
echo Place canonical tess-portrait.webp and tess-reference.wav in the private folder.
if not exist private mkdir private
powershell -NoProfile -ExecutionPolicy RemoteSigned -File "%~dp0start.ps1"
pause
