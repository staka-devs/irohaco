# ADR-0001: AndroidネイティブとKotlin-firstを採用する
- 状態: 採用
- 日付: 2026-10-18

## 背景
基準端末での実機検証を前提にしており、AndroidのMediaStore、SAF、ギャラリーの表示、Material 3 Expressive、LiteRT-LMと密に連携する必要がある。UIや写真へのアクセスまでRustで実装すると、JNIや別のUI基盤の負担が増える。

## 決定
UI、Application、永続化との連携はKotlin、Jetpack Compose、Roomで実装する。Rustは、計測によってCPU向けのネイティブ最適化が必要だと分かった箇所にのみ使う。推論にはLiteRT-LMのBackendを使う。

## 影響
Android APIの変更への追従とUIの開発を優先できる。iOSに展開する場合は、UIを別に実装する想定とする。Rustを導入するには、性能とFFIのコストの計測を必須とする。
