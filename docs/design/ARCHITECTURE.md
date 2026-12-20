# アーキテクチャ

- ドキュメントID: IRO-ARCH-001
- バージョン: 1.0.0
- 作成日: 2026-10-18
- 確定日: 2026-10-19
- 状態: 確定
- 対象プラットフォーム: Android（ハイエンド機種1台を基準端末とする）
- プロダクト要件: [`PRD.md`](../product/PRD.md)
- 技術: KotlinとJetpack ComposeによるAndroidネイティブアプリ。クリーンアーキテクチャとPorts & Adaptersを採用する
- このドキュメントのKotlinコードは考え方を示す例であり、実際の型名やメソッド名とは一致しないことがある。テスト結果は[`docs/verification/`](../verification/)に置く。

## 0. 設計上の前提

- 写真と動画は、どちらも`MediaAsset`として扱う。動画は時刻付きのセグメントとフレームに分け、シーンごとに検索できるようにする。
- メタデータはDBの値を正とする。原本のEXIFを変更するのは、ユーザーが操作し、権限があり、書き込み結果を検証できる場合だけにする。
- Embeddingモデルごとに別々のインデックスを持つ。モデルを切り替えるときに、異なるモデルのベクトルを混在させない。
- MediaStoreとの同期とAIインデックスの作成は分ける。最初のインデックス作成は、ユーザーが操作したときだけ開始する。
- 外部のAIとAPIはデフォルトで無効にし、用途ごとに許可を得る。APIの障害時に、無断でクラウドへ切り替えない。
- AIモデルがない、破損している、読み込めない、ネットワークがないといった場合でも、ギャラリーは使える。
- AIの推測、ユーザーの記録、EXIF、OCRは、根拠の種類と信頼度を区別して保存する。原本に保存されている情報を無断で書き換えない。

## 1. 論理コンポーネント

```mermaid
flowchart TB
  UI["UI（Compose、Material 3 Expressive）"] --> APP["ユースケース"]
  APP --> DOMAIN["ドメインとPort（インターフェース）"]
  APP --> INDEX["インデックスの作成"]
  APP --> POLICY["ポリシーの確認（外部送信、権限、端末の負荷）"]
  DOMAIN --> MEDIA["メディアのPort"]
  DOMAIN --> SEARCH["検索のPort"]
  DOMAIN --> AIPORT["EmbeddingとAI生成のPort"]
  MEDIA --> MS["MediaStore、SAF"]
  MEDIA --> META["EXIF、XMP、IPTCの読み書き"]
  MEDIA --> DB[("Room、SQLite")]
  SEARCH --> DB
  AIPORT --> LOCAL["ローカルモデル（LiteRT-LM）"]
  AIPORT --> REMOTE["外部API（許可した場合のみ）"]
  INDEX --> FRAME["動画のフレーム抽出"]
  INDEX --> OCR["端末でのOCR"]
  INDEX --> AIPORT
  INDEX --> DB
  POLICY -. 確認 .-> REMOTE
  POLICY -. 確認 .-> INDEX
```

依存の向きは、UI → ユースケース → ドメインとPort ← 実装（Infrastructure）とする。ドメインはAndroid Framework、Room、LiteRT-LM、HTTPクライアントを参照しない。推論、画像の読み込み、保存の実装はPortを通してユースケースに注入する。

### 1.1 モジュール構成

矢印はGradleモジュールの依存関係を表す。`app`がすべてのモジュールを組み合わせる。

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
| `app` | エントリーポイント、画面遷移、DI、フォアグラウンドサービス |
| `core/domain` | 値オブジェクトと不変条件 |
| `core/contracts` | Port（インターフェース）と、UIに渡すデータの型 |
| `core/application` | ユースケース（同期、検索、インデックス、質問、バックアップなど） |
| `core/database` | Roomのエンティティとクエリ、全文検索、ベクトル検索 |
| `core/designsystem` | テーマ、共通コンポーネント、アイコン、アニメーション |
| `feature/timeline` | 写真、アルバム、地図、AI、ライブラリ、ビューワーの画面 |
| `feature/settings` | 設定画面 |
| `infrastructure/android-media` | MediaStore、SAF、権限、EXIF、XMP、IPTC、動画のフレーム |
| `infrastructure/preferences` | 設定の保存（DataStore） |
| `infrastructure/local-ai` | ローカルモデルの取得と実行（LiteRT-LM）、OCR（ML Kit） |
| `infrastructure/remote-ai` | 外部APIの形式ごとの通信 |
| `infrastructure/backup` | 暗号化したバックアップファイル |
| `infrastructure/cloud` | クラウドサービスへのログインと通信 |
| `benchmark` | 起動とスクロールの計測 |

モジュールは`src/`の下に置く。このドキュメントでは`src/`を省略し、モジュール名だけで表記する。参照DDL（`schema.sql`）とそのテストは`database/`に、ドキュメントは[`docs/`](../)に置く。

ビルド構成は次のとおり。

| 項目 | 値 |
|---|---|
| minSdk | 33（Android 13。ADR-0012） |
| compileSdk / targetSdk | 37 |
| ビルド | Gradle 9.8.1、Android Gradle Plugin 9.4.1、Kotlin 2.4.21、JDK 21（純粋なKotlinモジュールはJava 17のバイトコードを出力する） |
| 依存関係のバージョン | `gradle/libs.versions.toml`で管理する |
| 開発環境 | JDKとAndroid SDKを含む`.devcontainer/`のDockerイメージでビルドする |

`core/domain`、`core/contracts`、`core/application`は純粋なKotlinモジュールとし、AndroidX、Room、LiteRT-LM、HTTPクライアントへの依存を宣言するとビルドが失敗する（ルートの`build.gradle.kts`）。

### 1.2 主なユースケース

ユースケースは`core/application`に置く。

| 分野 | 主なクラス |
|---|---|
| 一覧と同期 | `GetTimelinePage`、`BrowseLibrary`、`SyncMediaCatalog`、`CloudCatalog` |
| 検索 | `SearchMedia`、`SearchByMeaning` |
| インデックス | `PlanMediaIndex`、`IndexJobs`、`IndexMedia` |
| 質問 | `AskLibrary`、`ChatWithLibrary`、`LibraryTools` |
| 画像の生成と編集 | `MakeImages` |
| モデルと外部API | `ManageModels`、`AiResourceManager`、`RemoteAnswering`、`RemoteEmbedding`、`GrantedEgressPolicy` |
| メモと場所 | `ManageAnnotations`、`IndexLocations`、`LocationHistory` |
| バックアップ | `ExportBackup`、`RestoreBackup` |

データの整合性に関わる手順は[`USE_CASES.md`](./USE_CASES.md)に示す。

