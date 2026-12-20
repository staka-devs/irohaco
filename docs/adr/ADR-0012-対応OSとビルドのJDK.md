# ADR-0012: 最小対応OSをAndroid 13とし、JDK 21でビルドする

- 日付: 2026-10-20
- 状態: 採用
- 関連: ARCHITECTURE §1.1、PRD §14、#1、#68

## 背景
対応するAndroidの最小バージョンと、ビルドとテストに使うJDKを決める必要がある。PRD §14では最小APIの候補をAndroid 13（API 33）としていた。テストにはJVM上でAndroid環境を再現するRobolectricを使う。RobolectricでAndroid SDK 35以降の環境を使うには、Java 21が必要である。

## 決定
- minSdkは33、compileSdkとtargetSdkは37にする。
- ビルドとCIのJDKは21にする。純粋なKotlinモジュール（`core:domain`、`core:contracts`）は、これまでどおりJava 17のバイトコードを出力する。
- ビルド環境は`.devcontainer/`のDockerイメージで統一する。

## 影響
Android 13以降を前提にできるため、Dynamic Colorを常に使える。Robolectricのテストを、targetSdkと同じSDK 37で実行できる。Android 12以前の端末ではアプリをインストールできない。基準端末と依存するランタイムの確認結果によって最小バージョンを変更する場合は、ARCHITECTURE §1.1とPRD §14を更新する。

## 採らなかった案
- JDK 17のままにする: RobolectricのテストをSDK 34に固定する必要がある。
