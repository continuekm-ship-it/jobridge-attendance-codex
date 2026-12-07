# IMP-01C verification plan — C-02A final review candidate

2026-12-07 JST. 基準: feature/impl-01-foundation / 1f2cf69b8015712a184c40848d0a3344ea575233。専用リポジトリ continuekm-ship-it/jobridge-attendance-codex、訓練校PC C:\dev\codex\jobridge-attendance-codex、非管理者PowerShell、Codexなし。AGENTS.md Ver0.3、IMPLEMENTATION_SPEC / TEST_SPEC R1、FW-D01〜18、DB-SAFE-01、C-D01〜20、CA-F01〜15、CA-AC01〜20。C-02A一括承認済み。C-02B以降の操作は未承認。本文は正式管理資料の代替ではない。

## 実績（提出ログに基づく）
- GIT-PUSH02: 11項目ユーザー承認、HEAD/remote/tracking一致、main維持。B3最終14合格1条件付き（Failsafe未取得・未実行）。
- PRE01: 25/25、承認8/8、依存JAR/POM14/14、API読取成功、60.95秒。
- R01: 8ファイル配置（既存4、新規4）、対象外21/21、46.98秒。接続固定拒否維持。
- R02: 2026-12-07 11:55:15 JST、Maven14.645秒、外側16.69秒、全63.65秒、終了0。JUnit120成功、失敗/エラー/skip各0、IT0。JAR 26216799 bytes、B34A29AB5AAE0AA0EDE7EF3F8B1070AB11DA0B6B7E1594CA8D56EFC944BBD57C。
- R03: 新規4ファイル、対象外29/29、50.08秒。移行固定拒否。ResourceProvider未実装。
- R04: IT1ファイル更新、対象外32/32、48.66秒。32メソッド、固定拒否2箇所、実行0。SHA256 15D1DFD19FFAE098AED47531C5BF885E91137BACC46C76B8040195C44027CD1A。
- R05: 2026-12-07 12:21:24 JST、Maven15.068秒、外側16.95秒、全64.28秒、終了0。Java25.0.3、本体8/試験9ソースコンパイル。JUnit158（Clock1、Config51、Validator28、Factory11、Session27、MigrationTool7、MigrationValidator31、Application2）、失敗/エラー/skip各0、fresh reports8/8。IT0、class SHA256 E04959444B065A10B3594A445EDF53A5BB7EF81CC328267FB5B07563F5960BE5 → 3EDFC0C3A208BC6E043A10F08DDF103368716DC008A79BB73B2CA9776E9B38D8。JAR 26225531 bytes、880F2038521A5BD4E7289550612D7943A7DE907ADFDDFD2E78E1BDC4A980EDFE。DDL5/5、設定3/3、本体主要8/8、IT混入なし。
- 全工程でキャッシュ4124件、配布物90件の前後差なし（各報告範囲）。R05作業33/33、設定・参照・index維持、プロセス環境復元。DB操作要求・外部取得命令・clean・Git書込・自動再試行0。独立通信監視なし。verify 2/4使用、予備2回は使わない方針。R06文書のみ、配置結果待ち。

## CA-AC判定案（DBなし段階限定）
|ID|判定|根拠・制約|
|---|---|---|
|01|合格|基準・環境一致|
|02|合格|AGENTS明示読取|
|03|合格|R05まで13/15、範囲内。R06で15/15確認予定|
|04|合格|DDL/POM/設定維持|
|05|合格|固定拒否、生成関数呼出0|
|06|条件付き|default/unitコンテキスト成功、unit profile指定の独立verify未実施（R1 T02）|
|07|合格|純粋入力・偽ポリシー試験|
|08|条件付き|既知禁止キー補強、任意の列挙不能ソースは未解決|
|09|合格|偽セッション27試験、実DB対象外|
|10|合格|設定・生成前拒否・候補接続解放11試験、実プール統合対象外|
|11|合格|操作モード制限・固定拒否|
|12|条件付き|5本の不変スナップショット検証、実行時ResourceProvider・重複検出未実装|
|13|合格|通常構成除外・固定拒否・DBなし試験、実DB T05未実施|
|14|条件付き|T08〜13補強、網羅性・期待制約・境界値・正常全列確認未完|
|15|条件付き|T14〜19コード補強・コンパイル、実待機証跡・限定再試行・後処理未確定|
|16|合格|IT32メソッドコンパイル、実行0|
|17|合格|既存75目的維持、通常158成功|
|18|合格|JAR照合|
|19|合格|報告範囲の安全確認、独立監視なし|
|20|確認待ち|R06文書配置・ハッシュ・対象外維持確認後に合格候補|