## 2. ドメインモデルと永続ID

この章の`data class`はアプリ内で扱う形式であり、DBのカラムとは一致しない。DBでは第三正規形（3NF）のテーブル（[`DATABASE_DESIGN.md`](./DATABASE_DESIGN.md)）に分けて保存する。例えば`MediaAsset`は、`media_assets`、`media_sources`、`media_revisions`を結合したものである。`SemanticAnnotation`は、`annotation_subjects`、`semantic_annotations`と、最新の`semantic_annotation_revisions`を結合したものである。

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

- MediaStoreのIDは端末やボリュームの変更、再スキャンによって変わることがある。そのため、アプリ側で不変の`assetId`を割り当てる。
- 重複、移動、復元の場合は、ボリュームとURI、ファイルサイズ、日付、部分ハッシュ、必要に応じて全体のハッシュを組み合わせて、同じ写真かどうかを判断する。確実に一致しない場合は自動で確定しない。
- `MISSING_CANDIDATE`は、再スキャンで一時的に見つからなくなった状態を表す。アクセス権限が取り消された場合は`INACCESSIBLE`、SDカードが取り外された場合は`OFFLINE`にする。`MISSING_CANDIDATE`は削除の確定を意味しない。
- 原本のコピーと移動はユーザーの操作でのみ行う。メディアが移動しても、タグとメモを引き継ぐ。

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

- セグメントの範囲は半開区間`[startMs, endMs)`に統一し、境界が重ならないようにする。
- セグメントとフレームのIDは、可能な限り`assetId`、抽出設定、時刻、revisionから算出する。これにより、同じ処理を再実行しても同じIDになる。
- 動画全体、シーン、代表フレームの3階層で関連付ける。インデックスの最小単位はフレームとテキストのメモ、表示の最小単位はシーンとする。
- 動画を一定の間隔で分割し、指定時刻に近いキーフレームをフレームとして抽出する（ADR-0024）。フレームを抽出できなかったことと、時刻が近似値であることは、結果に反映する。
- 動画の再生位置はMedia3に合わせてミリ秒で統一する。根拠には`frameTimestampMs`も持たせる。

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
- ファイルから読み取った値（`originalMetadata`）と、ユーザーがアプリで設定した値（`effectiveMetadata`）を分けて保存する。EXIFに記録された場所の正確性は、アプリでは保証しない。
- 機密情報を含むメモを外部APIへ送信する場合は、画像とは別に許可を得る。
- 元の画像のピクセルが変わらず、メモだけが変更された場合は、画像のEmbeddingを更新しない。説明文、OCR、検索用メモのEmbeddingは、必要な部分だけを更新する。

## 3. データベース（基本テーブルは第三正規形以上）

基本テーブル（派生データ以外のテーブル）は、すべて第三正規形（3NF）以上にする。同じ値を複数の行に重複して持つテーブルや、多対多の関係をJSONや配列に格納したテーブルは作らない。スキーマの詳細は、このドキュメントより次の資料を優先する。

- [`docs/design/DATABASE_DESIGN.md`](./DATABASE_DESIGN.md): ER図、候補キー、関数従属性、FK、不変条件、Roomへの移行方針。
- [`database/schema.sql`](../../database/schema.sql): 参照用のDDL（Room database version 1）。アプリはこのDDLを実行してDBを作り、Roomが開くときにエンティティとの一致を検証する（DATABASE_DESIGN §9）。
- [`docs/design/INDEX_STATE_MACHINE.md`](./INDEX_STATE_MACHINE.md): カタログ同期、ジョブとインデックスの状態遷移、クラッシュからの復旧、変更の影響範囲ごとの再作成方針。
- [`docs/adr/ADR-0005-正本スキーマ第三正規形を必須とする.md`](../adr/ADR-0005-正本スキーマ第三正規形を必須とする.md): この決定の記録。

### 3.1 正規化した主な関係

| 分野 | 関係 | 備考 |
|---|---|---|
| メディア | `media_assets`, `media_sources`, `media_revisions`, `asset_current_revisions` | MediaStoreのURIと永続的なasset IDを分ける |
| メタデータ | `metadata_observations`, `metadata_override_sets`, `metadata_override_values`, `metadata_sync_baselines`, `metadata_conflicts`, `location_evidence`, `location_evidence_support` | 複数の値の編集、3-wayの競合、推定の根拠は別の関係にする |
| 管理 | `tags`, `media_tags`, `albums`, `album_items`, `smart_album_rules`, `media_ratings` | 1対多と多対多を別のテーブルにする。スマートアルバムは保存した検索条件を参照する |
| 動画 | `frame_extraction_profiles`, `video_segments`, `sampled_frames`, `ocr_observations` | 元の動画、セグメント、フレームの順に関連付ける |
| メモ | `annotation_subjects`, `semantic_annotations`, `semantic_annotation_revisions` | 動画のセグメントか、写真や動画の全体かを、排他的なFKで区別する。本文は追記型の履歴にする |
| 同一性 | `media_discoveries`, `identity_candidates`, `identity_candidate_signals`, `identity_resolutions` | 新しく見つかったメディアを既存のassetへ自動で統合しない |
| アクセス | `media_access_events`, `asset_privacy_rules` | イベントは監査にのみ使い、認可は毎回OSに確認する |
| バックアップ | `backup_archives`, `backup_archive_entries`, `restore_sessions`, `restore_asset_bindings` | 段階的に復元し、確定できない一致は状態として明示する |
| AI | `provider_connections`, `model_profiles`, `model_capabilities`, `embedding_spaces`, `embedding_targets`, `embedding_vectors` | 接続、モデル、空間、ベクトルで責務を分ける |
| 検索 | `search_profiles`, `search_profile_spaces`, `saved_searches`, `saved_search_roots`, `search_rule_nodes`, `search_rule_set_values` | 検索条件をJSONのまま基本テーブルに保存しない |
| 処理と権限 | `indexing_jobs`, `indexing_job_items`, `egress_grants`, `task_model_assignments`, `metadata_write_operations`, `metadata_write_operation_items`, `catalog_sync_state` | 最初のAIインデックス作成を開始したユーザーの操作、外部通信の許可、書き戻しのジャーナル |

### 3.2 基本テーブルと派生データ

全文検索インデックス、ランキングのキャッシュ、サムネイルは派生データであり、基本テーブルから再作成できる。検索の高速化を目的に基本テーブルの正規化を崩すことはしない。

スキーマの変更は次のように扱う。

