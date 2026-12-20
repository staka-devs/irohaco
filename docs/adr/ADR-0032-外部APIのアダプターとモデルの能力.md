# ADR-0032: 外部APIは形式ごとのアダプターで既存の推論インターフェースに合わせ、使えるかどうかは確認済みのモデルの対応機能で決める

- 日付: 2026-10-31
- 状態: 採用
- 関連: ADR-0002（ローカルファースト）、ADR-0003、ADR-0021、ADR-0031、API-001〜008、AC-009、ARCHITECTURE §4.2、§9、#49

## 背景
外部APIは10の形式に対応する（ARCHITECTURE §9.1）。テキスト生成はOpenAI Chat Completions、OpenAI Responses、Anthropic Messages、Gemini generateContent、Agent Client Protocolで、EmbeddingはOpenAI EmbeddingsとGemini embedContentである。画像の生成と編集はOpenAI Images、OpenRouter Images、Gemini Imagesである。同じ形式でも、画像入力とストリーミングに対応しているかどうかはモデルによって異なる。互換サーバーでは形式名から対応機能を推定できない（§4.2）。

アプリ内では、検索とインデックスの作成は`EmbeddingSession`の`embedText`と`embedImage`を、質問への回答は`AnswerSession`の`answer`を使っている。どちらもローカルのLiteRT-LMで実装している。DBには接続先（`provider_connections`）、モデル（`model_profiles`）、対応機能のコード（`model_capabilities`）、タスクごとのモデル（`task_model_assignments`）、送信の許可（`egress_grants`）のテーブルがある。

## 決定
- 外部APIは形式ごとに1つのアダプターで、既存の`EmbeddingSession`と`AnswerSession`を実装する。検索、インデックス、質問のユースケースでは、ローカルか外部かを区別しない。アダプターは新しいモジュール`infrastructure:remote-ai`に置く。
- 通信には既存のモデルのダウンロードと同じ`HttpURLConnection`を、JSONにはAndroidの`org.json`を使い、ライブラリを追加しない。ストリーミング（Server-Sent Events）は、形式ごとのイベント名に合わせて読み取る。
- 対応機能は`model_capabilities`にコードで保存する。使うコードは次の7つで、アプリが使わない機能（JSONスキーマ、ツール）は保存しない。
  - `INPUT_TEXT`、`INPUT_IMAGE`、`INPUT_VIDEO`
  - `OUTPUT_TEXT`、`OUTPUT_EMBEDDING`、`OUTPUT_IMAGE`
  - `STREAMING`
- 対応機能は、ユーザーが登録時に選択し、接続テストで確認できたものだけを保存する。接続テストはユーザーの操作で行い、アプリに含まれるサンプルのテキストと画像を送信する。形式名やモデルIDから対応機能を判断しない。
- タスクに割り当てられるのは、そのタスクに必要な機能をすべて備えたモデルだけとする。
  - 写真のインデックスと検索（`IMAGE_INDEX`、`SEARCH_QUERY`）: 同じモデルが`INPUT_TEXT`、`INPUT_IMAGE`、`OUTPUT_EMBEDDING`を備える。テキストと画像を同じ空間に埋め込めるモデルでなければ、テキストで写真を検索できないためである。
  - 動画のインデックス（`VIDEO_INDEX`）: 写真と同じモデルで、フレームを画像として送信する（ADR-0024）。`INPUT_VIDEO`に対応していても、R0では使わない。
  - 質問への回答（`RAG`）: `INPUT_TEXT`、`INPUT_IMAGE`、`OUTPUT_TEXT`を備える。`STREAMING`がなければ、回答全体を受信してから表示する。
  - 画像の生成（`IMAGE_GENERATE`）: `INPUT_TEXT`と`OUTPUT_IMAGE`を備える。写真の編集（`IMAGE_EDIT`）には、さらに`INPUT_IMAGE`が必要である。
- 画像の形式は`ImageSession`を実装する。画像モデルは1枚ごとに料金がかかるため、接続テストではサンプル画像の編集を1回だけリクエストし、拒否された場合にだけテキストから生成させる。画質はその形式で指定できる最も低いものにする。
- Agent Client Protocolのエージェントも`AnswerSession`を実装する。接続テストではほかのテキスト生成の形式と同じくサンプルのテキストと画像を送信するが、質問のたびにエージェントが起動するため時間がかかる。アプリのツール（ADR-0034）は、アプリが起動するMCPサーバーとして提供する。
- 外部のEmbeddingはモデルごとに別の`embedding_spaces`を作成し、ローカルの空間と混在させない（ADR-0003）。次元数は接続テストのレスポンスから決定し、`model_profiles.embedding_dimension`に保存する。APIがモデルのバージョンを返さない場合は、`artifact_revision`を空にして、インデックスの作成時に、モデルの内容が変わる可能性があることを示す。モデルを削除すると、そのモデルの空間とベクトルも削除する。
- インデックスに使うモデルはユーザーが選択し、外部モデルを選択している間は、新しい写真のインデックスを自動では作成しない。ユーザーが送信件数と内訳を確認して承認した場合だけ送信する（ARCHITECTURE §9.2）。
- アダプターは送信前に毎回`EgressPolicy`の許可を確認し、許可がなければ送信しない。ローカルと外部の間でも、外部の接続先の間でも、失敗時に別のモデルへ自動で切り替えない（AC-009）。
- 1回のリクエストで送信できる件数とサイズは、形式ごとにアダプター内で定義した値を使い、DBには保存しない。
- 形式ごとのコントラクトテストでは、アプリが送信するリクエストと、あらかじめ定義したレスポンスの解析を、JVMのテスト内で起動したHTTPサーバーで検証する。実際のAPIには接続しない。

## 影響
ユースケースと画面は、ローカルモデルと同じインターフェースで外部モデルを使える。新しい形式を追加するときは、アダプターとコントラクトテストを追加すればよい。

対応機能を確認するのは登録時だけなので、サーバー側でモデルが変わると、使えない機能が残ることがある。その場合は通信エラーとして表示し（API-008）、ユーザーに接続テストをやり直してもらう。テキストだけを入力できるEmbeddingモデルは、R0では写真の検索に使えない。
