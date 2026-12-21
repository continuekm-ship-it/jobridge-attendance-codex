# QR-IMPL30 SCHOOL PC: a DEDICATED MariaDB 10.4.32 instance for the local-integration demo. It uses the school PC's XAMPP program files (read only) but its OWN data directory
# C:\dev\codex\mariadb-school\data and 127.0.0.1:3307. The shared school MariaDB (3306, classes) is never used, never stopped, never changed.
# Steps: init (one time: data directory + my.ini) -> start -> setup (one time: root password, dedicated schema, 2 accounts) -> ... -> stop.
# Run in PowerShell 5.1 (non-admin): powershell -NoProfile -ExecutionPolicy Bypass -File .\docs\real-db\school-iso.ps1 -Step init|start|setup|stop|status
# Passwords are typed hidden, never saved, never pasted in chat. Stop the instance ONLY with -Step stop (no Ctrl+C, no closing, no process kill).
param([Parameter(Mandatory=$true)][ValidateSet('init','start','setup','stop','status')][string]$Step)
$ErrorActionPreference = 'Stop'
$Xampp = 'C:\xampp\mysql'
$Mysqld = Join-Path $Xampp 'bin\mysqld.exe'; $Mysql = Join-Path $Xampp 'bin\mysql.exe'; $Admin = Join-Path $Xampp 'bin\mysqladmin.exe'; $Install = Join-Path $Xampp 'bin\mysql_install_db.exe'
$Base = 'C:\dev\codex\mariadb-school'; $Data = Join-Path $Base 'data'; $Ini = Join-Path $Base 'my.ini'; $Tmp = Join-Path $Base 'tmp'
$Port = 3307
function ReadSecret([string]$label) { $s = Read-Host $label -AsSecureString; $b = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($s); try { [Runtime.InteropServices.Marshal]::PtrToStringBSTR($b) } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($b) } }
function Quote([string]$v) { "'" + $v.Replace('\','\\').Replace("'","''") + "'" }
function Listening { @(Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue).Count -gt 0 }
function NeedFiles { foreach ($f in @($Mysqld,$Mysql,$Admin)) { if (-not (Test-Path $f)) { throw "NOT_FOUND: $f" } } }
function CheckVersion { $v = (& $Mysqld --version) -join ' '; if ($v -notmatch '10\.4\.32-MariaDB') { throw "UNEXPECTED_VERSION: $v (expected 10.4.32-MariaDB)" } }

switch ($Step) {
 'init' {
  NeedFiles; CheckVersion
  if (-not (Test-Path $Install)) { throw "NOT_FOUND: $Install (tell the assistant; another initialisation method is needed)" }
  if (Listening) { throw "PORT_IN_USE: $Port" }
  if (Test-Path $Data) { throw "ALREADY_INITIALIZED: $Data (do not re-run)" }
  New-Item -ItemType Directory -Path $Base -Force | Out-Null; New-Item -ItemType Directory -Path $Tmp -Force | Out-Null
  $b = $Base.Replace('\','/')
  $iniLines = @(
   '[client]', "port=$Port", 'default-character-set=utf8mb4',
   '[mysqld]', "port=$Port", 'bind-address=127.0.0.1', 'basedir=C:/xampp/mysql', "datadir=$b/data", "tmpdir=$b/tmp",
   "pid-file=$b/mariadb-school.pid", "log-error=$b/error.log",
   'character-set-server=utf8mb4', 'collation-server=utf8mb4_general_ci', "default-time-zone='+09:00'", 'innodb_lock_wait_timeout=2',
   'max_connections=30', 'innodb_buffer_pool_size=64M'
  )
  [IO.File]::WriteAllLines($Ini, [string[]]$iniLines, (New-Object System.Text.UTF8Encoding($false)))
  & $Install "--datadir=$Data"
  if ($LASTEXITCODE -ne 0 -or -not (Test-Path (Join-Path $Data 'mysql'))) { throw 'INIT_FAILED (report the message above; the folder C:\dev\codex\mariadb-school is ours and may be reported, not the school server)' }
  Write-Host "INIT_DONE  (next: -Step start)"
 }
 'start' {
  NeedFiles; CheckVersion
  if (-not (Test-Path $Ini) -or -not (Test-Path $Data)) { throw 'NOT_INITIALIZED (run -Step init first)' }
  if (Listening) { throw "ALREADY_LISTENING on $Port (do not start a second one)" }
  Start-Process -FilePath $Mysqld -ArgumentList "--defaults-file=$Ini","--standalone" -WindowStyle Minimized
  $ok = $false
  for ($i = 0; $i -lt 30; $i++) { Start-Sleep -Seconds 1; if (Listening) { $ok = $true; break } }
  if (-not $ok) { throw "START_FAILED (nothing listening on $Port after 30 s; see $Base\error.log, report the last lines)" }
  Write-Host "START_DONE  listening on 127.0.0.1:$Port"
 }
 'status' {
  Write-Host ("listening on {0}: {1}" -f $Port, (Listening))
  Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue | Select-Object LocalAddress,LocalPort,OwningProcess
 }
 'setup' {
  NeedFiles
  if (-not (Listening)) { throw 'NOT_RUNNING (run -Step start first)' }
  $info = & $Mysql -h 127.0.0.1 -P $Port -u root -N -B -e "SELECT VERSION(), @@port, @@datadir, @@bind_address" 2>&1
  if ($LASTEXITCODE -ne 0) { throw "ROOT_LOGIN_FAILED (the setup step is already done, or something else listens on $Port): $info" }
  Write-Host "SERVER: $info"
  $norm = ("$info" -replace '\\\\', '\')
  if ($norm -notmatch '^10\.4\.32-MariaDB\s+3307\s+C:\\dev\\codex\\mariadb-school\\data\\\s+127\.0\.0\.1') { throw 'UNEXPECTED_SERVER (expected 10.4.32-MariaDB, 3307, C:\dev\codex\mariadb-school\data\, 127.0.0.1)' }
  $exists = & $Mysql -h 127.0.0.1 -P $Port -u root -N -B -e "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='jobridge_attendance_local_it'"
  $users = & $Mysql -h 127.0.0.1 -P $Port -u root -N -B -e "SELECT COUNT(*) FROM mysql.user WHERE user IN ('jobridge_local_it_admin','jobridge_local_it_app')"
  if ("$exists" -ne '0' -or "$users" -ne '0') { throw 'ALREADY_EXISTS (do not re-run, ask first)' }
  $typed = Read-Host 'Type APPROVE SCHOOL ISOLATED LOCAL_IT ROOT SETUP to set the instance root password and create the schema and 2 accounts'
  if ($typed -cne 'APPROVE SCHOOL ISOLATED LOCAL_IT ROOT SETUP') { throw 'NOT_APPROVED' }
  $r = ReadSecret 'NEW instance root password'; $r2 = ReadSecret 'NEW instance root password (again)'
  if ($r -cne $r2 -or $r.Length -lt 12) { throw 'ROOT_PASSWORD_MISMATCH_OR_SHORT (12+ chars)' }
  $a = ReadSecret 'NEW setup-account password'; $a2 = ReadSecret 'NEW setup-account password (again)'
  if ($a -cne $a2 -or $a.Length -lt 12 -or $a -ceq $r) { throw 'SETUP_PASSWORD_MISMATCH_SHORT_OR_SAME (12+ chars, different from the root password)' }
  $p = ReadSecret 'NEW app-account password'; $p2 = ReadSecret 'NEW app-account password (again)'
  if ($p -cne $p2 -or $p.Length -lt 12 -or $p -ceq $a -or $p -ceq $r) { throw 'APP_PASSWORD_MISMATCH_SHORT_OR_SAME (12+ chars, different from the other two)' }
  $sql = @"
DROP USER IF EXISTS 'root'@'127.0.0.1';
DROP USER IF EXISTS 'root'@'::1';
DROP USER IF EXISTS ''@'localhost';
DROP DATABASE IF EXISTS test;
CREATE DATABASE jobridge_attendance_local_it CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
CREATE USER 'jobridge_local_it_admin'@'localhost' IDENTIFIED BY $(Quote $a);
CREATE USER 'jobridge_local_it_app'@'localhost' IDENTIFIED BY $(Quote $p);
GRANT CREATE, ALTER, DROP, INDEX, REFERENCES, TRIGGER, SELECT, INSERT, UPDATE, DELETE ON jobridge_attendance_local_it.* TO 'jobridge_local_it_admin'@'localhost' WITH GRANT OPTION;
ALTER USER 'root'@'localhost' IDENTIFIED BY $(Quote $r);
FLUSH PRIVILEGES;
"@
  $sql | & $Mysql -h 127.0.0.1 -P $Port -u root
  if ($LASTEXITCODE -ne 0) { throw 'SETUP_SQL_FAILED (do not retry; report the message)' }
  $r = $null; $r2 = $null; $a = $null; $a2 = $null; $p = $null; $p2 = $null; $sql = $null
  Write-Host 'ISO_SETUP_DONE  (next: .\docs\real-db\run-local-it-provision.ps1 -Mode --local-it-provision -Environment school-isolated)'
 }
 'stop' {
  NeedFiles
  if (-not (Listening)) { Write-Host 'ALREADY_STOPPED'; return }
  $r = ReadSecret 'Instance root password'
  $env:MYSQL_PWD = $r
  try { & $Admin -h 127.0.0.1 -P $Port -u root shutdown } finally { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue; $r = $null }
  $gone = $false
  for ($i = 0; $i -lt 30; $i++) { Start-Sleep -Seconds 1; if (-not (Listening)) { $gone = $true; break } }
  if (-not $gone) { throw 'STOP_NOT_CONFIRMED (still listening after 30 s; report, do not kill)' }
  Write-Host 'STOP_DONE'
 }
}
