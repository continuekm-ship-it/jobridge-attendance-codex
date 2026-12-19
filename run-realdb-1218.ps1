# JOBRIDGE real-DB test (QR R0-R11 + staff W07B-E). Approvals C, B, D given 2026-12-18. ONE run only. No retry on failure.
# Run in the repo root, PowerShell 5.1 (non-admin), AFTER ".\mvnw.cmd -B test" succeeded. Target: 127.0.0.1:3307 only.
# The repo source stays closed: the gate-open copy is generated in %TEMP% and removed afterwards.
$ErrorActionPreference = 'Stop'
$repo = (Get-Location).Path
$cfg  = 'src\test\java\jp\jobridge\attendance\config'
function Stop-Here($m) { Write-Host "STOP: $m" -ForegroundColor Red; exit 1 }
function Read-Secret($label) {
  $s = Read-Host $label -AsSecureString
  $b = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($s)
  try { return [Runtime.InteropServices.Marshal]::PtrToStringBSTR($b) } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($b) }
}
foreach ($f in "$cfg\QrRealDbRunner.java","$cfg\StaffRealDbRunner.java",'docs\real-db\qr_it_root_setup_draft.sql','docs\real-db\staff_it_root_setup_draft.sql','docs\candidates\V006__create_qr_terminal_guard.sql') {
  if (-not (Test-Path $f)) { Stop-Here "missing $f (run from the repo root, apply QR-IMPL08)" } }
# 1) pre-checks (read-only)
if (-not (Test-NetConnection 127.0.0.1 -Port 3307 -WarningAction SilentlyContinue).TcpTestSucceeded) { Stop-Here 'MariaDB 3307 is not running' }
if ((Test-NetConnection 127.0.0.1 -Port 8080 -WarningAction SilentlyContinue).TcpTestSucceeded) { Stop-Here 'port 8080 is in use (stop the app)' }
$xml = Get-ChildItem target\surefire-reports\TEST-*.xml -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $xml) { Stop-Here 'run .\mvnw.cmd -B test first' }
$cp = (Select-String -Path $xml.FullName -Pattern 'name="surefire.test.class.path" value="([^"]+)"' | Select-Object -First 1).Matches[0].Groups[1].Value
$client = Get-ChildItem C:\dev\codex\mariadb-isolated -Recurse -Include mariadb.exe,mysql.exe -ErrorAction SilentlyContinue | Select-Object -First 1
if (-not $client) { Stop-Here 'mariadb client not found under C:\dev\codex\mariadb-isolated' }
$javac = Get-Command javac -ErrorAction SilentlyContinue
if (-not $javac) { Stop-Here 'javac not found in PATH' }
Write-Host "client: $($client.FullName)"
Write-Host 'Use THROW-AWAY passwords (12+ chars, no quote or backslash) used nowhere else. Nothing is saved or shown.'
$root = Read-Secret 'MariaDB root password'
$adm  = Read-Secret 'NEW admin-account password (used for both schemas)'
$app  = Read-Secret 'NEW app-account password (used for both schemas, different from admin)'
foreach ($p in $adm,$app) { if ($p.Length -lt 12 -or $p -match "['\\]") { Stop-Here 'password must be 12+ chars without quote or backslash' } }
if ($adm -eq $app) { Stop-Here 'admin and app passwords must differ' }
# 2) approval C: root creates 2 schemas + 4 accounts (once)
$sql = (Get-Content docs\real-db\qr_it_root_setup_draft.sql -Raw -Encoding UTF8) + "`n" + (Get-Content docs\real-db\staff_it_root_setup_draft.sql -Raw -Encoding UTF8)
$sql = $sql.Replace('<ADMIN_PASSWORD>', $adm).Replace('<APP_PASSWORD>', $app)
$env:MYSQL_PWD = $root
try {
  $sql | & $client.FullName --protocol=tcp -h 127.0.0.1 -P 3307 -u root
  $rc = $LASTEXITCODE
} finally { Remove-Item Env:\MYSQL_PWD -ErrorAction SilentlyContinue; $sql = $null; $root = $null; $adm = $null; $app = $null }
if ($rc -ne 0) { Stop-Here "root setup failed (exit $rc). Do NOT re-run; report the message." }
Write-Host 'PHASE C: schemas and accounts created' -ForegroundColor Green
# 3) approvals B+D: gate-open copies in %TEMP%, compiled over the repo classes (repo files untouched)
$work = Join-Path $env:TEMP ('jobridge_realdb_' + (Get-Date -Format 'yyyyMMddHHmmss'))
New-Item -ItemType Directory -Path "$work\src","$work\out" | Out-Null
$closed = 'private static boolean executionApproved() { return false; }'
$open   = 'private static boolean executionApproved() { return true; }'
foreach ($n in 'Qr','Staff') {
  $t = [IO.File]::ReadAllText("$repo\$cfg\${n}RealDbRunner.java")
  if (($t.Split(@($closed), [StringSplitOptions]::None).Count - 1) -ne 1) { Stop-Here "${n}: gate line not found exactly once" }
  [IO.File]::WriteAllText("$work\src\${n}RealDbRunner.java", $t.Replace($closed, $open), (New-Object Text.UTF8Encoding($false)))
}
& javac -encoding UTF-8 -cp $cp -d "$work\out" "$work\src\QrRealDbRunner.java" "$work\src\StaffRealDbRunner.java"
if ($LASTEXITCODE -ne 0) { Stop-Here 'javac failed' }
Write-Host 'Next: QR runner. Type the admin password, then APPLY, then GRANT, then the app password when asked.' -ForegroundColor Yellow
& java -cp "$work\out;$cp" jp.jobridge.attendance.config.QrRealDbRunner --qr-it 2>&1 | Tee-Object -FilePath "$work\qr.log"
if ($LASTEXITCODE -ne 0) { Stop-Here "QR runner did not PASS (log: $work\qr.log). Do NOT re-run; report the log." }
Write-Host 'Next: staff runner (same sequence).' -ForegroundColor Yellow
& java -cp "$work\out;$cp" jp.jobridge.attendance.config.StaffRealDbRunner --staff-it 2>&1 | Tee-Object -FilePath "$work\staff.log"
if ($LASTEXITCODE -ne 0) { Stop-Here "Staff runner did not PASS (log: $work\staff.log). Do NOT re-run; report the log." }
Remove-Item "$work\src","$work\out" -Recurse -Force
Write-Host "ALL PASS. Logs (no secrets): $work\qr.log, $work\staff.log" -ForegroundColor Green
