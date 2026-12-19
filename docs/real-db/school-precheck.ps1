# QR-IMPL27 school PC read-only pre-check (no changes, no passwords of ours). Run in PowerShell 5.1 in the repo folder.
param([string]$Mysql = 'C:\xampp\mysql\bin\mysql.exe')
Write-Host '--- java / maven / git'; java -version 2>&1 | Select-Object -First 2; if (Test-Path .\mvnw.cmd) { Write-Host 'mvnw.cmd: found' } else { Write-Host 'mvnw.cmd: MISSING' }
Write-Host '--- PowerShell'; $PSVersionTable.PSVersion.ToString(); Write-Host ('ExecutionPolicy(Process-bypass used by us): ' + (Get-ExecutionPolicy))
Write-Host '--- ports'; foreach ($p in 3306, 8080) { $c = Get-NetTCPConnection -LocalPort $p -State Listen -ErrorAction SilentlyContinue; Write-Host ("port ${p}: " + $(if ($c) { 'LISTENING' } else { 'free' })) }
Write-Host '--- XAMPP MariaDB (read-only)'
if (-not (Test-Path $Mysql)) { Write-Host "mysql.exe not found: $Mysql" } else {
  & $Mysql -h 127.0.0.1 -P 3306 -u root -N -B -e "SELECT CONCAT('version=',VERSION(),' port=',@@port,' datadir=',@@datadir); SELECT CONCAT('local_it schema present=',COUNT(*)) FROM information_schema.schemata WHERE schema_name='jobridge_attendance_local_it'; SELECT CONCAT('local_it accounts present=',COUNT(*)) FROM mysql.user WHERE user LIKE 'jobridge_local_it_%'; SELECT CONCAT('other schemas: ',GROUP_CONCAT(schema_name)) FROM information_schema.schemata WHERE schema_name NOT IN ('information_schema','mysql','performance_schema','phpmyadmin','test','sys')" 2>&1 }
Write-Host '--- reader check: click the box below, scan any barcode; the text should appear and the window closes on Enter.'
$t = Read-Host 'Scan now (text will be shown; use any non-secret barcode)'
Write-Host ("READ: length=" + $t.Length)
