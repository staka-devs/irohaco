# UIデザイン（Material 3 Expressive）

- ドキュメントID: IRO-DESIGN-001
- バージョン: 1.0.0
- 作成日: 2026-10-19
- 状態: 確定
- プロダクト要件: [`PRD.md`](../product/PRD.md) §2.1 G-06、§8
- アーキテクチャ: [`ARCHITECTURE.md`](./ARCHITECTURE.md) §11（UIの実装）
- 実装先: `core/designsystem/`（トークン、テーマ、共通コンポーネント、モーション）

このドキュメントではIrohacoのUIをMaterial 3 Expressive（以下M3E）に準拠させるためのルールを定める。画面とコンポーネントの実装とレビューは、このドキュメントに従う。M3Eの公式ガイドラインと矛盾する場合は公式に合わせ、このドキュメントを更新する。

## 0. デザイン原則

1. 写真と動画を主役にする。写真の上には装飾（シェイプの変形、強調色、大きな枠）を重ねない。M3Eらしい表現は操作、状態、画面遷移に使う。
2. 1つの画面で主な操作は1つに絞り、大きさ、色、形で目立たせる（例: 検索、インデックスの作成、選択中の一括操作）。
3. AIモデルがない、インデックスがない、作成中、更新が必要、SDカードが未接続、権限がない、という状態を区別して表示する（PRD §8.2）。進捗と待機状態は必ず画面に表示する。
4. AIの詳細な設定は必要になったときに表示する。AIの処理が失敗しても、ギャラリーの操作を妨げない。
5. Compose Material 3の公式コンポーネントを使う。公式にないものだけを`core/designsystem`内で作る（ARCHITECTURE R-10）。

## 1. 技術基盤

| 項目 | 内容 |
|---|---|
| UIライブラリ | Jetpack Compose と`androidx.compose.material3`（M3E APIを含む1.5系）。バージョンはversion catalogで固定し、ベータ版から安定版への切り替えはIssueで扱う |
| 画面サイズへの対応 | `material3-adaptive`、`material3-adaptive-navigation-suite`（`NavigationSuiteScaffold`）、`ListDetailPaneScaffold` |
| テーマ | `MaterialExpressiveTheme`を`IrohacoTheme`で包む。アプリでは`IrohacoTheme`以外のテーマを直接使わない |
| 実験的API | `@ExperimentalMaterial3ExpressiveApi`などが付いたAPIは、`core/designsystem`内でのみ使う。画面のモジュール（`feature/`）では、安定版のAPIか、`core/designsystem`のコンポーネントを使う |
| アイコン | Material Symbols（Rounded。可変フォント軸はFILL 0/1、wght 400、GRAD 0、opsz 24）。選択状態はFILL=1にする |
| 画像の読み込み | Coil系。サムネイルのプレースホルダー色は`surfaceContainerHigh` |

### 1.1 2026-10-19時点のAPIの状況（Material3 1.5.0-beta01）

- 安定API: Expressiveボタン、`ButtonGroup`、`SplitButton`、`ToggleButton`、`FloatingToolbar`、FABと`FloatingActionButtonMenu`、Expressiveメニュー、Expressiveリスト項目、Expressive `TopAppBar`
- 実験的API（使用にはアノテーションが必要）: `LoadingIndicator`、`MaterialShapes`。そのほかのAPIは各APIリファレンスのアノテーションで確認する
- ライブラリを更新したらこの一覧も更新し、アノテーションが不要になったAPIのラッパーを見直す

## 2. デザイントークン

画面のモジュール（`feature/`）では、色の値（`Color(0x…)`）、dpやspの数値、アニメーションの時間をハードコードしない。`MaterialTheme`か`IrohacoTokens`の値を使う。

### 2.1 カラー

