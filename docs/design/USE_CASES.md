# データの整合性に関わるユースケース

このドキュメントでは写真の情報の消失や誤った紐付けを防ぐための手順を定める。テーブル名は[`database/schema.sql`](../../database/schema.sql)、型は`core/contracts`と`core/domain`で定義している。見出しの英語名は手順の名称である。

共通ルールは次のとおり。

- 書き込みはユースケースを通して行う。
- Androidの権限は保存した結果を使わず、毎回その時点の状態を確認する。
- 再作成できるキャッシュと、原本やユーザーが入力した情報を区別する。

## UC-META-01: メタデータを編集する（`EditMetadata`）

前提条件: Assetが存在し、編集するキーの`local_revision_no`が期待した値と一致している。DB内の編集なので、原本のEXIFへのアクセス許可は不要である。

1. `metadata_override_sets`の行と、その`local_revision_no`を読み取る。保存時に番号が一致しなければ、その間に別の編集があったとみなす。
2. `metadata_sync_baselines` がなければ、現在の原本のrevisionをその場で再度読み込み、基準値を固定する。元の基準値を復元できない場合は、自動で上書きせず確認を求める。
3. トランザクション内で`metadata_override_values`を置き換え、`edit_mode`をREPLACEかREMOVEにして、`local_revision_no`に1を足す。複数の値はoccurrenceで管理する。空の配列は禁止する。
4. 注釈、全文検索インデックス、位置の検索など、影響を受ける派生データだけを更新のキューに登録する。EXIFを編集しただけでは画像のEmbeddingを再作成しない。
5. 更新後の値とrevisionを返す。競合した場合は元の値を変更せず、UC-META-02に進む。

`REMOVE`の場合は、値を持たせない。複数の値をJSONの配列で保存しない。保存はタグごとに1つのトランザクションで行う。

## UC-META-02: ほかのアプリによる変更との競合を解決する（`DiscoverMetadataConflicts`、`ResolveMetadataConflict`）

競合は次の3つの値を比較して検出する（3-way）。

- Base（編集開始時の値）: `metadata_sync_baselines.base_revision_id`の`metadata_observations`。タグが存在しなかったことも、値の1つとして扱う。
- Local（アプリで編集した値）: `metadata_override_sets`と`metadata_override_values`。
- Remote（現在の原本の値）: 最後に原本を再度読み込んだrevisionの`metadata_observations`。

比較結果は次のように扱う。

- BaseとRemoteが同じ値なら、原本は変わっていない。LocalがBaseと同じ値ならRemoteを優先してよい（ただし、古いローカルの編集が残っていないことを確認する）。
- 両方がBaseと異なり、LocalとRemoteも異なる場合は、`metadata_conflicts`に1行登録し、ユーザーにBase、Local、Remoteを示す。
- 競合の解決は`KEEP_LOCAL`、`ACCEPT_REMOTE`、`MANUAL_MERGE`のいずれかとする。マージした場合は、base revisionとlocal revisionをトランザクションで更新する。
- `KEEP_LOCAL`を選んでも、原本に自動で反映するわけではない。エクスポートは別の操作である。

Baseが不明な場合は、推測でマージせず、ユーザーに確認を求める。

## UC-META-03: 編集を原本に書き込む（`ExportMetadataToOriginal`）

1. 編集のプレビューを表示する。変更箇所、GPSなどのプライバシーへの影響、ファイル形式ごとに書き込めるかどうかを示す。
2. Androidの`MediaStore.createWriteRequest`やSAFなどで、必要な書き込みの許可を得て、URIを再確認する。
3. `metadata_write_operations`に操作を記録し、書き込むタグの編集とそのlocal revisionを`metadata_write_operation_items`に記録する。`before_revision_id`と原本のダイジェストを比較し、原本が変わっていればキャンセルして競合を再評価する。
4. 書き込みに対応した形式の場合のみ、作業用コピーを作成する。EXIF、XMP、IPTCの構造と、HDR、Gain Map、Motion Photo、動画のコンテナの構造を検証する。安全に置き換える手段がない場合は、コピーへの書き出しにする。
5. 原本に反映できる場合だけ書き込む。再度読み込んで、編集結果と、ファイルをデコードできることを確認し、読み込んで得たrevisionを`after_revision_id`に記録し、操作の状態をCOMMITTEDにする。
6. 失敗やクラッシュの場合はRECOVERY_REQUIREDにし、再試行するかどうかをユーザーに確認する。記録したlocal revisionより編集が進んでいる場合は、そのまま再実行せず差分を再評価する。元のタグと評価はDBから削除しない。

## UC-ID-01: 検出した写真が既存の写真かどうかを判定する（`DiscoverNewSources`、`DecideIdentity`）

- MediaStoreやSAFで新しく検出したものは、まず`media_discoveries`に登録する。未知のメディアを、既存の`media_sources.asset_id`にすぐには紐付けない。
- 候補は`identity_candidates`に、根拠は`identity_candidate_signals`に保存する（内容のSHA-256、画像のハッシュ、URIの継続性、EXIFの日時など）。
- 内容が完全に同じでも、コピーは別の写真として扱うことがある。SHA-256やEXIFの日時が一致しただけで、自動で統合しない。
- 自動で紐付けるのは、同じ保存先の同じファイルであり続けていることを確認できた場合だけにする。それ以外はユーザーに確認するか、新しい写真（`NEW_ASSET`）として扱う。
- `identity_resolutions`に判定結果を記録してから、`media_sources`を追加または更新する。ユーザーのタグ、評価、メモが属するAssetIdは変更しない。
- SDカードの一時的な取り外しはOFFLINE、検出できない場合はMISSING_CANDIDATEとして扱う。明示的に削除されたことを確認できなければ、基本テーブルのレコードを物理的に削除しない。

