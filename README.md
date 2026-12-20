<p align="center"><img src="./docs/wiki/images/logo.png" width="96" alt=""></p>

<h1 align="center">Irohaco</h1>

<p align="center">
  <a href="https://github.com/staka-devs/irohaco/actions/workflows/ci.yml"><img src="https://github.com/staka-devs/irohaco/actions/workflows/ci.yml/badge.svg?branch=develop" alt="CI"></a>
  <img src="https://img.shields.io/badge/Android-13%2B-3DDC84" alt="Android 13以降">
  <a href="./LICENSE"><img src="https://img.shields.io/badge/License-Apache_2.0-blue" alt="Apache License 2.0"></a>
</p>

IrohacoはAndroid用の写真・動画ギャラリーです。「去年の夏の花火」のような言葉で、写真や動画の中の場面を探せます。

検索と質問への回答には、スマートフォンの中で動くAIを使えます。AIを入れなくても、普通のギャラリーとして使えます。

| 日付順に見る | 言葉で探す | 地図で見る | AIに聞く |
|---|---|---|---|
| <img src="./docs/wiki/images/photos.jpg" width="200" alt="写真が年ごとに並んだ一覧"> | <img src="./docs/wiki/images/search.jpg" width="200" alt="「花火」の検索結果"> | <img src="./docs/wiki/images/map.jpg" width="200" alt="日本地図に並んだ写真"> | <img src="./docs/wiki/images/ask.jpg" width="200" alt="AIの回答と根拠の写真"> |

写真の出典は[画像の出典](./docs/wiki/画像の出典.md)にあります。

## できること

- **見る**: 日付順、フォルダ、アルバム、地図。Google ドライブ、Dropbox、OneDrive、pCloudの写真も見られます。
- **探す**: 写っているもの、写真の中の文字、メモ、日付、場所から探せます。動画は見つかった場面から再生します。
- **整理する**: お気に入り、評価、タグ、アルバム、メモ。撮影日時や場所も直せます。
- **AIに聞く**: 「去年の夏はどこに行った？」のように、自分の写真について質問できます。
- **画像を作る**: 外部のAIサービスを登録すると、画像の作成や写真の編集ができます。元の写真は変わりません。

## 始め方

配布用のAPKはまだありません。Android 13以降の端末をつなぎ、ソースコードからビルドして入れます。

```sh
git clone https://github.com/staka-devs/irohaco.git
cd irohaco
./gradlew :app:installDebug
```

言葉で探すには、アプリの設定の「AI」で検索用のモデル（388 MB）をダウンロードし、インデックスを作ります。詳しくは[マニュアル](https://github.com/staka-devs/irohaco/wiki)を見てください。

## プライバシー

- 端末のAIを使う検索と質問では、写真やメモを外部に送りません。
- 外部のAIサービスは自分で登録し、送る内容を許可したときだけ使います。
- オンライン地図は許可したときだけ使います。使うと、表示している範囲や撮影した場所が、地図の提供元に送られます。
- 評価、タグ、メモなどはアプリの中に保存します。元のファイルに書き込むのは、書き込みを選んだときだけです。

## 開発

### ビルド

JDK 21と、Android SDK Platform 37が必要です。同じ環境を作るDockerfileが[`.devcontainer/`](./.devcontainer/)にあります。

```sh
./gradlew :app:assembleDebug
```

クラウドの写真を使うには、[サービスごとのアプリの登録](./docs/guides/CLOUD_APP_REGISTRATION.md)も必要です。登録しなくても、ほかの機能は使えます。

### テスト

```sh
./gradlew build lint verifyRoborazziDebug
python -m unittest discover -s database/tests -v
```

### 技術

Kotlin、Jetpack Compose（Material 3 Expressive）、Room、Media3、LiteRT-LM、MapLibre

```mermaid
flowchart LR
  UI["画面<br/>feature"] --> UseCase["ユースケース<br/>core/application"]
  UseCase --> Port["インターフェース<br/>core/contracts"]
  DB["データベース<br/>core/database"] -.実装.-> Port
  Infra["MediaStore、端末のAI、外部API、クラウド<br/>infrastructure"] -.実装.-> Port
```

### フォルダー

```text
src/
├── app/             アプリの起動と組み立て
├── core/            データの型、ユースケース、データベース、共通の部品
├── feature/         画面
├── infrastructure/  MediaStore、AI、クラウドとのやり取り
└── benchmark/       速さの計測
database/            データベースの定義とテスト
docs/                文書とマニュアル
```

### 文書

| 文書 | 内容 |
|---|---|
| [CONTRIBUTING.md](./CONTRIBUTING.md) | ブランチ、Issue、PR、コードの決まり |
| [アーキテクチャ](./docs/design/ARCHITECTURE.md) | アプリの構成と技術仕様 |
| [製品の要求](./docs/product/PRD.md) | 作る機能と優先度 |
| [文書の一覧](./docs/README.md) | そのほかの設計書、ADR、試験の記録 |

## 不具合の報告と要望

[Issue](https://github.com/staka-devs/irohaco/issues)に書いてください。

## ライセンス

[Apache License 2.0](./LICENSE)で公開しています。使っているライブラリのライセンスは、アプリの設定の「このアプリについて」で確認できます。
