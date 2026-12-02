$ErrorActionPreference='Stop'
Set-Location (Split-Path -Parent $PSScriptRoot)
foreach ($cmd in @('git','node','npm.cmd')) { if (-not (Get-Command $cmd -ErrorAction SilentlyContinue)) { throw "Install $cmd first." } }
node -e "const [a,b]=process.versions.node.split('.').map(Number);if(a<22||(a===22&&b<12))process.exit(1)"
if ($LASTEXITCODE -ne 0) { throw 'Node 22.12+ required' }
$pin='0a36fefeb913055c8c7a1a29b63d82b96b2e841a'
$dest=Join-Path $PWD 'private/siwc-devkit'
New-Item -ItemType Directory -Force private | Out-Null
if (-not (Test-Path "$dest/.git")) {
    git clone https://github.com/openai/sign-in-with-chatgpt-devkit.git $dest
    if ($LASTEXITCODE -ne 0) { throw 'SDK clone failed' }
}
Push-Location $dest
try {
    git checkout --detach $pin
    if ($LASTEXITCODE -ne 0) { throw 'SDK revision checkout failed' }
    npm.cmd ci --ignore-scripts
    if ($LASTEXITCODE -ne 0) { throw 'SDK dependency install failed' }
    npm.cmd run build -w '@siwc/local'
    if ($LASTEXITCODE -ne 0) { throw 'SDK build failed' }
} finally { Pop-Location }
Write-Host 'Optional ChatGPT integration installed. Review plan usage in ChatGPT before connecting.'
