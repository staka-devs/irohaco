# 画面のデザイン（Material 3 Expressive）

- 文書ID: IRO-DESIGN-001
- バージョン: 1.0.0
- 作成日: 2026-10-19
- 状態: 確定
- 要求仕様: [`PRD.md`](../product/PRD.md) §2.1 G-06、§8
- アーキテクチャ: [`ARCHITECTURE.md`](./ARCHITECTURE.md) §11（UIアーキテクチャ）
- 実装先: `core/designsystem/`（トークン、テーマ、共通コンポーネント、モーション）

この文書はIrohacoの画面をMaterial 3 Expressive（以下M3E）に合わせて作るための決まりである。画面と部品の実装とレビューは、この文書に従う。M3Eの公式ガイドラインと食い違うときは公式に合わせ、この文書を直す。

## 0. デザイン原則

1. 写真と動画を主役にする。写真の上には装飾（形の変化、強調色、大きな枠）を載せない。M3Eらしい表現は操作、状態、画面の切り替えに使う。
2. 1つの画面で主な操作は1つに絞り、大きさ、色、形で目立たせる（例: 検索、インデックスの作成、選択中のまとめての操作）。
3. AIのモデルがない、索引がない、作成中、更新が必要、SDカードが外れている、権限がない、という状態を区別して表示する（PRD §8.2）。進み具合と待ち状態は必ず画面に出す。
4. AIの細かい設定は必要になったときに見せる。AIが失敗しても、ギャラリーの操作は止めない。
5. Compose Material 3の公式コンポーネントを使う。公式にないものだけを`core/designsystem`内で作る（ARCHITECTURE R-10）。

## 1. 技術基盤

| 項目 | 規定 |
|---|---|
| UIライブラリ | Jetpack Compose と`androidx.compose.material3`（M3E APIを含む1.5系）。バージョンはversion catalogで固定し、ベータ版から安定版への切り替えはIssueで扱う |
| 画面の大きさへの対応 | `material3-adaptive`、`material3-adaptive-navigation-suite`（`NavigationSuiteScaffold`）、`ListDetailPaneScaffold` |
| テーマ | `MaterialExpressiveTheme`を`IrohacoTheme`で包む。アプリでは`IrohacoTheme`以外のテーマを直接使わない |
| 実験的API | `@ExperimentalMaterial3ExpressiveApi`などの付いたAPIは、`core/designsystem`の中だけで使う。画面のモジュール（`feature/`）では、安定したAPIか、`core/designsystem`の部品を使う |
| アイコン | Material Symbols（Rounded。可変フォント軸はFILL 0/1、wght 400、GRAD 0、opsz 24）。選択状態はFILL=1にする |
| 画像の読み込み | Coil系。サムネイルのプレースホルダー色は`surfaceContainerHigh` |

### 1.1 2026-10-19時点のAPIの状況（Material3 1.5.0-beta01）

- 安定API: Expressiveボタン、`ButtonGroup`、`SplitButton`、`ToggleButton`、`FloatingToolbar`、FABと`FloatingActionButtonMenu`、Expressiveメニュー、Expressiveリスト項目、Expressive `TopAppBar`
- 実験的API（使うには注釈が要る）: `LoadingIndicator`、`MaterialShapes`。そのほかのAPIは各APIリファレンスのアノテーションで確かめる
- ライブラリを更新したらこの一覧を直し、注釈が要らなくなったAPIのラッパーを見直す

## 2. デザイントークン

画面のモジュール（`feature/`）では、色の値（`Color(0x…)`）、dpとspの数値、アニメーションの時間を直接書かない。`MaterialTheme`か`IrohacoTokens`の値を使う。

### 2.1 色

- 既定は端末の壁紙から作られるDynamic Color（Material You。`dynamicLightColorScheme` / `dynamicDarkColorScheme`）にする。
- 設定の「端末の色を使用」をオフにすると、次の3つのタブから色を選べる。オンのとき、タブは選べない。オフにした直後はBlue 500を使う。
  - 基本: 10色の丸い見本
  - パレット: Material UIの19の色相と、それぞれの14の濃さ（`MaterialPalette`）
  - カラーコード: `#RRGGBB`の入力