- デフォルトは端末の壁紙から生成されるDynamic Color（Material You。`dynamicLightColorScheme` / `dynamicDarkColorScheme`）にする。
- 設定の「端末の色を使用」をオフにすると、次の3つのタブから色を選べる。オンの場合、タブは選択できない。オフにした直後はBlue 500を使う。
  - 基本: 10色の円形のカラーサンプル
  - パレット: Material UIの19の色相と、それぞれ14段階の濃さ（`MaterialPalette`）
  - カラーコード: `#RRGGBB`の入力
- 選択した色をもとに、MaterialKolorでライトとダークのカラースキームを生成する。
- 設定の「コントラスト」で、「端末の設定」（デフォルト。Android 14以降のシステム設定）、「標準」、「中」、「高」を選べる。端末の壁紙の色を使う設定で標準以外を選んだ場合は、壁紙から生成されたプライマリカラーをシードにしてスキームを再生成する。
- Dynamic Colorを使えない場合と、プレビュー、スクリーンショットテストではBlue 500（#2196F3）をシードにしたスキームを使う。
- 色はカラーロールで選ぶ。主要な操作は`primary`、補助的な操作は`secondary`か`tertiary`、サーフェスは`surface*`、エラーは`error`を使う。サーフェスの階層は`surfaceContainerLowest`から`Highest`までの5段階で表し、影よりもサーフェスの色で区別する。
- ビューワーと動画プレイヤーは、テーマに関係なく背景を黒、前景を白系にする。オーバーレイUIには`scrim`系の半透明の背景を使う。
- 状態は色だけで伝えない（§5）。

### 2.2 タイポグラフィ

- M3のタイプスケール15スタイルと、Emphasizedスタイルを使う。Emphasizedは見出し、主要な操作、選択状態などの強調箇所だけに使う。
- フォントはシステムのデフォルトを使う（日本語はシステムのCJKフォント）。独自のフォントを同梱する場合は、ライセンスを確認してADRを書く。
- 用途ごとのスタイルは次のとおり。

| 用途 | スタイル |
|---|---|
| 画面タイトル（大きいTopAppBar） | `displaySmall`か`headlineLarge`（Emphasizedも可） |
| タイムラインの日付の見出し | `titleMedium`（Emphasized） |
| リスト項目の主テキスト | `bodyLarge` |
| メタデータの値と補足 | `bodyMedium`か`bodySmall` |
| チップとボタン | `labelLarge` |
| 動画のタイムコードバッジ | `labelMedium`（数字は等幅にする。`fontFeatureSettings = "tnum"`） |

- フォントサイズを200%にしても、文字が切れたり重なったりしないようにする（§7）。

### 2.3 シェイプ

- M3Eのシェイプスケール（None、Extra small、Small、Medium、Large、Large increased、Extra large、Extra large increased、Extra extra large、Full）を`IrohacoTheme`の`Shapes`に定義する。
- 要素ごとのシェイプは次のとおり。

| 要素 | シェイプ |
|---|---|
| グリッドのサムネイル | Extra small（選択するとMediumに変形し、少し縮小する） |
| アルバムや検索結果のカード | MediumからLarge |
| ボトムシートとダイアログ | Extra large |
| FABと主要なボタン | M3Eのデフォルト（押すとシェイプが変わる） |
| 空状態のイラストやAI準備完了のバッジなどのアクセント | `MaterialShapes`（designsystemのラッパーから使う） |

- `MaterialShapes`によるシェイプの変形は状態の切り替え（読み込みから完了、未選択から選択）と空状態だけに使う。写真のサムネイルを装飾用のシェイプで切り抜かない。

### 2.4 モーション

- `MotionScheme.expressive()`をデフォルトとし、`IrohacoTheme`で設定する。アニメーションには`MaterialTheme.motionScheme`のスプリングを使う。
  - 位置、サイズ、シェイプの変化には`defaultSpatialSpec`、`fastSpatialSpec`、`slowSpatialSpec`を使う。
  - 色と不透明度の変化には`defaultEffectsSpec`、`fastEffectsSpec`、`slowEffectsSpec`を使い、バウンスさせない。
