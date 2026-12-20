# クラウドサービスへのアプリ登録

クラウドの写真を一覧し、削除や移動などの操作をするには（ADR-0035）、サービスごとにアプリを登録し、クライアント ID をビルドに渡す。クライアント ID はリポジトリに含めず、各自の `local.properties` に記述する。クライアント ID を設定していないサービスは、アプリの「アカウントを追加」に表示されない。Google ドライブはクライアント ID の記述が不要で、Google Play 開発者サービスのある端末で表示される。

```properties
# local.properties
irohaco.cloud.pcloud.clientId=...
irohaco.cloud.dropbox.clientId=...
irohaco.cloud.onedrive.clientId=...
```

ログイン後のリダイレクト URI は次のとおりである。Google ドライブはブラウザを使わず、Google Play 開発者サービスの Authorization API で接続する。アプリの `CloudSignInActivity` が `dev.irohaco` のスキームへのリダイレクトを受け取る。

| サービス | リダイレクト URI | 必要な権限 |
|---|---|---|
| Google ドライブ | なし（Google Play 開発者サービスで接続） | `https://www.googleapis.com/auth/drive` |
| Dropbox | `dev.irohaco://oauth2redirect` | `account_info.read`、`files.metadata.read`、`files.content.read`、`files.content.write` |
| OneDrive | `dev.irohaco://oauth2redirect` | `Files.ReadWrite`、`offline_access` |
| pCloud | `dev.irohaco://oauth2redirect` | すべての権限（アプリの登録時に All permissions を選択） |

## Google ドライブ

1. Google Cloud コンソールでプロジェクトを作成し、Google Drive API を有効にする。
2. OAuth 同意画面を作成し、スコープに `drive` を追加する。公開ステータスが「テスト」の間は、使用するアカウントをテストユーザーに登録する。
3. 認証情報で、種類が Android の OAuth クライアント ID を作成する。パッケージ名には `dev.irohaco`、SHA-1 には署名に使う証明書のものを入力する。デバッグビルドとリリースビルドで証明書が異なる場合は、それぞれ作成する。Google Play 開発者サービスがパッケージ名と証明書でアプリを識別するため、クライアント ID は `local.properties` に記述しない。

`drive` は制限付きスコープのため、一般に公開するには Google の審査を受ける。

### Google フォト

設定の「Google フォトから取り込む」は、Google ドライブと同じ Android 用の OAuth クライアント ID を使い、Google Play 開発者サービスの Authorization API で許可を要求する。

1. Google ドライブと同じプロジェクトで、Google Photos Picker API を有効にする。
2. OAuth 同意画面のスコープに `photospicker.mediaitems.readonly` を追加する。

選択した写真は端末の `Pictures/Irohaco/Google フォト/` に保存する。

## Dropbox

1. App Console で、Scoped access と Full Dropbox を選択してアプリを作成する。
2. Permissions タブで、`files.metadata.read`、`files.content.read`、`files.content.write` をオンにする。`account_info.read` は最初からオンになっている。
3. Settings タブで、Redirect URIs に `dev.irohaco://oauth2redirect` を追加する。Allow public clients（PKCE）は Allow のままにする。
4. App key を `irohaco.cloud.dropbox.clientId` に記述する。App secret は使わない。

開発中の状態のアプリには、接続できるユーザー数の上限がある。

## OneDrive

1. Microsoft Entra 管理センターの「アプリの登録」で、新しいアプリを登録する。サポートされているアカウントの種類は、個人用 Microsoft アカウントを含むものを選択する。
2. 「認証」で、モバイルとデスクトップのアプリケーションのプラットフォームを追加し、リダイレクト URI に `dev.irohaco://oauth2redirect` を入力する。
3. 「API のアクセス許可」で、Microsoft Graph の委任されたアクセス許可 `Files.ReadWrite` と `offline_access` を追加する。
4. アプリケーション（クライアント）ID を `irohaco.cloud.onedrive.clientId` に記述する。クライアントシークレットは作成しない。

## pCloud

1. pCloud の My applications で、アプリを作成する。権限は All permissions を選択する。
2. リダイレクト URI に `dev.irohaco://oauth2redirect` を追加する。
3. Client ID を `irohaco.cloud.pcloud.clientId` に記述する。Client secret は使わない。

pCloud は PKCE に対応しておらず、認可コードの交換にはクライアントシークレットが必要になる。シークレットをアプリに含めないように、トークンフローで接続する。このトークンには有効期限がない。
