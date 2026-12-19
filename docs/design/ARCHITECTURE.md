# アーキテクチャと技術仕様

- 文書ID: IRO-ARCH-001
- バージョン: 1.0.0
- 作成日: 2026-10-18
- 確定日: 2026-10-19
- 状態: 確定
- 対象プラットフォーム: Android（ハイエンド機種1台を基準端末とする）
- 要求仕様: [`PRD.md`](../product/PRD.md)
- 技術: KotlinとJetpack Composeで作るAndroidネイティブアプリ。クリーンアーキテクチャとPorts & Adaptersに従う
- この文書のKotlinのコードは考え方を示す例で、実際の型やメソッドの名前とは一致しないことがある。試験の結果は[`docs/verification/`](../verification/)に置く。

## 0. 設計上の前提

- 写真と動画は、どちらも`MediaAsset`として扱う。動画は時刻付きのセグメント（区間）とフレームに分け、場面ごとに検索できるようにする。
- メタデータはDBの値を正とする。原本のEXIFを変えるのは、利用者が操作し、権限があり、書き込みの結果を検証できるときだけにする。
- Embeddingモデルごとに別々の索引を持つ。モデルを切り替えるときに、別のモデルのベクトルを混ぜない。
- MediaStoreとの同期と、AIの索引の作成は分ける。最初の索引は、利用者が操作したときだけ作り始める。
- 外部のAIとAPIは既定で無効にし、用途ごとに許可する。APIの障害時に、無断でクラウドへ切り替えない。
- AIのモデルがないとき、壊れているとき、読み込めないとき、ネットワークがないときも、ギャラリーは使える。
- AIの推測、利用者の記録、EXIF、OCRは、根拠の種類と確かさを分けて持つ。原本に保存されている情報を無断で書き換えない。

## 1. 論理コンポーネント

```mermaid
flowchart TB
  UI["画面（Compose、Material 3 Expressive）"] --> APP["ユースケース"]
  APP --> DOMAIN["ドメインとPort（インターフェース）"]
  APP --> INDEX["索引の作成"]
  APP --> POLICY["許可の確認（外部送信、権限、端末の負荷）"]
  DOMAIN --> MEDIA["メディアのPort"]
  DOMAIN --> SEARCH["検索のPort"]
  DOMAIN --> AIPORT["EmbeddingとAI生成のPort"]
  MEDIA --> MS["MediaStore、SAF"]
  MEDIA --> META["EXIF、XMP、IPTCの読み書き"]
  MEDIA --> DB[("Room、SQLite")]
  SEARCH --> DB
  AIPORT --> LOCAL["端末のモデル（LiteRT-LM）"]
  AIPORT --> REMOTE["外部のAPI（許可したときだけ）"]
  INDEX --> FRAME["動画のフレームの取り出し"]
  INDEX --> OCR["端末での文字の読み取り（OCR）"]
  INDEX --> AIPORT
  INDEX --> DB
  POLICY -. 確認 .-> REMOTE
  POLICY -. 確認 .-> INDEX
```

依存の向きは、画面 → ユースケース → ドメインとPort ← 実装（Infrastructure）とする。ドメインは、Androidのフレームワーク、Room、LiteRT-LM、HTTPクライアントを参照しない。推論、画像の読み込み、保存の実装は、Portを通してユースケースに渡す。

### 1.1 モジュール構成

矢印はGradleのモジュールの依存を表す。`app`はすべてのモジュールを組み立てる。

```mermaid
flowchart TB
  app["app"]
  subgraph feature["feature（画面）"]
    timeline["timeline"]
    settings["settings"]
  end
  subgraph core["core"]
    application["application"]
    contracts["contracts"]
    domain["domain"]
    designsystem["designsystem"]
    database["database"]
  end
  subgraph infrastructure["infrastructure（外部とのやり取り）"]
    media["android-media"]
    preferences["preferences"]
    localai["local-ai"]
    backup["backup"]
    cloud["cloud"]
    remoteai["remote-ai"]
  end
  app --> feature
  app --> infrastructure
  app --> database
  feature --> application
  feature --> designsystem
  application --> contracts
  contracts --> domain
  designsystem --> contracts
  database --> contracts
  infrastructure --> contracts
  remoteai --> application
```

| モジュール | 役割 |
|---|---|
| `app` | アプリの起動、画面の切り替え、依存の組み立て、前面サービス |
| `core/domain` | 値オブジェクトと、守るべき条件 |
| `core/contracts` | Port（インターフェース）と、画面に渡すデータの型 |
| `core/application` | ユースケース（同期、検索、索引、質問、バックアップなど） |
| `core/database` | Roomのエンティティと問い合わせ、全文検索、ベクトルの検索 |
| `core/designsystem` | テーマ、共通の部品、アイコン、アニメーション |
| `feature/timeline` | 写真、アルバム、地図、AI、ライブラリ、ビューワーの画面 |
| `feature/settings` | 設定の画面 |
| `infrastructure/android-media` | MediaStore、SAF、権限、EXIF、XMP、IPTC、動画のフレーム |
| `infrastructure/preferences` | 設定の保存（DataStore） |
| `infrastructure/local-ai` | 端末のモデルの取得と実行（LiteRT-LM）、文字の読み取り（ML Kit） |
| `infrastructure/remote-ai` | 外部のAPIの形式ごとの通信 |
| `infrastructure/backup` | 暗号化したバックアップのファイル |
| `infrastructure/cloud` | クラウドのサービスへのログインと通信 |
| `benchmark` | 起動とスクロールの計測 |

モジュールは`src/`の下に置く。この文書では、`src/`を省いてモジュールの名前で書く。参照DDL（`schema.sql`）とそのテストは`database/`に、文書は[`docs/`](../)に置く。

ビルドの構成は次のとおりとする。

| 項目 | 値 |
|---|---|
| minSdk | 33（Android 13。ADR-0012） |
| compileSdk / targetSdk | 37 |
| ビルド | Gradle 9.8.1、Android Gradle Plugin 9.4.1、Kotlin 2.4.21、JDK 21（純粋なKotlinのモジュールはJava 17のバイトコードを出力する） |
| 依存のバージョン | `gradle/libs.versions.toml`で管理する |
| 開発環境 | `.devcontainer/`のDockerイメージで、JDKとAndroid SDKをそろえてビルドする |

`core/domain`、`core/contracts`、`core/application`は純粋なKotlinのモジュールとし、AndroidX、Room、LiteRT-LM、HTTPクライアントへの依存を宣言するとビルドが失敗する（ルートの`build.gradle.kts`）。

### 1.2 主なユースケース

ユースケースは`core/application`に置く。

| 分野 | 主なクラス |
|---|---|
| 一覧と同期 | `GetTimelinePage`、`BrowseLibrary`、`SyncMediaCatalog`、`CloudCatalog` |
| 検索 | `SearchMedia`、`SearchByMeaning` |
| 索引 | `PlanMediaIndex`、`IndexJobs`、`IndexMedia` |
| 質問 | `AskLibrary`、`ChatWithLibrary`、`LibraryTools` |
| 画像の生成と編集 | `MakeImages` |
| モデルと外部API | `ManageModels`、`AiResourceManager`、`RemoteAnswering`、`RemoteEmbedding`、`GrantedEgressPolicy` |
| メモと場所 | `ManageAnnotations`、`IndexLocations`、`LocationHistory` |
| バックアップ | `ExportBackup`、`RestoreBackup` |

データの整合性に関わる手順は[`USE_CASES.md`](./USE_CASES.md)に書く。

## 2. ドメインモデルと永続ID

