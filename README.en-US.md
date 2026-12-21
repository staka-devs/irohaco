<p align="center"><img src="./docs/wiki/images/banner.jpg" alt="Irohaco"></p>

<p align="center">
  <a href="https://github.com/staka-devs/irohaco/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/staka-devs/irohaco/ci.yml?branch=develop&amp;label=CI&amp;logo=githubactions&amp;style=flat-square&amp;labelColor=1f2a46&amp;logoColor=white" alt="CI"></a>
  <img src="https://img.shields.io/badge/Android-13%2B-3f90f9?logo=android&amp;style=flat-square&amp;labelColor=1f2a46&amp;logoColor=white" alt="Android 13 or later">
  <a href="./LICENSE"><img src="https://img.shields.io/badge/License-Apache_2.0-ffc845?logo=apache&amp;style=flat-square&amp;labelColor=1f2a46&amp;logoColor=white" alt="Apache License 2.0"></a>
</p>

<p align="center"><a href="./README.md">日本語</a> | <b>English</b></p>

Irohaco is a photo and video gallery app for Android. Type something like "fireworks last summer" to find photos and scenes in videos.

Search and chat can use AI that runs on your phone. You can also use Irohaco as a regular gallery app without downloading any AI models.

| Timeline | AI search | Map | AI chat |
|---|---|---|---|
| <img src="./docs/wiki/images/photos.jpg" width="200" alt="Photos listed by year"> | <img src="./docs/wiki/images/search.jpg" width="200" alt="Search results for fireworks"> | <img src="./docs/wiki/images/map.jpg" width="200" alt="Photos on a map of Japan"> | <img src="./docs/wiki/images/ask.jpg" width="200" alt="An AI answer with the photos it is based on"> |

The screenshots show the Japanese version. The app is also available in English. Photo credits are listed in [Image credits](./docs/wiki/画像の出典.md) (Japanese).

## Features

- Browse: View your photos by timeline, folder, album, or map. Photos in Google Drive, Dropbox, OneDrive, and pCloud are also supported.
- Search: Search by what is in the photo, text in the photo, memos, date, or place. Videos play from the matching scene.
- Organize: Use favorites, ratings, tags, albums, and memos. You can also edit the date taken and the location.
- AI chat: Ask questions about your own photos, such as "Where did I go last summer?"
- Create and edit images: Connect an external AI service to generate images or edit photos. Your original photos are not changed.

## Installation

APKs are not available yet. Connect a device running Android 13 or later, then build and install the app from source.

```sh
git clone https://github.com/staka-devs/irohaco.git
cd irohaco
./gradlew :app:installDebug
```

To use AI search, download the search model (388 MB) under Settings > AI in the app and build an index. See the [manual](https://github.com/staka-devs/irohaco/wiki) (Japanese) for details.

## Privacy

- When you search or chat with on-device AI, your photos and memos are not sent anywhere.
- External AI services are used only if you connect one and allow the content to be sent.
- Online maps are used only if you allow them. When you use them, the displayed area and photo locations are sent to the map provider.
- Ratings, tags, memos, and similar data are stored in the app. The original files are changed only when you choose to write to them.

## Development

### Build

You need JDK 21 and Android SDK Platform 37. A Dockerfile for the build environment is in [`.devcontainer/`](./.devcontainer/).

```sh
./gradlew :app:assembleDebug
```

To show photos from cloud storage, you also need to [register the app with each service](./docs/guides/CLOUD_APP_REGISTRATION.md) (Japanese). Everything else works without registration.

### Test

```sh
./gradlew build lint verifyRoborazziDebug
python -m unittest discover -s database/tests -v
```

### Tech stack

Kotlin, Jetpack Compose (Material 3 Expressive), Room, Media3, LiteRT-LM, MapLibre

```mermaid
flowchart LR
  UI["UI<br/>feature"] --> UseCase["Use cases<br/>core/application"]
  UseCase --> Port["Interfaces<br/>core/contracts"]
  DB["Database<br/>core/database"] -.implements.-> Port
  Infra["MediaStore, on-device AI, external APIs, cloud<br/>infrastructure"] -.implements.-> Port
```

### Directory structure

```text
src/
├── app/             Entry point and DI
├── core/            Domain, use cases, database, shared components
├── feature/         UI
├── infrastructure/  MediaStore, AI, and cloud integrations
└── benchmark/       Benchmarks
database/            Database schema and tests
docs/                Documentation and manual
```

### Documentation

The documents are in Japanese.

| Document | Contents |
|---|---|
| [CONTRIBUTING.md](./CONTRIBUTING.md) | Rules for branches, issues, PRs, and code |
| [Architecture](./docs/design/ARCHITECTURE.md) | App structure and technical specifications |
| [PRD](./docs/product/PRD.md) | Feature requirements and priorities |
| [All documents](./docs/README.md) | Other design documents, ADRs, and test results |

## Feedback

Please report bugs and request features in [Issues](https://github.com/staka-devs/irohaco/issues).

## License

Irohaco is released under the [Apache License 2.0](./LICENSE). Licenses for the libraries it uses are listed under Settings > About in the app.
