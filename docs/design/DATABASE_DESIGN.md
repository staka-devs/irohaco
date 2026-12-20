# データベース設計

- ドキュメントID: IRO-DB-001
- バージョン: 1.0.0
- 状態: 確定（初期バージョン、Room database version 1）。Roomの実装は`core/database`
- 作成日: 2026-10-18
- 確定日: 2026-10-19
- 関連ドキュメント: [`PRD.md`](../product/PRD.md)、[`ARCHITECTURE.md`](./ARCHITECTURE.md)
- DDL: [`schema.sql`](../../database/schema.sql)（Room database version 1）
- 変更の条件: 基本テーブルを3NF未満にしない。値の重複は検索用の派生データに限って認め、その場合はADRを書く。

このドキュメントで基本テーブルとは派生データ（FTS、ANN、キャッシュなど）以外のテーブルを指す。

## 1. 正規化のルール

データベースの基本テーブルはすべて第三正規形（3NF）以上を必須とする。

1. 1NF: カラムには1つの意味を持つスカラー値を格納する。カンマ区切りのID、配列、JSONのリストで多対多を表現しない。
2. 2NF: 非キー属性はどの候補キーについても、その一部ではなく候補キー全体に完全関数従属させる。
3. 3NF: 非キー属性が別の非キー属性を経由してキーに推移的に従属する設計にしない。属性の関数従属性を定義し、必要に応じて別の関係に分ける。
4. 例外の扱い: 全文検索インデックス、キャッシュ、件数の集計、画面表示用のJOINの結果は派生データであり、基本テーブルではない。削除しても基本テーブルから再作成できるようにする。派生データが3NFでなくても、基本テーブルは3NFを維持する。
5. JSONとBLOBの制限: 外部キーで関連付けるべき値やリストを、JSONのまま基本テーブルに保存しない。ベクトルのBLOBは要素ごとに検索するものではないため、1つの値として扱う。外部APIのキーは暗号化したものもDBに保存しない。
6. 変更のレビュー: 新しいテーブルとカラムには、候補キー、関数従属性、FK、一意制約、更新の責任を負う処理を明記する。新しいテーブルが3NFを満たすことはレビューで確認する。SQLiteは正規形を自動では検証しない。

### 基本テーブルで禁止する例

| 禁止する例 | 理由 | 正しい分け方 |
|---|---|---|
| `location_evidence.supporting_asset_ids = ['a','b']` | 値の繰り返しで、参照整合性がない | `location_evidence_support(evidence_id,supporting_asset_id)` |
| `media_assets.tags_json` | 多対多の埋め込み | `tags` + `media_tags` |
| `model_profiles.capability_json` | モデルと対応機能は1対多 | `model_capabilities` |
| `albums.items_json` | アルバムと写真は多対多 | `album_items` |
| `saved_searches.query_json`（構造化した条件を基本テーブルとして保存） | 繰り返しと階層が暗黙に埋め込まれる | `saved_search_roots` + `search_rule_nodes` + `search_rule_set_values` |
| `embedding_vectors.model_name, provider_url` | `space_id → model_profile_id → connection_id → base_url` という推移従属 | `embedding_spaces` → `model_profiles` → `provider_connections` |
| `sampled_frames.asset_id` を `segment_id` と並べて持つ | `segment_id → revision_id → asset_id` | 基本テーブルには `sampled_frames.segment_id` だけを持つ |
| `semantic_annotations.asset_id` を `segment_id` と並べて持つ | セグメントからassetが決まり、推移従属になる | `annotation_subjects`による排他的な参照 |
| `embedding_vectors.source_kind, source_id` の文字列による参照 | FKで実在を保証できない | `embedding_targets`の種類ごとのFK |

## 2. ER図

### 2.1 メディア・動画・メタデータ