この章の`data class`はアプリの中で扱う形で、DBの列とは一致しない。DBには、第三正規形（3NF）の表（[`DATABASE_DESIGN.md`](./DATABASE_DESIGN.md)）に分けて保存する。たとえば`MediaAsset`は、`media_assets`、`media_sources`、`media_revisions`を結合したものである。`SemanticAnnotation`は、`annotation_subjects`、`semantic_annotations`と、最新の`semantic_annotation_revisions`を結合したものである。

### 2.1 MediaAsset

```kotlin
enum class MediaKind { IMAGE, VIDEO }
enum class AssetAvailability { AVAILABLE, OFFLINE, INACCESSIBLE, MISSING_CANDIDATE }

data class MediaAsset(
    val assetId: AssetId,                 // app-side UUID/ULID
    val kind: MediaKind,
    val contentUri: String?,              // 現在のContent URI。永続IDにしない
    val volumeName: String?,
    val mediaStoreId: Long?,
    val mimeType: String,
    val displayName: String,
    val sizeBytes: Long,
    val durationMs: Long?,                // video only
    val contentRevision: String,          // bytes/fingerprint/source generation
    val catalogRevision: Long,
    val availability: AssetAvailability   // DBでは media_sources.access_state
)
```

- MediaStoreのIDは、端末やボリュームが変わったときや再スキャンのあとに変わることがある。そのため、変わらない`assetId`をアプリで付ける。
- 重複、移動、復元のときは、ボリュームとURI、ファイルの大きさ、日付、部分ハッシュ、必要なら全体のハッシュを組み合わせて、同じ写真かを判断する。一致があいまいなときは自動で確定しない。
- `MISSING_CANDIDATE`は、再スキャンで一時的に見つからなくなった状態である。アクセス権限が取り消されたときは`INACCESSIBLE`、SDカードを取り外したときは`OFFLINE`にする。`MISSING_CANDIDATE`は削除が確定したことを意味しない。
- 原本のコピーと移動はユーザーの操作でだけ行う。メディアが移っても、タグとメモを引き継ぐ。

### 2.2 VideoSegment / SampledFrame

```kotlin
data class VideoSegment(
    val segmentId: String,
    val assetId: AssetId,
    val startMs: Long,                    // inclusive
    val endMs: Long,                      // exclusive
    val representativeFrameMs: Long,
    val extractionProfileId: String,
    val segmentRevision: String
)

data class SampledFrame(
    val frameId: String,
    val segmentId: String,
    val timestampMs: Long,
    val decodeWidth: Int,
    val decodeHeight: Int,
    val perceptualHash: String?,
    val frameRevision: String,
    val status: FrameIndexStatus
)
```

- 区間は半開区間`[startMs, endMs)`にそろえ、境界が重ならないようにする。
- セグメントとフレームのIDは、できるだけ`assetId`、抽出の設定、時刻、revisionから計算する。同じ処理をやり直しても、同じIDになる。
- 動画全体、シーン、代表フレームの3階層で関連付ける。索引の最小単位はフレームとテキストのメモ、表示の最小単位はシーンとする。
- フレームは動画を一定の間隔で区切り、指定した時刻に近いキーフレームから取り出す（ADR-0024）。フレームを取り出せなかったことと、時刻がおおよその値であることは、結果に反映する。
- 動画の再生位置は、Media3が扱うミリ秒の値にそろえる。根拠には`frameTimestampMs`も持たせる。

### 2.3 メタデータ／注釈／位置情報

```kotlin
enum class AnnotationSource { USER, AI }
enum class AnnotationKind { CONTEXT, VISUAL_DESCRIPTION, KEYWORDS, AI_CAPTION }

data class SemanticAnnotation(
    val annotationId: String,
    val assetId: AssetId,
    val segmentId: String?,               // video segment-specific or null
    val text: String,
    val kind: AnnotationKind,
    val source: AnnotationSource,
    val searchable: Boolean,
    val revision: Long
)

enum class LocationSource { EXIF, USER, OCR, NEARBY_MEDIA, AI_INFERENCE }
enum class LocationStatus { CONFIRMED, CANDIDATE, REJECTED, UNKNOWN }

data class LocationEvidence(
    val evidenceId: String,
    val assetId: AssetId,
    val source: LocationSource,
    val status: LocationStatus,
    val latitude: Double?,
    val longitude: Double?,
    val placeText: String?,
    val confidence: Double?,
    val supportingAssetIds: List<String>,
    val explanation: String
)
```

- `supportingAssetIds`は、DBでは`location_evidence_support`に1件1行で保存する。
- ファイルから読み取った値（`originalMetadata`）と、利用者がアプリで決めた値（`effectiveMetadata`）を分けて持つ。EXIFに書かれた場所が正しいかどうかは、アプリでは保証しない。
- 機密情報を含むメモを外部APIへ送るときは、画像とは別に許可を得る。
- 元の画像のピクセルを変えずにメモだけを変えたときは、画像のEmbeddingは変えない。説明文、OCR、検索メモのEmbeddingは、必要な部分だけを更新する。

## 3. データベース（基本テーブルは第三正規形以上）

基本テーブル（派生データ以外のテーブル）は、すべて第三正規形（3NF）以上にする。同じ値をいくつもの行に持つ横長のテーブルや、多対多の関係をJSONや配列に詰めたテーブルは作らない。スキーマの詳細はこの文書より次の資料を優先する。

- [`docs/design/DATABASE_DESIGN.md`](./DATABASE_DESIGN.md): ER図、候補キー、関数従属性、FK、不変条件、Roomへの移植の方針。
- [`database/schema.sql`](../../database/schema.sql): 参照用のDDL（Room database version 1）。アプリはこのDDLを実行してDBを作り、Roomが開くときにエンティティとの一致を検証する（DATABASE_DESIGN §9）。
- [`docs/design/INDEX_STATE_MACHINE.md`](./INDEX_STATE_MACHINE.md): カタログの同期、ジョブと索引の状態遷移、クラッシュからの復旧、変更の影響範囲ごとの作り直しの方針。
- [`docs/adr/ADR-0005-正本スキーマ第三正規形を必須とする.md`](../adr/ADR-0005-正本スキーマ第三正規形を必須とする.md): この判断の記録。

### 3.1 正規化した主な関係

| 分野 | 関係 | 備考 |
|---|---|---|
| メディア | `media_assets`, `media_sources`, `media_revisions`, `asset_current_revisions` | MediaStoreのURIと永続的なasset IDを分ける |
| メタデータ | `metadata_observations`, `metadata_override_sets`, `metadata_override_values`, `metadata_sync_baselines`, `metadata_conflicts`, `location_evidence`, `location_evidence_support` | 複数の値の編集、3-wayの競合、推定の根拠は別の関係にする |
| 管理 | `tags`, `media_tags`, `albums`, `album_items`, `smart_album_rules`, `media_ratings` | 1対多と多対多を別の表にする。スマートアルバムは保存した検索を参照する |
| 動画 | `frame_extraction_profiles`, `video_segments`, `sampled_frames`, `ocr_observations` | 元の動画、セグメント、フレームの順に関連付ける |
| メモ | `annotation_subjects`, `semantic_annotations`, `semantic_annotation_revisions` | 動画の区間か、写真や動画の全体かを、排他的なFKで区別する。本文は追記していく履歴にする |
| 同一性 | `media_discoveries`, `identity_candidates`, `identity_candidate_signals`, `identity_resolutions` | 新しく見つかったメディアを既存のassetへ自動で統合しない |
| アクセス | `media_access_events`, `asset_privacy_rules` | イベントは監査のためだけに使い、認可はそのつどOSに問い合わせる |
| バックアップ | `backup_archives`, `backup_archive_entries`, `restore_sessions`, `restore_asset_bindings` | 段階的に復元し、あいまいな一致は状態として明示する |
| AI | `provider_connections`, `model_profiles`, `model_capabilities`, `embedding_spaces`, `embedding_targets`, `embedding_vectors` | 接続、モデル、空間、ベクトルで責務を分ける |
| 検索 | `search_profiles`, `search_profile_spaces`, `saved_searches`, `saved_search_roots`, `search_rule_nodes`, `search_rule_set_values` | 検索条件をJSONのまま基本テーブルに入れない |
| 処理と権限 | `indexing_jobs`, `indexing_job_items`, `egress_grants`, `task_model_assignments`, `metadata_write_operations`, `metadata_write_operation_items`, `catalog_sync_state` | 最初のAI索引を始めたユーザーの操作、外部通信の許可、書き戻しのジャーナル |