- 初期バージョンはRoom database version 1とし、マイグレーションは用意しない。
- リリース前にCHECK制約の値を追加した場合は、`IrohacoDatabaseFactory`がRoomより先に既存のDBを開き、対象のテーブルを新しいCHECK制約で再作成して行をコピーする。
- リリース後にスキーマを変更する場合は、`MigrationTest`を必須とする。`fallbackToDestructiveMigration`は使わない。
- 変更のたびに、`PRAGMA foreign_key_check`と関数従属性のレビューを行う。

### 3.3 データ整合性の前提

- ファイルのSHA-256が一致しただけでは、同じ写真として統合しない。SDカードの取り外しを削除として扱わない。
- 原本に書き込む場合は、Androidの権限、作業用コピーへの書き込み、再読み込み、検証を必須とする。
- 過去にアクセスできた記録を、現在のOSの権限の代わりにしない。
- 外部APIへの送信には、接続先、用途、送信内容の許可があり、対象の写真の送信が禁止されていないことが必要である。許可がなければ送信しない。
- 復元時に、APIキー、外部送信の許可、OSの権限は復元しない。
- 第三正規形のレビューはSQLiteのユニットテストとは別に必ず行う。

## 4. Embeddingモデルと検索空間

### 4.1 使うモデル

- Embedding: ローカルのデフォルトモデルはEmbeddingGemma 2 Text-Vision 440Mとする。テキストと画像を同じ空間に埋め込めるため、テキストで写真を検索できる。動画は抽出したフレームを画像として入力する（ADR-0021）。
- 回答: Gemma 4 E2B、Gemma 4 E4B、LFM3-VL 2Bから選べる（ADR-0031）。
- EmbeddingGemma 2のフル構成（740M）は動画と音声も扱える。Androidでの動画の直接入力は、モデルの配布物とランタイムが対応していることを実機で確認してから採用する。
- ベクトルの次元は768とする。512、256、128を使う場合は、それぞれ別の`EmbeddingSpace`とし、切り詰めたあとにL2正規化をやり直す。

### 4.2 モデルの対応機能の定義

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

- テキストで画像を検索できるのは、同じモデル、次元、設定で作成したベクトル同士だけである。次元数が同じというだけで、異なるモデルのベクトルを比較しない。
- APIの形式名だけでモデルの対応機能を判断しない。接続テストで確認した結果を使う（ADR-0032）。
- サーバー側で同じモデル名のまま中身が変わると、古いインデックスは正しく使えなくなる。モデルのバージョンが分からない場合は警告を表示し、インデックスを再作成できるようにする。
- モデル設定の追加と削除は、インデックスの削除とは別の操作にする。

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

### 4.4 インデックスの切り替えの状態遷移

空間の状態（`embedding_spaces.lifecycle_state`）とジョブの状態（`indexing_jobs.state`）は別のものである。詳細な仕様は[`INDEX_STATE_MACHINE.md`](./INDEX_STATE_MACHINE.md)で定め、ここでは要点だけを示す。

```mermaid
stateDiagram-v2
  direction LR
  [*] --> PLANNED
  PLANNED --> BUILDING: インデックスの作成を開始
  BUILDING --> VERIFYING: すべての対象の処理が完了
  VERIFYING --> READY: 検証に成功
  VERIFYING --> FAILED: 検証に失敗
  FAILED --> BUILDING: 再作成
  READY --> STALE: モデルや前処理の変更
  READY --> DELETING: ユーザーが削除
```

- 一時停止と再開はジョブ側（`RUNNING/PAUSING/PAUSED`）で扱い、空間は`BUILDING`のままにする。
- `READY`の空間は同時にいくつでも持てる。切り替えは`search_profile_spaces`の参照か、検索で選択する空間を変更するだけで行い、古い空間は削除しない。
- `READY`の空間が1つもない場合でも、メタデータ検索と全文検索は使える。作成途中のインデックスで検索する場合は、カバレッジ（インデックス済みの割合）を表示する。
- 新しい空間は、検証（`VERIFYING`）が完了するまで古い空間と並行して保持する。検証が完了したら、1つのトランザクションで`search_profile_spaces`を切り替える。

## 5. 動画のインデックス

```mermaid
flowchart TD
  Video["動画"] --> Probe["長さ、解像度、デコードの可否を確認"]
  Probe --> Sample["一定の間隔で抽出時刻を決定"]
  Sample --> Frame["フレームを抽出"]
  Frame --> Segment["時刻付きのセグメントに紐付け"]
  Segment --> Embed["代表フレームのEmbeddingを生成"]
  Segment --> OCR["フレームをOCR"]
  Embed --> Vector[("ベクトル")]
  OCR --> FTS[("全文検索インデックス")]
  Segment --> DB[("セグメントとフレーム")]
  Vector --> Search["検索結果を統合"]
  FTS --> Search
  DB --> Search
  Search --> Seek["ヒットしたシーンから再生"]
```

### 5.1 抽出方法

1. 動画を固定の間隔で分割する。間隔は標準で10秒、詳細で3秒とする。フレーム数の上限はどちらの細かさでも3時間分とする（ADR-0024）。
2. セグメントの中央の時刻に最も近いキーフレームを、`MediaMetadataRetriever`で抽出する。元の動画は変更しない。
3. 抽出したフレームを縮小し、画像としてEmbeddingを生成する。
4. 同じフレームにOCRを実行し、結果を全文検索インデックスに登録する。
5. セグメントに追加したメモはそのセグメントに関連付け、独立したEmbeddingを生成する。
6. 動画の編集やトリミング、置き換えで内容が変わった場合は、影響するセグメントを古いrevisionとして無効にし、再抽出する。サイズと更新日時が同じというだけでは、内容が同じとみなさない。

10秒間隔では数秒しかないシーンを見落とすことがある。そのため、インデックスのカバレッジを画面に表示し、より細かい間隔で再インデックスできるようにする。1枚のサムネイルだけで動画全体を代表させる実装にはしない。

シーンの切り替わりでの分割と、類似フレームの除外は、まだ実装していない。必要かどうかは計測結果で判断する。

### 5.2 動画の検索結果

- ヒットしたフレームはセグメント（`segmentId`）ごとに1件にまとめる。同じ動画でも、別のセグメントは別の結果として返す。
- 結果にはヒットしたフレームの時刻、セグメントの開始と終了の時刻、根拠を含める。
- 同じ動画のシーンばかりが並ばないように、動画1本あたりの表示件数を調整できるようにする。
- 結果をタップするとプレイヤーを開き、その時刻から再生する。時刻はキーフレームの位置なので、実際のシーンから少しずれることがある。

### 5.3 動画を直接入力するモデルへの差し替え

現在はフレームを画像として入力する方式だけを使う。動画を直接入力できるモデルに差し替える場合も、モデルの入力制限と外部送信の許可を守る。Gemini Embedding 2で動画を直接入力すると、120秒、32フレームなどの制限がある。長い動画を、許可なく一括で送信しない。