- 選んだ色をもとに、MaterialKolorでライトとダークの配色を作る。
- 設定の「コントラスト」で、「端末の設定」（既定。Android 14以降のシステムの設定）、「標準」、「中」、「高」を選べる。端末の壁紙の色を使うときに標準以外を選んだ場合は、壁紙から作られた主の色をシードにしてスキームを作り直す。
- Dynamic Colorを使えないとき、プレビュー、スクリーンショットテストではBlue 500（#2196F3）をシードにしたスキームを使う。
- 色は役割で選ぶ。主操作は`primary`、補助の操作は`secondary`か`tertiary`、面は`surface*`、エラーは`error`を使う。面の階層は`surfaceContainerLowest`から`Highest`までの5段で表し、影より面の色で区別する。
- ビューワーと動画プレイヤーは、テーマに関係なく黒背景にし、前景は白系にする。重ねるUIは`scrim`系の半透明の背景に載せる。
- 状態は色だけで伝えない（§5）。

### 2.2 文字

- M3のタイプスケール15スタイルと、Emphasizedスタイルを使う。Emphasizedは見出し、主操作、選択状態のような強調する箇所だけに使う。
- フォントはシステム既定を使う（日本語はシステムのCJKフォント）。独自のフォントを同梱するときは、ライセンスを確かめてADRを起こす。
- 用途ごとのスタイルは次のとおりとする。

| 用途 | スタイル |
|---|---|
| 画面タイトル（大きいTopAppBar） | `displaySmall`か`headlineLarge`（Emphasizedも可） |
| タイムラインの日付の見出し | `titleMedium`（Emphasized） |
| リスト項目の主テキスト | `bodyLarge` |
| メタデータの値と補足 | `bodyMedium`か`bodySmall` |
| チップとボタン | `labelLarge` |
| 動画のタイムコードバッジ | `labelMedium`（数字は等幅にする。`fontFeatureSettings = "tnum"`） |

- 文字の倍率を200%にしても、文字が切れたり重なったりしないようにする（§7）。

### 2.3 形

- M3Eのシェイプスケール（None、Extra small、Small、Medium、Large、Large increased、Extra large、Extra large increased、Extra extra large、Full）を`IrohacoTheme`の`Shapes`に定義する。
- 要素ごとのシェイプは次のとおりとする。

| 要素 | シェイプ |
|---|---|
| グリッドのサムネイル | Extra small（選択するとMediumへ変形し、少し縮める） |
| アルバムや検索結果のカード | MediumからLarge |
| ボトムシートとダイアログ | Extra large |
| FABと主ボタン | M3Eの既定（押すとシェイプが変わる） |
| 空状態のイラストやAI準備完了のバッジなどのアクセント | `MaterialShapes`（designsystemのラッパーから使う） |

- `MaterialShapes`によるシェイプの変形は状態の切り替え（読み込みから完了、未選択から選択）と空状態だけに使う。写真のサムネイルを装飾のシェイプで切り抜かない。

### 2.4 動き

- `MotionScheme.expressive()`を既定にして`IrohacoTheme`から渡す。アニメーションには`MaterialTheme.motionScheme`のスプリングを使う。
  - 位置、サイズ、シェイプの変化には`defaultSpatialSpec`、`fastSpatialSpec`、`slowSpatialSpec`を使う。
  - 色と不透明度の変化には`defaultEffectsSpec`、`fastEffectsSpec`、`slowEffectsSpec`を使い、バウンスさせない。
- グリッドからビューワーへの遷移は共有要素遷移（Shared Element）にする。戻る操作はPredictive Backのプレビューに合わせて動かす。
- システムの「アニメーションを削除」（animator duration scale = 0）が有効なときは、変形とバウンスをやめてすぐに切り替える。判定は`core/designsystem`の`LocalReducedMotion`にまとめる。
- スクロール中のグリッドでは重いアニメーションを動かさない（NFR-002）。

### 2.5 余白と重なり

- 4dpグリッドを使う。`IrohacoTokens.spacing`（`xxs=2, xs=4, s=8, m=12, l=16, xl=24, xxl=32`）を定義して参照する。
- 画面の左右の余白はCompactで16dp、Mediumで24dp、Expandedで24dpとし、Expandedではペインの間も24dp空ける。
- 階層は面の色で表し、影はFABや浮いたツールバーのような浮いている要素だけに付ける。