```mermaid
erDiagram
  STORAGE_VOLUMES ||--o{ MEDIA_SOURCES : "含む"
  MEDIA_ASSETS ||--o{ MEDIA_SOURCES : "実際のファイル"
  MEDIA_ASSETS ||--o{ MEDIA_REVISIONS : "持つ"
  MEDIA_ASSETS ||--o| ASSET_CURRENT_REVISIONS : "現在のrevision"
  MEDIA_REVISIONS ||--o{ METADATA_OBSERVATIONS : "読み取った値"
  MEDIA_ASSETS ||--o{ METADATA_OVERRIDE_SETS : "編集"
  MEDIA_REVISIONS ||--o{ VIDEO_SEGMENTS : "分割"
  FRAME_EXTRACTION_PROFILES ||--o{ VIDEO_SEGMENTS : "使う"
  VIDEO_SEGMENTS ||--o{ SAMPLED_FRAMES : "抽出"
  MEDIA_ASSETS ||--o{ LOCATION_EVIDENCE : "持つ"
  LOCATION_EVIDENCE ||--o{ LOCATION_EVIDENCE_SUPPORT : "根拠"
  MEDIA_ASSETS ||--o{ LOCATION_EVIDENCE_SUPPORT : "根拠になる"
```

`media_assets.asset_id` はアプリ内で不変だが、`media_sources.content_uri` とMediaStoreのIDは変わることがある。`media_revisions.file_digest` と `visual_digest` は別の概念であり、EXIFだけが変わって見た目が同じ場合は、Embeddingを再作成しない。推定した位置は元の画像のEXIFに書き込まず、`location_evidence` に保存する。

### 2.2 管理・注釈

```mermaid
erDiagram
  MEDIA_ASSETS ||--o{ MEDIA_TAGS : "付ける"
  TAGS ||--o{ MEDIA_TAGS : "分類"
  MEDIA_ASSETS ||--o| MEDIA_RATINGS : "評価"
  ALBUMS ||--o{ ALBUM_ITEMS : "含む"
  MEDIA_ASSETS ||--o{ ALBUM_ITEMS : "所属"
  ALBUMS ||--o| SMART_ALBUM_RULES : "条件"
  SAVED_SEARCHES ||--o{ SMART_ALBUM_RULES : "使われる"
  MEDIA_ASSETS ||--o| ANNOTATION_SUBJECTS : "メモの対象"
  VIDEO_SEGMENTS ||--o| ANNOTATION_SUBJECTS : "メモの対象"
  ANNOTATION_SUBJECTS ||--o{ SEMANTIC_ANNOTATIONS : "持つ"
  SEMANTIC_ANNOTATIONS ||--|{ SEMANTIC_ANNOTATION_REVISIONS : "履歴"
  MODEL_PROFILES ||--o{ SEMANTIC_ANNOTATION_REVISIONS : "生成元"
  MEDIA_ASSETS ||--o{ OCR_OBSERVATIONS : "写真のOCR"
  SAMPLED_FRAMES ||--o{ OCR_OBSERVATIONS : "フレームのOCR"
```

`annotation_subjects` は、assetとsegmentの**ちょうど一方**を参照する排他的なFKである。どの対象にも複数のメモを登録できる。動画のメモが動画全体に対するものかシーンに対するものかは、参照先で区別する。

メモの本文は`semantic_annotation_revisions`に追記のみで保存し、`revision_no`が最大の行を現在の本文とする（本文を`semantic_annotations`に複製しない）。各revisionには作成者（USERかAI）を持たせ、AIが生成したものには生成元の`model_profile_id`を必須とする。

スマートアルバムは`smart_album_rules`で保存済みの検索条件を1つ参照して定義し、メンバーは検索結果から算出する（`album_items`に行を持たない）。逆に、手動のアルバムは条件を持たない。

### 2.3 モデル・Embedding・インデックス・プライバシー

```mermaid
erDiagram
  PROVIDER_CONNECTIONS ||--o{ MODEL_PROFILES : "提供"
  MODEL_PROFILES ||--o{ MODEL_CAPABILITIES : "根拠になる"
  MODEL_PROFILES ||--o{ EMBEDDING_SPACES : "定義"
  MEDIA_ASSETS ||--o| EMBEDDING_TARGETS : "写真"
  SAMPLED_FRAMES ||--o| EMBEDDING_TARGETS : "フレーム"
  SEMANTIC_ANNOTATIONS ||--o| EMBEDDING_TARGETS : "メモ"
  OCR_OBSERVATIONS ||--o| EMBEDDING_TARGETS : "OCR"
  EMBEDDING_TARGETS ||--o{ EMBEDDING_VECTORS : "生成"
  EMBEDDING_SPACES ||--o{ EMBEDDING_VECTORS : "含む"
  EMBEDDING_SPACES ||--o{ INDEXING_JOBS : "作成"
  INDEXING_JOBS ||--o{ INDEXING_JOB_ITEMS : "持つ"
  SEARCH_PROFILES ||--o{ SEARCH_PROFILE_SPACES : "選ぶ"
  EMBEDDING_SPACES ||--o{ SEARCH_PROFILE_SPACES : "選ばれる"
  PROVIDER_CONNECTIONS ||--o{ EGRESS_GRANTS : "許可"
```

