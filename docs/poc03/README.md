# POC-03 MariaDB 技術検証

## 1. 目的

MariaDB接続、JdbcTemplate、CRUD、CHECK制約、
SQL厳格モード、トランザクションを検証する。

## 2. 検証済み環境

- Java 25
- Spring Boot 4.1.3
- MariaDB 10.4.32
- MariaDB Connector/J 3.5.11
- HikariCP 7.0.2
- InnoDB
- utf8mb4 / utf8mb4_general_ci

MariaDB 10.4.32は訓練校での開発検証専用とする。
正式運用環境のDB製品・バージョンは別途決定する。

## 3. DB再構築

1. MariaDBを起動する。
2. 許可された環境でsetup.sqlを実行する。
3. DB・テーブル定義を確認する。
4. 新規作成された空のPOC用テーブルであることを確認する。
5. seed.sqlを実行する。
6. 初期データ3件を確認する。

対象DB：jobridge_attendance_poc
対象テーブル：poc_users

既存DB・実データの削除は禁止する。

## 4. 接続設定

接続先：
jdbc:mariadb://127.0.0.1:3306/jobridge_attendance_poc

必要な環境変数：

- POC_DB_USERNAME
- POC_DB_PASSWORD

認証情報はローカル環境で設定する。
Git・ソースコード・手順書には記録しない。

## 5. 通常テスト

    mvnw.cmd clean test

期待結果：通常テスト1件成功。

## 6. DB結合テスト

    mvnw.cmd -Dtest=PocDatabaseIT,PocCrudIT test

期待結果：

- PocDatabaseIT：7件成功
- PocCrudIT：6件成功
- Failures：0
- Errors：0
- Skipped：0

## 7. JARビルド

    mvnw.cmd clean package

## 8. POC実行

    java -jar target\jobridge-attendance-0.1.0-SNAPSHOT.jar --spring.profiles.active=poc

以下を確認する。

- MariaDB接続成功
- 接続先DB名の一致
- SQL厳格モード有効
- CRUD検証成功
- CHECK制約による不正値拒否
- ロールバック成功
- 最終レコード数3件

確認後、Ctrl+Cで停止する。

## 9. 安全管理

- 架空データのみ使用する。
- POC専用DB以外では実行しない。
- 同時に別のDB更新処理を実行しない。
- 学校PCでは許可なくDB権限やサーバー設定を変更しない。
- ロールバック後もAUTO_INCREMENT値は進む場合がある。
- 検証専用Runnerを正式運用へ混入させない。
- POCブランチを無断でmainへ統合しない。

## 10. 検証状況

- 訓練校PC：POC-03検証完了
- 検証コード：b2b4a97
- 自宅PC：再現確認待ち
- DB専用ユーザー・権限分離：確認待ち
- 正式運用環境：未確認

関連管理ID：POC-03、ENV-09、CR-054、REV-16～18