## 3. 用途とコンポーネントの対応

| 用途 | コンポーネント | 備考 |
|---|---|---|
| 主なナビゲーション（写真、アルバム、地図、AI、ライブラリ） | `NavigationSuiteScaffold` | タブは5つ。設定は上のバーから開く |
| 画面のヘッダー | Expressive `TopAppBar`（Small、Medium flexible、Large flexible） | スクロールすると折りたたむ |
| 検索の入口 | 上のバーに置いた検索欄 | 写真タブの上のバーから開く |
| 複数選択中の一括操作 | `HorizontalFloatingToolbar`（Medium以上は`VerticalFloatingToolbar`も可） | 共有、移動、削除、タグ、アルバムに追加 |
| 絞り込みの条件 | `FilterChip`、`InputChip` | 意味、日時、位置、文字、メモ（SRCH-004） |
| 表示の切り替え（グリッドの密度、写真と動画） | `ButtonGroup`と`ToggleButton` | 1つだけ選ぶものはconnected形式にする |
| Embeddingモデルの切り替え | 2〜3件なら`ButtonGroup`、それより多ければ`ExposedDropdownMenu` | READYでないモデルは状態ラベルを付け、選べなくするか警告を出す（AC-005） |
| インデックスの開始 | `SplitButton`（主ボタンで開始、副ボタンで動画の品質を選ぶ） | 確認ダイアログは初回だけ出す。対象は開始ボタンの上の一覧で選び、その場で保存する |
| 作成の主な操作 | FAB | アルバムの作成など。1画面に1つ |
| 短い待ち時間（1秒から数秒） | `LoadingIndicator`、`ContainedLoadingIndicator` | 全画面の`CircularProgressIndicator`は使わない |
| 長い処理の進捗（索引作成、ダウンロード） | `LinearWavyProgressIndicator`（進捗率を表示する） | 件数、残り、失敗数も並べて出す |
| アルバムの一覧 | グリッド | |
| 詳細情報とメタデータ | `ModalBottomSheet` | |
| 会話と画像の切り替え（AIタブ） | `SingleChoiceSegmentedButtonRow` | |
| 外部送信の確認と、元に戻せない操作 | `AlertDialog` | 送信先、送信する内容、件数を示す（API-007） |
| 通知と取り消し | `Snackbar`（元に戻す操作を付ける） | 削除はゴミ箱への移動にし、元に戻せるようにする |
| 設定の項目 | Expressiveリスト項目と`Switch` | |
| 動画の区間 | 代表フレームとタイムコードバッジ（`Badge`をラップする） | タップすると`PlayVideoAt`を呼ぶ |

## 4. 画面ごとの決まり（PRD §8.1）

### 4.1 写真（タイムライン）

- 上のバーには保存先を選ぶボタン、検索欄、並べ替え、「その他」を並べる。バーの下に、種類、お気に入り、日付、評価などの絞り込みのチップを置く。
- 日付の見出しはスクロールしても上に残す。
- ピンチで列の数を変える。範囲は、Compactが3〜28列、Mediumが5〜40列、Expandedが6〜45列とする。列が増えるほど1段の差を大きくし、数回で全体を見渡せるようにする。ピンチを使えない人のために、「その他」のメニューでも列の数を変えられるようにする。
- サムネイルは列の数に合った大きさで読み込む。
- 長押ししてからドラッグすると、範囲を選べる。選択中は`FloatingToolbar`を出す。
- 場所の付いた写真と動画には、サムネイルの左下にピンを出す。ファイルのGPSと、利用者が付けた場所の両方が対象になる。ピンは設定の「表示」で消せる。

### 4.2 アルバム

お気に入りと、利用者が作ったアルバムをグリッドで並べる。アルバムはFABから作る。

### 4.3 検索

写真タブの検索欄をタップすると、その場で検索が開く。