### 3.2 基本テーブルと派生データ

全文検索の索引、ランキングのキャッシュ、サムネイルは派生データで、基本テーブルから作り直せる。検索を速くするために、基本テーブルの正規化を崩すことはしない。

スキーマの変更は次のように扱う。

- 初版はRoom database version 1とし、移行の経路は持たない。
- リリースの前にCHECK制約の値を増やしたときは、`IrohacoDatabaseFactory`がRoomより先に既存のDBを開き、その表を新しいCHECKで作り直して行を写す。
- リリース後にスキーマを変えるときは、`MigrationTest`を必須とする。`fallbackToDestructiveMigration`は使わない。
- 変更のたびに、`PRAGMA foreign_key_check`と関数従属性のレビューを行う。

### 3.3 データ整合性の前提

- ファイルのSHA-256が一致しただけでは、同じ写真として統合しない。SDカードを抜いたことを削除とは扱わない。
- 原本に書き込むときは、Androidの許可、作業用コピーへの書き込み、読み込み直し、検証を必須とする。
- アプリが過去にアクセスできた記録を、今のOSの許可の代わりにしない。
- 外部APIに送るには、接続先、用途、送る内容の許可と、写真ごとに送信が禁止されていないことが必要である。許可がなければ送らない。
- 復元のときは、APIキー、外部送信の許可、OSの権限を戻さない。
- 第三正規形のレビューは、SQLiteのユニットテストとは別に必ず行う。

## 4. Embeddingモデルと検索空間

### 4.1 使うモデル

- Embedding: 端末の既定は、EmbeddingGemma 2 Text-Vision 440Mとする。文と画像を同じ空間に写せるので、文で写真を探せる。動画は、取り出したフレームを画像として入力する（ADR-0021）。
- 回答: Gemma 4 E2B、Gemma 4 E4B、LFM3-VL 2Bから選べる（ADR-0031）。
- EmbeddingGemma 2のフル構成（740M）は動画と音声も扱える。Androidで動画を直接入力するのは、モデルの配布物とランタイムが実機で対応していると確かめてからにする。
- ベクトルの次元は768とする。512、256、128を使うときは、それぞれ別の`EmbeddingSpace`にし、切り詰めたあとにL2で正規化し直す。

### 4.2 モデルの能力の定義

```kotlin
enum class InputModality { TEXT, IMAGE, VIDEO, AUDIO }
enum class TaskType { SEARCH_QUERY, IMAGE_INDEX, VIDEO_INDEX, CAPTION, RAG, OCR_ASSIST, IMAGE_GENERATE, IMAGE_EDIT }

data class ModelCapabilities(
    val inputs: Set<InputModality>,
    val outputEmbedding: Boolean,
    val outputText: Boolean,
    val supportsStreaming: Boolean,
    val supportsJsonSchema: Boolean,
    val supportsTools: Boolean,
    val supportsBatching: Boolean,
    val maxInputsPerCall: Int?,
    val maxVideoDurationMs: Long?
)

data class EmbeddingSpaceSpec(
    val spaceId: String,
    val modelProfileId: String,
    val modelArtifactDigest: String?,
    val dimension: Int,
    val normalization: String,
    val preprocessingProfileId: String,
    val queryTaskPrefix: String?,
    val corpusTaskPrefix: String?,
    val modalityPolicy: String
)
```

- 文で画像を探せるのは、同じモデル、次元、設定で作ったベクトルの間だけである。次元の数が同じというだけで、別のモデルのベクトルとは比べない。
- APIの形式の名前だけで、モデルの能力を決めない。接続テストで確かめた能力を使う（ADR-0032）。
- サーバー側でモデルの名前が同じまま中身が変わると、古い索引は正しく使えなくなる。モデルの版が分からないときは警告を出し、索引を作り直せるようにする。
- モデルの設定の追加と削除は、索引の削除とは別の操作にする。

### 4.3 Embeddingプロバイダーのインターフェース

```kotlin
interface EmbeddingProvider {
    val profileId: String
    val capabilities: ModelCapabilities
    suspend fun embedText(input: TextEmbeddingInput): EmbeddingVector
    suspend fun embedImage(input: ImageEmbeddingInput): EmbeddingVector
    // 動画ネイティブ入力は対応する場合のみ実装する。初期はFrameExtractor経由。
    suspend fun embedVideo(input: VideoEmbeddingInput): EmbeddingVector =
        throw UnsupportedOperationException("Video embeddings not supported")
}

data class EmbeddingVector(
    val spaceId: String,
    val values: FloatArray,
    val dimension: Int,
    val normalized: Boolean
)
```

### 4.4 索引の切り替えの状態遷移

空間の状態（`embedding_spaces.lifecycle_state`）とジョブの状態（`indexing_jobs.state`）は別のものである。詳しい仕様は[`INDEX_STATE_MACHINE.md`](./INDEX_STATE_MACHINE.md)にあり、ここでは要点だけを示す。

```mermaid
stateDiagram-v2
  direction LR
  [*] --> PLANNED
  PLANNED --> BUILDING: 索引の作成を始める
  BUILDING --> VERIFYING: 対象をすべて処理した
  VERIFYING --> READY: 検証に通った
  VERIFYING --> FAILED: 検証に失敗した
  FAILED --> BUILDING: 作り直す
  READY --> STALE: モデルや前処理が変わった
  READY --> DELETING: 利用者が削除した
```

- 一時停止と再開はジョブの側（`RUNNING/PAUSING/PAUSED`）で扱い、空間は`BUILDING`のままにする。
- `READY`の空間はいくつでも同時に持てる。切り替えるときは`search_profile_spaces`の参照か、検索で選ぶ空間を変えるだけで、古い空間は削除しない。
- `READY`の空間が1つもないときも、メタデータの検索と全文検索は使える。作成途中の索引で検索するときは、索引済みの割合（カバレッジ）を表示する。
- 新しい空間は、検証（`VERIFYING`）が終わるまで古い空間と並べて持つ。検証が済んだら、1つのトランザクションで`search_profile_spaces`を切り替える。

## 5. 動画の索引

```mermaid
flowchart TD
  Video["動画"] --> Probe["長さ、解像度、デコードできるかを調べる"]
  Probe --> Sample["一定の間隔で、取り出す時刻を決める"]
  Sample --> Frame["フレームを取り出す"]
  Frame --> Segment["時刻付きのセグメントに結び付ける"]
  Segment --> Embed["代表フレームの画像をEmbeddingにする"]
  Segment --> OCR["フレームの文字を読み取る"]
  Embed --> Vector[("ベクトル")]
  OCR --> FTS[("全文検索の索引")]
  Segment --> DB[("セグメントとフレーム")]
  Vector --> Search["検索の結果を統合する"]
  FTS --> Search
  DB --> Search
  Search --> Seek["見つかった場面の時刻から再生する"]
```

