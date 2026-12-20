# QR-IMPL29 (home PC, local_it entry running on 127.0.0.1:8080). Web-side checks only: login lock-out and a timed soak. PowerShell 5.1, non-admin.
#   -Mode Lockout : 5 wrong passwords for one login id, then the CORRECT password must be refused (locked) - the account is locked for about 5 minutes.
#   -Mode Soak    : log in, GET /dashboard every 5 s for -Minutes (default 30), re-login when the session has expired (expected about every 10 minutes), print a summary.
# Passwords are typed into hidden prompts only; nothing is saved or printed. Wrong passwords used for the lock-out test are fixed dummy text.
param([Parameter(Mandatory=$true)][ValidateSet('Lockout','Soak')][string]$Mode, [string]$LoginId, [int]$Minutes = 30)
$ErrorActionPreference = 'Stop'
$base = 'http://127.0.0.1:8080'
if (-not $LoginId) { $LoginId = Read-Host 'Login ID' }
function Get-Plain([string]$label) { $s = Read-Host $label -AsSecureString; $b = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($s); try { [Runtime.InteropServices.Marshal]::PtrToStringBSTR($b) } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($b) } }
# Returns the HTTP status and Location of a request without following redirects.
function Send([string]$method, [string]$path, $body, $session) {
  $p = @{ Uri = "$base$path"; Method = $method; WebSession = $session; UseBasicParsing = $true; MaximumRedirection = 0; ErrorAction = 'Stop' }
  if ($body) { $p.Body = $body; $p.ContentType = 'application/x-www-form-urlencoded' }
  try { $r = Invoke-WebRequest @p; return [pscustomobject]@{ Status = [int]$r.StatusCode; Location = $null; Content = $r.Content } }
  catch {
    $resp = $_.Exception.Response
    if ($resp) { $loc = $null; try { $loc = $resp.Headers['Location'] } catch { }; return [pscustomobject]@{ Status = [int]$resp.StatusCode; Location = $loc; Content = '' } }
    throw
  }
}
function New-Session { New-Object Microsoft.PowerShell.Commands.WebRequestSession }
function Try-Login($session, [string]$id, [string]$pw) {
  $page = Send 'GET' '/login' $null $session
  if ($page.Status -ne 200) { throw "LOGIN_PAGE_UNEXPECTED status=$($page.Status)" }
  $m = [regex]::Match($page.Content, 'name="_csrf"[^>]*value="([^"]+)"|value="([^"]+)"[^>]*name="_csrf"')
  if (-not $m.Success) { throw 'CSRF_FIELD_NOT_FOUND' }
  $csrf = if ($m.Groups[1].Success) { $m.Groups[1].Value } else { $m.Groups[2].Value }
  $body = 'loginId=' + [uri]::EscapeDataString($id) + '&password=' + [uri]::EscapeDataString($pw) + '&_csrf=' + [uri]::EscapeDataString($csrf)
  $res = Send 'POST' '/login' $body $session
  # Success = the session can open /session/status (200). The redirect target of the POST is not relied on.
  $ok = $false
  if ($res.Status -ge 300 -and $res.Status -lt 400) { $chk = Send 'GET' '/session/status' $null $session; $ok = ($chk.Status -eq 200) }
  return [pscustomobject]@{ Status = $res.Status; Location = $res.Location; Success = $ok }
}
if ($Mode -eq 'Lockout') {
  Write-Host "LOCKOUT TEST for login id '$LoginId' (the account will be locked for about 5 minutes)"
  $wrong = 'Wrong-Password-For-Lockout-Test-1!'
  for ($i = 1; $i -le 5; $i++) { $r = Try-Login (New-Session) $LoginId $wrong; Write-Host ("wrong attempt $i -> status " + $r.Status + " success=" + $r.Success) }
  $right = Get-Plain 'CORRECT login password (expected to be REFUSED because of the lock)'
  $r = Try-Login (New-Session) $LoginId $right; $right = $null
  Write-Host ("correct password during lock -> status " + $r.Status + " success=" + $r.Success)
  if (-not $r.Success) { Write-Host 'LOCKOUT_RESULT=PASS (correct password refused while locked). Wait 5+ minutes, then run -Mode Soak or log in normally.' } else { Write-Host 'LOCKOUT_RESULT=FAIL (the correct password was accepted after 5 failures)' }
}
else {
  $pw = Get-Plain 'Login password'
  $session = New-Session
  $r = Try-Login $session $LoginId $pw
  if (-not $r.Success) { $pw = $null; throw "FIRST_LOGIN_FAILED status=$($r.Status) (locked? wait 5 minutes)" }
  $end = (Get-Date).AddMinutes($Minutes); $lat = New-Object System.Collections.Generic.List[double]; $codes = @{}; $relogins = 0; $errors = 0; $n = 0
  Write-Host ("SOAK start " + (Get-Date -Format 'HH:mm:ss') + " for $Minutes minutes (dashboard every 5 s). Leave this window open; do not press Ctrl+C.")
  while ((Get-Date) -lt $end) {
    $sw = [Diagnostics.Stopwatch]::StartNew()
    try {
      $res = Send 'GET' '/dashboard' $null $session; $sw.Stop(); $n++
      if ($res.Status -ge 300 -and $res.Status -lt 400) {          # session expired (designed: 10 min idle, polling does not extend)
        $key = 'expired->' + $res.Status; $codes[$key] = 1 + [int]$codes[$key]
        $session = New-Session; $r = Try-Login $session $LoginId $pw
        if ($r.Success) { $relogins++ } else { $errors++; Write-Host ('re-login failed status=' + $r.Status) }
      } else { $lat.Add($sw.Elapsed.TotalMilliseconds); $k = [string]$res.Status; $codes[$k] = 1 + [int]$codes[$k]; if ($res.Status -ge 500) { $errors++ } }
    } catch { $sw.Stop(); $errors++; $codes['exception'] = 1 + [int]$codes['exception'] }
    if ($n % 60 -eq 0) { Write-Host ((Get-Date -Format 'HH:mm:ss') + " requests=$n errors=$errors relogins=$relogins") }
    Start-Sleep -Seconds 5
  }
  $pw = $null
  $s = $lat | Sort-Object
  function Pct($a, $p) { if ($a.Count -eq 0) { return 'n/a' } ; [math]::Round($a[[math]::Min($a.Count - 1, [int][math]::Floor($a.Count * $p))], 0) }
  Write-Host ('SOAK_SUMMARY requests=' + $n + ' ok_samples=' + $lat.Count + ' errors=' + $errors + ' relogins=' + $relogins)
  Write-Host ('status counts: ' + (($codes.GetEnumerator() | Sort-Object Name | ForEach-Object { $_.Name + '=' + $_.Value }) -join ', '))
  Write-Host ('latency ms: p50=' + (Pct $s 0.5) + ' p95=' + (Pct $s 0.95) + ' max=' + $(if ($s.Count) { [math]::Round($s[-1], 0) } else { 'n/a' }))
  if ($errors -eq 0) { Write-Host 'SOAK_RESULT=PASS' } else { Write-Host 'SOAK_RESULT=CHECK (errors above)' }
}