- 検索の文に日付（去年の夏、先月、8月など）や、写真か動画かが入っていれば、規則で読み取ってチップに当てる。残りの言葉で、写っているものと文字を探す。
- 回答用のモデルが入っているときは、続けてモデルが文を読む。読み取った条件が違えばチップを差し替え、探し直す。読んでいる間は、そのことをバーの下に出す。
- 文に場所の名前が入っていれば、その場所のチップを出す。オンの間はその場所の写真と動画だけを出す。どのチップも外せる。
- 結果は写真と動画の場面を混ぜてグリッドで並べ、一致した根拠を添える。索引が全体に届いていないときは、その割合を出す（SRCH-006）。
- 文が質問だったときは、結果から答えを作って出す。「この結果について AI に聞く」でも答えを作れる。

### 4.4 回答のカード

検索、AIタブ、ビューワーの質問では、同じ形のカードを使う。

- 回答の文、根拠の写真、AIが間違えることがあるという注記を、この順に置く。文は、モデルが書いた順に出す。書き始めるまでは、答えを作っていることを示す。
- 回答の文は根拠を`[1]`のような番号で引く。根拠の欄には、回答が引いた写真だけを横に並べる。
- 根拠には、番号と種類（「写真から」「メモから」「推測」）を文字で出す。「推測」は色と斜体でも区別する。TalkBackでは、番号と種類を読み上げる。
- 動画の場面には時刻を出し、タップするとその時刻から再生する。
- 根拠から答えられないときは、モデルに「分からない」と答えさせる。類似度がいくつ以下なら答えない、という決め方はしない。類似度の意味は空間ごとに違い、順位を統合したあとの結果には共通の目安がないためである。
- モデルが入っていないときは、設定を開くボタンを出す。答えを作れなかったときは、「もう一度」を出す。

### 4.5 AI

- 上の切り替えで、「会話」と「画像」を選ぶ。
- 「会話」では写真を探したり、写真について質問したりする。続けて質問すると、前の問いと答えも合わせてモデルに渡す。
- モデルがライブラリを調べたときは、何を調べたかを順に出し、答えのあとは畳む（ADR-0034）。
- 回答の期間が分かるときは「地図で見る」を出し、その期間に絞った地図を開く。
- 会話は残しておき、あとから開いたり消したりできるようにする。
- 「画像」では外部の画像モデルで、言葉から画像を作る。保存した画像だけを写真に加える。

### 4.6 地図

場所の付いた写真と動画を、まとまりごとにサムネイルで地図に並べる。日付で絞り込める。「場所のない写真」を開くと、場所を付けられる。地図を使う前に、通信することを示して許可を得る（ADR-0011）。

### 4.7 ライブラリ

フォルダのツリー、内蔵ストレージとSDカード、タグ、ゴミ箱を並べる。SDカードが外れているときは、灰色にするだけで済ませず、状態の文字とアイコンで示す。

### 4.8 設定 > AI

上から順に、次のものを置く。

- 索引の進み具合: 進捗率を`LinearWavyProgressIndicator`で出し、処理した件数、動画の場面の数、失敗の数、残り時間、使う容量の見込みを並べる。一時停止、再開、中止と、失敗したものの再試行ができる。
- 索引を作る場所: 「この端末」と、つないだアカウントを並べ、チェックと未索引の件数を出す。フォルダは行のボタンから開くシートで選ぶ。
- 索引の開始: `SplitButton`に置き、動画の細かさもここで選ぶ。
- 検索用と回答用のモデル: 状態を付けて並べ、ダウンロード、一時停止、削除ができる。
- 外部のモデル: 既定では使わない。有効にするときは、用途ごとに確認する。

### 4.9 ビューワー

- 黒い背景の全画面にする。タップすると、上に重ねたボタン類を出したり隠したりする。詳細はボトムシートに出す。
- カメラのサムネイルなど、ほかのアプリがMediaStoreの写真や動画を開くときも、このビューワーで開く。ロック画面からの表示（`REVIEW_SECURE`）は受けない（#231）。
- 「その他」の「AI に聞く」で、開いている写真か、再生中の場面について質問できる。問いと答えを上から順に並べ、続けて質問するときは、直前の3つまでの問いと答えをモデルに渡す。別の写真に移るかシートを閉じると、問答を消す。

### 4.10 位置情報の履歴

設定の「プライバシー」、地図タブの「場所のない写真」、写真を選んだときの「場所を付ける」から開く。Googleマップから書き出した`Timeline.json`を取り込み、GPSのない写真に場所の候補を付ける（ADR-0029）。