### 5.1 抽出の方法

1. 動画を固定の間隔で区切る。間隔は、標準で10秒、詳細で3秒とする。フレームの数は、どちらの品質でも3時間分までにする（ADR-0024）。
2. 区間の中央の時刻にいちばん近いキーフレームを、`MediaMetadataRetriever`で取り出す。元の動画は変えない。
3. 取り出したフレームを縮小し、画像としてEmbeddingにする。
4. 同じフレームから文字を読み取り、全文検索の索引に入れる。
5. 区間に付けたメモはその区間に関連付け、独立したEmbeddingにする。
6. 動画の編集やトリム、置き換えで中身が変わったら、影響する区間を古いrevisionとして無効にし、抽出し直す。大きさと更新日時が同じというだけでは、同じ中身と決めつけない。

10秒の間隔では、数秒しかない場面を見落とすことがある。そのため、索引がどこまで届いているかを画面に示し、より細かく索引し直せるようにする。1枚のサムネイルだけで動画全体を代表させる実装にはしない。

シーンの変わり目で区切る処理と、よく似たフレームを除く処理は、まだ入れていない。必要かどうかは計測の結果で決める。

### 5.2 動画の検索結果

- 一致したフレームは区間（`segmentId`）ごとに1件にまとめる。同じ動画でも、別の区間は別の結果として返す。
- 結果には一致したフレームの時刻、区間の始まりと終わり、根拠を持たせる。
- 同じ動画の場面ばかりが並ばないように、1本の動画から出す件数を調整できるようにする。
- 結果をタップするとプレイヤーを開き、その時刻から再生する。時刻はキーフレームの位置なので、実際の場面から少しずれることがある。

### 5.3 動画を直接入力するモデルへの差し替え

今はフレームを画像として入力する方式だけを使う。動画を直接入力できるモデルに替えるときも、モデルの入力の制限と、外部送信の許可を守る。Gemini Embedding 2で動画を直接入力すると、120秒、32フレームなどの制限がある。長い動画を、許可なくまとめて送らない。

## 6. カタログの同期と索引のジョブ

### 6.1 カタログ同期

- MediaStoreの画像と動画のコレクションを対象にする。権限はAPIレベルと、写真の部分的な選択の権限に従う。
- `MediaStore.getVersion(volume)`で大きな変更を確かめ、同じバージョンの中なら`getGeneration()`と追加、更新の世代を使って差分を同期する。
- アプリ内の既存の注釈と索引を残したまま、新しいURIとの対応を付ける。
- 利用者が許可した範囲から外れた写真は、DBから消さずに`INACCESSIBLE`にし、表示と検索から外す。
- カタログの同期はAIの索引を作っていなくても行う。
- 新しく見つけたメディアは、まず`media_discoveries`に記録し、`NEW_ASSET`として新しいAssetにする（USE_CASES UC-ID-01）。同じボリュームで同じMediaStoreのIDを持つものは、続いている同じソースとして更新する。既存のAssetとの自動の統合はしない。
- 世代の差分には削除が現れないので、同期のたびにボリュームごとのIDの一覧と比べる。見えなくなったメディアは、その種類の写真と動画へのアクセスがすべて許可されていれば`MISSING_CANDIDATE`、選んだものだけが許可されていれば`INACCESSIBLE`にする。見えるようになったものは`AVAILABLE`に戻す。
- 今見えないボリュームは`OFFLINE`にし、そのボリュームのソースも`OFFLINE`にする。どの場合も行は消さない。
- クラウドのアカウントは1つのボリュームとして扱い、各サービスの差分のAPIで同期する。MediaStoreのIDの代わりに、サービスの中でのIDでソースを見分ける（ADR-0035）。
- カタログ同期は`media_revisions`を作らない。撮影日時はMediaStoreの`DATE_TAKEN`を`media_sources.observed_taken_at`に持つので、タイムラインは中身のハッシュを待たずに表示できる。

### 6.2 索引のジョブの流れ

```mermaid
flowchart TD
  Start["利用者が索引の作成を始める"] --> Check["モデル、空き容量、権限、外部送信の許可を確かめる"]
  Check --> List["対象の写真と動画を数え上げる"]
  List --> Plan["ジョブの計画をDBに保存する"]
  Plan --> Batch{"残りの項目があるか"}
  Batch -- ある --> Image["写真: デコード → Embedding → 保存"]
  Batch -- ある --> Video["動画: フレーム → セグメント → Embedding → 保存"]
  Batch -- ある --> Text["文字: OCRとメモ → 全文検索とEmbedding"]
  Image --> Save["進み具合を保存する"]
  Video --> Save
  Text --> Save
  Save --> Stop{"一時停止の要求か、端末の制約があるか"}
  Stop -- ない --> Batch
  Stop -- ある --> Pause["一時停止する"]
  Pause -- 再開 --> Batch
  Batch -- ない --> Verify["件数と、ベクトルを読めることを確かめる"]
  Verify -- すべて成功 --> Ready["完了（READY）"]
  Verify -- 一部が失敗 --> Partial["一部だけ完了（PARTIAL）"]
```

- 同じ処理が二重に走らないように、`indexing_job_items`の`(job_id, target_id, source_revision_digest)`と、`embedding_vectors`の`(space_id, target_id, source_revision_digest)`を一意にする。対象は`embedding_targets`の外部キーで指し、種類とIDの文字列では指さない。
- 失敗は写真1枚、動画1本ごとに記録し、ほかの項目の処理を続ける。メモリの不足や発熱のときは、項目の区切りで止める。
- 端末を再起動しても、最後に保存したところから再開できる。
- 最初の索引は利用者の操作で始める。そのあとの差分は、利用者が設定で「新しい写真を自動でインデックス」を有効にしたときだけ処理する（ADR-0023）。
- 索引は`dataSync`の前面サービスで動かす。Androidは前面サービスの時間を制限するので、止められたら一時停止にし、次に開いたときに再開する。
- 索引を作っている間も、ギャラリーの操作が遅くならないようにする。検索や質問が来たら、索引より先に処理する。

### 6.3 差分更新のルール

何が変わったときにどの索引を作り直すかは、[`INDEX_STATE_MACHINE.md`](./INDEX_STATE_MACHINE.md) §6の表に従う。画像のEmbeddingを作り直すのは、写真や動画の中身が変わったときだけで、EXIFやメモを変えても作り直さない。

## 7. 検索と質問への回答（RAG）

### 7.1 検索のインターフェース

```kotlin
data class SearchRequest(
    val queryText: String?,
    val queryAssetId: String?,
    val profileId: String,
    val embeddingSpaceIds: List<String>,
    val includeImages: Boolean = true,
    val includeVideos: Boolean = true,
    val locationPolicy: LocationSearchPolicy,
    val filters: SearchFilters,
    val limit: Int = 100
)

data class SearchHit(
    val assetId: String,
    val segmentId: String?,
    val startMs: Long?,
    val endMs: Long?,
    val representativeFrameMs: Long?,
    val rank: Int,
    val evidence: List<SearchEvidence>,
    val indexedCoverage: Double?
)
```

`SearchEvidence`には一致した根拠を入れる。根拠の種類（`source=IMAGE_VECTOR|FRAME_VECTOR|ANNOTATION_VECTOR|OCR|EXIF|USER_LOCATION|INFERRED_LOCATION`）、使った`embeddingSpaceId`、出典のID、一致した時刻である。スコアを「一致する確率」としては表示しない。

### 7.2 検索の手順

