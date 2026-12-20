# 開発ガイド

- ドキュメントID: IRO-DEV-001
- バージョン: 1.0.0
- 作成日: 2026-10-19
- 状態: 確定
- 関連: [`docs/product/ROADMAP.md`](./docs/product/ROADMAP.md)（Issue計画）、[`ARCHITECTURE.md`](./docs/design/ARCHITECTURE.md)、[`DESIGN.md`](./docs/design/DESIGN.md)

## 1. Issue駆動開発

1. 作業はすべてIssueから始める。Issueのない変更はマージしない。誤字の修正などの軽微な変更は除く。
2. Issueには目的、受け入れ条件、対応するPRDの要件IDかADR、対象外の範囲を書く。テンプレートは`.github/ISSUE_TEMPLATE/`にある。
3. 1つのIssueに1つのfeatureブランチと1つのPRを対応させ、PR本文に`Closes #<番号>`と書く。
4. 差分が800行を超えそうなIssueや、複数のモジュールにまたがる独立した変更を含むIssueは分割する。親Issueにはタスクリストで子Issueを並べる。
5. 仕様が変わるときは、同じPRで設計ドキュメント（PRD、ARCHITECTURE、DESIGN、ADR）も更新する。バージョンは上げず、既存の記述を直接書き換える。リリース後の変更はADRで扱う。ドキュメントの置き場所は[`docs/README.md`](./docs/README.md)に従う。

### 1.1 ラベル

| 系統 | ラベル |
|---|---|
| 種類 | `type:feature` `type:bug` `type:chore` `type:spike` `type:docs` `type:adr` `type:test` |
| 領域 | `area:app` `area:designsystem` `area:domain` `area:database` `area:media` `area:viewer` `area:search` `area:indexing` `area:ai` `area:metadata` `area:api` `area:backup` `area:ci` |
| 優先度 | `R0`（初期リリースに必須） `R1` `R2` |
| 状態 | `blocked` `needs-design` |

### 1.2 マイルストーン

PRD §13のM0〜M4と`R0 Release`を、GitHubのMilestoneとして使う。どのIssueをどのMilestoneに入れるかは[`docs/product/ROADMAP.md`](./docs/product/ROADMAP.md)に従う。

## 2. ブランチ戦略（Git Flow）

```mermaid
gitGraph
  commit id: "最初のコミット"
  branch develop order: 3
  commit id: "開発の開始"
  branch "feature/12-timeline-grid" order: 4
  commit id: "作業1"
  commit id: "作業2"
  checkout develop
  merge "feature/12-timeline-grid" id: "Squash merge"
  branch "release/1.0.0" order: 2
  commit id: "リリース前の修正"
  checkout main
  merge "release/1.0.0" id: "リリース" tag: "v1.0.0"
  checkout develop
  merge "release/1.0.0" id: "修正を戻す"
  checkout main
  branch "hotfix/1.0.1" order: 1
  commit id: "緊急の修正"
  checkout main
  merge "hotfix/1.0.1" id: "修正版のリリース" tag: "v1.0.1"
  checkout develop
  merge "hotfix/1.0.1" id: "緊急の修正を戻す"
```

| ブランチ | 派生元 | マージ先 | 命名 | マージ方法 |
|---|---|---|---|---|
| `main` | なし | なし | なし | 直接pushしない |
| `develop` | `main` | なし | なし | 直接pushしない |
| feature | `develop` | `develop` | `feature/<issue番号>-<短い英語>`（例: `feature/12-timeline-grid`） | Squash merge |
| spike | `develop` | マージしない。結果はIssueと`docs/verification/`に残す | `spike/<issue番号>-<短い英語>` | なし |
| release | `develop` | `main`と`develop` | `release/<X.Y.Z>` | Merge commit |
| hotfix | `main` | `main`と`develop` | `hotfix/<X.Y.Z>` | Merge commit |

- `main`にマージしたら`vX.Y.Z`のタグを付け、GitHub Releaseを作る。アプリの`versionName`はタグと同じにする。
- `release/*`では、バグ修正、リリースノートの作成、バージョン番号の変更だけを行う。機能は追加しない。
- `main`と`develop`にはブランチ保護を設定する。PRとCIの成功を必須にし、force pushを禁止する。
- バージョンはSemantic Versioningに従い、R0リリースを`1.0.0`とする。

