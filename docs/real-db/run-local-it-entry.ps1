# QR-IMPL23 launcher of the local integration entry (after separate approval). Run in the repo root in PowerShell 5.1 (non-admin), AFTER ".\mvnw.cmd -B test" has produced target\surefire-reports.
# Starts the real application on 127.0.0.1:8080 over the dedicated local-integration schema. Stop it ONLY by typing STOP at the COMMAND> prompt (no Ctrl+C, no closing the window).
# Passwords are typed into hidden prompts of the Java program only. The source gate stays closed in the repository: a temporary copy with the gate opened is compiled and run from %TEMP%, then removed.
param([ValidateSet('home','school','school-isolated')][string]$Environment = 'home')   # QR-IMPL27: school = the school PC's XAMPP MariaDB (127.0.0.1:3306); QR-IMPL30: school-isolated = the dedicated instance (127.0.0.1:3307, C:\dev\codex\mariadb-school)
$ErrorActionPreference = 'Stop'
$xml = Get-ChildItem target\surefire-reports\TEST-*.xml | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $xml) { throw 'Run .\mvnw.cmd -B test first.' }
$cp = (Select-String -Path $xml.FullName -Pattern 'name="surefire.test.class.path" value="([^"]+)"' | Select-Object -First 1).Matches[0].Groups[1].Value
$work = Join-Path $env:TEMP 'localit-entry'
if (Test-Path $work) { Remove-Item -LiteralPath $work -Recurse -Force }
New-Item -ItemType Directory -Path $work | Out-Null
$gate = 'private static boolean executionApproved() { return false; }'
$pkg = Join-Path $work 'jp\jobridge\attendance\config'
New-Item -ItemType Directory -Path $pkg -Force | Out-Null
$srcDir = 'src\test\java\jp\jobridge\attendance\config'
$src = Get-Content -Raw -Encoding UTF8 (Join-Path $srcDir 'LocalIntegrationEntry.java')
if (([regex]::Matches($src, [regex]::Escape($gate))).Count -ne 1) { throw 'GATE_LINE_NOT_FOUND' }
$file = Join-Path $pkg 'LocalIntegrationEntry.java'
[IO.File]::WriteAllText($file, $src.Replace($gate, 'private static boolean executionApproved() { return true; }'), (New-Object System.Text.UTF8Encoding($false)))
javac -encoding UTF-8 -cp $cp -d $work $file
if ($LASTEXITCODE -ne 0) { throw 'COMPILE_FAILED' }
java "-Dmariadb.logging.disable=true" "-Djava.awt.headless=false" -cp "$work;$cp" jp.jobridge.attendance.config.LocalIntegrationEntry --local-integration "--environment=$Environment" --target=local_it
Remove-Item -LiteralPath $work -Recurse -Force
