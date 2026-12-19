# QR-IMPL23 helper for the local-integration real-DB preparation (approval A given 12/19). PowerShell 5.1, non-admin, repo root.
# Usage: powershell -NoProfile -ExecutionPolicy Bypass -File .\localit-1219.ps1 -Step start-db | root-setup | stop-db
# Targets only 127.0.0.1:3307. Based on the proven appit-1218.ps1. No secret is printed or stored (root-setup writes a short-lived temp file that is deleted at once).
param([Parameter(Mandatory = $true)][ValidateSet('start-db', 'root-setup', 'stop-db')][string]$Step)
$ErrorActionPreference = 'Stop'
$base = 'C:\dev\codex\mariadb-isolated'
function Find-One($filter, $pattern) {
    $f = @(Get-ChildItem -Path $base -Recurse -Filter $filter -File -ErrorAction SilentlyContinue | Where-Object { $_.FullName -notmatch '(?i)backup' -and $_.FullName -match $pattern })
    if ($f.Count -ne 1) { Write-Host "STOP: expected exactly one $filter, found $($f.Count)"; $f | ForEach-Object { Write-Host $_.FullName }; throw 'AMBIGUOUS' }
    return $f[0].FullName
}
function Port-Open { return [bool](Get-NetTCPConnection -LocalPort 3307 -State Listen -ErrorAction SilentlyContinue) }
$bin = Split-Path (Find-One 'mariadbd.exe' '\\bin\\') -Parent

if ($Step -eq 'start-db') {
    if (Port-Open) { throw 'STOP: port 3307 is already in use' }
    if (Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue) { throw 'STOP: port 8080 is in use' }
    $ini = Find-One 'my.ini' '\\mariadb-isolated\\config\\my\.ini$'
    Write-Host "mariadbd: $bin\mariadbd.exe"; Write-Host "my.ini  : $ini"
    Start-Process -FilePath "$bin\mariadbd.exe" -ArgumentList "--defaults-file=`"$ini`"", '--console'
    for ($i = 0; $i -lt 60; $i++) { if (Port-Open) { break }; Start-Sleep -Seconds 1 }
    if (-not (Port-Open)) { throw 'STOP: DB did not start in 60 s (look at the DB window, do not close it with Ctrl+C)' }
    Write-Host 'DB_STARTED (leave the new DB window open; never press Ctrl+C in it)'
    return
}
if ($Step -eq 'stop-db') {
    & "$bin\mariadb-admin.exe" --protocol=tcp -h 127.0.0.1 -P 3307 -u root -p shutdown
    for ($i = 0; $i -lt 30; $i++) { if (-not (Port-Open)) { break }; Start-Sleep -Seconds 1 }
    if (Port-Open) { throw 'STOP: port 3307 is still open' }
    Write-Host 'DB_STOPPED'
    return
}
if (-not (Port-Open)) { throw 'STOP: the DB is not running (run -Step start-db first)' }
if ($Step -eq 'root-setup') {
    $sqlFile = 'docs\real-db\local_it_root_setup_draft.sql'
    if (-not (Test-Path $sqlFile)) { throw 'STOP: run this in the repo root after applying QR-IMPL23' }
    function Read-Throwaway($label) {
        $s = Read-Host -Prompt $label -AsSecureString
        $p = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($s))
        if ($p -notmatch '^[A-Za-z0-9_-]{12,64}$') { throw 'STOP: use 12-64 letters/digits/_/- (a throw-away value)' }
        return $p
    }
    $adm = Read-Throwaway 'NEW setup-account password (throw-away, remember it: the next steps ask again)'
    $app = Read-Throwaway 'NEW app-account password (throw-away, different from the setup one, remember it)'
    if ($adm -eq $app) { throw 'STOP: the two passwords must differ' }
    $sql = (Get-Content -Raw -Encoding UTF8 $sqlFile).Replace('<ADMIN_PASSWORD>', $adm).Replace('<APP_PASSWORD>', $app)
    $tmp = 'C:\dev\codex\localit_tmp_root_setup.sql'
    try {
        [IO.File]::WriteAllText($tmp, $sql, (New-Object Text.UTF8Encoding($false)))
        $client = if (Test-Path "$bin\mariadb.exe") { "$bin\mariadb.exe" } else { "$bin\mysql.exe" }
        & $client --protocol=tcp -h 127.0.0.1 -P 3307 -u root -p -e "source $tmp"
        if ($LASTEXITCODE -ne 0) { throw "STOP: root setup failed (exit $LASTEXITCODE); do not retry, report the message" }
        Write-Host 'ROOT_SETUP_DONE (schema jobridge_attendance_local_it, 2 accounts)'
    } finally { if (Test-Path $tmp) { Remove-Item -LiteralPath $tmp -Force }; $sql = $null; $adm = $null; $app = $null }
    return
}