`embedding_targets`も**ちょうど1つ**のFKだけが非NULLになる。`embedding_vectors`は `space_id + target_id + source_revision_digest` の重複を禁止する。ベクトルは上書きせず、別のrevisionとして追加する。検索では選択したspaceと、参照元の現在のrevisionが一致するものだけを候補にする。

### 2.4 競合の解決・復元・アクセス・同一性の判定

```mermaid
erDiagram
  MEDIA_ASSETS ||--o{ MEDIA_REVISIONS : "持つ"
  MEDIA_ASSETS ||--o{ METADATA_OVERRIDE_SETS : "持つ"
  METADATA_OVERRIDE_SETS ||--o{ METADATA_OVERRIDE_VALUES : "持つ"
  METADATA_OVERRIDE_SETS ||--o| METADATA_SYNC_BASELINES : "基準"
  METADATA_OVERRIDE_SETS ||--o{ METADATA_CONFLICTS : "競合"
  MEDIA_REVISIONS ||--o{ METADATA_CONFLICTS : "比較対象"
  MEDIA_ASSETS ||--o{ METADATA_WRITE_OPERATIONS : "書き戻し"
  METADATA_WRITE_OPERATIONS ||--|{ METADATA_WRITE_OPERATION_ITEMS : "対象のタグ"
  METADATA_OVERRIDE_SETS ||--o{ METADATA_WRITE_OPERATION_ITEMS : "書き戻し"
  STORAGE_VOLUMES ||--o{ MEDIA_DISCOVERIES : "検出"
  MEDIA_DISCOVERIES ||--o{ IDENTITY_CANDIDATES : "候補"
  MEDIA_ASSETS ||--o{ IDENTITY_CANDIDATES : "候補になる"
  IDENTITY_CANDIDATES ||--o{ IDENTITY_CANDIDATE_SIGNALS : "根拠"
  MEDIA_DISCOVERIES ||--o| IDENTITY_RESOLUTIONS : "決定"
  MEDIA_ASSETS ||--o{ MEDIA_ACCESS_EVENTS : "持つ"
  MEDIA_ASSETS ||--o| ASSET_PRIVACY_RULES : "制限"
  BACKUP_ARCHIVES ||--o{ BACKUP_ARCHIVE_ENTRIES : "一覧"
  BACKUP_ARCHIVES ||--o{ RESTORE_SESSIONS : "復元"
  RESTORE_SESSIONS ||--o{ RESTORE_ASSET_BINDINGS : "紐付け"
  MEDIA_ASSETS ||--o{ RESTORE_ASSET_BINDINGS : "紐付け先"
```

メタデータの明示的な編集はタグごとの意図（`metadata_override_sets`）と、occurrenceごとの1つのスカラー値（`metadata_override_values`）に分ける。`REMOVE`は値が0件、`REPLACE`は値が1件以上の状態で表す。操作の種類と値を同じカラムに混在させない。

原本への書き戻しのジャーナル`metadata_write_operations`は、どのタグの編集をどのlocal revisionで書いたかを`metadata_write_operation_items`に持つ。これにより、`RECOVERY_REQUIRED`からの再実行時や検証時に対象を特定できる。`before/after_revision_id`は複合FKで同じassetのrevisionだけを参照し、`COMMITTED`にするには、書き込み後に再度読み込んだrevision（`after_revision_id`）を必須とする。

## 3. 関数従属性（主なテーブル）

