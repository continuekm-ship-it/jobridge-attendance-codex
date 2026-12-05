# POC-04 再現手順

## 1. 前提と停止条件

自宅PCの架空データ専用環境のみ。既存の成功DBを初期状態に戻す操作は行わない。初回から再現する場合は管理者が別途空の専用DBを準備し、以下の固定名との対応をレビューしてから実施する。以下の固定名は今回の実績環境であり、現在は正常系002、異常系003まで適用済み。初回手順をそのまま再実行しない。

| 用途 | DB | アカウント（localhost） |
|---|---|---|
| 正常系 | jobridge_attendance_flyway_poc | jobridge_flyway_poc |
| 異常系 | jobridge_attendance_flyway_fail_poc | jobridge_flyway_fail |

管理者が空DB、utf8mb4/utf8mb4_general_ci、専用アカウントの設定を確認する。権限は対象DBのみの SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER。DROP、GRANT OPTION、グローバル操作権限は付与しない。DB単位GRANTの名前に含むアンダースコアはワイルドカードにならないようエスケープする。パスワードは個別生成・安全に保管し、プレースホルダーを実行しない。既存アカウントやDBの再作成、権限変更は本手順の対象外。

`netstat -ano | findstr :3306` で127.0.0.1の待受を確認。管理者による権限確認と専用アカウントによる他DBアクセス拒否を確認。異常時は中断する。

## 2. ビルドと認証情報

PowerShell、リポジトリ直下、feature/poc04-flywayで実施。

```powershell
git status
.\mvnw.cmd clean package
```

通常テスト1件成功、JAR生成を確認。認証情報は対象の専用ユーザーに合わせて以下のように設定する（正常系の例）。

```powershell
$env:SPRING_FLYWAY_USER = 'jobridge_flyway_poc'
$secure = Read-Host 'Flyway POC DB Password' -AsSecureString
$env:SPRING_FLYWAY_PASSWORD = [System.Net.NetworkCredential]::new('', $secure).Password
Remove-Variable secure
```

## 3. 移行実行の共通手順

以下は検証時のJAR起動条件を再利用するための関数案。関数化した形自体は未実機検証。対象のDB、ユーザー、SQL配置先、適用上限を実行前に確認する。正式運用には流用しない。

```powershell
function Invoke-PocMigration {
    param([string]$Db, [string]$Location, [int]$Target)
    $allowed = @{
        jobridge_attendance_flyway_poc = 'jobridge_flyway_poc'
        jobridge_attendance_flyway_fail_poc = 'jobridge_flyway_fail'
    }
    if (-not $allowed.ContainsKey($Db) -or
        $env:SPRING_FLYWAY_USER -ne $allowed[$Db] -or
        -not $env:SPRING_FLYWAY_PASSWORD -or
        -not (Test-Path -LiteralPath $Location -PathType Container) -or
        $Target -lt 1 -or $Target -gt 3 -or
        ($Db -eq 'jobridge_attendance_flyway_poc' -and $Target -gt 2)) {
        throw 'PRECONDITION FAILED'
    }
    java -jar target\jobridge-attendance-0.1.0-SNAPSHOT.jar `
      --spring.profiles.active=poc-flyway `
      --spring.main.web-application-type=none `
      --spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration `
      --spring.flyway.enabled=true `
      "--spring.flyway.url=jdbc:mariadb://127.0.0.1:3306/$Db" `
      "--spring.flyway.locations=filesystem:$Location" `
      "--spring.flyway.target=$Target" `
      --spring.flyway.create-schemas=false `
      --spring.flyway.clean-disabled=true `
      --spring.flyway.baseline-on-migrate=false `
      --spring.flyway.validate-on-migrate=true `
      --spring.flyway.fail-on-missing-locations=true `
      --spring.sql.init.mode=never
    Write-Host "EXIT CODE: $LASTEXITCODE"
}
```

正常系の空DBでのみ、Locationをdocs/poc04/migrationとしてtarget=1、1、2の順に実施。初回適用、重複なし、追加適用を確認する。チェックサム試験はV001/V002を新規TEMPフォルダにコピーし、コピーしたV001の末尾にコメントを追加してtarget=2で実行。不一致で終了1を確認後、元の配置先で終了0を確認する。Git管理下のSQLは変更しない。

照会用SQL（各DBの専用アカウントで実行）:

```sql
SELECT CURRENT_USER(), DATABASE();
SHOW TABLES;
SHOW CREATE TABLE poc_flyway_users\G
SELECT installed_rank, version, checksum, success
FROM flyway_schema_history ORDER BY installed_rank;
```

## 4. 異常系・復旧の再現

空の異常系DBと専用ユーザーに切り替え、V001/V002を新規TEMPフォルダへコピーしてtarget=2を適用。次のSQLを一時フォルダだけに V003__failure_test.sql として作成する。

```sql
-- POC-04: Intentional migration failure

