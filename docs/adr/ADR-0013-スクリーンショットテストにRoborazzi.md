# ADR-0013: スクリーンショットテストにRoborazziを使う

- 日付: 2026-10-19
- 状態: 採用
- 関連: DESIGN §8、ARCHITECTURE §13、#4

## 背景
UIの意図しない変更を、PRごとのCIで検出したい。DESIGN §8では画面のプレビューをスクリーンショットテストにすると決めている。

## 決定
- スクリーンショットテストにRoborazziとRobolectricを使う。
- `@IrohacoPreviews`を付けたプレビューから、テストを自動生成する。プレビューごとに、ライト、ダーク、フォントサイズ2.0倍の画像を撮影する。
- 参照画像は各モジュールの`src/test/screenshots/`に置き、CIの`verifyRoborazziDebug`で比較する。差分があればCIを失敗させ、差分の画像をアーティファクトとして保存する。

## 影響
エミュレーターなしで、JVMのテストとしてUIを比較できる。UIを変更するPRでは参照画像を撮り直してコミットする。RobolectricはAndroidの描画を再現するものであり、実機での見た目と完全には一致しない。

## 採らなかった案
- Google公式のCompose Preview Screenshot Testing: まだalphaであり、単体のプラグインは非推奨になって、実験的なAGP test suitesへの移行が進んでいる。