## 6. カタログ同期とインデックスジョブ

### 6.1 カタログ同期

- MediaStoreの画像と動画のコレクションを対象にする。権限はAPIレベルと、写真の部分的なアクセス許可に従う。
- `MediaStore.getVersion(volume)`で大きな変更を検出し、同じバージョン内であれば`getGeneration()`と追加、更新の世代を使って差分を同期する。
- アプリ内の既存の注釈とインデックスを残したまま、新しいURIに紐付ける。
- ユーザーが許可した範囲から外れた写真は、DBから削除せずに`INACCESSIBLE`にし、表示と検索の対象から除外する。
- カタログ同期はAIインデックスがなくても行う。
- 新しく検出したメディアは、まず`media_discoveries`に記録し、`NEW_ASSET`として新しいAssetを作成する（USE_CASES UC-ID-01）。同じボリュームで同じMediaStore IDを持つものは、同一のソースとして更新する。既存のAssetとの自動統合は行わない。
- 世代の差分には削除が含まれないため、同期のたびにボリュームごとのIDの一覧と比較する。取得できなくなったメディアは、その種類のメディアへのフルアクセスが許可されていれば`MISSING_CANDIDATE`、選択したメディアだけが許可されていれば`INACCESSIBLE`にする。再び取得できるようになったものは`AVAILABLE`に戻す。
- 現在取得できないボリュームは`OFFLINE`にし、そのボリュームのソースも`OFFLINE`にする。いずれの場合も行は削除しない。
- クラウドのアカウントは1つのボリュームとして扱い、各サービスの差分APIで同期する。MediaStore IDの代わりに、サービス内のIDでソースを識別する（ADR-0035）。
- カタログ同期は`media_revisions`を作らない。撮影日時はMediaStoreの`DATE_TAKEN`を`media_sources.observed_taken_at`に保存するため、タイムラインはファイルのハッシュを待たずに表示できる。

### 6.2 インデックスジョブの流れ

```mermaid
flowchart TD
  Start["ユーザーがインデックスの作成を開始"] --> Check["モデル、空き容量、権限、外部送信の許可を確認"]
  Check --> List["対象の写真と動画を列挙"]
  List --> Plan["ジョブの計画をDBに保存"]
  Plan --> Batch{"残りの項目があるか"}
  Batch -- ある --> Image["写真: デコード → Embedding → 保存"]
  Batch -- ある --> Video["動画: フレーム → セグメント → Embedding → 保存"]
  Batch -- ある --> Text["テキスト: OCRとメモ → 全文検索とEmbedding"]
  Image --> Save["進捗を保存"]
  Video --> Save
  Text --> Save
  Save --> Stop{"一時停止の要求か、端末の制約があるか"}
  Stop -- ない --> Batch
  Stop -- ある --> Pause["一時停止"]
  Pause -- 再開 --> Batch
  Batch -- ない --> Verify["件数と、ベクトルが読み込めることを検証"]
  Verify -- すべて成功 --> Ready["完了（READY）"]
  Verify -- 一部が失敗 --> Partial["一部のみ完了（PARTIAL）"]
```

- 同じ処理が重複して実行されないように、`indexing_job_items`の`(job_id, target_id, source_revision_digest)`と、`embedding_vectors`の`(space_id, target_id, source_revision_digest)`を一意にする。対象は`embedding_targets`の外部キーで参照し、種類とIDの文字列では参照しない。
- 失敗は写真1枚、動画1本ごとに記録し、ほかの項目の処理を続ける。メモリ不足や発熱の場合は、項目の区切りで停止する。
- 端末を再起動しても、最後に保存した時点から再開できる。
- 最初のインデックス作成はユーザーの操作で開始する。以降の差分は、ユーザーが設定で「新しい写真を自動でインデックス」を有効にしている場合だけ処理する（ADR-0023）。
- インデックスの作成は`dataSync`のフォアグラウンドサービスで実行する。Androidにはフォアグラウンドサービスの実行時間の制限があるため、停止された場合は一時停止の状態にし、次にアプリを開いたときに再開する。
- インデックスの作成中も、ギャラリーの操作が遅くならないようにする。検索や質問のリクエストは、インデックスの作成より優先して処理する。

### 6.3 差分更新のルール

何が変わったときにどのインデックスを再作成するかは、[`INDEX_STATE_MACHINE.md`](./INDEX_STATE_MACHINE.md) §6の表に従う。画像のEmbeddingを再作成するのは、写真や動画の内容が変わった場合だけで、EXIFやメモを変更しても再作成しない。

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

`SearchEvidence`にはヒットした根拠を格納する。内容は根拠の種類（`source=IMAGE_VECTOR|FRAME_VECTOR|ANNOTATION_VECTOR|OCR|EXIF|USER_LOCATION|INFERRED_LOCATION`）、使用した`embeddingSpaceId`、出典のID、ヒットした時刻である。スコアを「一致する確率」としては表示しない。

### 7.2 検索の手順

```mermaid
flowchart TD
  Q["検索クエリ"] --> Rule["ルールベースで日付と種類を解析"]
  Rule --> Find["意味（ベクトル）、文字とメモ（全文検索）、場所で検索"]
  Find --> Merge["順位を統合（RRF）"]
  Merge --> Show["写真と動画のシーンを根拠とともに表示"]
  Q --> Model["チャットモデルで日付、種類、場所、キーワードを解析"]
  Model -- "ルールベースの解析と異なる" --> Find
  Model -- "質問だった" --> Answer["検索結果から回答を生成"]
```

1. まず、ルールベースで日付と種類を解析し、すぐに結果を表示する。チャットモデルがあれば続けてクエリを解析し、条件が異なる場合は再検索する。
2. `READY`の空間ごとに検索クエリのEmbeddingを生成し、写真、動画のフレーム、メモと比較する。同時に、写真内の文字とメモを全文検索し、地名でも検索する。
3. 結果はRRF（Reciprocal Rank Fusion）で統合する。異なるモデルの類似度を、直接比較したり加算したりしない。画面には空間ごとの類似度を小数第2位まで表示する。
4. 場所の条件では、GPSやユーザーが確定した場所と、推定した場所を区別する。GPSのない写真も意味や文字の検索では候補に残す。
5. 同じ写真や同じセグメントの結果は1件にまとめる。アクセスできないファイルは除外する。
6. インデックスが完了していない場合は、インデックス済みの割合を表示する。

### 7.3 質問への回答

ツール呼び出しに対応したモデルには、ライブラリを調べるツールを渡し、必要な情報がそろった時点で回答させる（ADR-0034）。モデルがツールを呼び出すとアプリが実行し、結果をモデルに返す。呼び出しは1つの質問につき8回までとする。

