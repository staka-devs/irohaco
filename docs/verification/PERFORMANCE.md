# パフォーマンスの計測結果（M4-08）

- 対象: NFR-001（起動）、NFR-002（グリッド）、NFR-003（検索）
- 計測日: 2026-12-19
- 環境: PC上のエミュレーター（API 35、x86_64、PCのGPU、120Hz描画）。実機の120Hzでは計測していない。
- テストデータ: 画像10,013枚と動画502本。うち10,000枚と500本は`src/benchmark/seed_media.py`で生成した。

## 結果

| ID | 項目 | 結果 | 目標 | 判定 |
|---|---|---|---|---|
| NFR-001 | コールドスタートから最初の表示まで | 中央値1.50秒と1.61秒（10回×2セット）。1回だけ2.10秒 | 2秒未満 | 達成 |
| NFR-002 | 1フレームあたりのUIスレッドのCPU時間（約1,000フレーム×5回） | 50パーセンタイル1.4〜1.6ms、99パーセンタイル5.9〜7.0ms | 120Hzの8.3ms | 99%のフレームで達成 |
| NFR-002 | フレーム全体の処理時間 | 50パーセンタイル30.8ms、90パーセンタイル42.6ms | 120Hzの8.3ms | エミュレーターでは判定できない |
| NFR-002 | 25回のフリングを4セット続けたときのメモリ（PSS） | 166MB、161MB、108MB、107MB | 増え続けない | 達成 |
| NFR-002 | スクロール中のクラッシュとANR | なし | なし | 達成 |
| NFR-003 | 3万件のベクトルの検索（`VectorSearchScaleTest`、PC） | 約0.5秒 | 2秒以内 | 達成 |
| NFR-003 | 検索キーワードのEmbedding（実機、#24で計測） | GPUで67ms、CPUで135ms | 2秒以内 | 達成 |

フレーム全体の処理時間のほとんどは、エミュレーターからPCのGPUへ描画命令を送る際の待ち時間である。同じアプリでも、エミュレーターを数時間起動したままにすると、50パーセンタイルが88msまで延びた。再起動すると30.8msに戻ったため、アプリの性能の判断には使わない。

実機では60Hzの設定で50パーセンタイル10ms、90パーセンタイル11msだった（#13）。120Hzでの滑らかさはリリース後に実機で確認する。

## 120Hzに向けた改善（#93）

グリッドのセルは写真の読み込み後も、写真に隠れて見えない背景を毎フレーム描画していた。写真が不透明な場合は背景を描画しないようにした。1フレームあたりの塗りつぶし命令は、約38回から約22回に減った。

## 計測手順

エミュレーターを1台だけ起動し、描画を120Hzにする。

```
emulator -avd <AVD名> -gpu host -vsync-rate 120
adb shell settings put system peak_refresh_rate 120
adb shell settings put system min_refresh_rate 120
```

テストデータを追加して計測する。

```
python src/benchmark/seed_media.py emulator-5554
./gradlew :app:installBenchmark
adb shell pm grant dev.irohaco android.permission.READ_MEDIA_IMAGES
adb shell pm grant dev.irohaco android.permission.READ_MEDIA_VIDEO
./gradlew :benchmark:connectedBenchmarkAndroidTest
```

- インストール直後にアプリを一度開き、写真の取り込みが完了してから計測する。
- ビルドなど、PCに負荷のかかる処理と同時に計測しない。
- エミュレーターを長時間起動していた場合は、再起動して1分以上待ってから計測する。
- `seed_media.py`は、エミュレーター以外の端末では動作しない。