- グリッドからビューワーへの遷移は共有要素遷移（Shared Element）にする。戻る操作はPredictive Backのプレビューに連動させる。
- システムの「アニメーションを削除」（animator duration scale = 0）が有効な場合は、変形とバウンスを行わず即座に切り替える。判定は`core/designsystem`の`LocalReducedMotion`に集約する。
- スクロール中のグリッドでは負荷の高いアニメーションを実行しない（NFR-002）。

### 2.5 余白とエレベーション

- 4dpグリッドを使う。`IrohacoTokens.spacing`（`xxs=2, xs=4, s=8, m=12, l=16, xl=24, xxl=32`）を定義して参照する。
- 画面の左右の余白はCompactで16dp、Mediumで24dp、Expandedで24dpとし、Expandedではペイン間の余白も24dpとする。
- 階層はサーフェスの色で表し、影はFABやフローティングツールバーなどの浮いた要素だけに付ける。

## 3. 用途とコンポーネントの対応

| 用途 | コンポーネント | 備考 |
|---|---|---|
| メインナビゲーション（写真、アルバム、地図、AI、ライブラリ） | `NavigationSuiteScaffold` | タブは5つ。設定はトップバーから開く |
| 画面のヘッダー | Expressive `TopAppBar`（Small、Medium flexible、Large flexible） | スクロールすると折りたたむ |
| 検索 | トップバーの検索バー | 写真タブのトップバーから開く |
| 複数選択中の一括操作 | `HorizontalFloatingToolbar`（Medium以上は`VerticalFloatingToolbar`も可） | 共有、移動、削除、タグ、アルバムに追加 |
| 絞り込みの条件 | `FilterChip` | 種類、お気に入り、日付、評価、場所、タグを1列に並べる。タグはいくつ選んでも1つのチップにまとめる。条件を選ぶと、選んだチップを先頭に移し、すべて解除する`InputChip`（「N件を解除」）を左端に固定する。このチップは横にスクロールしても残る（SRCH-004） |
| 表示の切り替え（グリッドの列数、写真と動画） | `ButtonGroup`と`ToggleButton` | 単一選択の場合はconnected形式にする |
| 地図のまとめ方 | トップバーのアイコンと`DropdownMenu` | 表示を変えるだけで写真は減らないので、絞り込みのチップとは分ける |
| 一覧から1つを選ぶ（並べ替え、設定、接続先） | `ChoiceItem` | ラジオボタンは使わず、選んでいる項目の背景をメインの色（`primary`の12%）で薄く塗り、文字をメインの色にする。メニューの項目では角の丸くない`choiceHighlight`を使う |
| Embeddingモデルの切り替え | 検索の設定のシートに`FilterChip`を並べる。似た写真の画面では条件の下に並べる | めったに変えない設定なので、絞り込みのチップとは分ける。READYでないモデルには状態ラベルを付け、選択不可にする（AC-005） |
| インデックスの開始 | `SplitButton`（メインボタンで開始、サブボタンで動画の細かさを選択） | 確認ダイアログは初回だけ表示する。対象は開始ボタンの上の一覧で選択し、すぐに保存する |
| 主要な作成操作 | FAB | アルバムの作成など。1画面に1つ |
| 短い待ち時間（1秒から数秒） | `LoadingIndicator`、`ContainedLoadingIndicator` | 全画面の`CircularProgressIndicator`は使わない |
| 長い処理の進捗（インデックスの作成、ダウンロード） | `LinearWavyProgressIndicator`（進捗率を表示する） | 件数、残り時間、失敗数も表示する |
| アルバムの一覧 | グリッド | |
| 詳細情報とメタデータ | `ModalBottomSheet` | 写っている文字は6行まで表示し、「すべて表示」で全文を表示する。文字は選択してコピーできる |
| 会話と画像の切り替え（AIタブ） | `SingleChoiceSegmentedButtonRow` | |
| 外部送信の確認と、元に戻せない操作 | `AlertDialog` | 送信先、送信する内容、件数を示す（API-007） |
| 通知と取り消し | `Snackbar`（元に戻す操作を付ける） | 削除はゴミ箱への移動にし、元に戻せるようにする |
| 設定の項目 | Expressiveリスト項目と`Switch` | |
| 動画のシーン | 代表フレームとタイムコードバッジ（`Badge`をラップする） | タップすると`PlayVideoAt`を呼ぶ |