| 関係 | 候補キーと識別子 | 主な関数従属性 | 3NFにするための分割 |
|---|---|---|---|
| `media_assets` | `asset_id` | `asset_id → media_kind, first_seen_at, tombstoned_at` | 物理ファイルの情報は持たない |
| `media_sources` | `source_id`、非NULLの`(volume_id,media_store_id)` | `source_id → asset_id, uri, name, mime, observed_taken_at, access_state,...` | ボリューム名は`storage_volumes`に持つ。`observed_taken_at`はMediaStoreの`DATE_TAKEN`、`observed_duration_ms`は動画の`DURATION`で、どちらもソースを観測した値である。クラウドのファイルは`media_store_id`の代わりに`provider_item_id`を持ち、非NULLの`(volume_id,provider_item_id)`で識別する（ADR-0035） |
| `storage_volumes` | `volume_id`、`provider_volume_name` | `volume_id → provider_volume_name, state, volume_kind, account_name` | クラウドのアカウント1つを1つのボリュームとして扱う。同期の再開位置は`catalog_sync_state.provider_cursor`に持つ |
| `media_revisions` | `revision_id` | `revision_id → asset_id, file_digest, visual_digest, dimensions,...` | 現在のrevisionを指すポインタは別の関係にする |
| `video_segments` | `segment_id` | `segment_id → revision_id, extraction_profile_id, start_ms, end_ms` | `asset_id`を持たない |
| `sampled_frames` | `frame_id` | `frame_id → segment_id, timestamp_ms, frame_digest` | `asset_id`と`revision_id`を持たない |
| `semantic_annotations` | `annotation_id` | `annotation_id → subject_id, kind, searchable, exportable, created_at` | 親のassetの情報と現在の本文を重複して持たない |
| `semantic_annotation_revisions` | `(annotation_id,revision_no)` | キー → `author, model_profile_id, text, modified_at` | 履歴を行で持ち、現在の本文は最大のrevision |
| `smart_album_rules` | `album_id` | `album_id → saved_search_id` | 条件のJSONやメンバーの行を持たない |
| `location_evidence_support` | `(evidence_id,supporting_asset_id)` | 非キー属性はない | 根拠となるIDの配列を禁止する |
| `model_profiles` | `model_profile_id` | `model_profile_id → connection_id, provider_model_id,...` | 接続先のURLを重複して持たない |
| `model_capabilities` | `(model_profile_id,capability_code)` | 非キー属性はない | JSONの配列を禁止する |
| `embedding_spaces` | `space_id`、`space_signature` | `space_id → model_profile_id, dimension, normalization,...` | モデルの接続先は参照だけにする |
| `embedding_targets` | `target_id` | `target_id → {4つのFKのうち1つ}` | 参照先の型が定まらない文字列のFKを禁止する |
| `embedding_vectors` | `vector_id`、`(space_id,target_id,source_revision_digest)` | 各キー → `vector_blob,created_at` | `dimension`を重複して持たない |
| `egress_grants` | `(connection_id,task_code,payload_type)` | キー → `granted_at` | 送信内容の種類を配列で持たない |
| `search_profile_spaces` | `(search_profile_id,space_id)`、`(search_profile_id,priority)` | 各キー → そのほかの列 | プロファイルが使う複数の空間を中間テーブルに持つ |

### 3.1 競合の解決・識別・アクセス・バックアップの関数従属性

