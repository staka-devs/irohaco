# OSバックアップのポリシー

Irohacoはデフォルトで完全にローカルで動作する。OSの自動バックアップと、ユーザーの操作でアプリが行う暗号化エクスポートは別のものである。

## 方針

- データの保護を最優先し、初期リリースではOSのクラウドバックアップをオプトアウトする。
- 端末間転送も自動のままだと、機密情報や大きなキャッシュが転送されることがある。初期実装では自動移行を無効にし、手動の暗号化インポートを用意する。
- Android 12以降では`android:allowBackup="false"`だけでは端末間転送を無効にできない。そのため`android:dataExtractionRules`で、クラウドバックアップと端末間転送の両方からアプリのデータを除外する。
- minSdkは33なので、Android 11以前でのみ使われる`android:fullBackupContent`は設定しない。
- 実装は`src/app/src/main/AndroidManifest.xml`と`src/app/src/main/res/xml/data_extraction_rules.xml`にある。

```xml
<!-- AndroidManifest.xml <application> attributes -->
android:allowBackup="false"
android:dataExtractionRules="@xml/data_extraction_rules"
```

```xml
<!-- res/xml/data_extraction_rules.xml -->
<data-extraction-rules>
  <cloud-backup>
    <exclude domain="root" path="."/>
    <exclude domain="external" path="."/>
  </cloud-backup>
  <device-transfer>
    <exclude domain="root" path="."/>
    <exclude domain="external" path="."/>
  </device-transfer>
</data-extraction-rules>
```

`root`はアプリのデータディレクトリ全体（files、databases、shared_prefs）で、`external`は`getExternalFilesDir`である。

## 確認手順

OSやメーカーによっては設定が適用されないことがあるため、基準端末で確認する。アプリをインストールして写真を1枚以上同期し、DBが作成された状態で行う。端末間転送の確認には、Google Playを搭載した端末またはエミュレーターが必要である。

### クラウドバックアップ

ローカルトランスポートで代用する。

```bash
adb shell bmgr enable true
adb shell bmgr transport com.android.localtransport/.LocalTransport
adb shell bmgr backupnow dev.irohaco
```

### 端末間転送

テストモードで行う。

```bash
adb shell settings put secure backup_enable_d2d_test_mode 1
adb shell bmgr transport com.google.android.gms/.backup.migrate.service.D2dTransport
adb shell bmgr init com.google.android.gms/.backup.migrate.service.D2dTransport
adb shell bmgr backupnow dev.irohaco
```

### 合格条件

それぞれのバックアップのあとに、アプリをアンインストールして再インストールする。再インストール時に、OSは選択したトランスポートから復元する。アプリを起動する前に次のコマンドを実行し、`databases`が空であれば合格とする（デバッグビルドで行う）。

```bash
adb shell pm uninstall --user 0 dev.irohaco
adb install app-debug.apk
adb shell run-as dev.irohaco ls databases
```

確認が完了したら、トランスポートとテストモードを元に戻す。

```bash
adb shell settings put secure backup_enable_d2d_test_mode 0
adb shell bmgr transport com.google.android.gms/.backup.BackupTransportService
```

## 参考資料

- https://developer.android.com/identity/data/autobackup
- https://developer.android.com/identity/data/testingbackup
- https://developer.android.com/about/versions/14/changes/partial-photo-video-access