## 4. 画面ごとの仕様（PRD §8.1）

### 4.1 写真（タイムライン）

- トップバーにはストレージの選択ボタン、検索バー、並べ替え、「その他」を配置する。その下に、種類、お気に入り、日付、評価などのフィルターチップを置く。
- 日付の見出しはスクロールしても上部に固定する。
- ピンチで列数を変更する。範囲は、Compactが3〜28列、Mediumが5〜40列、Expandedが6〜45列とする。列数が多いほど1段階の増減幅を大きくし、数回のピンチで全体を見渡せるようにする。ピンチ操作ができないユーザーのために、「その他」のメニューからも列数を変更できるようにする。
- サムネイルは列数に合ったサイズで読み込む。
- 長押ししてからドラッグすると、範囲選択ができる。選択中は`FloatingToolbar`を表示する。
- 並べ替えや絞り込みに時間がかかる場合は、並べ替えのシートでは選んだ項目の背景に、シートを閉じているときは一覧の写真の上に、読み込み中と同じ光を流す（`movingLight`）。プログレスバーは表示しない。距離の順では、現在地を調べていることと、現在地が分からなかったこともシートに表示する。
- 位置情報のある写真と動画には、サムネイルの左下にピンを表示する。ファイルのGPSと、ユーザーが設定した場所の両方が対象になる。ピンは設定の「表示」で非表示にできる。

### 4.2 アルバム

お気に入りと、ユーザーが作成したアルバムをグリッドで表示する。アルバムはFABから作成する。

### 4.3 検索

写真タブの検索バーをタップすると、同じ画面上で検索が開く。

- 検索クエリに日付（去年の夏、先月、8月など）や、写真または動画の指定が含まれていれば、ルールベースで解析してチップに反映する。残りのキーワードで、写っているものと文字を検索する。
- チャットモデルがインストールされている場合は、続けてモデルがクエリを解析する。解析した条件が異なる場合はチップを差し替え、再検索する。解析中はその旨をバーの下に表示する。
- クエリに地名が含まれていれば、その場所のチップを表示する。オンの間はその場所の写真と動画だけを表示する。どのチップも解除できる。
- 結果は写真と動画のシーンを混在させてグリッドで表示し、ヒットした根拠を付ける。写真の中の文字でヒットした場合は、読み取った文字のうち検索した語の前後を表示し、その語に色を付ける。インデックスが完了していない場合は、その割合を表示する（SRCH-006）。
- 検索では回答を生成しない。結果の上に「この結果について聞く」を表示し、押すとAIタブに切り替える。AIタブでは、検索した文とその結果を最初のやり取りとして新しい会話を始め、続けて質問すると、その検索の条件を引き継いで回答する。

### 4.4 回答のカード

AIタブとビューワーの質問では、同じ形のカードを使う。

- 回答文、根拠の写真、AIが間違えることがあるという注記を、この順に配置する。回答文はストリーミングで表示する。出力が始まるまでは、回答の生成中であることを示す。
- 回答文では根拠を`[1]`のような番号で引用する。根拠の欄には回答で引用した写真だけを横に並べる。
- 根拠には番号と種類（「写真から」「メモから」「推測」）をテキストで表示する。「推測」は色と斜体でも区別する。TalkBackでは番号と種類を読み上げる。
- 動画のシーンには時刻を表示し、タップするとその時刻から再生する。
- 根拠から回答できない場合は、モデルに「分からない」と回答させる。類似度のしきい値で回答の可否を決めることはしない。類似度の意味は空間ごとに異なり、順位を統合したあとの結果には共通の基準がないためである。
- モデルがインストールされていない場合は、設定を開くボタンを表示する。回答を生成できなかった場合は、「再試行」を表示する。