```mermaid
flowchart TD
  Q["検索の文"] --> Rule["決まった規則で、日付と種類を読む"]
  Rule --> Find["意味（ベクトル）、文字とメモ（全文検索）、場所で探す"]
  Find --> Merge["順位を統合する（RRF）"]
  Merge --> Show["写真と動画の場面を、根拠と一緒に表示する"]
  Q --> Model["回答用のモデルで、日付、種類、場所、言葉を読む"]
  Model -- "規則の読み方と違う" --> Find
  Model -- "質問だった" --> Answer["結果から答えを作る"]
```

1. まず、決まった規則で日付と種類を読み取り、すぐに結果を出す。回答用のモデルがあれば続けて文を読み、条件が違っていたら探し直す。
2. `READY`の空間ごとに検索の文をベクトルにし、写真、動画のフレーム、メモと比べる。同時に、写真の文字とメモを全文検索し、場所の名前も探す。
3. 結果はRRF（順位にもとづく統合）でまとめる。別のモデルの類似度は、直接比べたり足したりしない。画面には、空間ごとの類似度を小数2桁で添える。
4. 場所の条件では、GPSや利用者が確定した場所と、推定した場所を分ける。GPSのない写真も、意味や文字の検索では候補に残す。
5. 同じ写真や、同じ区間の一致は1件にまとめる。アクセスできないファイルは除く。
6. 索引がまだ全体に届いていないときは、その割合を表示する。

### 7.3 質問への回答

道具（ツール）を使えるモデルには、ライブラリを調べる道具を渡し、十分に分かったところで答えさせる（ADR-0034）。モデルが道具を呼ぶとアプリが実行し、結果をモデルに返す。呼べるのは、1つの質問につき8回までとする。

```mermaid
sequenceDiagram
  participant U as 利用者
  participant P as アプリ
  participant M as モデル
  U->>P: 質問する
  P->>M: 質問と、使える道具を渡す
  loop 答えが出るまで（8回まで）
    M->>P: 道具を呼ぶ（写真を探す、場所を集計する、写真を見る など）
    P->>P: ライブラリを調べ、外部のモデルなら送信の許可を確かめる
    P->>M: 結果を返す
  end
  M->>P: 答えと、使った根拠の番号
  P->>U: 答えと根拠の写真を表示する
```

道具を使えないモデルには検索の上位4件までの画像と、メモや写真の文字を渡して、1回で答えさせる。ベクトルだけを渡して、写真の内容を答えさせることはしない。

答えにはどの写真や場面を根拠にしたかを付ける。たとえば次のような形になる。

```json
{
  "answer": "夕焼けが映る動画は2件です。",
  "citations": [
    {
      "assetId": "asset-video-01",
      "segmentId": "segment-02",
      "startMs": 72000,
      "endMs": 84000,
      "sourceType": "VIDEO_FRAME",
      "observedOrInferred": "OBSERVED"
    }
  ]
}
```

- 根拠のない説明は推測（`INFERRED`）と示す。利用者のメモにある内容は`USER_STATED`とし、写真に写っていること（`OBSERVED`）と分ける。
- 端末のモデルにはJSONではなく、`ANSWER:`、`KNOWN:`、`SOURCES:`の3つの行で返させる（ADR-0031）。`SOURCES:`には`1=OBSERVED`のように、引いた根拠の番号と種類を並べさせる。小さなモデルでも崩れにくく、JSONのライブラリを使わずに読めるためである。
- 根拠の番号はモデルに渡した順の番号である。回答の文の`[n]`と`SOURCES:`の番号を合わせて、引いた根拠を決める。行の形が崩れた答えでは文をそのまま出し、文の中で引いた根拠を`INFERRED`として扱う。メモのない根拠を`USER_STATED`とした答えは、`INFERRED`に直す。
- 動画は関連する場面のフレームだけをモデルに渡す。動画の全体は渡さない。
- モデルに渡す道具は読み取りだけで、写真やメタデータを変えるものは作らない。

## 8. メタデータの編集と書き出し

### 8.1 保存のしかた

| 方法 | 内容 | 原本 |
|---|---|---|
| アプリの中の編集 | DBの値を変える。検索にはすぐ反映する | 変えない |
| 原本への書き込み | 対応する形式でだけ行う。変わる内容を示し、許可を得てから書き込み、読み込み直して検証する | 変える |
| コピーの書き出し | 原本に書き込めない形式のときや、位置情報を除いて渡すときに使う | 変えない |

原本に書き込むのは、JPEGの撮影日時、GPS、説明だけにする。HEIC、RAW、PNG、WebP、動画、Motion Photo、HDRのJPEGには書き込まない（ADR-0030）。

### 8.2 書き込みの記録と復旧

原本への書き込みは途中で止まっても復旧できるように、`metadata_write_operations`に段階を記録しながら進める。状態の進み方は[`INDEX_STATE_MACHINE.md`](./INDEX_STATE_MACHINE.md) §7に書く。書き込むタグとその編集の版は`metadata_write_operation_items`に記録し、読み込み直して確かめたときだけ`COMMITTED`にする。

- まず作業用のコピーに書き込み、読み込み直して確かめてから、原本に反映する。安全に反映できると確かめられないときは、コピーの書き出しを使う。
- AndroidのContent URIでは、ファイルを一度に置き換えられるとは限らない。どの保存先でも必ず元に戻せるとは保証しない。
- ほかのアプリの写真を変えるときは、`MediaStore.createWriteRequest()`などで許可を得る。拒否されても、DBの編集は残す。
- 共有のために位置情報を除くときは、EXIFのGPSに加えて、XMPなどの位置情報も調べる。除くのはコピーからで、原本は変えない。

## 9. モデルの登録と10のAPI形式

### 9.1 プロバイダーと接続の方式

| Protocol ID | 形式 | 標準のパス | 能力の判断 |
|---|---|---|---|
| `OPENAI_CHAT` | OpenAI Chat Completions | `POST /v1/chat/completions` | 画像入力、JSON、streamはモデルによる |
| `OPENAI_RESPONSES` | OpenAI Responses | `POST /v1/responses` | Responses固有の形式とイベントに対応する |
| `ANTHROPIC_MESSAGES` | Anthropic Messages | `POST /v1/messages` | 独立したアダプター。認証とイベントの形式が異なる |
| `GEMINI_CHAT` | Gemini generateContent | `POST /v1beta/models/{model}:generateContent`、`:streamGenerateContent?alt=sse` | 考える深さは`thinkingLevel`で指定する。道具を呼んだ返事は、思考の署名ごと次の要求に戻す |
| `OPENAI_EMBEDDINGS` | OpenAI Embeddings | `POST /v1/embeddings` | 公式はテキストのみ。独自の互換サーバーは能力を手動で設定する |
| `GEMINI_EMBED_CONTENT` | Gemini embedContent | `POST /v1beta/models/{model}:embedContent` | テキスト、画像、動画などのモデルの能力と制限を取得する |
| `OPENAI_IMAGES` | OpenAI Images | `POST /v1/images/generations`、`POST /v1/images/edits` | 写真を受け取れるかはモデルによる |
| `OPENROUTER_IMAGES` | OpenRouter Images | `POST /api/v1/images` | 写真は`input_references`で送る。受け取れるかはモデルによる |
| `GEMINI_GENERATE_CONTENT` | Gemini Images | `POST /v1beta/models/{model}:generateContent` | 文と画像を返すように求める。画像の生成と編集にだけ使う |
| `ACP` | Agent Client Protocol | `tcp://127.0.0.1:{port}/{作業フォルダー}`に、改行で区切ったJSON-RPCを送る（`initialize`、`session/new`、`session/prompt`） | 写真を受け取れるかはエージェントによる。文の生成にだけ使う |

URL、モデルID、APIキー、タイムアウト、答えを少しずつ受け取るかどうかは、モデルごとに設定する。

