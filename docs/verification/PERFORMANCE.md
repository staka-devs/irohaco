# 性能の計測（M4-08）

- 対象: NFR-001（起動）、NFR-002（グリッド）、NFR-003（検索）
- 計測日: 2026-12-19
- 環境: PC上のエミュレーター（API 35、x86_64、PCのGPU、120Hz描画）。実機の120Hzでは測っていない。
- 素材: 画像10,013枚と動画502本。うち10,000枚と500本は`src/benchmark/seed_media.py`で作った。

## 結果

| ID | 項目 | 結果 | 目標 | 判定 |
|---|---|---|---|---|
| NFR-001 | コールドスタートから最初の表示まで | 中央値1.50秒と1.61秒（10回を2組）。1回だけ2.10秒 | 2秒未満 | 満たす |
| NFR-002 | 1フレームにUIスレッドが使うCPU時間（1,000フレーム前後を5回） | 50パーセンタイル1.4〜1.6ms、99パーセンタイル5.9〜7.0ms | 120Hzの8.3ms | 99%のフレームが収まる |
| NFR-002 | フレームの全体の時間 | 50パーセンタイル30.8ms、90パーセンタイル42.6ms | 120Hzの8.3ms | エミュレーターでは判定できない |
| NFR-002 | 25回のフリングを4組続けたときのメモリ（PSS） | 166MB、161MB、108MB、107MB | 増え続けない | 満たす |
| NFR-002 | スクロール中のクラッシュとANR | なし | なし | 満たす |
| NFR-003 | 3万件のベクトルの検索（`VectorSearchScaleTest`、PC） | 約0.5秒 | 2秒以内 | 満たす |
| NFR-003 | 検索の言葉のEmbedding（実機、#24で計測） | GPUで67ms、CPUで135ms | 2秒以内 | 満たす |

フレームの全体の時間は、ほとんどがエミュレーターからPCのGPUへ描画の命令を送る待ち時間である。同じアプリでも、エミュレーターを数時間動かした後は、50パーセンタイルが88msまで延びた。再起動すると30.8msに戻ったため、アプリの速さの判断には使わない。

実機では、60Hzの設定で50パーセンタイル10ms、90パーセンタイル11msだった（#13）。実機での120Hzの滑らかさは、リリース後に実機で確かめる。

## 120Hzに向けて直したこと（#93）

グリッドのセルは写真を読み込んだ後も、写真に隠れて見えない下地を毎フレーム描いていた。写真が不透明なら下地を描かないようにした。1フレームあたりの塗りつぶしの命令は、約38回から約22回に減った。

## 測り方

エミュレーターを1台だけ起動し、描画を120Hzにする。

```
emulator -avd <AVD名> -gpu host -vsync-rate 120
adb shell settings put system peak_refresh_rate 120
adb shell settings put system min_refresh_rate 120
```

素材を入れて、計測する。

```
python src/benchmark/seed_media.py emulator-5554
./gradlew :app:installBenchmark
adb shell pm grant dev.irohaco android.permission.READ_MEDIA_IMAGES
adb shell pm grant dev.irohaco android.permission.READ_MEDIA_VIDEO
./gradlew :benchmark:connectedBenchmarkAndroidTest
```

- 入れた直後にアプリを一度開き、写真の取り込みが終わってから測る。
- ビルドなど、PCに負荷のかかる処理と同時に測らない。
- エミュレーターを長く動かしていたら、再起動して1分以上待ってから測る。
- `seed_media.py`は、エミュレーター以外の端末では動かない。
