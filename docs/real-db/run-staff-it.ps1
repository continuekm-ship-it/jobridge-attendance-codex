# QR-IMPL08 launcher (12/22, after approval D). Run in the repo root in PowerShell 5.1 (non-admin), AFTER ".\mvnw.cmd -B test" has produced target\surefire-reports.
# Uses only the classpath Maven itself recorded; no download, no new tool. Passwords are typed into hidden prompts of the Java program only.
$ErrorActionPreference = 'Stop'
$xml = Get-ChildItem target\surefire-reports\TEST-*.xml | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $xml) { throw 'Run .\mvnw.cmd -B test first.' }
$cp = (Select-String -Path $xml.FullName -Pattern 'name="surefire.test.class.path" value="([^"]+)"' | Select-Object -First 1).Matches[0].Groups[1].Value
java -cp $cp jp.jobridge.attendance.config.StaffRealDbRunner --staff-it
