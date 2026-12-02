$ErrorActionPreference = 'Stop'
$env:Path=[Environment]::GetEnvironmentVariable('Path','Machine')+';'+[Environment]::GetEnvironmentVariable('Path','User')+';'+$env:Path
Set-Location $PSScriptRoot
try { Invoke-RestMethod http://127.0.0.1:11434/api/tags -TimeoutSec 5 | Out-Null } catch {
    Start-Process ollama -ArgumentList 'serve'
    $ok=$false
    for ($i=0;$i -lt 30;$i++) {
        try { Invoke-RestMethod http://127.0.0.1:11434/api/tags -TimeoutSec 2 | Out-Null; $ok=$true; break } catch { Start-Sleep -Seconds 1 }
    }
    if (-not $ok) { throw 'Ollama startup failed.' }
}
try {
    $existing = Invoke-RestMethod http://127.0.0.1:8765/status -TimeoutSec 2
    if ($existing.application -eq 'TalkingTess') {
        Start-Process 'http://127.0.0.1:8765'
        exit 0
    }
} catch {}
$server = Start-Process -FilePath 'py' -ArgumentList '-3.11','app.py' -WorkingDirectory $PSScriptRoot -PassThru -NoNewWindow
try {
    $ready = $false
    for ($i=0; $i -lt 30; $i++) {
        if ($server.HasExited) { throw 'TalkingTess server exited during startup.' }
        try {
            $status = Invoke-RestMethod http://127.0.0.1:8765/status -TimeoutSec 2
            if ($status.application -eq 'TalkingTess') { $ready = $true; break }
        } catch {}
        Start-Sleep -Milliseconds 500
    }
    if (-not $ready) { throw 'TalkingTess did not become ready.' }
    Start-Process 'http://127.0.0.1:8765'
    $server.WaitForExit()
} finally {
    if (-not $server.HasExited) { Stop-Process -Id $server.Id }
}