| 関係 | 候補キー | 非自明な関数従属性 | 3NFのための配慮 |
|---|---|---|---|
| `metadata_override_sets` | `override_id`, `(asset_id,namespace,tag_name)` | 候補キー → edit_mode,local_revision_no,modified_at | 複数の値は子テーブルに持つ |
| `metadata_override_values` | `(override_id,occurrence)` | キー → 1つの型の値 | 複数の値をJSONにしない |
| `metadata_sync_baselines` | `override_id` | キー → base_revision_id,base_local_revision_no,checked_at | asset IDは親からJOINで取得する |
| `metadata_conflicts` | `conflict_id`, `(override_id,base_revision_id,remote_revision_id,observed_local_revision_no)` | キー → detected_at,resolution_code,resolved_at | asset IDのカラムを重複して持たない |
| `metadata_write_operations` | `operation_id` | キー → asset_id,before/after_revision_id,operation_state,backup_artifact_ref,requested_at | revisionは複合FKで同じassetのものを参照する |
| `metadata_write_operation_items` | `(operation_id,override_id)` | キー → written_local_revision_no | 書き込んだ内容を値の複製ではなく参照で記録する |
| `media_discoveries` | `discovery_id` | キー → volume,provider_media_store_id,provider_item_id,uri,size,observed_at,state | Assetが決まる前の観測の記録 |
| `identity_candidates` | `(discovery_id,asset_id)` | キー → confidence,candidate_state | 根拠の種類は別の関係にする |
| `identity_candidate_signals` | `(discovery_id,asset_id,signal_code)` | キー → signal_digest | 複数の根拠を行として記録する |
| `identity_resolutions` | `discovery_id` | キー → resolution_kind,selected_asset_id,decided_by,resolved_at | ハッシュの一致だけでは決めない |
| `media_access_events` | `access_event_id` | キー → assetかsource、event_code,observed_at | assetとsourceの両方を持つことはCHECKで禁止する |
| `asset_privacy_rules` | `asset_id` | キー → allow_ai_indexing,allow_remote_send,updated_at | 個別の禁止は用途ごとの許可とは別にする |
| `backup_archives` | `backup_id` | キー → version,created_at,archive_ref,hash,encryption,state | 含まれる個々のレコードは別の関係にする |
| `backup_archive_entries` | `(backup_id,entity_kind,exported_entity_id)` | キー → content_sha256 | 正規化した内容の一覧 |
| `restore_sessions` | `restore_id` | キー → backup_id,state,started_at,completed_at | 失敗しても履歴を残す |
| `restore_asset_bindings` | `(restore_id,exported_asset_id)` | キー → local_asset_id,match_decision | 確定できない紐付けは状態として明示する |

### 3.2 レビューでの確認事項

- どの値がどの値から決まるか（関数従属性）を先に書き出す。`CHECK`や外部キー、SQLの制約のテストだけでは3NFであることを証明できない。
- 候補キーを見落とすと、2NFや3NFの判断を誤る。上の表にない候補キーも追加時にレビューする。
- 複合キーの一部だけで決まる値があれば、テーブルを分ける。JOINを減らすために、基本テーブルの正規化を崩すことはしない。
- 読み取りの高速化には全文検索インデックス、DAOの専用クエリ、VIEWを使う。
- ほかのテーブルから算出できる値は複製しない。

## 4. 基本テーブルと派生インデックスの区別

| データ | 種類 | 復元方法 |
|---|---|---|
| `media_assets`, `media_sources`, `media_revisions` | 基本テーブル（現在アクセスできるメディアの観測情報） | MediaStoreなどから再同期する。ただし不変のasset_idとの対応は残す |
| タグ、評価、アルバム、検索用メモ、EXIFの上書き | 重要なユーザーデータ | アプリのDBのバックアップから復元する。自動で削除しない |
| `location_evidence`（推定を含む） | 推定の根拠のDB上の記録 | 根拠の種類を付けて復元するか、再推定する |
| 元のEXIF | 画像ファイルの状態のスナップショット | 原本を再度読み込んで観測する。ユーザーの上書きはoverrideとして別に保存する |
| `embedding_vectors` | 派生データ | 選択したモデル、入力のrevision、前処理から再計算する |
| 全文検索インデックス、サムネイル、ランキングのキャッシュ | 派生データ | 基本テーブルから再作成する |
| `egress_grants` | ユーザーの許可の記録（基本テーブル） | バックアップから復元するときも、改めて認証と確認が必要 |

### 削除と外部キー

- 基本テーブルの関連は原則として `ON DELETE RESTRICT` にする。メディアが見つからなくなっただけでは、`asset_id`を削除しない。
- 端末の再スキャンでMediaStoreのIDが変わっても、既存の注釈と評価のFKは変わらない。
- DBの行を完全に削除するのは、ユーザーがアプリのゴミ箱からファイルを完全に削除した場合だけにする（ADR-0018）。
- `foreign_keys=ON`を必ず有効にし、`PRAGMA foreign_key_check`で検証する。

## 5. インデックスと検索の整合性