```mermaid
sequenceDiagram
  participant U as ユーザー
  participant P as アプリ
  participant M as モデル
  U->>P: 質問する
  P->>M: 質問と、使えるツールを渡す
  loop 回答が出るまで（最大8回）
    M->>P: ツールを呼び出す（写真の検索、場所の集計、写真の参照など）
    P->>P: ライブラリを検索し、外部モデルなら送信の許可を確認する
    P->>M: 結果を返す
  end
  M->>P: 回答と、使用した根拠の番号
  P->>U: 回答と根拠の写真を表示する
```

ツール呼び出しに対応していないモデルには、検索結果の上位4件までの画像と、メモや写真内の文字を渡し、1回で回答させる。ベクトルだけを渡して写真の内容を回答させることはしない。

回答には根拠にした写真やシーンを付ける。例を次に示す。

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

- 根拠のない説明は推測（`INFERRED`）と表示する。ユーザーのメモにある内容は`USER_STATED`とし、写真に写っていること（`OBSERVED`）と区別する。
- ローカルモデルにはJSONではなく、`ANSWER:`、`KNOWN:`、`SOURCES:`の3行で出力させる（ADR-0031）。`SOURCES:`には`1=OBSERVED`のように、引用した根拠の番号と種類を並べさせる。小さなモデルでも形式が崩れにくく、JSONライブラリなしで解析できるためである。
- 根拠の番号はモデルに渡した順の番号である。回答文の`[n]`と`SOURCES:`の番号を組み合わせて、引用した根拠を特定する。形式が崩れた回答はテキストをそのまま表示し、文中で引用した根拠を`INFERRED`として扱う。メモのない根拠を`USER_STATED`とした回答は、`INFERRED`に修正する。
- 動画は関連するシーンのフレームだけをモデルに渡す。動画全体は渡さない。
- モデルに渡すツールは読み取り専用とし、写真やメタデータを変更するツールは作らない。

## 8. メタデータの編集と書き出し

### 8.1 保存方法

| 方法 | 内容 | 原本 |
|---|---|---|
| アプリ内の編集 | DBの値を変更する。検索にはすぐに反映される | 変更しない |
| 原本への書き込み | 対応する形式でのみ行う。変更内容を示し、許可を得てから書き込み、再度読み込んで検証する | 変更する |
| コピーの書き出し | 原本に書き込めない形式の場合や、位置情報を除いて共有する場合に使う | 変更しない |

原本への書き込みはJPEGの撮影日時、GPS、説明に限定する。HEIC、RAW、PNG、WebP、動画、Motion Photo、HDRのJPEGには書き込まない（ADR-0030）。

### 8.2 書き込みの記録と復旧

原本への書き込みが途中で中断しても復旧できるように、`metadata_write_operations`に各段階を記録しながら進める。状態遷移は[`INDEX_STATE_MACHINE.md`](./INDEX_STATE_MACHINE.md) §7で定める。書き込むタグとその編集のバージョンは`metadata_write_operation_items`に記録し、再度読み込んで検証できた場合だけ`COMMITTED`にする。

- まず作業用コピーに書き込み、再度読み込んで検証してから、原本に反映する。安全に反映できることを確認できない場合は、コピーの書き出しを使う。
- AndroidのContent URIでは、ファイルをアトミックに置き換えられるとは限らない。すべての保存先で必ずロールバックできるとは保証しない。
- ほかのアプリが作成した写真を変更する場合は、`MediaStore.createWriteRequest()`などで許可を得る。拒否されても、DBの編集内容は残す。
- 共有時に位置情報を削除する場合は、EXIFのGPSに加えて、XMPなどの位置情報も確認する。コピーから削除し、原本は変更しない。

## 9. モデルの登録と10のAPI形式

### 9.1 プロバイダーと接続方式

| Protocol ID | 形式 | 標準のパス | 対応機能の判断 |
|---|---|---|---|
| `OPENAI_CHAT` | OpenAI Chat Completions | `POST /v1/chat/completions` | 画像入力、JSON、streamはモデルによる |
| `OPENAI_RESPONSES` | OpenAI Responses | `POST /v1/responses` | Responses固有の形式とイベントに対応する |
| `ANTHROPIC_MESSAGES` | Anthropic Messages | `POST /v1/messages` | 独立したアダプター。認証とイベントの形式が異なる |
| `GEMINI_CHAT` | Gemini generateContent | `POST /v1beta/models/{model}:generateContent`、`:streamGenerateContent?alt=sse` | 思考の深さは`thinkingLevel`で指定する。ツールを呼び出した応答は、思考の署名（thought signature）を含めて次のリクエストに渡す |
| `OPENAI_EMBEDDINGS` | OpenAI Embeddings | `POST /v1/embeddings` | 公式はテキストのみ。互換サーバーは対応機能を手動で設定する |
| `GEMINI_EMBED_CONTENT` | Gemini embedContent | `POST /v1beta/models/{model}:embedContent` | テキスト、画像、動画などのモデルの対応機能と制限を取得する |
| `OPENAI_IMAGES` | OpenAI Images | `POST /v1/images/generations`、`POST /v1/images/edits` | 画像入力に対応しているかどうかはモデルによる |
| `OPENROUTER_IMAGES` | OpenRouter Images | `POST /api/v1/images` | 写真は`input_references`で送信する。画像入力に対応しているかどうかはモデルによる |
| `GEMINI_GENERATE_CONTENT` | Gemini Images | `POST /v1beta/models/{model}:generateContent` | テキストと画像を返すようにリクエストする。画像の生成と編集にのみ使う |
| `ACP` | Agent Client Protocol | `tcp://127.0.0.1:{port}/{作業ディレクトリ}`に、改行で区切ったJSON-RPCを送る（`initialize`、`session/new`、`session/prompt`） | 画像入力に対応しているかどうかはエージェントによる。テキスト生成にのみ使う |

URL、モデルID、APIキー、タイムアウト、ストリーミングの有無は、モデルごとに設定する。

- 認証が不要なセルフホストのサーバーには、APIキーを空欄にして接続できる。HTTPの場合は警告を表示する。
- URLのパスは形式ごとに組み立て、`/v1/v1`のような重複を防ぐ。
- OpenAIの2つの形式ではサービス側で回答を保存するかどうか（`store`）をモデルごとに設定できる。未設定の場合はパラメーターを送信せず、サービスのデフォルトに従う。
- OpenRouterには`OPENAI_RESPONSES`の形式でも接続できる。ただし会話を保存しないため、`store`をtrueにするとリクエストが拒否される。
- OpenRouterのキーは貼り付けるほかに、OpenRouterへのログイン（OAuth PKCE）でも取得できる。OpenRouterのリダイレクト先はhttpsかlocalhostに限られる。そのため、アプリが`127.0.0.1`の空きポートで認可コードを待ち受け、検証用の値（code verifier）とともに送信してキーと交換する。

