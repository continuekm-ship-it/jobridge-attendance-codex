# QR-IMPL23 launcher (after approval). Run in the repo root in PowerShell 5.1 (non-admin), AFTER ".\mvnw.cmd -B test" has produced target\surefire-reports.
# Mode is the single argument: --local-it-provision (DDL + grants) or --local-it-seed (one settings row). Passwords are typed into hidden prompts of the Java program only.
# The source gate stays closed in the repository: a temporary copy with the gate opened is compiled and run from %TEMP%, then removed.
param([Parameter(Mandatory=$true)][ValidateSet('--local-it-provision','--local-it-seed')][string]$Mode, [ValidateSet('home','school','school-isolated')][string]$Environment = 'home')
$ErrorActionPreference = 'Stop'
$xml = Get-ChildItem target\surefire-reports\TEST-*.xml | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $xml) { throw 'Run .\mvnw.cmd -B test first.' }
$cp = (Select-String -Path $xml.FullName -Pattern 'name="surefire.test.class.path" value="([^"]+)"' | Select-Object -First 1).Matches[0].Groups[1].Value
$work = Join-Path $env:TEMP 'localit-provision'
if (Test-Path $work) { Remove-Item -LiteralPath $work -Recurse -Force }
New-Item -ItemType Directory -Path $work | Out-Null
$src = Get-Content -Raw -Encoding UTF8 src\test\java\jp\jobridge\attendance\config\LocalItProvisionRunner.java
$gate = 'private static boolean executionApproved() { return false; }'
if (([regex]::Matches($src, [regex]::Escape($gate))).Count -ne 1) { throw 'GATE_LINE_NOT_FOUND' }
$pkg = Join-Path $work 'jp\jobridge\attendance\config'
New-Item -ItemType Directory -Path $pkg -Force | Out-Null
[IO.File]::WriteAllText((Join-Path $pkg 'LocalItProvisionRunner.java'), $src.Replace($gate, 'private static boolean executionApproved() { return true; }'), (New-Object System.Text.UTF8Encoding($false)))
javac -encoding UTF-8 -cp $cp -d $work (Join-Path $pkg 'LocalItProvisionRunner.java')
if ($LASTEXITCODE -ne 0) { throw 'COMPILE_FAILED' }
java -cp "$work;$cp" jp.jobridge.attendance.config.LocalItProvisionRunner $Mode $(if ($Environment -ne 'home') { "--environment=$Environment" })
Remove-Item -LiteralPath $work -Recurse -Force