### 2.1 コミットメッセージ

コミットメッセージは[Conventional Commits](https://www.conventionalcommits.org/)の形式`<type>(<scope>): <要約>`で書く。typeには`feat` `fix` `refactor` `test` `docs` `build` `ci` `chore` `perf`を使い、scopeにはモジュール名を書く（例: `feat(timeline): add pinch to change grid density`）。

## 3. 設計原則

### 3.1 クリーンアーキテクチャ

- 依存の向きはUI → ユースケース → ドメイン ← 実装（Infrastructure）とする（[`ARCHITECTURE.md`](./docs/design/ARCHITECTURE.md) §1）。内側の層は外側の層を参照しない。
- `core/domain`、`core/contracts`、`core/application`は、Android Framework、Room、LiteRT-LM、HTTPクライアントに依存しない純粋なKotlinモジュールにする。この制約はGradleの依存関係で守らせる。
- MediaStore、DB、推論、HTTP、ファイルとのやり取りは、`core/contracts`のインターフェース（Port）を通して行う。実装は`infrastructure/*`と`core/database`に置き、`app`で依存関係を注入する。
- UIの状態は`StateFlow<UiState>`で単方向に流す。ViewModelはユースケースだけを呼び、DAOを直接呼ばない。
- DBのエンティティ、APIのDTO、ドメインモデルは別のクラスにし、層をまたぐときに変換する。

### 3.2 SOLID

| 原則 | Irohacoでの適用 |
|---|---|
| S 単一責任 | ユースケースは、1つの目的に1つのクラスにする（例: `SyncMediaCatalog`）。ViewModelは1つの画面の状態だけを扱う |
| O 開放閉鎖 | Embeddingや生成のプロバイダー、APIの形式、メタデータの形式は、Adapterの追加で対応する。既存のユースケースは変更しない |
| L リスコフの置換 | 同じPortの実装（ローカルとリモート、Fakeと本物）は、同じ契約テストに通す |
| I インターフェース分離 | Portは用途ごとに小さく分ける（例: `EmbeddingSession`と`AnswerSession`を分ける）。使わないメソッドを実装させない |
| D 依存性逆転 | ユースケースはPortだけに依存させる。インスタンスは`app`の`AppContainer`で作る |

### 3.3 YAGNI

- 作るのは、着手しているIssueの受け入れ条件に必要なものだけにする。将来に備えた抽象化、設定項目、汎用化は、2つ目の具体的な利用箇所が出てきたときに行う。
- モジュールは最初に必要になったIssueで作る。今の構成は[`ARCHITECTURE.md`](./docs/design/ARCHITECTURE.md) §1.1にある。
- Rustによるネイティブ化、ANNインデックス、R1とR2の機能は、計測結果かIssueで必要性が確認できるまで実装しない。
- 設計ドキュメントで確定した事項（3NF、外部APIはデフォルトで無効、動画のシーン検索など）は、YAGNIを理由に後回しにせず、最初から守る。
- YAGNIとSOLIDのどちらを優先するか迷ったら、層の境界にあるPortは作り、層の内側の抽象化は必要になるまで作らない。

## 4. 完了の条件（Definition of Done）

- [ ] Issueの受け入れ条件をすべて満たした
- [ ] ユニットテストを追加した（ドメインとユースケースは必須。PortのFakeを使う）
- [ ] CIが成功した（ビルド、Lint、ユニットテスト、参照DDLのテスト、スクリーンショットテスト）
- [ ] 層の依存の向きに反していない
- [ ] UIの変更は[`DESIGN.md`](./docs/design/DESIGN.md) §10のチェックリストを満たした
- [ ] DBの変更は[`docs/guides/SCHEMA_REVIEW_TEMPLATE.md`](./docs/guides/SCHEMA_REVIEW_TEMPLATE.md)でレビューした
- [ ] 外部と通信する変更には、EgressPolicyのテストがある
- [ ] 必要な設計ドキュメントを更新した

## 5. テストのレベル

テストは[`ARCHITECTURE.md`](./docs/design/ARCHITECTURE.md) §13.0のレベルに分ける。L1（JVMとホストのSQLite）とL2（エミュレーター）はPRごとにCIで動かす。L3（基準端末）はマイルストーンごとに行い、結果をIssueに残す。