#### Agent Client Protocol（ACP）

`ACP`は、Termuxなどで動作するエージェントのCLIに接続するための形式である。ACPは標準入出力で通信するため、ユーザーが`socat`などの中継を用意し、エージェントの標準入出力を端末のポートにつなぐ。アプリはそのポートに接続する。

```mermaid
flowchart LR
  App["アプリ"] -- "質問（ACP）" --> Relay["中継（socatなど）<br/>127.0.0.1のポート"]
  Relay -- 標準入出力 --> Agent["エージェントのCLI"]
  Agent -- "ツール呼び出し（MCP）" --> Mcp["アプリが質問中だけ起動する<br/>MCPサーバー"]
  Mcp --> App
  Agent -- 質問を送信 --> Service["エージェントのサービス"]
```

接続:

- アドレスは端末自身（`127.0.0.1`、`localhost`、`::1`）だけを受け付ける。接続にAPIキーは使わず、エージェントへのログインはエージェント側で済ませる。
- 質問ごとに、新しい接続とセッションを開く。回答を停止した場合は接続を閉じ、中継がエージェントを終了させる。
- モデルは、セッションが示す選択肢（`configOptions`のうち種類が`model`のもの。古いエージェントでは`models`）から選択する。現在のモデルと異なる場合は、切り替えてから質問する。
- エージェントにはファイルやターミナルを提供しない。エージェントからの許可の要求はすべて拒否する。
- エージェントは受け取った質問を自身のサービスに送信する。そのため、送信してよい内容はほかの形式と同じく接続先ごとの許可で決める。

写真ライブラリのツール（ADR-0034）:

- アプリは質問ごとに`127.0.0.1`でMCPサーバー（Streamable HTTP）を起動し、ツールをエージェントに提供する。質問が終わると停止する。
- サーバーはMCPのバージョン2026-07-28に準拠し、バージョンやヘッダーが本文と一致しないリクエストを拒否する。`initialize`で開始する古いエージェントには、バージョン2025-11-25で応答する。
- トークンのないリクエストと、Webページからのリクエストは拒否する。
- HTTPでMCPに接続できないエージェントには、ツールなしで回答させる。

作業ディレクトリ:

- アドレスのパスはエージェントの作業ディレクトリ（`cwd`）として渡す。使えるのは絶対パスだけである。`.`や`..`のセグメント（エンコードしたものを含む）、空のセグメント、バックスラッシュ、制御文字、クエリ、フラグメントを含むアドレスは拒否する。
- 保存したアドレスはバックアップから復元されることもあるため、接続前にも同じ検証を行う。
- この検証の対象は作業ディレクトリの指定だけであり、エージェントがTermux内で読み取れる範囲は制限できない。
- 中継のポートには端末内のほかのアプリも接続できる。使わないときは中継を停止するよう、設定画面で案内する。

### 9.2 用途ごとのモデルと送信許可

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
- 許可は用途ごとに分けられる。例えば、質問への回答（`RAG`）だけを許可し、インデックスの作成（`IMAGE_INDEX`、`VIDEO_INDEX`）は許可しない設定にできる。
- 写真ごとの送信の禁止は`asset_privacy_rules.allow_remote_send`で別に管理する。
- 接続テストはユーザーの操作で行い、通信が発生することを事前に示す。送信するのはアプリに付属するサンプルで、ユーザーの写真は使わない。
- 外部モデルでインデックスを作成する場合は、件数と、送信内容（写真、動画のフレーム、メモ、写真内の文字）の内訳を示し、ユーザーの確認を得る。
- 画像の生成（`IMAGE_GENERATE`）では入力したテキスト（`QUERY_TEXT`）だけを、写真の編集（`IMAGE_EDIT`）ではテキストと写真（`IMAGE_PIXELS`）を送信する。生成した画像はアプリ内にのみ保存し、ユーザーが保存したときだけ`Pictures/Irohaco`に新しいファイルとして書き出す。
- 写真は縮小してJPEGに再エンコードしてから送信するため、位置情報などのメタデータは残らない。メモの本文に地名が含まれていることがある点は、画面で警告する。
- レート制限（429）、認証エラー、タイムアウト、部分的な成功は画面に表示する。料金が重複して発生しないよう、無断で再試行しない。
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

APIと通信する前に、必ず`EgressPolicy`で許可を確認する。画面のスイッチの状態だけで、送信の可否を判断しない。処理の途中で許可が取り消されたら、できる範囲で中止する。

## 10. ローカルAIの実行

### 10.1 モデル管理の一元化

```mermaid
flowchart LR
  M["AiResourceManager"] --> L["モデルの状態<br/>未導入、準備済み、読み込み中、読み込み済み、失敗"]
  M --> Q["処理の優先順位<br/>検索 → 質問 → 編集 → インデックス"]
  M --> S["GPUとCPUの選択"]
  M --> R["メモリの管理<br/>モデル、画像のデコード、ベクトル"]
  M --> T["温度とバッテリー<br/>一時停止、減速、再試行"]
  M --> X["中止<br/>ユーザーの操作、アプリの終了"]
```

- アプリの起動だけではモデルを読み込まない。検索用モデルとチャットモデルが、常に同時にメモリ上にあることを前提にしない。
- チャットモデルは別プロセス（`:answer`）で実行する（ADR-0031）。
- ローカルモデルが動作しない場合に、外部モデルへ自動で切り替えない。
- GPUで動作するかどうかは、モデルファイルを初めて読み込む前に別プロセスで確認する。GPUドライバーがクラッシュしても、そのプロセスが終了するだけで、アプリはクラッシュしない。ユーザーはGPUとCPUを選択でき、GPUが動作しない端末ではCPUだけを選択できる。選択したほうで読み込めない場合は、もう一方に切り替えずにエラーとする。
- GPUバックエンドは端末のOpenCLを使うため、manifestで`uses-native-library`を宣言する。
- 温度、メモリ、バッテリー残量に応じて、インデックスの処理を減速するか一時停止する。
- 推論の中止、メモリの解放、モデルの再読み込みをテストする。

## 11. UIの実装

デザインは[`DESIGN.md`](./DESIGN.md)に従い、共通コンポーネントは`core/designsystem`に置く。

