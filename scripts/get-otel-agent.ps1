# Downloads the OpenTelemetry Java agent (traces for AgentPass, Day 54) into tools/ (git-ignored), and refuses it
# unless its SHA-256 is exactly the one GitHub published for this release. A changed or broken download never runs
# inside the server.
#
#   powershell -ExecutionPolicy Bypass -File scripts/get-otel-agent.ps1
#
# To upgrade: change $Version and $Sha256 together. The digest is in the GitHub API:
#   https://api.github.com/repos/open-telemetry/opentelemetry-java-instrumentation/releases/tags/v<version>
#   (assets[name=opentelemetry-javaagent.jar].digest)

$ErrorActionPreference = 'Stop'

$Version = '2.34.0'
$Sha256 = 'da44154cea128257779c8a782b9651fd7c0c6aa177cd3810f9a867ac8509555d'
$Url = "https://github.com/open-telemetry/opentelemetry-java-instrumentation/releases/download/v$Version/opentelemetry-javaagent.jar"

$Tools = Join-Path (Split-Path $PSScriptRoot -Parent) 'tools'
$Target = Join-Path $Tools 'opentelemetry-javaagent.jar'
New-Item -ItemType Directory -Force $Tools | Out-Null

function Test-Agent([string] $Path) {
    (Test-Path $Path) -and ((Get-FileHash -Algorithm SHA256 $Path).Hash.ToLowerInvariant() -eq $Sha256)
}

if (Test-Agent $Target) {
    Write-Host "OpenTelemetry agent $Version is already in $Target (checksum OK)."
    exit 0
}

$Partial = "$Target.download"
Write-Host "Downloading OpenTelemetry agent $Version ..."
# curl.exe (built into Windows 10+) resumes a broken download with -C -; Invoke-WebRequest would start again.
& curl.exe --fail --location --retry 5 --retry-all-errors -C - --output $Partial $Url
if ($LASTEXITCODE -ne 0) {
    throw "Download failed (curl exit code $LASTEXITCODE). Run the script again to resume."
}

if (-not (Test-Agent $Partial)) {
    Remove-Item $Partial -Force
    throw "Checksum mismatch: the downloaded file is not the published agent $Version. Deleted it; nothing installed."
}
Move-Item -Force $Partial $Target
Write-Host "OK: $Target (SHA-256 checked)."
