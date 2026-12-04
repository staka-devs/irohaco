# クラウドのサービスへのアプリ登録（実装ガイド）

クラウドの写真を一覧するには（ADR-0035）、サービスごとにアプリを登録し、クライアント ID をビルドに渡す。クライアント ID はリポジトリに入れず、各自の `local.properties` に書く。クライアント ID がないサービスは、アプリの「アカウントを追加」に出ない。

```properties
# local.properties
irohaco.cloud.pcloud.clientId=...
irohaco.cloud.googleDrive.clientId=...
irohaco.cloud.dropbox.clientId=...
irohaco.cloud.onedrive.clientId=...
```

ログインのあとにブラウザが戻る先（リダイレクト URI）は次のとおりである。アプリの `CloudSignInActivity` が `dev.irohaco` のスキームを受け取る。

| サービス | リダイレクト URI | 求める権限 |
|---|---|---|
| Google ドライブ | `dev.irohaco:/oauth2redirect` | `https://www.googleapis.com/auth/drive.readonly` |
| Dropbox | `dev.irohaco://oauth2redirect` | `account_info.read`、`files.metadata.read`、`files.content.read` |
| OneDrive | `dev.irohaco://oauth2redirect` | `Files.Read`、`offline_access` |
| pCloud | `dev.irohaco://oauth2redirect` | 分けられない（すべての操作） |

## Google ドライブ

1. Google Cloud コンソールでプロジェクトを作り、Google Drive API を有効にする。
2. OAuth の同意画面を作り、スコープに `drive.readonly` を加える。公開の状態がテストのあいだは、使う人のアカウントをテストユーザーに登録する。
3. 認証情報で、種類が Android の OAuth クライアント ID を作る。パッケージ名は `dev.irohaco`、SHA-1 は署名に使う証明書のものを入れる。デバッグのビルドと配布のビルドで証明書が違うときは、それぞれに作る。
4. 作ったクライアントの詳細設定で、カスタム URI スキームを有効にする。新しく作った Android のクライアントでは、初期状態で無効になっている。
5. クライアント ID を `irohaco.cloud.googleDrive.clientId` に書く。

`drive.readonly` は制限付きのスコープなので、一般に公開するには Google の審査を受ける。

## Dropbox

1. App Console で、Scoped access と Full Dropbox を選んでアプリを作る。
2. Permissions のタブで、`files.metadata.read` と `files.content.read` をオンにする。`account_info.read` は最初からオンになっている。
3. Settings のタブで、Redirect URIs に `dev.irohaco://oauth2redirect` を加える。Allow public clients（PKCE）は Allow のままにする。
4. App key を `irohaco.cloud.dropbox.clientId` に書く。App secret は使わない。

開発中の状態のアプリは、つなげる利用者の数に上限がある。

## OneDrive

1. Microsoft Entra 管理センターのアプリの登録で、新しいアプリを登録する。サポートされるアカウントの種類は、個人の Microsoft アカウントを含むものを選ぶ。
2. 認証で、モバイルとデスクトップのアプリケーションのプラットフォームを加え、リダイレクト URI に `dev.irohaco://oauth2redirect` を入れる。
3. API のアクセス許可で、Microsoft Graph の委任されたアクセス許可 `Files.Read` と `offline_access` を加える。
4. アプリケーション（クライアント）ID を `irohaco.cloud.onedrive.clientId` に書く。クライアントシークレットは作らない。

## pCloud

1. pCloud の My applications で、アプリを作る。
2. リダイレクト URI に `dev.irohaco://oauth2redirect` を加える。
3. Client ID を `irohaco.cloud.pcloud.clientId` に書く。Client secret は使わない。

pCloud は PKCE に対応しておらず、認可コードを交換するにはクライアントシークレットが要る。シークレットをアプリに入れないため、トークンフローでつなぐ。このトークンには期限がない。pCloud の権限は範囲を分けられないため、アプリは読み取りしかしないことを画面で示す。