- Kotlin、Compose、Material 3 Expressiveを使う。UIの状態は`StateFlow<UiState>`で単方向に流す。
- グリッドのキーには不変の`assetId`を使う。ページングで読み込み、スクロール位置を復元できるようにする。サムネイルはCoilで読み込む。
- 写真と動画は、同じビューワーで開く。動画の再生は`VideoPlayer`にまとめる。
- 検索結果の動画にはシーンのフレームと時刻を表示する。タップすると、その時刻から再生する。
- インデックスの作成とモデルのダウンロードは、画面を離れても継続し、通知で進捗を確認できるようにする。
- 画面に表示する高画質の画像と、AIに渡す縮小した画像は、別の経路で読み込む。
- モデルを選択しただけで、外部への送信やインデックスの作成を開始しない。
- TalkBack、ジェスチャーの代替操作、十分な大きさのタッチターゲット、文字の拡大、ダークテーマに対応する。

## 12. 安定性、バックアップ、ライセンス

- 初期バージョンのDBはRoom database version 1とし、バックアップ形式は`format_version=1`のJSONとする。リリース後に変更する場合は、DBのMigrationとエクスポート形式の変換を用意する。
- モデルファイルはSHA-256（`model_profiles.artifact_revision`）を検証してから使う。ダウンロードの一時停止、再開、中止と、モデルの削除は、設定の「AI」で行う（ADR-0022）。
- ネイティブライブラリはAndroidの16KBのページサイズに対応したものを使う。ABI、GPUドライバー、モデルのバージョンの組み合わせは、CIと実機で確認する。
- アプリはApache License 2.0で公開する（ADR-0033）。モデル、ライブラリ、素材のライセンスは、それぞれ確認する。
- 大きなRAW、Motion Photo、HDR、非常に長い動画、SDカード、部分的なアクセス許可などは、対応できない場合も原本を変更せず、状態と代替手段を示す。

## 13. テスト計画

### 13.0 テスト環境の分担

| レベル | 環境 | 主な確認内容 | 実行タイミング |
|---|---|---|---|
| L1 | PC（JVM、SQLite） | 参照DDLの制約とトリガー、ドメインとユースケース、DBのクエリ、UIのスクリーンショット | PRごと（CI） |
| L2 | エミュレーター（Gradle Managed Devices） | UI操作、MediaStore、権限、EXIF、動画の再生、仮想SDカードの抜き差し | PRごと（CI） |
| L3 | 基準端末（実機） | 実際のモデルの推論、速度、発熱、消費電力、メモリ、120Hzの描画、SDカード、メーカーごとの差異 | マイルストーンごと |

- L2は最小API（33）と最新API（37）のエミュレーターで実行する。
- L2ではモデルをFakeに置き換え、機能と状態遷移だけを確認する。エミュレーターでは端末のGPUを再現できないため、モデルの品質と速度はL3で評価する。
- L1にはSQLiteだけで行う参照DDLの検証と、Robolectricを使うRoomの検証がある。参照DDLから作成したDBをRoomで開けることと、外部キー、CHECK制約、トリガーが機能することを確認する。

### 13.1 自動テスト

- 単体: 写真の同一性、Embedding空間の署名、送信の許可、検索クエリの解析、RRFによる順位の統合、時刻の境界値。
- DB: 参照DDLから作成したDBとエンティティの一致、外部キー、複数のインデックスの保持、ジョブの再開、復元。マイグレーションのテストはリリース後にスキーマを変更するときに追加する。
- 結合: MediaStoreの権限と差分、ファイルの移動、SDカードの抜き差し、EXIFの編集、動画のフレーム抽出の失敗、モデルの切り替え。
- 外部API: §9.1の形式ごとに、リクエストの生成とレスポンスの解析、SSE、レート制限（429）、拒否（403）、タイムアウト、部分的な成功、必要な機能に対応していないモデル。
- UI: モデルのないギャラリー、インデックスの一時停止、動画の再生位置、メタデータの差分、アクセシビリティ。

### 13.2 検索品質と端末の性能

- 評価データ: 写真100〜300件と、さまざまなシーンを含む動画50件以上（暫定）。GPSのあるものとないもの、写真内の文字、メモ、複数の言語、長い動画、短いシーンの切り替わりを含める。
- 検索の指標: Precision@10、Recall@20、MRR、動画のシーンのヒット率、再生開始時刻の誤差、カバレッジ。
- 端末の指標: 動画1分あたりのインデックス作成時間、消費電力、温度、最大メモリ使用量。GPUとCPU、フレームの間隔を変えて比較する。
- 性能の計測には画像1万枚と動画500本を使う。方法と結果は[`PERFORMANCE.md`](../verification/PERFORMANCE.md)に記録する。

### 13.3 障害テスト

1. 動画の処理中にアプリを強制終了しても、保存した時点から再開し、フレームが重複しない。
2. 新しいインデックスの作成を途中で中止しても、古いインデックスで検索できる。
3. 外部モデルを登録しても、許可していなければ通信しない。
4. 原本への書き込みを拒否されても、DBの編集内容は残り、原本は変わらない。
5. 空き容量の不足、省電力、温度の上昇で一時停止し、あとから再開できる。
6. 動画のフレームを抽出できなかった場合に、誤ったシーンを結果に表示しない。
7. SDカードの再挿入でURIが変わった場合は紐付けをやり直し、確定できないものはユーザーに確認する。

## 14. リスクと対策

| リスク | 想定される障害 | 対策 |
|---|---|---|
| R-01 動画のインデックスの肥大化 | 使用容量、処理時間、発熱の増加 | フレーム数の上限、細かさの選択、ベクトルの次元数の見直し |
| R-02 動画の短いシーンの見落とし | 目的のシーンがヒットしない | 細かい間隔での再インデックス、カバレッジの表示 |
| R-03 MediaStoreのIDの変更 | ユーザーのメタデータの誤った紐付け | 独立したassetId、ハッシュでの照合、確定できない一致の確認 |
| R-04 異なるモデルのベクトルの混在 | 意味のない検索結果 | 空間ごとの署名、検索時の署名の照合 |
| R-05 原本のEXIFの破損 | 写真の破損 | DBでの編集を基本とする、書き込む形式の制限、書き込み後の検証、コピーの書き出し |
| R-06 意図しない通信と料金 | 写真の流出、料金の発生 | デフォルトで送信しない、用途ごとの許可、送信前の確認 |
| R-07 Androidのバックグラウンド制限 | インデックス作成の中断 | 項目ごとの保存、一時停止と再開 |
| R-08 端末ごとの推論の差 | メモリ不足、発熱 | 実機での計測、GPUとCPUの選択、処理の優先順位、モデルの解放 |
| R-09 場所の推定の誤り | 間違った場所での検索、EXIFへの誤った値の混入 | 根拠と信頼度の表示、推定と確定の区別、原本への自動書き込みの禁止 |
| R-10 Googleのアプリとの過度な類似 | 混同、商標の問題 | Materialの公式コンポーネントを使い、固有の画面やブランドを模倣しない |