14合格、5条件付き、1確認待ち。R06配置成功後は15合格5条件付きの候補。条件付きは未解消事項を残す判定であり、実DB試験合格を意味しない。最終判定はユーザー確認後。重要な安全条件不一致は停止する。

## C-02B以降の引継ぎ（未承認操作）
- C-D01〜08: 自宅PC、MariaDB10.11系ZIP候補、127.0.0.1:3307、C:\dev\codex\mariadb-isolated、手動起動、dev/testスキーマ jobridge_attendance_dev / jobridge_attendance_test、各 jobridge_dev_app / jobridge_test_app / jobridge_dev_migrator / jobridge_test_migrator。具体版、ポート空き、権限、データ領域、復旧を実機確認。既存DB3306に触れない。通常DELETE/DDL/他DB権限なし、移行専用権限は別途確定。取得・構築・起動停止・DB作成・接続・有効化は個別承認。
- C-D09〜11: Hikari max4/min1、取得3000ms、検証1000ms、idle600000ms、lifetime1800000ms、JDBC connect3000ms/socket10000ms、lock2秒/SQL5秒。固定許可リスト空、生成固定拒否を維持。全物理接続/貸出時検証・異常接続排除・権限・DB版/datadir/current_user・FK/CHECK・RR・utf8mb4・+09:00・strict modeの実効確認。列挙不能設定の未知キー対策。環境/秘密入力で固定拒否を解除しない。
- C-D12〜14: Flyway Java API migrate/validateのみ。実行時の検証済みSQLと使用リソース同一性、重複・callback・外部設定・telemetry・自動検出の確認、認証情報供給、最小権限、移行前後構造/履歴、復旧手順の確定。V001〜005固定、14業務表136物理列＋履歴表、初回履歴5件、初期業務行0、再移行0。DDL暗黙commit、結果不明時再試行なし。repair/clean/自動移行/自動スキーマ作成/履歴直接編集禁止。
- C-D15〜17: 架空fixture・固有ID・通常rollback、commit済み分保持。物理削除禁止。run全体ID・環境・ケース・SQLState/番号/制約・行ハッシュ・接続ID・時間・結果・残存行を統合。実DBエラー分類・複数違反ケース・正常全列期待値・ASCII/補助文字/末尾空白/TIME丸め・NULL等を確認。T08全24FK定義/不存在親挿入候補、親変更は代表試験。T09/T10網羅性照合。T14〜19全rollback/別接続/競合の実行未実施。T18ラッチは実待機の証明ではない。T19限定再試行は未実装、全rollback後のみ最大1回候補、commit不明/接続障害は再試行禁止。同期5秒、SQL5秒、Future15秒、試験30秒候補、DB処理終了・worker解放・例外時の秘密非出力を実測。全テーブル状態比較は専用test排他が前提。
- T01通常2件成功、T02部分確認（上記）、T03/T04 DBなし試験成功、T05 DBなし確認のみ、T06/T07未実施、T08〜19コード段階・実行0。管理IDの合格数はJUnit158と別。C-AC01〜20の最終判定は未実施。
- Failsafe3.5.6取得/実行は個別承認。独立DB実施順: 最新成果取得→C-01→C-02B→C-03→C-04→C-05→C-06→C-07→C-08→C-09。各操作別承認、失敗時停止。GIT-C03/GIT-PUSH03は個別承認。main/正本禁止。
- SCH-ISS-04/05、以前のキャッシュ520件増加原因、依存脆弱性/ライセンス、Mockito動的agent・Thymeleaf警告、独立監視なしを保持。GATE-01部分達成、02未達、03機能別、04/05未達。正式管理資料未更新。
