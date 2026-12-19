# QR-IMPL28 difference transfer kit (text script only; nothing is installed, nothing is deleted automatically). PowerShell 5.1, run in the repo root of the PC you are on.
# Mode Manifest : write a SHA-256 list of the source tree (no target, .git, .idea, .vscode, *.jbbk, *.log).  Run on the SCHOOL PC first.
# Mode Pack     : (HOME) compare the school list with this tree and zip ONLY new/changed files + DELETE_CANDIDATES.txt + MANIFEST_HOME.csv.
# Mode Verify   : (SCHOOL, after Expand-Archive -Force) compare the tree with MANIFEST_HOME.csv. Files that exist only at school are reported, never deleted.
# Mode M2Pack   : (HOME) zip only the named Maven artifact folders (relative to the repository root, e.g. com/google/zxing/core/3.5.3) from -M2Repo.
param([Parameter(Mandatory=$true)][ValidateSet('Manifest','Pack','Verify','M2Pack')][string]$Mode,
      [string]$SchoolManifest, [string]$Out, [string[]]$M2Path, [string]$M2Repo = (Join-Path $env:USERPROFILE '.m2\repository'))
$ErrorActionPreference = 'Stop'
$root = (Get-Location).Path.TrimEnd('\')
function Get-Manifest {
  Get-ChildItem -LiteralPath $root -Recurse -File -Force | Where-Object {
    $r = $_.FullName.Substring($root.Length + 1)
    -not ($r -match '^(target|\.git|\.idea|\.vscode)\\') -and $_.Extension -notin '.jbbk', '.log'
  } | ForEach-Object { [pscustomobject]@{ path = $_.FullName.Substring($root.Length + 1); sha256 = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash } }
}
switch ($Mode) {
  'Manifest' {
    if (-not $Out) { throw 'Give -Out <csv path>' }
    $m = @(Get-Manifest); $m | Export-Csv -LiteralPath $Out -NoTypeInformation -Encoding UTF8
    Write-Host ("MANIFEST " + $m.Count + " files -> " + $Out)
  }
  'Pack' {
    if (-not $SchoolManifest -or -not $Out) { throw 'Give -SchoolManifest <csv> and -Out <zip>' }
    if (Test-Path $Out) { throw "OUT_EXISTS: $Out" }
    $school = @{}; Import-Csv -LiteralPath $SchoolManifest | ForEach-Object { $school[$_.path] = $_.sha256 }
    $homeList = @(Get-Manifest); $homeSet = @{}; foreach ($h in $homeList) { $homeSet[$h.path] = $true }
    $changed = @($homeList | Where-Object { -not $school.ContainsKey($_.path) -or $school[$_.path] -ne $_.sha256 })
    $gone = @($school.Keys | Where-Object { -not $homeSet.ContainsKey($_) } | Sort-Object)
    $tmp = Join-Path $env:TEMP 'jobridge-diff'
    if (Test-Path $tmp) { Remove-Item -LiteralPath $tmp -Recurse -Force }
    New-Item -ItemType Directory -Path $tmp | Out-Null
    foreach ($c in $changed) { $dst = Join-Path $tmp $c.path; New-Item -ItemType Directory -Path (Split-Path $dst) -Force | Out-Null; Copy-Item -LiteralPath (Join-Path $root $c.path) -Destination $dst }
    $homeList | Export-Csv -LiteralPath (Join-Path $tmp 'MANIFEST_HOME.csv') -NoTypeInformation -Encoding UTF8
    $gone | Set-Content -LiteralPath (Join-Path $tmp 'DELETE_CANDIDATES.txt') -Encoding UTF8
    ($changed | ForEach-Object { $_.path }) | Set-Content -LiteralPath (Join-Path $tmp 'CHANGED_FILES.txt') -Encoding UTF8
    Compress-Archive -Path (Join-Path $tmp '*') -DestinationPath $Out
    Remove-Item -LiteralPath $tmp -Recurse -Force
    Write-Host ("PACKED changed/new=" + $changed.Count + " school-only(delete candidates)=" + $gone.Count + " unchanged=" + ($homeList.Count - $changed.Count))
    Write-Host ("pom.xml changed: " + [bool]($changed | Where-Object { $_.path -eq 'pom.xml' }))
    Get-FileHash $Out -Algorithm SHA256 | ForEach-Object { "ZIP_SHA256 " + $_.Hash }
  }
  'Verify' {
    $expected = Join-Path $root 'MANIFEST_HOME.csv'
    if (-not (Test-Path $expected)) { throw 'MANIFEST_HOME.csv not found in the repo root (Expand-Archive the diff zip first)' }
    $want = @{}; Import-Csv -LiteralPath $expected | ForEach-Object { $want[$_.path] = $_.sha256 }
    $have = @{}; Get-Manifest | ForEach-Object { $have[$_.path] = $_.sha256 }
    $missing = @($want.Keys | Where-Object { -not $have.ContainsKey($_) }); $diff = @($want.Keys | Where-Object { $have.ContainsKey($_) -and $have[$_] -ne $want[$_] })
    $extra = @($have.Keys | Where-Object { -not $want.ContainsKey($_) -and $_ -ne 'MANIFEST_HOME.csv' -and $_ -ne 'DELETE_CANDIDATES.txt' -and $_ -ne 'CHANGED_FILES.txt' } | Sort-Object)
    Write-Host ("VERIFY missing=" + $missing.Count + " different=" + $diff.Count + " school-only=" + $extra.Count)
    $missing | Select-Object -First 20 | ForEach-Object { "MISSING   $_" }; $diff | Select-Object -First 20 | ForEach-Object { "DIFFERENT $_" }; $extra | Select-Object -First 40 | ForEach-Object { "SCHOOL_ONLY $_" }
    if ($missing.Count -eq 0 -and $diff.Count -eq 0) { Write-Host 'VERIFY_PASS (school-only files are listed above; they were not touched)' } else { Write-Host 'VERIFY_FAIL' }
  }
  'M2Pack' {
    if (-not $M2Path -or -not $Out) { throw 'Give -M2Path <relative folder(s)> and -Out <zip>' }
    if (Test-Path $Out) { throw "OUT_EXISTS: $Out" }
    $tmp = Join-Path $env:TEMP 'jobridge-m2'
    if (Test-Path $tmp) { Remove-Item -LiteralPath $tmp -Recurse -Force }
    New-Item -ItemType Directory -Path $tmp | Out-Null
    foreach ($p in $M2Path) {
      $src = Join-Path $M2Repo $p
      if (-not (Test-Path -LiteralPath $src)) { throw "NOT_IN_HOME_CACHE: $src" }
      $dst = Join-Path $tmp $p; New-Item -ItemType Directory -Path (Split-Path $dst) -Force | Out-Null
      Copy-Item -LiteralPath $src -Destination $dst -Recurse
    }
    Compress-Archive -Path (Join-Path $tmp '*') -DestinationPath $Out
    Get-ChildItem -LiteralPath $tmp -Recurse -File | ForEach-Object { $_.FullName.Substring($tmp.Length + 1) }
    Remove-Item -LiteralPath $tmp -Recurse -Force
    Get-FileHash $Out -Algorithm SHA256 | ForEach-Object { "ZIP_SHA256 " + $_.Hash }
  }
}