取り込み:

- 「Timeline.json を選ぶ」でファイルを選ぶ。読めないファイルは理由を出して取り込まない。
- 「位置情報サービスを開く」で、書き出しの画面に近い端末の設定を開く。開けない端末では位置情報の設定を開く。

候補の一覧:

- 場所ごとに1行にまとめる。「日ごとに分ける」を選ぶと、日付と場所ごとに分ける。「日付」で、撮った日の範囲に絞れる。
- 1行には最初の写真、場所の名前（なければ座標）、件数、撮った日を出す。
- 右へスワイプすると確定、左へスワイプすると却下する。処理した写真はすぐに一覧から消す。
- 行をタップすると開き、場所の名前と日付の全体、確かさ（滞在していた場所、移動中の場所、時刻が少し離れた移動中の場所）、サムネイル、確定と却下のボタンを出す。オンライン地図を許可しているときは、地図も出す。
- 開いた行で写真を選ぶと、確定と却下は選んだ写真だけに効く。選んでいないときは、行の全部に効く。

候補のない写真:

- 「候補のない写真」のタブに、場所も候補もない写真を並べる。写真を選んで「場所を付ける」を押すと、ほかの写真や候補にある場所の名前から選べる。

写真を選んで開いたときは、選んだ写真の候補だけを出す。ビューワーの詳細でも、1枚ずつ確定と却下ができる。確定した場所はアプリの中にだけ付き、写真のファイルはビューワーから書き込むまで変えない。

## 5. 状態の表示

状態はアイコン、文字、色の3つで示す。表示には`core/designsystem`の`StatusBadge`を使う。

| 状態 | 元になる値 | 色の役割 | アイコン（Material Symbols） | 表示の例 |
|---|---|---|---|---|
| 検索できる | `lifecycle_state = READY` | `primaryContainer` | `check_circle` | 検索できます |
| 索引作成中 | `lifecycle_state = BUILDING`、`VERIFYING` | `secondaryContainer` | `progress_activity`と進捗率 | 索引作成中 42% |
| 未索引 | `lifecycle_state = PLANNED` | `surfaceContainerHighest` | `radio_button_unchecked` | 未索引 |
| 更新が必要 | `lifecycle_state = STALE` | `tertiaryContainer` | `update` | 更新が必要 |
| 失敗 | `lifecycle_state = FAILED` | `errorContainer` | `error` | 失敗（理由を表示） |
| 削除中 | `lifecycle_state = DELETING` | `surfaceContainerHighest` | `delete` | 削除中 |
| SDカード未接続 | `access_state = OFFLINE` | `surfaceContainerHighest` | `sd_card_alert` | SDカード未接続 |
| 権限なし | `access_state = INACCESSIBLE` | `errorContainer` | `lock` | アクセス権限がありません |
| 低カバレッジ | 索引の対象範囲から算出 | `tertiaryContainer` | `data_alert` | 低カバレッジ |
| AI未導入 | モデルのプロファイルがない | `surfaceContainerHigh` | `smart_toy` | AIモデル未導入（設定を開く） |

- `lifecycle_state`は`embedding_spaces.lifecycle_state`、`access_state`は`media_sources.access_state`を指す。状態の名前と遷移は[`docs/design/INDEX_STATE_MACHINE.md`](./INDEX_STATE_MACHINE.md)と[`database/schema.sql`](../../database/schema.sql)に合わせる。UIの文言はstringsリソースに置く。

## 6. 画面の大きさとシステムへの対応

- Window Size Class（Compact、Medium、Expanded、Large、Extra-large）でレイアウトを切り替える。横画面、折りたたみ端末、タブレットでは`ListDetailPaneScaffold`を使う（例: ライブラリとフォルダの中身、検索結果と詳細）。
- Edge-to-Edgeにする。インセットは`WindowInsets`で扱い、グリッドはシステムバーの下までスクロールさせる。
- Predictive Backに対応する。シート、検索、ビューワー、選択モードの解除が対象になる。
- 画面の回転とプロセスの再生成のあとも、スクロール位置、選択状態、ビューワーの位置を戻す。

## 7. アクセシビリティ