- 認証のいらない自宅のサーバーには、APIキーを空欄にしてつなげる。HTTPのときは警告を出す。
- URLのパスは形式ごとに組み立て、`/v1/v1`のように重ならないようにする。
- OpenAIの2つの形式では、サービスが答えを保存するかどうか（`store`）をモデルごとに設定できる。設定しないときは送らず、サービスの既定に従う。
- OpenRouterは`OPENAI_RESPONSES`の形式でもつなげる。ただし会話を保存しないので、`store`をtrueにすると断られる。
- OpenRouterのキーは貼り付けるほかに、OpenRouterへのログイン（OAuthのPKCE）でも受け取れる。OpenRouterはブラウザーをhttpsかlocalhostにしか戻さない。そのため、アプリが`127.0.0.1`の空いたポートでコードを待ち、検証用の値と合わせてキーに交換する。

#### Agent Client Protocol（ACP）

`ACP`は、Termuxなどで動くエージェントのCLIにつなぐ形式である。ACPは標準入出力で通信するので、利用者が`socat`などの中継を用意し、エージェントの標準入出力を端末のポートにつなぐ。アプリはそのポートに接続する。

```mermaid
flowchart LR
  App["アプリ"] -- "質問（ACP）" --> Relay["中継（socatなど）<br/>127.0.0.1のポート"]
  Relay -- 標準入出力 --> Agent["エージェントのCLI"]
  Agent -- "道具を呼ぶ（MCP）" --> Mcp["アプリが質問の間だけ開く<br/>MCPのサーバー"]
  Mcp --> App
  Agent -- 質問を送る --> Service["エージェントのサービス"]
```

接続:

- アドレスは端末自身（`127.0.0.1`、`localhost`、`::1`）だけを受け付ける。接続にはキーを使わず、エージェントへのログインはエージェントの側で済ませる。
- 質問ごとに、新しい接続とセッションを開く。答えを止めたときは接続を閉じ、中継がエージェントを終わらせる。
- モデルは、セッションが示す選択肢（`configOptions`のうち種類が`model`のもの。古いエージェントでは`models`）から選ぶ。今のモデルと違うときは、切り替えてから質問する。
- エージェントにはファイルやターミナルを提供しない。エージェントが求める許可はすべて断る。
- エージェントは、受け取った質問を自分のサービスに送る。そのため、何を送ってよいかは、ほかの形式と同じく接続先ごとの許可で決める。

写真のライブラリの道具（ADR-0034）:

- アプリは質問ごとに`127.0.0.1`でMCPのサーバー（Streamable HTTP）を開き、道具をエージェントに渡す。質問が終わると閉じる。
- サーバーはMCPの2026-07-28版に従い、バージョンやヘッダーが本文と食い違う要求を断る。`initialize`で始める古いエージェントには、2025-11-25版で答える。
- トークンのない要求と、Webページからの要求は断る。
- HTTPでMCPにつなげないエージェントには、道具なしで答えさせる。

作業フォルダー:

- アドレスのパスはエージェントの作業フォルダー（`cwd`）として渡す。受け付けるのは絶対パスだけである。`.`や`..`の区切り（符号化したものを含む）、空の区切り、バックスラッシュ、制御文字、クエリー、フラグメントを含むアドレスは断る。
- 保存したアドレスはバックアップから戻ることもあるので、つなぐ前にも同じ確認をする。
- この確認が守るのは作業フォルダーの指定だけで、エージェントがTermuxの中で読めるものは狭められない。
- 中継のポートには端末のほかのアプリもつなげる。使わないときは中継を止めるよう、設定の画面で案内する。

### 9.2 用途ごとのモデルと送信の許可

```kotlin
enum class EgressPayload { QUERY_TEXT, IMAGE_PIXELS, VIDEO_FRAMES, VIDEO_BYTES, OCR_TEXT, USER_ANNOTATIONS, GPS_EXIF, PLACE_NAME }

// 1行 = 1つの許可。行が無ければDENY（allowedフラグは持たない）。
data class EgressGrant(
    val connectionId: String,
    val task: TaskType,
    val payload: EgressPayload,
    val grantedAt: Long
)
```

- 許可は接続先（`provider_connections`）ごとに持つ。同じ接続先のモデルは同じ許可を使う。
- 許可は用途ごとに分けられる。たとえば、質問への回答（`RAG`）だけを許可し、索引（`IMAGE_INDEX`、`VIDEO_INDEX`）は許可しないようにできる。
- 写真ごとの送信の禁止は`asset_privacy_rules.allow_remote_send`で別に持つ。
- 接続テストは利用者の操作で行い、通信することを先に示す。送るのはアプリが用意したサンプルで、利用者の写真は使わない。
- 外部のモデルで索引を作るときは、件数と、送る内容（写真、動画のフレーム、メモ、写真の文字）の内訳を示し、確認してもらう。
- 画像の生成（`IMAGE_GENERATE`）では入力した言葉（`QUERY_TEXT`）だけを、写真の編集（`IMAGE_EDIT`）では言葉と写真（`IMAGE_PIXELS`）を送る。作った画像はアプリの中だけに置き、利用者が保存したときだけ`Pictures/Irohaco`に新しいファイルとして書く。
- 写真は縮小してJPEGに作り直してから送るので、位置情報などのメタデータは残らない。メモの本文に地名が入っていることがある点は、画面で警告する。
- 利用の上限（429）、認証のエラー、時間切れ、一部だけの成功は画面に示す。料金が重ならないよう、無断で再試行しない。
- APIキーはAndroid Keystoreの鍵で暗号化して保存する。それ以外の設定はDataStoreかDBに保存する。キーは通常のバックアップに含めない。

### 9.3 推論のPort

```kotlin
interface GenerationProvider {
    val profileId: String
    val capabilities: ModelCapabilities
    fun generate(request: GenerationRequest): kotlinx.coroutines.flow.Flow<GenerationEvent>
}

interface EgressPolicy {
    suspend fun authorize(
        task: TaskType,
        profileId: String,
        payloads: Set<EgressPayload>,
        assetIds: Set<String>
    ): EgressDecision
}
```

APIと通信する前に、必ず`EgressPolicy`で許可を確かめる。画面のスイッチの状態だけで、送ってよいかを判断しない。処理の途中で許可が取り消されたら、できる範囲で中止する。

## 10. 端末のAIの動かし方

### 10.1 モデルの管理を1か所にまとめる

```mermaid
flowchart LR
  M["AiResourceManager"] --> L["モデルの状態<br/>未導入、準備済み、読み込み中、読み込み済み、失敗"]
  M --> Q["処理の優先順位<br/>検索 → 質問 → 編集 → 索引"]
  M --> S["GPUとCPUの選択"]
  M --> R["メモリの管理<br/>モデル、画像のデコード、ベクトル"]
  M --> T["温度と電池<br/>一時停止、処理を遅くする、再試行"]
  M --> X["中止<br/>利用者の操作、アプリの終了"]
```

- アプリを開いただけではモデルを読み込まない。検索用と回答用のモデルが、いつも同時にメモリにあるとは考えない。
- 回答用のモデルは別のプロセス（`:answer`）で動かす（ADR-0031）。
- 端末のモデルが動かないときに、外部のモデルへ自動で切り替えない。
- GPUで動くかはモデルのファイルを初めて読み込む前に別のプロセスで確かめる。GPUのドライバが落ちても、そのプロセスが終わるだけで、アプリは落ちない。利用者はGPUとCPUを選べ、GPUが動かない端末ではCPUだけを選べる。選んだほうで読み込めなければ、もう一方に切り替えずに失敗とする。
- GPUのバックエンドは端末のOpenCLで動くので、manifestで`uses-native-library`を宣言する。
- 温度、メモリ、電池の残量を見て、索引の処理を遅くするか一時停止する。
- 推論の中止、メモリの解放、モデルの読み込み直しをテストする。

