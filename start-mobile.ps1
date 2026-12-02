$ErrorActionPreference='Stop'
Set-Location $PSScriptRoot
$env:Path=[Environment]::GetEnvironmentVariable('Path','Machine')+';'+[Environment]::GetEnvironmentVariable('Path','User')+';'+$env:Path
$ts=Get-Command tailscale -ErrorAction SilentlyContinue
if (-not $ts) {
    $candidate=Join-Path $env:ProgramFiles 'Tailscale/tailscale.exe'
    if (-not (Test-Path $candidate)) { throw 'Install Tailscale on the PC and phone, then sign into your personal tailnet.' }
    $ts=$candidate
} else { $ts=$ts.Source }
$desktop=Invoke-RestMethod http://127.0.0.1:8765/status -TimeoutSec 5
if ($desktop.application -ne 'TalkingTess') { throw 'Start desktop Tess using start.cmd first.' }
$raw=& $ts status --json
if ($LASTEXITCODE -ne 0) { throw 'Tailscale status unavailable.' }
$s=$raw | ConvertFrom-Json
if ($s.BackendState -ne 'Running' -or -not $s.Self.DNSName) { throw 'Sign into Tailscale on this PC and enable MagicDNS.' }
$name=$s.Self.DNSName.TrimEnd('.')
if ($name -notmatch '^[a-zA-Z0-9.-]+\.ts\.net$') { throw 'Expected a private Tailscale DNS name.' }
$login=Read-Host 'Enter YOUR exact Tailscale account login (usually email)'
if ([string]::IsNullOrWhiteSpace($login)) { throw 'Login is required.' }
$env:TESS_MOBILE_LOGIN=$login.Trim()
$env:TESS_MOBILE_ORIGIN="https://${name}:8443"
Write-Host 'Review existing Serve/Funnel configuration below; no changes are made yet.'
& $ts serve status
if ($LASTEXITCODE -ne 0) { throw 'Could not review Serve configuration.' }
& $ts funnel status
if ($LASTEXITCODE -ne 0) { throw 'Could not review Funnel configuration.' }
$yes=Read-Host 'Confirm HTTPS port 8443 is unused by Serve AND Funnel, this is your personal PC/tailnet, and you want private mobile access [y/N]'
if ($yes -notmatch '^[yY]$') { exit 0 }
$gateway=Start-Process -FilePath 'py' -ArgumentList '-3.11','mobile.py' -WorkingDirectory $PSScriptRoot -PassThru -NoNewWindow
try {
    Start-Sleep -Seconds 1
    if ($gateway.HasExited) { throw 'Mobile gateway failed to start.' }
    Write-Host "Open on your phone: $env:TESS_MOBILE_ORIGIN"
    Write-Host 'Keep this window, desktop Tess, and the PC running. Ctrl+C stops foreground Serve.'
    & $ts serve --https=8443 http://127.0.0.1:8766
    if ($LASTEXITCODE -ne 0) { throw 'Tailscale Serve failed. Review the output.' }
} finally {
    if (-not $gateway.HasExited) { Stop-Process -Id $gateway.Id }
}