1. カタログの更新は基本テーブルのDBトランザクション内で確定し、影響を受けるターゲットをキューに登録する。
2. ソースの署名には、画像と動画では見た目のRevision、メモとOCRではそれぞれのコンテンツのRevisionを使う。
3. モデルごとの`embedding_spaces`は不変の署名を持ち、変更する場合は新しいspaceを作成する。
4. 新しいspaceは、BUILDINGとVERIFYINGの間は既存のREADYのspaceと並行して保持し、検証が完了したら`search_profile_spaces`の参照を1つのトランザクションで変更する。
5. 検索では選択したプロファイルに紐付くREADYのspaceだけを参照する。期限切れのベクトルと、アクセスできない写真は結果から除外する。
6. RRFなどによる統合結果は検索結果の一時的なデータであり、メディアの基本テーブルにスコアを保存しない。
7. 差分同期の状態遷移と障害注入テストは [`INDEX_STATE_MACHINE.md`](./INDEX_STATE_MACHINE.md) を参照する。

## 6. 追加の整合性条件（アプリ層とDB層）

| 不変条件 | 保証する層 |
|---|---|
| フレームの時刻は親のセグメントの `[start_ms,end_ms)` の範囲内にある（フレームとセグメントのどちらを更新しても） | SQLiteのtrigger（INSERT/UPDATE） |
| セグメントは動画のrevisionだけを参照する | SQLiteのtrigger（INSERT/UPDATE） |
| `asset_current_revisions`は同じassetのrevisionだけを指す | 複合FK |
| 書き戻しのジャーナルのrevisionと、対象のタグの編集は同じasset | 複合FK + SQLiteのtrigger |
| 手動のアルバムは条件を持たず、スマートアルバムはメンバーの行を持たない。種類の変更は空のときだけ | SQLiteのtrigger |
| タグ、アルバム、検索条件のノードは自分自身を親にしない | `CHECK` |
| 2段以上の親子の循環を作らない | ユースケース（移動時に祖先を確認する）。SQLiteのトリガーでは再帰CTEを使えないため |
| メモの履歴は追記のみで、AIが生成したrevisionは生成元のモデルを持つ | `CHECK` + SQLiteのtrigger |
| 外部送信の許可とタスクの割り当てで使うタスクの種類は、定義済みの値のみ | `CHECK` |
| `annotation_subjects`はassetとsegmentのどちらか一方だけ | `CHECK` + FK |
| `embedding_targets`はasset、frame、annotation、OCRのどれか1つだけ | `CHECK` + FK |
| ベクトルのBLOBの長さは指定した次元の4倍（Float32 LE） | SQLiteのtrigger。正規化とNaNの検査は推論の境界で行う |
| 最初のインデックスジョブはユーザーの操作で開始する | `CHECK` + UIとユースケース |
| 外部APIには、明示的に許可されていない用途と内容を送信しない | `egress_grants`に行がなければ拒否 + ネットワーク層でのブロック |
| スマートアルバムに物理的なメンバーの行を登録しない | SQLiteのtrigger |
| メタデータの削除指示と値の設定を混在させない | SQLiteのtrigger（`metadata_override_sets.edit_mode`と`metadata_override_values`） |
| 検索条件のツリーは、保存済みの検索からのroot参照で始まり、ノードは親への参照だけを持つ | `saved_search_roots` + FK + ASTの検証（循環、NOTの子の数） |
| SDカードを取り外してもユーザーのメタデータを失わない | RESTRICT + カタログの状態 + テスト |

## 7. DBが保証することとアプリ層が保証すること

| 性質 | DBが保証すること | ユースケースで保証すること |
|---|---|---|
| メタデータの複数の値 | occurrenceごとの1つの型と一意性 | タグ単位のトランザクション、REPLACEは1つ以上の要素を持つ |
| 競合 | 必須のFK、別のassetのrevisionを拒否する | 3-wayの比較、楽観ロック、原本の再読み込み |
| 同一性 | SHAの一致のみによる自動リンクを拒否する | ソースの連続性の確認、確定できない場合のユーザーへの確認 |
| アクセス | イベントの参照整合性 | その時点のOSの権限の確認、URIを開けるかどうかの確認、結果からの除外 |
| バックアップ | manifest、entry、restoreのFKと状態 | 暗号化、署名の検証、パスの検証、容量の上限、ロールバック |
| エクスポート | ジャーナルのrevisionと対象のタグの編集は同じAssetで、COMMITTEDには書き込み後のrevisionが必須 | 書き込み権限、file digestの確認、作業用コピーと書き込み後の検証 |
| 階層 | 自分自身を親にすることを禁止する | 2段以上の循環の検査 |