## 11. 画面の実装

デザインの決まりは[`DESIGN.md`](./DESIGN.md)に従い、共通の部品は`core/designsystem`に置く。

- Kotlin、Compose、Material 3 Expressiveを使う。画面の状態は`StateFlow<UiState>`で一方向に流す。
- グリッドのキーには変わらない`assetId`を使う。少しずつ読み込み、スクロールの位置を戻せるようにする。サムネイルはCoilで読み込む。
- 写真と動画は、同じビューワーで開く。動画の再生は`VideoPlayer`にまとめる。
- 検索結果の動画には場面のフレームと時刻を出す。タップすると、その時刻から再生する。
- 索引の作成とモデルのダウンロードは、画面を離れても続け、通知で進み具合を確かめられるようにする。
- 画面に表示する高画質の画像と、AIに渡す縮小した画像は、別の経路で読み込む。
- モデルを選んだだけで、外部に送信したり、索引を作り始めたりしない。
- TalkBack、ジェスチャーの代わりの操作、十分な大きさのボタン、文字の拡大、ダークテーマに対応する。

## 12. 安定性、バックアップ、ライセンス

- 初版のDBはRoom database version 1とし、バックアップの形式は`format_version=1`のJSONとする。リリース後に変えるときに、DBのMigrationとエクスポート形式の変換を用意する。
- モデルのファイルはSHA-256（`model_profiles.artifact_revision`）を確かめてから使う。ダウンロードの一時停止、再開、中止と、モデルの削除は、設定の「AI」で行う（ADR-0022）。
- ネイティブライブラリはAndroidの16KBのページサイズに対応したものを使う。ABI、GPUのドライバー、モデルのバージョンの組み合わせは、CIと実機で確かめる。
- アプリはApache License 2.0で公開する（ADR-0033）。モデル、ライブラリ、素材のライセンスは、それぞれ確かめる。
- 大きなRAW、Motion Photo、HDR、とても長い動画、SDカード、一部だけの許可などは、対応できないときも原本を変えず、状態とほかの方法を示す。

## 13. テスト計画

### 13.0 テスト環境の分担

| 層 | 環境 | 主に確かめること | 実行するとき |
|---|---|---|---|
| L1 | PC（JVM、SQLite） | 参照DDLの制約とトリガー、ドメインとユースケース、DBの問い合わせ、画面のスクリーンショット | PRごと（CI） |
| L2 | エミュレーター（Gradle Managed Devices） | 画面の操作、MediaStore、権限、EXIF、動画の再生、仮想SDカードの抜き差し | PRごと（CI） |
| L3 | 基準端末（実機） | 本物のモデルの推論、速度、発熱、電力、メモリ、120Hzの描画、SDカード、メーカーごとの違い | マイルストーンごと |

- L2は最小のAPI（33）と最新のAPI（37）のエミュレーターで動かす。
- L2ではモデルを偽物に置き換え、機能と状態の変化だけを確かめる。エミュレーターでは端末のGPUを再現できないので、モデルの品質と速度はL3で判断する。
- L1にはSQLiteだけで行う参照DDLの検証と、Robolectricで動かすRoomの検証がある。参照DDLから作ったDBをRoomが開けることと、外部キー、CHECK制約、トリガーが働くことを確かめる。

### 13.1 自動テスト

- 単体: 写真の同一性、Embedding空間の署名、送信の許可、検索の文の読み取り、RRFによる順位の統合、時刻の境界。
- DB: 参照DDLから作ったDBとエンティティの一致、外部キー、複数の索引の保持、ジョブの再開、復元。移行のテストはリリース後にスキーマを変えるときに足す。
- 結合: MediaStoreの権限と差分、ファイルの移動、SDカードの抜き差し、EXIFの編集、動画のフレームの取り出しの失敗、モデルの切り替え。
- 外部API: §9.1の形式ごとに、送る要求と応答の読み方、SSE、利用の上限（429）、拒否（403）、時間切れ、一部だけの成功、能力の足りないモデル。
- 画面: モデルのないギャラリー、索引の一時停止、動画の再生位置、メタデータの差分、アクセシビリティ。

### 13.2 検索品質と端末の性能

- 評価に使う素材: 写真100〜300件と、いろいろな場面を含む動画50件以上（暫定）。GPSのあるものとないもの、写真の文字、メモ、複数の言語、長い動画、短い場面の変化を含める。
- 検索の指標: Precision@10、Recall@20、MRR、動画の場面を当てた割合、再生を始める時刻の誤差、カバレッジ。
- 端末の指標: 動画1分あたりの索引の時間、電力、温度、メモリの最大値。GPUとCPU、フレームの間隔を変えて比べる。
- 性能の計測には画像1万枚と動画500本を使う。方法と結果は[`PERFORMANCE.md`](../verification/PERFORMANCE.md)に書く。

### 13.3 わざと失敗を起こすテスト

1. 動画を処理している途中でアプリを強制終了しても、保存したところから再開し、フレームが重複しない。
2. 新しい索引の作成を途中でやめても、古い索引で検索できる。
3. 外部のモデルを登録しても、許可していなければ通信しない。
4. 原本への書き込みを拒否されても、DBの編集は残り、原本は変わらない。
5. 空き容量の不足、省電力、温度の上昇で一時停止し、あとから再開できる。
6. 動画のフレームを取り出せなかったとき、間違った場面を結果に出さない。
7. SDカードを挿し直してURIが変わったら対応付けをやり直し、あいまいなものは確認に回す。

## 14. リスクと対策

| リスク | 想定される障害 | 対策 |
|---|---|---|
| R-01 動画の索引が大きくなりすぎる | 保存量、処理時間、発熱の増加 | フレームの数の上限、品質の選択、ベクトルの次元の見直し |
| R-02 動画の短い場面の見落とし | 探している場面が出ない | 細かい間隔での索引し直し、カバレッジの表示 |
| R-03 MediaStoreの識別子が変わる | ユーザーのメタデータの誤った紐付け | 独立したassetId、ハッシュでの照合、あいまいな一致は確認する |
| R-04 別のモデルのベクトルを混ぜる | 意味のない検索結果 | 空間ごとの署名、検索のときの一致の確認 |
| R-05 原本のEXIFの破損 | 写真が壊れる | DBでの編集を基本にする、書き込む形式の制限、書き込んだあとの検証、コピーの書き出し |
| R-06 意図しない通信と料金 | 写真の流出、料金の発生 | 既定では送らない、用途ごとの許可、送る前の確認 |
| R-07 Androidのバックグラウンドの制限 | 索引が途中で止まる | 項目ごとの保存、一時停止と再開 |
| R-08 端末ごとの推論の差 | メモリ不足、発熱 | 実機での計測、GPUとCPUの選択、処理の優先順位、モデルの解放 |
| R-09 場所の推定の誤り | 間違った場所での検索、EXIFへの誤った値の混入 | 根拠と確かさの表示、推定と確定の区別、原本への自動の書き込みの禁止 |
| R-10 Googleのアプリに似すぎる | 混乱、商標の問題 | Materialの公式の部品を使い、固有の画面やブランドをまねない |

## 15. ADRの一覧

