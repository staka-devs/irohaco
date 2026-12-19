# 文書の一覧

使い方のマニュアルは[Wiki](https://github.com/staka-devs/irohaco/wiki)にあります。このフォルダーにはその元になる原稿と、開発者向けの文書を置いています。

```text
docs/
├── wiki/          使い方のマニュアル（Wikiに自動で同期する）
│   └── images/    マニュアルとREADMEの画像
├── product/       何を作るか
├── design/        どう作るか
├── adr/           技術を選んだ理由
├── guides/        開発の手順
└── verification/  試験と計測の記録
```

| フォルダー | 文書 |
|---|---|
| [`wiki/`](./wiki/) | [Home](./wiki/Home.md) |
| [`product/`](./product/) | [製品の要求（PRD）](./product/PRD.md)、[開発計画](./product/ROADMAP.md) |
| [`design/`](./design/) | [アーキテクチャ](./design/ARCHITECTURE.md)、[画面のデザイン](./design/DESIGN.md)、[データベース](./design/DATABASE_DESIGN.md)、[索引の状態](./design/INDEX_STATE_MACHINE.md)、[データの整合性を守る手順](./design/USE_CASES.md) |
| [`adr/`](./adr/) | `ADR-番号-題名.md` |
| [`guides/`](./guides/) | [クラウドのサービスへのアプリ登録](./guides/CLOUD_APP_REGISTRATION.md)、[OSのバックアップの方針と確認](./guides/BACKUP_POLICY.md)、[スキーマ変更のレビュー項目](./guides/SCHEMA_REVIEW_TEMPLATE.md) |
| [`verification/`](./verification/) | [受け入れテスト](./verification/ACCEPTANCE.md)、[性能](./verification/PERFORMANCE.md)、[セキュリティとアクセシビリティ](./verification/SECURITY_A11Y_REVIEW.md)、[AI検索の技術検証](./verification/AI_SEARCH_SPIKE.md) |

## 文書を足すとき

- アプリを使う人に向けた説明は`wiki/`に書きます。Wikiの画面では編集しません。`develop`にマージすると、GitHub ActionsがWikiに反映します。
- `wiki/`のページの間のリンクはファイル名から`.md`を除いた名前で書きます。
- 仕様が変わったときは、`product/`と`design/`の文書をその場で直します。
- 技術を選んだときは、`adr/`に次の番号で1ファイル足します。見出しは「背景」「決定」「影響」「採らなかった案」とします。
- 図はMermaidで書きます。
- リポジトリの直下に置くのは、`README.md`、`CONTRIBUTING.md`、`LICENSE`だけにします。
