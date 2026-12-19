# QR-IMPL27 HOME PC: pack the current source (no target, no .git, no secrets) into one ZIP for the school PC. Usage: .\docs\real-db\pack-for-school.ps1 -Out D:\jobridge-school.zip
param([Parameter(Mandatory=$true)][string]$Out)
$ErrorActionPreference = 'Stop'
$root = (Get-Location).Path
$tmp = Join-Path $env:TEMP 'jobridge-pack'
if (Test-Path $tmp) { Remove-Item -LiteralPath $tmp -Recurse -Force }
New-Item -ItemType Directory -Path $tmp | Out-Null
robocopy $root $tmp /E /XD target .git .idea .vscode node_modules /XF *.jbbk *.log *.pwd /NFL /NDL /NJH /NJS /NP | Out-Null
if ($LASTEXITCODE -ge 8) { throw 'COPY_FAILED' }
if (Test-Path $Out) { throw "OUT_EXISTS: $Out" }
Compress-Archive -Path (Join-Path $tmp '*') -DestinationPath $Out
Remove-Item -LiteralPath $tmp -Recurse -Force
Write-Host ("PACKED " + $Out); Get-FileHash $Out -Algorithm SHA256 | Select-Object -ExpandProperty Hash
