$ErrorActionPreference='Stop'
Set-Location $PSScriptRoot
function Refresh-Path { $env:Path=[Environment]::GetEnvironmentVariable('Path','Machine')+';'+[Environment]::GetEnvironmentVariable('Path','User')+';'+$env:Path }
function Want($question,$defaultYes=$false) {
    $answer=Read-Host $question
    return ($answer -match '^[yY]$') -or ($defaultYes -and [string]::IsNullOrWhiteSpace($answer))
}
try {
    Refresh-Path
    & (Join-Path $PSScriptRoot 'setup.ps1')
    Refresh-Path
    if (Want 'Install and benchmark canonical local speech? [Y/n]' $true) {
        try { & (Join-Path $PSScriptRoot 'voice/setup.ps1') }
        catch { Write-Warning "Speech setup failed: $($_.Exception.Message). Text and original voice playback remain available." }
    }
    if (Want 'Install optional ChatGPT personal-plan login? [y/N]') {
        try {
            foreach ($dep in @(@{Command='git';Id='Git.Git'},@{Command='node';Id='OpenJS.NodeJS.LTS'})) {
                if (-not (Get-Command $dep.Command -ErrorAction SilentlyContinue)) {
                    if (-not (Get-Command winget -ErrorAction SilentlyContinue)) { throw "Install $($dep.Id) manually." }
                    if (-not (Want "Install $($dep.Id) from Windows Package Manager? [y/N]")) { throw 'Optional dependency declined.' }
                    winget install --id $dep.Id --exact --source winget
                    if ($LASTEXITCODE -ne 0) { throw "Dependency install failed: $($dep.Id)" }
                    Refresh-Path
                }
            }
            & (Join-Path $PSScriptRoot 'chatgpt/setup.ps1')
        } catch { Write-Warning "Optional ChatGPT setup failed: $($_.Exception.Message). Local AI remains available." }
    }
    Refresh-Path
    & (Join-Path $PSScriptRoot 'start.ps1')
} catch {
    Write-Error -ErrorAction Continue $_
    exit 1
}
