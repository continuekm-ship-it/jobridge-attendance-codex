# POC-04 Flyway技術検証

## 状態

2026-12-05 技術検証完了・FW-D01〜D18承認、Flyway正式採用。
検証対象コミット: `47f80c5` (`feature/poc04-flyway`)。
本番環境の安全性保証、mainへの統合、正式設計書への反映は別工程。

## 検証環境

- 自宅: Windows、Java 25.0.4.1、Spring Boot 4.1.3、MariaDB 10.11.19、Connector/J 3.5.11、Flyway Core/MySQL 12.4.0。
- 学校: 依存関係取得・DBなし通常テストのみ。FlywayによるDB変更なし。
- 自宅DBは127.0.0.1:3306。架空データのみ。

## ファイル

- `migration/V001__create_poc_table.sql`: 初期テーブル。
- `migration/V002__add_poc_column.sql`: status追加。
- [検証結果](RESULTS.md)
- [再現手順](REPRODUCTION.md)
- [承認済み設計方針](DECISIONS.md)

## 安全管理

通常設定は `spring.flyway.enabled=false`、`spring.flyway.clean-disabled=true`、`spring.sql.init.mode=never`。
移行は専用DB・専用アカウントで明示的に実行する。rootでアプリを動かさない。
検証用SQLを正式運用DBに適用しない。clean、履歴の直接編集、適用済みSQLの変更は禁止。
異常系V003/V004は一時フォルダ限定。通常のmigrationフォルダに追加しない。
認証情報はGit、コマンド引数、報告ログに記載しない。

## 検証上の制約

- 学校PCではDB構造を変更しない。
- 既存のPOC-03専用DBを変更しない。
- 正式運用DBには接続しない。

関連管理ID: POC-04、ENV-09、CR-054。
