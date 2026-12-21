# DB-VIEW01 SCHOOL PC: READ-ONLY look at the DEDICATED MariaDB instance (127.0.0.1:3307, schema jobridge_attendance_local_it).
# Runs only the SELECT statements of view-school.sql (no hash/token/password columns are selected). Any non-SELECT word in the SQL file is refused.
# The shared school MariaDB (3306) is never used. The password is typed hidden, never saved, never pasted in chat. Do not paste the output in chat either.
# Run in PowerShell 5.1 (non-admin): powershell -NoProfile -ExecutionPolicy Bypass -File .\docs\real-db\view-school.ps1
param([string]$Sql = '')
$ErrorActionPreference = 'Stop'
if ($Sql -eq '') { $Sql = Join-Path $PSScriptRoot 'view-school.sql' }
$Mysql = 'C:\xampp\mysql\bin\mysql.exe'; $Port = 3307; $Db = 'jobridge_attendance_local_it'
function ReadSecret([string]$label) { $s = Read-Host $label -AsSecureString; $b = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($s); try { [Runtime.InteropServices.Marshal]::PtrToStringBSTR($b) } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($b) } }
function Listening { @(Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue).Count -gt 0 }
if (-not (Test-Path $Mysql)) { throw "NOT_FOUND: $Mysql" }
if (-not (Test-Path $Sql)) { throw "NOT_FOUND: $Sql" }
if (-not (Listening)) { throw 'NOT_RUNNING (start the dedicated instance first with the DB start button)' }
$text = Get-Content -Raw -Encoding UTF8 $Sql
if ($text -match '(?i)\b(insert|update|delete|drop|alter|create|grant|revoke|truncate|replace|rename|load|call|flush|shutdown|kill|outfile|dumpfile|handler|lock|unlock|prepare|execute|source|use)\b' -or $text -match '(?i)set\s+(global|password)') { throw 'NOT_SELECT_ONLY (the SQL file contains a word that is not allowed)' }
$r = ReadSecret 'Instance root password'
$env:MYSQL_PWD = $r
[Console]::OutputEncoding = [Text.Encoding]::UTF8
try {
  $path = (Resolve-Path $Sql).Path.Replace('\', '/')
  & $Mysql -h 127.0.0.1 -P $Port -u root --default-character-set=utf8mb4 -t '--init-command=SET SESSION TRANSACTION READ ONLY' $Db -e "source $path"
  if ($LASTEXITCODE -ne 0) { throw 'VIEW_FAILED (report the message; do not retry with other options)' }
} finally { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue; $r = $null }
Write-Host 'VIEW_DONE  (read only; nothing was changed)'