## UC-ACCESS-01: 写真へのアクセス権を確認する（`EvaluateMediaAccess`、`ReconcileAfterResume`）

1. Android OSの権限を、その時点で確認する。`READ_MEDIA_IMAGES`、`READ_MEDIA_VIDEO`、写真の選択的なアクセス、`ACCESS_MEDIA_LOCATION`は別々に扱う。権限を永続的にキャッシュして、認可に使うことはしない。
2. ContentResolverで該当するURIを開けるかどうかを確認する。例外が発生したら`INACCESSIBLE`として扱い、OFFLINEと区別する。
3. AI検索、RAG、OCR、インデックスの作成、外部への送信のそれぞれの開始時と、原本を読み込む直前で確認する。部分的なアクセスで許可されていない写真を、検索結果やRAGの根拠として返さない。
4. 権限が取り消されたら、表示、検索、外部への送信の対象から除外し、`media_access_events`に監査のイベントを残す。派生のベクトルとOCRは、保持と削除の方針に従って無効にし、既存のユーザーのメモは自動で削除しない。
5. 起動時、`onResume`、システムの画面から戻ったとき、通信の直前に再評価する。再び許可された場合は、インデックスのrevisionと許可の範囲を再確認する。
6. 外部へ送信するのは、`asset_privacy_rules.allow_remote_send`、用途ごとの`egress_grants`、その時点のOSの権限の条件をすべて満たす場合だけとする。1つでも欠けていれば拒否する。

> `media_access_events`は過去の確認結果の監査ログであり、認可の状態を決めるものではない。

## UC-BACKUP-01: 暗号化してエクスポートする（`ExportEncryptedUserData`）

- ユーザーの操作でのみ開始する。対象は写真を識別するための記録、タグ、評価、アルバム、検索用メモ、修正したOCRの文字、EXIFの編集値、ユーザーが確定した位置情報、フォルダの設定などとする。
- デフォルトでは、画像と動画の原本、AIモデル、ベクトル、再作成できるキャッシュ、APIの秘密情報、外部APIの許可、OSの権限は含めない。
- バージョン付きのmanifestと、各レコードを順に書き出す。AndroidのContent URIは移行先で変わるため、写真を識別するIDには使わない。
- 鍵はパスフレーズからArgon2idで生成し、AES-256-GCMで暗号化する（ADR-0010）。書き出し後に、manifestと各レコードのSHA-256を照合する。暗号処理は自前で実装せず、実績のあるライブラリを使う。
- 作業中のファイルと完成したファイルを分け、検証が完了してから`backup_archives.state=VERIFIED`にする。失敗した場合に「成功」と表示しない。
- AndroidのAuto Backupと端末間転送の方針は別に定め、OSのデフォルトのクラウド転送を無条件に受け入れない。

## UC-RESTORE-01: 内容を確認して復元する（`PreviewEncryptedImport`、`ApplyRestore`、`VerifyRestore`）

1. ファイルを開き、鍵の設定、改ざんの有無、manifest、各レコードのハッシュ、形式のバージョンを検証する。サイズの上限を超えるファイルと、未知のバージョンのファイルは拒否する。ファイル内のパスは信用しない（パストラバーサル対策）。
2. 取り込みは`restore_sessions`のSTAGINGとして記録し、基本テーブルを直接上書きしない。
3. 外部のファイルとMediaStoreを再スキャンし、保存したハッシュ、撮影日時、サイズなどで`restore_asset_bindings`の候補を作成する。確定できないものはNEEDS_REVIEWにし、自動では適用しない。
4. 完全に一致した件数、確定できない件数、見つからなかった件数、競合した件数をユーザーに示す。見つからなかった写真のレコードは取り込まない。
5. 取り込みは1つのトランザクションで行う。レコードは追加のみ行い、端末にある編集内容は上書きしない。
6. `PRAGMA foreign_key_check`、主なレコードの件数、紐付け、サンプルの値を検証してからCOMMITTEDにする。失敗した場合はロールバックするか、復旧手順に進む。
7. APIキー、egress_grants、OSの権限は復元しない。AIインデックスは再作成できるキャッシュとして扱う。

## トランザクションのルール

- 画像のデコード、ファイルの読み書き、推論はDBのトランザクションの外で行う。保存の直前に、元の写真が変わっていないことと、アクセスできることを再確認する。
- インデックスジョブの登録は元になるデータの更新と同じトランザクションで行う。途中で終了しても、再実行できるようにする。
- 「一時的に検出できない」「権限がない」「元のファイルが削除された」は別の状態として管理する。
- DBの3NFのレビューでは新しいテーブルごとに候補キーと関数従属性をドキュメントに書く。DDLの自動テストだけでは3NFの形式的な証明にはならない。