- タッチターゲットは48×48dp以上にする。サムネイルは見た目が小さくても、この大きさのターゲットを確保する。
  - 例外として、タイムラインを10列以上に詰めた表示は全体を見渡すためのもので、セルは48dpより小さくなる。このときも、メニューの「列を減らす」でいつでもセルを大きくしてから操作できる。
- TalkBackではサムネイルについて種類、撮影日時、動画なら長さ、選択状態を読み上げるよう`contentDescription`を付ける。ピンチやドラッグ選択のような独自のジェスチャーには、同じことができるメニュー操作も用意する。
- 文字の倍率を200%にし、表示サイズを最大にしてもレイアウトが崩れないようにする。
- コントラスト比は本文で4.5:1以上、大きい文字とUI部品で3:1以上にする。High contrastのスキームで確かめる。
- アニメーションを減らす設定には§2.4のとおり従う。

## 8. `core/designsystem`の構成と実装の決まり

| パッケージ | 中身 |
|---|---|
| `theme/` | `IrohacoTheme`、配色の生成、文字のスタイル、シェイプ、アニメーションの設定 |
| `tokens/` | `IrohacoTokens`（余白など、時間以外の定数）、色のパレット |
| `component/` | `StatusBadge`、`MediaThumbnail`、`GridMediaCell`、`VideoPlayer`などの共通コンポーネント |
| `icon/` | `IrohacoIcons`（Material Symbolsの参照をまとめたもの） |
| `motion/` | `LocalReducedMotion`、共有要素遷移の補助 |
| `preview/` | `@IrohacoPreviews`（Light、Dark、Dynamic Color無効、文字の倍率2.0、Compact、Expanded） |

- 共通コンポーネントには`@IrohacoPreviews`のプレビューを付ける。
- designsystemの全コンポーネントと主な画面には、Light、Dark、文字の倍率2.0のスクリーンショットテストを用意し、CIで比べる。ツールはRoborazziで、`@IrohacoPreviews`を付けたプレビューから自動でテストを作る。参照画像は`src/test/screenshots/`に置き、見た目を意図して変えたときは`./gradlew recordRoborazziDebug`で撮り直してコミットする。
- 画面のモジュールで、色の直接の指定（`Color(0x`）、`MaterialTheme`以外のテーマ、実験的APIの注釈を使っていないかを、レビューで確かめる。
- 文字列はすべてリソースに置き、日本語と英語を用意する。

## 9. 禁止事項

- Googleのアプリに固有の画面、ブランド、アイコン、イラストをまねること（ARCHITECTURE R-10）。
- 写真と動画の表示面に、装飾のシェイプ、グラデーション、強調色を重ねること。
- 画面のモジュールで、色、寸法、アニメーションの時間を直接書くことと、実験的APIを直接使うこと。
- 状態を色だけで伝えること。
- AIの処理中に、全画面のローディングでギャラリーの操作を止めること。

## 10. UIレビューのチェックリスト（PRの完了条件）

- [ ] `IrohacoTheme`とトークンだけを使い、値を直接書いていない
- [ ] 実験的APIを`core/designsystem`の中だけで使っている
- [ ] Light、Dark、Dynamic Color無効、High contrastで表示を確かめた
- [ ] 文字の倍率200%とTalkBackで操作できる
- [ ] CompactとExpandedのレイアウトを確かめた（対象の画面だけ）
- [ ] Edge-to-EdgeとPredictive Backに対応している
- [ ] 状態の表示が§5に従っている
- [ ] アニメーションを減らす設定のとき、すぐに切り替わる
- [ ] スクリーンショットテストを追加または更新した

## 11. 参考資料（2026-10-19確認）

- Material 3 Expressive: https://m3.material.io/blog/building-with-m3-expressive
- Material Design 3: https://m3.material.io/
- Material 3 in Compose: https://developer.android.com/develop/ui/compose/designsystems/material3
- Compose Material 3 リリースノート: https://developer.android.com/jetpack/androidx/releases/compose-material3
- Material Symbols: https://fonts.google.com/icons
- Adaptive layouts in Compose: https://developer.android.com/develop/ui/compose/layouts/adaptive
- Predictive back: https://developer.android.com/guide/navigation/custom-back/predictive-back-gesture
