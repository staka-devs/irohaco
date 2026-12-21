# ドキュメント一覧

ユーザーマニュアルは[Wiki](https://github.com/staka-devs/irohaco/wiki)で公開しています。このディレクトリには、Wikiのソースと開発者向けのドキュメントがあります。

```text
docs/
├── wiki/          ユーザーマニュアル（Wikiに自動で同期）
│   └── images/    マニュアルとREADMEの画像
├── product/       プロダクト要件とロードマップ
├── design/        設計書
├── adr/           技術選定の記録（ADR）
├── guides/        開発ガイド
└── verification/  テストと計測の結果
```

| ディレクトリ | ドキュメント |
|---|---|
| [`wiki/`](./wiki/) | [Home](./wiki/Home.md) |
| [`product/`](./product/) | [PRD](./product/PRD.md)、[ロードマップ](./product/ROADMAP.md) |
| [`design/`](./design/) | [アーキテクチャ](./design/ARCHITECTURE.md)、[UIデザイン](./design/DESIGN.md)、[データベース](./design/DATABASE_DESIGN.md)、[インデックスの状態遷移](./design/INDEX_STATE_MACHINE.md)、[ユースケースとデータ整合性](./design/USE_CASES.md) |
| [`adr/`](./adr/) | `ADR-番号-タイトル.md` |
| [`guides/`](./guides/) | [クラウドサービスへのアプリ登録](./guides/CLOUD_APP_REGISTRATION.md)、[OSバックアップのポリシー](./guides/BACKUP_POLICY.md)、[スキーマレビューのテンプレート](./guides/SCHEMA_REVIEW_TEMPLATE.md) |
| [`verification/`](./verification/) | [受け入れテスト](./verification/ACCEPTANCE.md)、[パフォーマンス](./verification/PERFORMANCE.md)、[セキュリティとアクセシビリティ](./verification/SECURITY_A11Y_REVIEW.md)、[AI検索の技術検証](./verification/AI_SEARCH_SPIKE.md) |

## ドキュメントの追加・更新

- ユーザー向けの説明は`wiki/`に書きます。`develop`にマージするとGitHub ActionsがWikiに同期するため、Wiki上では直接編集しません。
- `wiki/`のページ間リンクは`[はじめに](はじめに.md)`のように`.md`付きで書きます。Wikiに同期するときに、GitHub Actionsが`.md`を外します。
- 仕様を変更したら、`product/`と`design/`の該当するドキュメントを更新します。
- 技術選定をしたら、`adr/`に次の番号でファイルを追加します。見出しは「背景」「決定」「影響」「採らなかった案」です。
- 図はMermaidで書きます。
- リポジトリのルートに置くドキュメントは、`README.md`、`README.en-US.md`、`CONTRIBUTING.md`、`LICENSE`だけです。`README.md`を更新したら、英語版の`README.en-US.md`も同じPRで更新します。
