# QR-IMPL27 school PC: one-time creation of the dedicated schema + 2 accounts in the XAMPP MariaDB (127.0.0.1:3306) as root. Needs the individual approval AND the school's permission.
# Run in PowerShell 5.1 (non-admin) with XAMPP MySQL started in the XAMPP control panel. Passwords are typed hidden, never saved, never pasted in chat.
# Only the dedicated schema jobridge_attendance_local_it and the accounts jobridge_local_it_admin / jobridge_local_it_app are created. Nothing else is touched.
param([string]$Mysql = 'C:\xampp\mysql\bin\mysql.exe')
$ErrorActionPreference = 'Stop'
if (-not (Test-Path $Mysql)) { throw "mysql.exe not found: $Mysql" }
function ReadSecret([string]$label) { $s = Read-Host $label -AsSecureString; $b = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($s); try { [Runtime.InteropServices.Marshal]::PtrToStringBSTR($b) } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($b) } }
function Quote([string]$v) { "'" + $v.Replace('\','\\').Replace("'","''") + "'" }
$info = & $Mysql -h 127.0.0.1 -P 3306 -u root -N -B -e "SELECT VERSION(), @@port, @@datadir" 2>&1
if ($LASTEXITCODE -ne 0) { throw "ROOT_LOGIN_FAILED (XAMPP root normally has an empty password; if the school set one, set MYSQL_PWD for this window only: `$env:MYSQL_PWD = typed)" }
Write-Host "SERVER: $info"
$infoNorm = ("$info" -replace '\\\\', '\')
if ($infoNorm -notmatch '^10\.4\.32-MariaDB\s+3306\s+C:\\xampp\\mysql\\data\\') { throw 'UNEXPECTED_SERVER (expected 10.4.32-MariaDB, 3306, C:\xampp\mysql\data\)' }
$exists = & $Mysql -h 127.0.0.1 -P 3306 -u root -N -B -e "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='jobridge_attendance_local_it'"
$users = & $Mysql -h 127.0.0.1 -P 3306 -u root -N -B -e "SELECT COUNT(*) FROM mysql.user WHERE user IN ('jobridge_local_it_admin','jobridge_local_it_app')"
if ("$exists" -ne '0' -or "$users" -ne '0') { throw 'ALREADY_EXISTS (schema or accounts present; do not re-run, ask first)' }
$typed = Read-Host 'Type APPROVE SCHOOL LOCAL_IT ROOT SETUP to create the schema and 2 accounts'
if ($typed -cne 'APPROVE SCHOOL LOCAL_IT ROOT SETUP') { throw 'NOT_APPROVED' }
$a = ReadSecret 'NEW setup-account password'; $a2 = ReadSecret 'NEW setup-account password (again)'
if ($a -cne $a2 -or $a.Length -lt 12) { throw 'SETUP_PASSWORD_MISMATCH_OR_SHORT (12+ chars)' }
$p = ReadSecret 'NEW app-account password'; $p2 = ReadSecret 'NEW app-account password (again)'
if ($p -cne $p2 -or $p.Length -lt 12 -or $p -ceq $a) { throw 'APP_PASSWORD_MISMATCH_SHORT_OR_SAME (12+ chars, different from the setup password)' }
$sql = @"
CREATE DATABASE jobridge_attendance_local_it CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
CREATE USER 'jobridge_local_it_admin'@'localhost' IDENTIFIED BY $(Quote $a);
CREATE USER 'jobridge_local_it_app'@'localhost' IDENTIFIED BY $(Quote $p);
GRANT CREATE, ALTER, DROP, INDEX, REFERENCES, TRIGGER, SELECT, INSERT, UPDATE, DELETE ON jobridge_attendance_local_it.* TO 'jobridge_local_it_admin'@'localhost' WITH GRANT OPTION;
"@
$sql | & $Mysql -h 127.0.0.1 -P 3306 -u root
if ($LASTEXITCODE -ne 0) { throw 'SETUP_SQL_FAILED (do not retry; report the message)' }
$a = $null; $a2 = $null; $p = $null; $p2 = $null; $sql = $null
Write-Host 'SCHOOL_ROOT_SETUP_DONE  (next: .\docs\real-db\run-local-it-provision.ps1 -Mode --local-it-provision -Environment school)'
