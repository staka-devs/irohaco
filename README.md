<p align="center"><img src="./docs/wiki/images/banner.jpg" alt="Irohaco"></p>

<p align="center">
  <a href="https://github.com/staka-devs/irohaco/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/staka-devs/irohaco/ci.yml?branch=develop&amp;label=CI&amp;logo=githubactions&amp;style=flat-square&amp;labelColor=1f2a46&amp;logoColor=white" alt="CI"></a>
  <img src="https://img.shields.io/badge/Android-13%2B-3f90f9?logo=android&amp;style=flat-square&amp;labelColor=1f2a46&amp;logoColor=white" alt="Android 13以降">
  <a href="./LICENSE"><img src="https://img.shields.io/badge/License-Apache_2.0-ffc845?logo=apache&amp;style=flat-square&amp;labelColor=1f2a46&amp;logoColor=white" alt="Apache License 2.0"></a>
</p>

<p align="center"><b>日本語</b> | <a href="./README.en-US.md">English</a></p>

IrohacoはAndroid向けの写真・動画ギャラリーアプリです。「去年の夏の花火」のように入力するだけで、写真や動画のシーンを検索できます。

検索とチャットには、スマートフォン上で動作するAIを使えます。AIモデルをダウンロードしなくても、通常のギャラリーアプリとして使えます。

| タイムライン | AI検索 | マップ | AIチャット |
|---|---|---|---|
| <img src="./docs/wiki/images/photos.jpg" width="200" alt="写真が年ごとに並んだ一覧"> | <img src="./docs/wiki/images/search.jpg" width="200" alt="「花火」の検索結果"> | <img src="./docs/wiki/images/map.jpg" width="200" alt="日本地図に並んだ写真"> | <img src="./docs/wiki/images/ask.jpg" width="200" alt="AIの回答と根拠の写真"> |

スクリーンショット内の写真のクレジットは[画像の出典](./docs/wiki/画像の出典.md)にあります。

## 主な機能

- 閲覧: タイムライン、フォルダ、アルバム、マップで表示できます。Google ドライブ、Dropbox、OneDrive、pCloudの写真にも対応しています。
- 検索: 写っているもの、写真内の文字、メモ、日付、場所で検索できます。動画はヒットしたシーンから再生できます。
- 整理: お気に入り、評価、タグ、アルバム、メモを使えます。撮影日時や場所も編集できます。
- AIチャット: 「去年の夏はどこに行った？」のように、自分の写真について質問できます。
- 画像の生成と編集: 外部のAIサービスを登録すると、画像の生成や写真の編集ができます。元の写真は変更されません。

## インストール

APKはまだ配布していません。Android 13以降の端末を接続し、ソースコードからビルドしてインストールしてください。

```sh
git clone https://github.com/staka-devs/irohaco.git
cd irohaco
./gradlew :app:installDebug
```

AI検索を使うには、アプリの「設定」→「AI」で検索用モデル（388 MB）をダウンロードし、インデックスを作成します。詳しくは[マニュアル](https://github.com/staka-devs/irohaco/wiki)を参照してください。

## プライバシー

- 端末上のAIで検索やチャットをする場合、写真やメモは外部に送信されません。
- 外部のAIサービスを使うのは、ユーザーがサービスを登録し、送信する内容を許可した場合だけです。
- オンラインマップを使うのは、ユーザーが許可した場合だけです。使用すると、表示範囲や撮影場所が地図のプロバイダーに送信されます。
- 評価、タグ、メモなどはアプリ内に保存されます。元のファイルに書き込むのは、ユーザーが書き込みを選んだ場合だけです。

## 開発

### ビルド

JDK 21とAndroid SDK Platform 37が必要です。ビルド環境のDockerfileは[`.devcontainer/`](./.devcontainer/)にあります。

```sh
./gradlew :app:assembleDebug
```

クラウドストレージの写真を表示するには、[各サービスへのアプリ登録](./docs/guides/CLOUD_APP_REGISTRATION.md)も必要です。登録しなくても、それ以外の機能は使えます。

### テスト

```sh
./gradlew build lint verifyRoborazziDebug
python -m unittest discover -s database/tests -v
```

### 技術スタック

Kotlin、Jetpack Compose（Material 3 Expressive）、Room、Media3、LiteRT-LM、MapLibre

```mermaid
flowchart LR
  UI["UI<br/>feature"] --> UseCase["ユースケース<br/>core/application"]
  UseCase --> Port["インターフェース<br/>core/contracts"]
  DB["データベース<br/>core/database"] -.実装.-> Port
  Infra["MediaStore、ローカルAI、外部API、クラウド<br/>infrastructure"] -.実装.-> Port
```

### ディレクトリ構成

```text
src/
├── app/             エントリーポイントとDI
├── core/            ドメイン、ユースケース、データベース、共通コンポーネント
├── feature/         UI
├── infrastructure/  MediaStore、AI、クラウドとの連携
└── benchmark/       ベンチマーク
database/            データベースのスキーマとテスト
docs/                ドキュメントとマニュアル
```

### ドキュメント

| ドキュメント | 内容 |
|---|---|
| [CONTRIBUTING.md](./CONTRIBUTING.md) | ブランチ、Issue、PR、コードのルール |
| [アーキテクチャ](./docs/design/ARCHITECTURE.md) | アプリの構成と技術仕様 |
| [PRD](./docs/product/PRD.md) | 機能要件と優先度 |
| [ドキュメント一覧](./docs/README.md) | その他の設計書、ADR、テスト結果 |

## フィードバック

バグ報告や機能の要望は[Issue](https://github.com/staka-devs/irohaco/issues)にお願いします。

## ライセンス

[Apache License 2.0](./LICENSE)で公開しています。使用しているライブラリのライセンスは、アプリの「設定」→「このアプリについて」で確認できます。
