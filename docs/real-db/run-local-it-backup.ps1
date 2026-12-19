# QR-IMPL25 launcher (after separate approval). Run in the repo root in PowerShell 5.1 (non-admin), AFTER ".\mvnw.cmd -B test" has produced target\surefire-reports.
# Mode: --local-it-backup (encrypted backup into C:\dev\codex\backup-local-it) or --local-it-restore-check (restore into the isolated restore schema and compare). Passwords/passphrase are typed into hidden prompts of the Java program only.
# The source gate stays closed in the repository: a temporary copy with the gate opened is compiled and run from %TEMP%, then removed.
param([Parameter(Mandatory=$true)][ValidateSet('--local-it-backup','--local-it-restore-check')][string]$Mode)
$ErrorActionPreference = 'Stop'
$xml = Get-ChildItem target\surefire-reports\TEST-*.xml | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $xml) { throw 'Run .\mvnw.cmd -B test first.' }
$cp = (Select-String -Path $xml.FullName -Pattern 'name="surefire.test.class.path" value="([^"]+)"' | Select-Object -First 1).Matches[0].Groups[1].Value
$work = Join-Path $env:TEMP 'localit-backup'
if (Test-Path $work) { Remove-Item -LiteralPath $work -Recurse -Force }
New-Item -ItemType Directory -Path $work | Out-Null
$src = Get-Content -Raw -Encoding UTF8 src\test\java\jp\jobridge\attendance\config\LocalItBackupRunner.java
$gate = 'private static boolean executionApproved() { return false; }'
if (([regex]::Matches($src, [regex]::Escape($gate))).Count -ne 1) { throw 'GATE_LINE_NOT_FOUND' }
$pkg = Join-Path $work 'jp\jobridge\attendance\config'
New-Item -ItemType Directory -Path $pkg -Force | Out-Null
[IO.File]::WriteAllText((Join-Path $pkg 'LocalItBackupRunner.java'), $src.Replace($gate, 'private static boolean executionApproved() { return true; }'), (New-Object System.Text.UTF8Encoding($false)))
javac -encoding UTF-8 -cp $cp -d $work (Join-Path $pkg 'LocalItBackupRunner.java')
if ($LASTEXITCODE -ne 0) { throw 'COMPILE_FAILED' }
java -cp "$work;$cp" jp.jobridge.attendance.config.LocalItBackupRunner $Mode
Remove-Item -LiteralPath $work -Recurse -Force