### 4.5 AI

- 上部の切り替えで、「会話」と「画像」を選択する。
- 「会話」では、写真の検索や写真についての質問ができる。続けて質問すると、それまでの質問と回答も合わせてモデルに渡す。
- モデルがライブラリを調べた場合は、調べた内容を順に表示し、回答後は折りたたむ（ADR-0034）。
- 回答の対象期間が分かる場合は「地図で見る」を表示し、その期間で絞り込んだ地図を開く。
- 会話は保存し、あとから開いたり削除したりできるようにする。
- 「画像」では外部の画像モデルを使ってテキストから画像を生成する。保存した画像だけを写真に追加する。

### 4.6 地図

位置情報のある写真と動画を、クラスターごとにサムネイルで地図に表示する。日付で絞り込める。クラスターのまとめ方は、トップバーのメニューで「距離」と「都市ごと」から選ぶ。「都市ごと」では、拡大率に応じて都道府県、市区町村の順に単位を細かくする（ADR-0011）。「位置情報のない写真」を開くと、場所を設定できる。地図を使う前に、通信が発生することを示して許可を得る（ADR-0011）。

### 4.7 ライブラリ

フォルダのツリー、内蔵ストレージとSDカード、タグ、ゴミ箱を表示する。SDカードが未接続の場合は、グレーアウトだけでなく、状態を示すテキストとアイコンも表示する。

### 4.8 設定 > AI

上から順に、次の項目を配置する。

- インデックスの進捗: 進捗率を`LinearWavyProgressIndicator`で表示し、処理した件数、動画のシーン数、失敗数、残り時間、使用容量の見込みを並べる。一時停止、再開、中止と、失敗した項目の再試行ができる。
- インデックスの対象: 「この端末」と、接続済みのアカウントを並べ、チェックボックスと未インデックスの件数を表示する。フォルダは各行のボタンから開くシートで選択する。
- インデックスの開始: `SplitButton`を使い、動画の細かさもここで選択する。
- 検索用モデルとチャットモデル: 状態とともに一覧表示し、ダウンロード、一時停止、削除ができる。
- 外部モデル: デフォルトでは使用しない。有効にする場合は、用途ごとに確認する。

### 4.9 ビューワー

- 黒背景の全画面で表示する。タップすると、オーバーレイのボタン類の表示と非表示を切り替える。詳細はボトムシートに表示する。
- カメラのサムネイルなど、ほかのアプリがMediaStoreの写真や動画を開くときも、このビューワーで開く。ロック画面からの表示（`REVIEW_SECURE`）には対応しない（#231）。
- 「その他」の「AI に聞く」から、表示中の写真か、再生中のシーンについて質問できる。質問と回答を上から順に表示し、続けて質問する場合は、直前の最大3つの質問と回答をモデルに渡す。別の写真に移動するかシートを閉じると、質問と回答を消去する。

### 4.10 位置情報の履歴

設定の「プライバシー」、地図タブの「位置情報のない写真」、写真を選んだときの「場所を設定」から開く。Googleマップからエクスポートした`Timeline.json`を取り込み、GPSのない写真に場所の候補を設定する（ADR-0029）。

取り込み:

- 「Timeline.json を選択」でファイルを選択する。読み込めないファイルは理由を表示し、取り込まない。
- 「位置情報サービスを開く」で、エクスポート画面に近い端末の設定を開く。開けない端末では位置情報の設定を開く。

候補の一覧:

- 場所ごとに1行にまとめる。「日ごとに分ける」を選択すると、日付と場所ごとに分ける。「日付」で、撮影日の範囲を絞り込める。
- 各行には最初の写真、地名（なければ座標）、件数、撮影日を表示する。
- 右にスワイプすると確定、左にスワイプすると却下する。処理した写真はすぐに一覧から除外する。
- 行をタップすると展開し、地名と日付の全体、信頼度（滞在していた場所、移動中の場所、時刻が少し離れた移動中の場所）、サムネイル、確定と却下のボタンを表示する。オンライン地図を許可している場合は、地図も表示する。
- 展開した行で写真を選択すると、確定と却下は選択した写真だけに適用される。選択していない場合は、行のすべての写真に適用される。

候補のない写真:

- 「候補のない写真」のタブに、場所も候補もない写真を表示する。写真を選択して「場所を設定」を押すと、ほかの写真や候補にある地名から選べる。

写真を選択して開いた場合は、選択した写真の候補だけを表示する。ビューワーの詳細でも、1枚ずつ確定と却下ができる。確定した場所はアプリ内にのみ保存され、写真のファイルはビューワーから書き込むまで変更されない。

## 5. 状態の表示

状態はアイコン、テキスト、色の3つで示す。表示には`core/designsystem`の`StatusBadge`を使う。

| 状態 | 元になる値 | 色の役割 | アイコン（Material Symbols） | 表示の例 |
|---|---|---|---|---|
| 検索できる | `lifecycle_state = READY` | `primaryContainer` | `check_circle` | 検索できます |
| 作成中 | `lifecycle_state = BUILDING`、`VERIFYING` | `secondaryContainer` | `progress_activity`と進捗率 | インデックス作成中 42% |
| 未作成 | `lifecycle_state = PLANNED` | `surfaceContainerHighest` | `radio_button_unchecked` | インデックス未作成 |
| 更新が必要 | `lifecycle_state = STALE` | `tertiaryContainer` | `update` | 更新が必要 |
| 失敗 | `lifecycle_state = FAILED` | `errorContainer` | `error` | 失敗（理由を表示） |
| 削除中 | `lifecycle_state = DELETING` | `surfaceContainerHighest` | `delete` | 削除中 |
| SDカード未接続 | `access_state = OFFLINE` | `surfaceContainerHighest` | `sd_card_alert` | SDカード未接続 |
| 権限なし | `access_state = INACCESSIBLE` | `errorContainer` | `lock` | アクセス権限がありません |
| 低カバレッジ | インデックスの対象範囲から算出 | `tertiaryContainer` | `data_alert` | 一部のみインデックス済み |
| AI未導入 | モデルプロファイルがない | `surfaceContainerHigh` | `smart_toy` | AIモデル未インストール（設定を開く） |

- `lifecycle_state`は`embedding_spaces.lifecycle_state`、`access_state`は`media_sources.access_state`を指す。状態名と遷移は[`docs/design/INDEX_STATE_MACHINE.md`](./INDEX_STATE_MACHINE.md)と[`database/schema.sql`](../../database/schema.sql)に合わせる。UIの文言はstringsリソースに置く。

## 6. 画面サイズとシステムへの対応

- Window Size Class（Compact、Medium、Expanded、Large、Extra-large）でレイアウトを切り替える。横画面、折りたたみ端末、タブレットでは`ListDetailPaneScaffold`を使う（例: ライブラリとフォルダの中身、検索結果と詳細）。
- Edge-to-Edgeで表示する。インセットは`WindowInsets`で扱い、グリッドはシステムバーの下までスクロールさせる。
- Predictive Backに対応する。シート、検索、ビューワー、選択モードの解除が対象になる。
- 画面の回転やプロセスの再生成後も、スクロール位置、選択状態、ビューワーの位置を復元する。

## 7. アクセシビリティ

- タッチターゲットは48×48dp以上にする。サムネイルの見た目が小さい場合でも、このサイズのターゲットを確保する。
  - 例外として、タイムラインを10列以上にした表示は全体を見渡すためのものであり、セルは48dpより小さくなる。この場合も、メニューの「列を減らす」でいつでもセルを大きくしてから操作できる。
