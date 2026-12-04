# POC-04 Flyway技術検証

## 1. 検証目的

MariaDBのDB構造をバージョン管理されたSQLで
構築・変更できることを検証する。

## 2. 検証環境

- Java 25
- Spring Boot 4.1.3
- Flyway Core 12.4.0
- Flyway MySQL 12.4.0
- MariaDB Connector/J 3.5.11

## 3. 専用環境候補

- DB: jobridge_attendance_flyway_poc
- Profile: poc-flyway
- Account: jobridge_flyway_poc

## 4. マイグレーションSQL

- V001: 初期テーブル構築
- V002: statusカラム追加

SQLはdocs/poc04/migrationに配置する。
通常の自動実行対象とは分離する。

## 5. 自宅PCでの検証予定

1. 専用DBと専用権限を準備する。
2. 接続先と安全設定を確認する。
3. V001を適用する。
4. 再実行時に重複適用されないことを確認する。
5. V002を追加適用する。
6. 移行履歴とテーブル定義を確認する。
7. チェックサム変更の検出を確認する。
8. 移行失敗時の動作を確認する。

具体的な実行設定は安全性確認後に決定する。

## 6. 安全管理

- 学校PCではDB構造を変更しない。
- 既存POC-03のDBを変更しない。
- 正式運用DBに接続しない。
- Flywayのclean操作は禁止する。
- 認証情報はGitに登録しない。
- 架空データのみ使用する。

## 7. 検証状況

- 依存関係取得: 合格
- DBなし通常テスト: 1件合格
- MariaDB実接続: 未検証
- マイグレーション実行: 未検証
- 正式採用: 未決定

関連管理ID: POC-04, ENV-09, CR-054