CREATE TABLE poc_failure_before (
    id BIGINT NOT NULL PRIMARY KEY
) ENGINE=InnoDB;

ALTER TABLE poc_nonexistent_table
    ADD COLUMN test_value INT;

CREATE TABLE poc_failure_after (
    id BIGINT NOT NULL PRIMARY KEY
) ENGINE=InnoDB;
```

target=3で1146、終了1を確認。先行CREATE残存、後続CREATE未実行、003 success=0を確認。再実行は検証エラーで拒否されることを確認。

復旧は管理者の明示承認のもと、異常系DBの残存テーブルがidのみで0件であることを確認し、そのテーブルだけを削除する（正式運用の一般的な復旧手順ではない）。履歴は直接編集しない。

repairはJAR内のBOOT-INF/libを別の新規TEMPフォルダに展開し、Java APIを使用した。V001/V002のSHA-256が元ファイルと一致し、V003を含む同じ配置先であることを確認。専用ユーザー・固定URL・cleanDisabled(true)・createSchemas(false)・baselineOnMigrate(false)を指定して `Flyway.configure().dataSource(url,user,password).locations(location).cleanDisabled(true).createSchemas(false).baselineOnMigrate(false).load().repair()` を明示実行する。実機ではJava 25ソースファイル直接実行と展開したライブラリのクラスパスを使用。repairは失敗履歴以外も変更し得るため、前後の履歴比較が必須。001/002維持、003のみ除去を確認。

失敗した未成功のV003だけを修正する。上記SQLの `ALTER TABLE poc_nonexistent_table` を `ALTER TABLE poc_failure_before` に変更し、先頭コメントを `-- POC-04: Corrected migration` に変更。target=3を実行し、003 success=1、test_value、後続テーブルを確認する。

## 5. 安全性試験の再現条件

- 認証情報未設定: 接続拒否1045、終了1を確認。権限変更は不要。
- 誤接続: 異常系ユーザーで正常系DBを指定した検証時のJAR起動（target=2、正常SQLのみ）で1044、終了1。共通関数は意図的にこの組合せを拒否するため使用しない。DB権限を事前確認し、通常の再現では読取専用の接続拒否確認を優先する。
- 自動移行防止: 異常系TEMPにV004__unexpected_migration.sqlを追加（CREATE TABLE poc_unexpected_migration (id BIGINT NOT NULL PRIMARY KEY) ENGINE=InnoDB;）。検証時は共通起動条件からenabled=trueの指定を除き、target=4で実行。SPRING_FLYWAY_ENABLEDが未設定であること、通常設定でenabled=falseであることを確認。終了0、V004未適用、テーブル4件維持。
- clean禁止: 実績は異常系専用DBでJava APIのcleanDisabled(true)と実行直前のisCleanDisabled()を確認したうえでclean呼び出しが拒否されたもの。DROP権限なしも事前確認済み。再現時に禁止設定を解除しない。既存DBに対するcleanの再試行は不要。

## 6. 終了確認

正常系002・異常系003の履歴とテーブル構成、POC-03の初期3件をRESULTS.mdと比較する。認証情報を現PowerShellから解除し、Git差分を確認。

```powershell
Remove-Item Env:SPRING_FLYWAY_USER, Env:SPRING_FLYWAY_PASSWORD -ErrorAction SilentlyContinue
Remove-Item Env:POC_DB_USERNAME, Env:POC_DB_PASSWORD -ErrorAction SilentlyContinue
git status
git diff HEAD --check
```

一時ファイルは検証記録の保存後に、今回作成したTEMPフォルダと確認したうえで個別に削除する。既存DBやアカウントは削除しない。不要な管理者接続を終了し、DBを使わない場合はXAMPPで停止する。