- TalkBackがサムネイルの種類、撮影日時、長さ（動画の場合）、選択状態を読み上げるように`contentDescription`を設定する。ピンチやドラッグ選択などの独自のジェスチャーには、同じ操作ができるメニューも用意する。
- フォントサイズを200%、表示サイズを最大にしてもレイアウトが崩れないようにする。
- コントラスト比は本文で4.5:1以上、大きい文字とUI部品で3:1以上にする。High contrastのスキームで確認する。
- アニメーションを減らす設定には§2.4のとおり従う。

## 8. `core/designsystem`の構成と実装ルール

| パッケージ | 内容 |
|---|---|
| `theme/` | `IrohacoTheme`、カラースキームの生成、タイポグラフィ、シェイプ、モーションの設定 |
| `tokens/` | `IrohacoTokens`（余白など、時間以外の定数）、カラーパレット |
| `component/` | `StatusBadge`、`MediaThumbnail`、`GridMediaCell`、`VideoPlayer`などの共通コンポーネント |
| `icon/` | `IrohacoIcons`（Material Symbolsへの参照を集約したもの） |
| `motion/` | `LocalReducedMotion`、共有要素遷移の補助 |
| `preview/` | `@IrohacoPreviews`（Light、Dark、Dynamic Color無効、フォントサイズ2.0倍、Compact、Expanded） |

- 共通コンポーネントには`@IrohacoPreviews`のプレビューを付ける。
- designsystemの全コンポーネントと主な画面には、Light、Dark、フォントサイズ2.0倍のスクリーンショットテストを用意し、CIで比較する。ツールはRoborazziで、`@IrohacoPreviews`を付けたプレビューから自動でテストを生成する。参照画像は`src/test/screenshots/`に置き、意図的に見た目を変更した場合は`./gradlew recordRoborazziDebug`で撮り直してコミットする。
- 画面のモジュールで、色のハードコード（`Color(0x`）、`MaterialTheme`以外のテーマ、実験的APIのアノテーションを使っていないかを、レビューで確認する。
- 文字列はすべてリソースに置き、日本語と英語を用意する。

## 9. 禁止事項

- Googleのアプリに固有の画面、ブランド、アイコン、イラストを模倣すること（ARCHITECTURE R-10）。
- 写真と動画の上に、装飾用のシェイプ、グラデーション、強調色を重ねること。
- 画面のモジュールで、色、寸法、アニメーションの時間をハードコードすることと、実験的APIを直接使うこと。
- 状態を色だけで伝えること。
- AIの処理中に、全画面のローディングでギャラリーの操作を妨げること。

## 10. UIレビューのチェックリスト（PRの完了条件）

- [ ] `IrohacoTheme`とトークンだけを使い、値をハードコードしていない
- [ ] 実験的APIを`core/designsystem`内だけで使っている
- [ ] Light、Dark、Dynamic Color無効、High contrastで表示を確認した
- [ ] フォントサイズ200%とTalkBackで操作できる
- [ ] CompactとExpandedのレイアウトを確認した（対象の画面のみ）
- [ ] Edge-to-EdgeとPredictive Backに対応している
- [ ] 状態の表示が§5に従っている
- [ ] アニメーションを減らす設定のときに、即座に切り替わる
- [ ] スクリーンショットテストを追加または更新した

## 11. 参考資料（2026-10-19確認）

- Material 3 Expressive: https://m3.material.io/blog/building-with-m3-expressive
- Material Design 3: https://m3.material.io/
- Material 3 in Compose: https://developer.android.com/develop/ui/compose/designsystems/material3
- Compose Material 3 リリースノート: https://developer.android.com/jetpack/androidx/releases/compose-material3
- Material Symbols: https://fonts.google.com/icons
- Adaptive layouts in Compose: https://developer.android.com/develop/ui/compose/layouts/adaptive
- Predictive back: https://developer.android.com/guide/navigation/custom-back/predictive-back-gesture