## 15. ADRの一覧

| ADR | 決定 |
|---|---|
| [ADR-0001](../adr/ADR-0001-Androidネイティブ採用.md) | AndroidネイティブとKotlin-firstを採用する |
| [ADR-0002](../adr/ADR-0002-ローカルファーストと外部API許可.md) | ローカルファーストとし、外部APIは許可制にする |
| [ADR-0003](../adr/ADR-0003-Embedding空間分離と切替.md) | Embedding空間を別々に保持し、すぐに切り替えられるようにする |
| [ADR-0004](../adr/ADR-0004-メタデータDB正本と原本安全編集.md) | メタデータはDBの値を正とし、原本の編集は明示的な操作にする |
| [ADR-0005](../adr/ADR-0005-正本スキーマ第三正規形を必須とする.md) | データベースの基本テーブルは第三正規形以上を必須とする |
| [ADR-0006](../adr/ADR-0006-動画AI検索を初期必須機能とする.md) | 動画のシーン検索を初期リリースの必須機能とする |
| [ADR-0007](../adr/ADR-0007-メタデータ競合解決と多値管理.md) | メタデータの競合解決と多値管理 |
| [ADR-0008](../adr/ADR-0008-メディア同一性と誤統合防止.md) | メディアの同一性と誤統合の防止 |
| [ADR-0009](../adr/ADR-0009-アクセス権限と検索隔離.md) | アクセス権限と検索の隔離 |
| [ADR-0010](../adr/ADR-0010-バックアップと復元の明示操作.md) | バックアップと復元は明示的な操作で行う |
| [ADR-0011](../adr/ADR-0011-地図ライブラリとプロバイダー.md) | 地図はMapLibreとOpenFreeMapで表示する |
| [ADR-0012](../adr/ADR-0012-対応OSとビルドのJDK.md) | 最小対応OSをAndroid 13とし、JDK 21でビルドする |
| [ADR-0013](../adr/ADR-0013-スクリーンショットテストにRoborazzi.md) | スクリーンショットテストにRoborazziを使う |
| [ADR-0014](../adr/ADR-0014-DBは参照DDLから作りスキーマを変えずに直す.md) | DBは参照DDLから作成してRoomに渡し、遅いクエリはスキーマを変えずに改善する |
| [ADR-0015](../adr/ADR-0015-画像はCoil3、動画はMedia3.md) | 画像の読み込みにCoil 3、動画の再生にMedia3を使う |
| [ADR-0016](../adr/ADR-0016-テーマの色の選び方.md) | テーマカラーは端末の色をデフォルトとし、基本・パレット・カラーコードから選べるようにする |
| [ADR-0017](../adr/ADR-0017-設定はDataStoreに保存する.md) | ユーザー設定はDataStoreの1つのファイルに保存する |
| [ADR-0018](../adr/ADR-0018-削除はAndroidのゴミ箱.md) | 削除ではAndroidのゴミ箱に移動し、完全な削除にはシステムの確認を挟む |
| [ADR-0019](../adr/ADR-0019-共有時の位置情報.md) | 共有時の位置情報はデフォルトで毎回確認し、原本は書き換えない |
| [ADR-0020](../adr/ADR-0020-グリッドのサムネイルと先読み.md) | グリッドはMediaStoreの縮小画像をセルのサイズに合わせて読み込み、先読みの量を列数で変える |
| [ADR-0021](../adr/ADR-0021-ローカルのEmbeddingにEmbeddingGemma2とLiteRT-LM.md) | ローカルのEmbeddingには、LiteRT-LMで実行するEmbeddingGemma 2を使う |
| [ADR-0022](../adr/ADR-0022-モデルの入手と確認.md) | モデルはバージョンを固定したURLからダウンロードし、SHA-256が一致したものだけを使う |
| [ADR-0023](../adr/ADR-0023-インデックスジョブの進め方.md) | インデックスはフォアグラウンドサービスで項目ごとに記録しながら作成し、自動インデックスはデフォルトでオフにする |
| [ADR-0024](../adr/ADR-0024-動画のフレームはキーフレームで取る.md) | 動画は固定の間隔で分割し、フレームはMediaMetadataRetrieverでキーフレームから抽出する |
| [ADR-0025](../adr/ADR-0025-OCRと全文検索.md) | OCRは同梱のML Kitで行い、FTS4とN-gramで全文検索する |
| [ADR-0026](../adr/ADR-0026-ベクトルはSQLiteで全件を比べる.md) | ベクトルはSQLiteに保存し、検索のたびに空間の全件を比較する |
| [ADR-0027](../adr/ADR-0027-GPSのない写真の場所の推定.md) | GPSのない写真の場所は、撮影時刻の近い写真から推定し、候補として区別して保存する |
| [ADR-0028](../adr/ADR-0028-GPUとCPUの選択.md) | GPUとCPUはユーザーが選択し、GPUで動作するかどうかは別プロセスで確認する |
| [ADR-0029](../adr/ADR-0029-位置情報履歴からの場所の候補.md) | 位置情報の履歴はユーザーがエクスポートしたファイルから取り込み、候補を確定してから原本に書き込む |
| [ADR-0030](../adr/ADR-0030-EXIFを書き戻す形式.md) | 原本に書き戻すのはJPEGのEXIFだけにし、ほかの形式はDBとコピーで対応する |
| [ADR-0031](../adr/ADR-0031-回答のモデルを選べるようにする.md) | チャットモデルを、画像入力に対応したLiteRT-LMのモデルから選べるようにする |
| [ADR-0032](../adr/ADR-0032-外部APIのアダプターとモデルの能力.md) | 外部APIは形式ごとのアダプターで既存の推論インターフェースに合わせ、使えるかどうかは確認済みのモデルの対応機能で決める |
| [ADR-0033](../adr/ADR-0033-アプリのOSSライセンス.md) | アプリはApache License 2.0で公開し、ライブラリのライセンスはビルド時に収集してアプリで表示する |
| [ADR-0034](../adr/ADR-0034-質問にはツールを使うエージェントで答える.md) | 質問には、ツールでライブラリを調べるエージェントが回答する |
| [ADR-0035](../adr/ADR-0035-クラウドの写真を一覧し端末でインデックスする.md) | クラウドの写真を一覧に追加して端末の写真と同じ操作で扱い、サムネイルをローカルモデルでインデックスする |

## 16. 技術検証（スパイク）

実装前に、この設計が実現可能かどうかを検証した。手順と結果は[`AI_SEARCH_SPIKE.md`](../verification/AI_SEARCH_SPIKE.md)に記録する。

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
