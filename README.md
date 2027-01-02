# Theoria Codex

A local-first Android app for browsing, collecting, and rediscovering media from multiple art and gallery sites in one place.

You search across sources (one at a time or all together), open posts in a full-screen viewer, and save what you like into personal collections called **Codices**. Your likes and tag history deal the **For You** deck. Everything (collections, likes, history, preferences) stays on your device. There is no Theoria account and no cloud sync. Android's own backup, if you use it, can include your library and settings, but never source sign-ins or downloaded media.

## What it does

- **Search**: tag-based search per source or across all of them (Unified), with include/exclude terms, autocomplete, saved tags, and filters like *Animated only*, *Hide liked*, and *Hide saved*.
- **Viewer**: images, video, GIFs, animated WebP, Pixiv ugoira, and multi-page galleries, with gesture seek, brightness and volume controls, playback speed, quality selection, and picture-in-picture.
- **Codex**: local collections you can sort, export or import as JSON, make available offline, or save to the device.
- **For You**: a swipe deck dealt from your liked posts' tags, where each card can branch into its tags, creator or similar posts, with a grid view, hidden tags and separate profiles.
- **Series**: manga and anime through Mihon and Aniyomi extensions you choose to turn on, with reading progress and downloads.
- **History**: what you watched and searched, with saved searches and gallery resume.
- **Creators**: follow creators locally. New posts are checked in the background and on demand.
- **Custom sites**: add sites that run supported gallery software by their address.
- **Picture tags**: optional tagging of your saved pictures, done on the device.
- **Backup**: export and restore profiles, collections, likes, and preferences. Credentials and media are never included.

## Sources

Pixiv (needs a Pixiv sign-in) · Gelbooru · Danbooru (guests can search two tags at a time) · AIBooru · NHentai · Hitomi · Iwara · Rule34 Paheal · Rule34 Video · Rule34 Gen · Rule34.xxx (needs an API key in Settings)

## Platform

Android 17 and 16 only (min API 36, target API 37). Release builds update themselves from GitHub prereleases. Debug builds install separately as **Theoria Debug**.

## Project layout

| Module | Role |
| --- | --- |
| `app` | Startup, the dependency container, navigation and the routes that connect screens |
| `feature-viewer`, `feature-search`, `feature-library`, `feature-discover`, `feature-series`, `feature-settings` | One screen family each, with its ViewModels |
| `ui-kit`, `media-kit`, `vision-kit`, `feed-kit` | Code several features share: theme and components, media playback and downloads, on-device picture tagging, feeds and cards |
| `app-logic` | Platform-free search, feed, media, and recommendation policy |
| `core-domain` | Domain models, source contracts, and query state |
| `core-data` / `core-data-android` | Repositories, DataStore settings, and Room storage |
| `core-sources` | Real provider integrations and HTTP |
| `extension-host` | Runs Mihon and Aniyomi extensions as series sources |
| `core-stubs` | Fixture sources for deterministic tests |
| `baseline-profile`, `macrobenchmark`, `benchmark-journeys` | Startup profiles, performance measurement and the journeys they share |
| `detekt-rules` | The project's own static-analysis rules |

## Building

Use **JDK 21** to run Gradle (Robolectric requires it) and keep JDK 17 installed for the JVM modules. Point the build at the Android SDK with `sdk.dir` in `local.properties` or `ANDROID_HOME`.

```sh
./gradlew :app:assembleDebug
scripts/check.sh --part tests   # every module's unit tests, with coverage; needs several GB of RAM
```

## More docs

- [.docs/DEVELOPMENT.md](.docs/DEVELOPMENT.md): architecture, releases, device and performance testing, and live provider checks
- [docs/subsystems/](docs/subsystems/README.md): how each part of the app works today, with the decisions behind it in [docs/adr/](docs/adr/README.md)
- [extension-host/README.md](extension-host/README.md): how extensions run, and what trusting one means
- [CHANGELOG.md](CHANGELOG.md): user-facing changes
- [.docs/PLANS.md](.docs/PLANS.md): ExecPlan standard (plans stay local in `.docs/exec/`)