| ADR | 決定 |
|---|---|
| [ADR-0001](../adr/ADR-0001-Androidネイティブ採用.md) | AndroidネイティブとKotlin-firstを採用する |
| [ADR-0002](../adr/ADR-0002-ローカルファーストと外部API許可.md) | ローカルファーストとし、外部APIは許可制にする |
| [ADR-0003](../adr/ADR-0003-Embedding空間分離と切替.md) | Embedding空間を別々に保持し、すぐに切り替えられるようにする |
| [ADR-0004](../adr/ADR-0004-メタデータDB正本と原本安全編集.md) | メタデータはDBの値を正とし、原本の編集は明示的な操作にする |
| [ADR-0005](../adr/ADR-0005-正本スキーマ第三正規形を必須とする.md) | データベースの基本テーブルは第三正規形以上を必須とする |
| [ADR-0006](../adr/ADR-0006-動画AI検索を初期必須機能とする.md) | 動画のシーン検索を初期リリースの必須機能とする |
| [ADR-0007](../adr/ADR-0007-メタデータ競合解決と多値管理.md) | メタデータの競合の解決と複数の値の管理 |
| [ADR-0008](../adr/ADR-0008-メディア同一性と誤統合防止.md) | メディアの同一性と誤った統合の防止 |
| [ADR-0009](../adr/ADR-0009-アクセス権限と検索隔離.md) | アクセス権限と検索の隔離 |
| [ADR-0010](../adr/ADR-0010-バックアップと復元の明示操作.md) | バックアップと復元は明示的な操作で行う |
| [ADR-0011](../adr/ADR-0011-地図ライブラリと提供元.md) | 地図はMapLibreとOpenFreeMapで表示する |
| [ADR-0012](../adr/ADR-0012-対応OSとビルドのJDK.md) | 最小のOSをAndroid 13にし、JDK 21でビルドする |
| [ADR-0013](../adr/ADR-0013-スクリーンショットテストにRoborazzi.md) | スクリーンショットテストにRoborazziを使う |
| [ADR-0014](../adr/ADR-0014-DBは参照DDLから作りスキーマを変えずに直す.md) | DBは参照DDLから作ってRoomに渡し、問い合わせの遅さはスキーマを変えずに直す |
| [ADR-0015](../adr/ADR-0015-画像はCoil3、動画はMedia3.md) | 画像の読み込みにCoil 3、動画の再生にMedia3を使う |
| [ADR-0016](../adr/ADR-0016-テーマの色の選び方.md) | テーマの色は端末の色を既定とし、基本・パレット・カラーコードから選べるようにする |
| [ADR-0017](../adr/ADR-0017-設定はDataStoreに保存する.md) | 利用者の設定はDataStoreの1つのファイルに保存する |
| [ADR-0018](../adr/ADR-0018-削除はAndroidのゴミ箱.md) | 削除はAndroidのゴミ箱に移し、完全な削除はシステムの確認を経る |
| [ADR-0019](../adr/ADR-0019-共有時の位置情報.md) | 共有するときの位置情報は、既定で毎回確認し、原本は書き換えない |
| [ADR-0020](../adr/ADR-0020-グリッドのサムネイルと先読み.md) | グリッドはMediaStoreの縮小画像をセルの大きさに合わせて読み、先読みの量を列の数で変える |
| [ADR-0021](../adr/ADR-0021-ローカルのEmbeddingにEmbeddingGemma2とLiteRT-LM.md) | ローカルのEmbeddingにEmbeddingGemma 2をLiteRT-LMで動かす |
| [ADR-0022](../adr/ADR-0022-モデルの入手と確認.md) | モデルはバージョンを固定したURLから取り、SHA-256が一致したものだけを使う |
| [ADR-0023](../adr/ADR-0023-索引ジョブの進め方.md) | 索引は前面サービスで項目ごとに記録しながら進め、自動の索引は既定でオフにする |
| [ADR-0024](../adr/ADR-0024-動画のフレームはキーフレームで取る.md) | 動画は固定の間隔で区切り、フレームはMediaMetadataRetrieverのキーフレームで取る |
| [ADR-0025](../adr/ADR-0025-OCRと全文検索.md) | 文字は同梱のML Kitで読み、FTS4とN-gramで全文検索する |
| [ADR-0026](../adr/ADR-0026-ベクトルはSQLiteで全件を比べる.md) | ベクトルはSQLiteに置き、検索のたびに空間の全件を比べる |
| [ADR-0027](../adr/ADR-0027-GPSのない写真の場所の推定.md) | GPSのない写真の場所は、撮影時刻の近い写真から推定し、候補として分けて持つ |
| [ADR-0028](../adr/ADR-0028-GPUとCPUの選択.md) | GPUとCPUは利用者が選び、GPUで動くかは別のプロセスで確かめる |
| [ADR-0029](../adr/ADR-0029-位置情報履歴からの場所の候補.md) | 位置情報履歴は利用者が書き出したファイルから取り込み、候補を確定してから原本に書き込む |
| [ADR-0030](../adr/ADR-0030-EXIFを書き戻す形式.md) | 原本に書き戻すのはJPEGのEXIFだけにし、ほかの形式はDBとコピーで扱う |
| [ADR-0031](../adr/ADR-0031-回答のモデルを選べるようにする.md) | 質問に答えるモデルを、画像を入力できるLiteRT-LMのモデルから選べるようにする |
| [ADR-0032](../adr/ADR-0032-外部APIのアダプターとモデルの能力.md) | 外部APIは形式ごとのアダプターで今の推論の口に合わせ、使えるかどうかは確かめたモデルの能力で決める |
| [ADR-0033](../adr/ADR-0033-アプリのOSSライセンス.md) | アプリはApache License 2.0で公開し、ライブラリのライセンスはビルドのときに集めてアプリで見せる |
| [ADR-0034](../adr/ADR-0034-質問にはツールを使うエージェントで答える.md) | 質問には、ツールでライブラリを調べるエージェントで答える |
| [ADR-0035](../adr/ADR-0035-クラウドの写真を一覧し端末で索引する.md) | クラウドの写真を一覧に加えて端末の写真と同じ操作で扱い、サムネイルを端末のモデルで索引する |

## 16. 技術検証（スパイク）

実装の前に、この設計が成り立つかどうかを確かめた。手順と結果は[`AI_SEARCH_SPIKE.md`](../verification/AI_SEARCH_SPIKE.md)に書く。

## 17. 主な公式資料（2026-10-18）

- Material 3 Compose: https://developer.android.com/develop/ui/compose/designsystems/material3
- MediaStore access / generation / edits: https://developer.android.com/training/data-storage/shared/media
- Partial visual access: https://developer.android.com/about/versions/14/changes/partial-photo-video-access
- Media3 FrameExtractor: https://developer.android.com/media/media3/inspector/extract-frames
- Media3 MetadataRetriever: https://developer.android.com/media/media3/inspector/retrieve-metadata
- AndroidX ExifInterface: https://developer.android.com/reference/androidx/exifinterface/media/ExifInterface
- Foreground service timeouts: https://developer.android.com/develop/background-work/services/fgs/timeout
- Long-running WorkManager: https://developer.android.com/develop/background-work/background-tasks/persistent/how-to/long-running
- EmbeddingGemma 2: https://ai.google.dev/gemma/docs/embeddinggemma/model_card_2
- EmbeddingGemma 2 Android LiteRT-LM 440M: https://huggingface.co/litert-community/embeddinggemma-2-text-vision-440m-litert-lm
- Gemma 4: https://ai.google.dev/gemma/docs/core
- Gemini multimodal embeddings: https://ai.google.dev/gemini-api/docs/embeddings
- Gemini function calling: https://ai.google.dev/gemini-api/docs/generate-content/function-calling
- Gemini thought signatures: https://ai.google.dev/gemini-api/docs/generate-content/thought-signatures
- ML Kit OCR: https://developers.google.com/ml-kit/vision/text-recognition/v2/android