## 8. セキュリティルール

- `media_access_events`は監査履歴としてのみ使う。端末の権限は永続的にキャッシュせず、毎回OSとContentResolverで確認する。
- 画像へのアクセス権を失っても、注釈やアルバムなどのユーザーが作成したデータは自動で削除しない。検索、表示、RAG、送信は停止する。
- 外部への送信には`egress_grants`に加えて、`asset_privacy_rules.allow_remote_send`と、実際にアクセスできることの両方を必須の条件とする。
- インポートで、APIの秘密情報、外部APIの許可、OSの権限を復元することは禁止する。
- AndroidのAuto Backupは、デフォルトでユーザーデータをクラウドに保存することがあるため、`dataExtractionRules`と、古いAndroid向けの`fullBackupContent`を明示的に設定する。これは手動の暗号化アーカイブとは別のものである。

## 9. Roomでの実装

- `schema.sql` は構造と制約を固定する参照用のDDLで、Room database version 1そのものとする。最初のリリース前には古いスキーマが存在しないため、`Migration`は用意しない。
- RoomのエンティティではCHECK制約とトリガーを表せない。そのため、アプリはエンティティからDBを作成しない。初回起動時に`schema.sql`をそのまま実行してDBを作成し、Roomには作成済みのDB（`createFromFile`）として渡す。Roomは開くときに、すべてのエンティティを実際のテーブルと照合する（カラム、型、NOT NULL、主キー、外部キー、インデックス）。一致しなければDBを開かない。
- エンティティは`database/generate_room_entities.py`で`schema.sql`から生成し、手で編集しない。`schema.sql`を変更したら再生成し、Roomのスキーマのエクスポート（`core/database/schemas/`）も一緒にコミットする。
- Roomのバージョンは2.8系、SQLiteのドライバーはAndroid標準のものを使う。`schema.sql`はminSdkのSQLite（3.32系）にある機能だけを使う。
- Roomは外部キーの検査を自動では有効にしないため、接続を開くたびに`PRAGMA foreign_keys=ON`を実行する。
- Roomはテーブル定義内のUNIQUE制約を認識しない。外部キーの親として参照するカラムの組には、名前付きの`CREATE UNIQUE INDEX`を使う。
- `saved_search_roots`で保存済みの検索とツリーのルートを関連付け、子ノードは`parent_node_id`だけを持つ。子ノードに`search_id`を重複して保存すると、親から検索IDへの推移従属が生じるため禁止する。
- `metadata_override_sets`のREMOVEは「行はあるが、対応する値が0件」として表し、上書きがない状態（行そのものがない）と区別する。操作の種類（edit_mode）と値を同じカラムに混在させない。
- `fallbackToDestructiveMigration` は使わない。リリース後にスキーマを変更する場合は、その時点で、データを削除しないMigrationと、失敗時の復旧手順を用意する。
- Roomのスキーマのエクスポートと、強制終了からの再開のテストを必須とする。リリース後にスキーマを変更する場合は、`MigrationTest`も必須とする。
- 全文検索にはFTS4を使う。日本語は単語間に空白がないため、1文字と、隣り合う2文字の組をインデックスに登録して検索する（ADR-0025）。

## 10. 今後の検討事項

- ベクトルをSQLiteとは別のインデックスに移すかどうか。検索時間を実機で計測してから決める（ADR-0026）。
- 権限を失った写真のベクトルとOCR結果の保持期間。
- 原本への書き込みは、OS、メーカー、保存先によって動作が異なる。失敗しても原本が破損しないことを、実機で確認する。

いずれの項目も基本テーブルを3NF以上にするルールを緩める理由にはしない。

## 11. 参考資料

- SQLite 外部キー制約: https://sqlite.org/foreignkeys.html
- SQLite FTS5 外部コンテンツ: https://sqlite.org/fts5.html
- Android Room Entity: https://developer.android.com/training/data-storage/room/defining-data
- Android Room migrations: https://developer.android.com/training/data-storage/room/migrating-db-versions
- Android MediaStore getVersion/getGeneration: https://developer.android.com/reference/android/provider/MediaStore
