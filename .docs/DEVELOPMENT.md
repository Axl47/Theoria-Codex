# Theoria Codex — Development Guide

Detailed architecture, storage, release, and verification notes. See the [README](../README.md) for the overview.

## Architecture

- `app`: startup, the dependency container, the Compose shell and top-level navigation, the routes that wire each screen to the container, deep links, update UI, and App lock with the main Settings screen.
- `feature-viewer`, `feature-search`, `feature-library` (Codex and Recents), `feature-discover` (For You and creator profiles), `feature-series` (the Series tab and a series' page), `feature-settings` (Settings, Sites, statistics, source accounts, backup): one screen family each. A feature may use the kits, `app-logic` and `core-*`, never another feature; a route in `app` passes in whatever one feature needs from another.
- `ui-kit`, `media-kit`, `vision-kit`, `feed-kit`: code that several features share, lowest first. `ui-kit` holds theme, navigation types and common components; `media-kit` holds HTTP clients, image and video playback infrastructure, downloads and diagnostics; `vision-kit` holds the opt-in on-device picture tagger (its model download, the LiteRT runner on the CPU, and the Library's tagging); `feed-kit` holds the search coordinator, result cards and the pieces Viewer, Search and the other features all draw. A kit may use only kits before it.
- `core-domain`: immutable domain models, source adapter contracts, query state, capability gates, unified search orchestration, and recommendation primitives.
- `app-logic`: platform-free Search reducers, visibility filtering, feed/media policy, recommendation policy, and duration scheduling.
- `core-data`: storage-independent repository contracts, shared policy, DataStore-backed Settings/UI restore, and the remaining bounded atomic-file repositories.
- `core-data-android`: Room ownership for Codex membership, versioned post snapshots, and profile Likes.
- `core-sources`: real source integrations, HTTP infrastructure, source helper policy, media MIME helpers, and opt-in live provider health tooling.
- `core-stubs`: fixture-backed source adapters and provider contract tests for deterministic development and CI coverage.
- `baseline-profile`: connected profile generation for the optimized release app: cold start, top-level navigation, the feed, Viewer and Search editor, and Series, the vertical reader and the For You deck.
- `benchmark-journeys`: UI steps the profile generator and the macrobenchmark both run.

Kotlin package names predate the module split and do not name the module: `com.theoriacodex.app.viewer`, for example, spans `media-kit`, `feed-kit` and `feature-viewer`. `scripts/check.sh` enforces the layering (`module_layering`) and that every kit and feature is in each list of checked modules (`module_registration`).

`TheoriaApplication` creates one asynchronous `TheoriaAppContainer` in `app/src/main/java/com/theoriacodex/app/di/TheoriaAppContainer.kt`. That container owns repositories, source clients, credentials, updates, coordinators, and cross-repository workflows; Compose only resolves the ready container.

Search, Viewer, and Creator each have a navigation-scoped ViewModel that owns immutable UI state, request identity, paging, and effects. Their composables render state and forward typed actions. For You's `ForYouDeckViewModel` owns the Mix and a stack of levels (the Mix, then each trail forked from a card) with one swipe deck each; its screen shows the top level as a deck or a grid over the same posts. `TheoriaApp.kt` remains the navigation and Android-effect host, and cross-route access uses weak ViewModel-lifetime handles rather than a second mutable state owner.

Search and Creator execution services return immutable results to those route owners, and For You's engine returns its lanes and their pages. Failed provider pages retain their exact continuation for in-place Retry while healthy posts keep their order. Shared browsing metadata observes membership IDs once across routes. Viewer sends stable controls to separate image/video/animation renderers; frame timing stays inside each renderer.

## Local Persistence

Runtime state is local-first. The production owners are:

- `databases/theoria_content.db`: Room owns Codices, ordered membership, reusable versioned post snapshots, profile Likes, Recents, durable media-duration decisions, and cross-boundary transactions.
- `theoria_codex/settings_store_v3.json`: typed DataStore file for source settings, profiles, favorites, blacklists, Viewer settings, health snapshots, and cache preferences.
- `theoria_codex/ui_restore_store_v2.json`: typed DataStore file for the selected tab, Library section, Search scroll state, and feed filters.
- `theoria_codex/query_store.json`: applied queries; Search scroll state belongs to UI restore storage.
- `theoria_codex/pinned_searches.json`: bounded named searches independent of rolling history.
- `theoria_codex/reading_positions.json`: last gallery page, separate from Recents' highest-page progress.
- `theoria_codex/offline_media`: verified complete media copies shared across offline collections, separate from disposable playback caches.
- `theoria_codex/pending_profile_restore.json`: temporary durable intent used to complete an interrupted additive backup restore before opening routes.
- `theoria_codex/tag_suggestions.json`: learned/cached tag suggestions seeded from the bundled `tag_store.json` asset.
- `theoria_codex/update_state.json`: startup updater state, ignored/remind-later choices, pending install metadata, and changelog state.
- `theoria_codex/cache/thumbnails` and `theoria_codex/cache/full`: local media cache folders.

Whole-file stores retired by v0.8.0 (`codex_store.json`, `likes_store.json`, `recents_store.json`, `settings_store.json`, `ui_restore_store.json`) and their `.migrated-*` archives are no longer read; the app neither imports nor deletes them. Source credentials and pending Pixiv PKCE sessions use separate bounded AES-GCM envelopes under `noBackupFilesDir`, backed by Android Keystore and excluded from device transfer.

## Deep Links And Imports

The Android manifest handles exact Pixiv auth callback paths, source post/profile links for supported providers, and JSON file/content URIs for Codex import. Hitomi routing accepts reader links and gallery paths for anime, CG, doujinshi, manga, artist-CG, game-CG, and image-set posts, plus `artist/<slug>-all.html` creator links. Codex sharing includes post identities and portable snapshots so collection metadata can import without a live provider. Imports validate document size, depth and version before preparing entries, prefer portable snapshots and local metadata, and resolve missing legacy entries in bounded batches. Progress, cancellation and Retry survive Activity recreation; membership commits only after preparation succeeds.

Settings > Storage & Caching also exports all profiles, collections, Likes, automatic rules, follows, favorites, named searches, and preferences, with optional Recents and reading positions. Restore previews the archive and adds new profiles alongside existing data; applying global preferences is optional. Credentials, downloaded media, signed media URLs, and device paths are excluded. Interrupted restores resume from a verified intent journal.

Profile creation and restore reject capacity overflow before changing library data. Collection commands retain their captured destination across navigation and Activity recreation, and keep Retry or exact membership Undo available until acknowledged.

Collection actions offer Make available offline. Only complete verified galleries count as available; shared copies are retained until their final collection owner is removed. Manage storage reports bytes, exposes offline progress/retry/cancel, and clears disposable Coil, video, GIF, and Ugoira caches separately from offline copies. Keep media offline when saving queues acquisition after the collection transaction completes. Save to device uses a separate bounded DownloadManager queue with progress, cancellation, and failed-item retry; a device-only intent journal resumes queued gallery pages after process restart and reconciles existing Android transfers before creating more. Offline collection jobs also resume from canonical IDs and reuse verified completed copies. These operational queues are excluded from backup and contain no media URLs or credentials.

## Releases And Updates

Release builds enable the startup updater. The updater reads GitHub prereleases for the `main` channel, expects the fixed APK asset name `theoria-codex-main.apk`, validates version metadata/signature, and launches Android's package installer. Debug builds appear as **Theoria Debug**, disable the updater, and use `applicationIdSuffix ".debug"` plus `versionNameSuffix "-debug"`, so debug and release installs have separate app storage. Benchmark, release-acceptance, and baseline-profile targets likewise use `.benchmark`, `.acceptance`, and `.baselineprofile` package identities; connected/install tasks verify their packaged metadata before touching a device.

One retained startup owner manages update choices and downloads. Release history shares a short-lived fetch cache; APK transfers are cancellable, bounded by size and time, and use separate staging files before atomic publication.

Shipping releases enable R8 and resource shrinking. Saved records use kotlinx.serialization with an explicit `@SerialName` on every property; the keys live in generated code, so R8 cannot rename them and the app needs no keep rules. Three things guard stored formats: golden files that older builds wrote, which tests decode to pinned values; those explicit names; and the minified `releaseAcceptance` run (`ReleaseDataAcceptanceActivity`), which writes each surface in one process and reads it back in a fresh one, including a pending profile-removal journal and a pending restore journal the second process must finish, proving the serializers survive R8. For every serializer-declared format (the DataStore files, pinned searches, reading positions and their entries, the offline manifest, the offline and download queues, the profile-removal journal, update state, the query store, tag suggestions, recent-search payloads, the credential envelope and payload, Room payloads, and the codex and stats share files), `assertStoredFormat` also checks that the surface's goldens together hold every key its serializer declares. The backup document and restore journal are assembled by hand rather than declared by one serializer, so `BackupGoldenTest` instead compares backup goldens as whole JSON trees and finishes the restore a pending-journal golden describes; the disposable Pixiv ugoira disk cache has a decode golden only. Checked-in baseline/startup profiles cover cold start, the top-level destinations, the feed, Viewer and Search editor, and Series, the vertical reader and the For You deck. The separate `releaseAcceptance` variant keeps the same optimizer behavior but uses a debug key and updater-disabled package identity for non-debuggable device acceptance.

Main-channel releases are deliberate, not made for every push to `main`. A release commit updates `versionName`, its matching SemVer-derived `versionCode`, and `release-notes/v<major>.<minor>.<patch>.md`. Dispatching `.github/workflows/release.yml` on `main` verifies those three pieces agree, runs emulator acceptance, signs the APK, and only then creates the `v<major>.<minor>.<patch>` tag and publishes the checked-in user-facing notes. A failed run creates no tag, so the same version can be retried. The Android code uses `1_500_000_000 + major * 10_000 + minor * 100 + patch`, preserving the updater’s existing ordering contract.

## Local Development

### Copy a personal production profile into Debug

The connected-device copy command imports profiles, collections, Likes, automatic rules, follows,
favorites, saved searches, preferences, Recents, reading positions, and source credentials into
`com.theoriacodex.debug`. It selects the copied active profile and preserves existing Debug profiles.
The same unchanged snapshot reuses its restored identities; a changed snapshot adds a new restored
set. Downloaded media, runtime caches, device paths, and pending transfers are not copied. The
existing logical backup's 32 MiB metadata limit applies.

Public builds contain no export bridge. A separate `personalRelease` variant exists only when you
explicitly supply the SHA-256 fingerprint of the Debug signing certificate. Its provider checks
the actual calling package and certificate on every request. No Settings feature is added.

First obtain the public certificate fingerprint and build both APKs on the host:

```sh
COPY_DEBUG_CERT="$(python3 scripts/copy_production_to_debug.py --print-debug-certificate)"
./gradlew :app:assembleDebug :app:assemblePersonalRelease \
  -Ptheoria.developerCopyCertSha256="$COPY_DEBUG_CERT" --offline
```

The personal APK is `app/build/outputs/apk/personalRelease/app-personalRelease-unsigned.apk`.
The **Build personal Debug copy bridge** Actions workflow (`personal-debug-copy.yml`) can sign it
using the repository's existing production signing secrets. Run that manual workflow on a revision
containing this implementation, paste the fingerprint printed above, and download the one-day
`theoria-personal-debug-copy` artifact. It is an Actions artifact, not a public release asset.
Save its signed APK as `/private/tmp/theoria-personal-signed.apk` for the commands below. Keep the
downloaded file: connected preflight compares it with the installed APK exactly.

Alternatively, sign locally with the **existing production key**, using the usual signed release path; retain the same
application ID and a version code at least as high as the installed production app. For local signing,
set `THEORIA_PERSONAL_KEYSTORE` to your keystore path, `THEORIA_UPLOAD_KEY_ALIAS` to its alias,
and the existing password environment variables, then use your Android SDK's `apksigner`:

```sh
apksigner sign --ks "$THEORIA_PERSONAL_KEYSTORE" --ks-key-alias "$THEORIA_UPLOAD_KEY_ALIAS" \
  --ks-pass env:THEORIA_UPLOAD_STORE_PASSWORD --key-pass env:THEORIA_UPLOAD_KEY_PASSWORD \
  --out /private/tmp/theoria-personal-signed.apk \
  app/build/outputs/apk/personalRelease/app-personalRelease-unsigned.apk
```

Before installing anything, verify both signed APKs without accessing a device:

```sh
python3 scripts/copy_production_to_debug.py --dry-run \
  --debug-apk app/build/outputs/apk/debug/app-debug.apk \
  --personal-apk /private/tmp/theoria-personal-signed.apk
```

Install the personal production APK once through the verified signed release/update path, and
install the matching Debug APK through `installDebug`. Open production normally once if it needs
to finish a store migration or pending recovery, then leave it idle. Do not uninstall or clear it.
The copy command performs no installation and requires the installed APKs to match the supplied
files exactly. With your phone connected, run:

```sh
python3 scripts/copy_production_to_debug.py --serial <device-serial> \
  --debug-apk app/build/outputs/apk/debug/app-debug.apk \
  --personal-apk /private/tmp/theoria-personal-signed.apk
```

The command reads both installed APKs for preflight, stops only Debug, places a short-lived private
request using `run-as`, and starts the Debug importer. Production export runs in a separate process
that skips ordinary app initialization, reads live stores without migration/recovery writes, and
rejects library/settings/account changes during capture. Temporary metadata staging lives only
in production's disposable cache and is deleted after export. Credentials travel directly through
an authenticated pipe and are re-encrypted with Debug's Keystore key; they never enter ADB output,
computer files, or portable profile backups. There are no provider login/refresh requests during copy.

Open **Theoria Debug** after completion. Normal `installDebug` updates keep its imported data and
accounts. If interrupted, rerun the command: admitted profile restores retain their durable recovery
journal, and credentials are atomically written only after complete payload validation and profile
restore. A credential-write failure can leave the profile imported while reporting failure; retry
finishes the account copy. A normal later public release update removes the personal bridge.

Public release assembly automatically runs `:app:verifyPublicDeveloperCopyAbsent`, checking both
the merged manifest and R8 mapping. Personal connected/install/uninstall tasks are deliberately blocked, and the Baseline
Profile plugin's two derived personal variants are disabled. Production signing and installation
remain separate from automated device-test lanes.

From the project root, run the deterministic test lane. `scripts/check.sh` holds the task lists for every module, so use it instead of naming Gradle tasks by hand:

```sh
scripts/check.sh --part tests   # unit tests of every module, coverage, changed-line coverage
scripts/check.sh --part lint    # Android lint of every Android module
python3 -m unittest discover -s scripts/tests -p 'test_*.py'
./gradlew :app:compileDebugAndroidTestKotlin :core-data-android:compileDebugAndroidTestKotlin
```

Run the maintainability lane:

```sh
npm ci
npm run audit:quality
python3 -m unittest discover -s scripts/tests -p 'test_*.py'
scripts/check.sh --part static  # Detekt of every module, duplicate code, configuration cache
./gradlew :koverXmlReportQuality :koverVerifyQuality
```

Gradle configuration cache is enabled repository-wide in strict fail mode. Gradle Actions 6.4.0 uses its enhanced cache provider for downloaded dependencies and build state; this does not disable local configuration-cache reuse. Trusted CI runs also save and restore encrypted configuration-cache entries using the repository’s `GRADLE_ENCRYPTION_KEY` secret. Fork and Dependabot PRs without that secret still run every check and use local configuration-cache reuse; they skip encrypted transfer. CI creates an isolated
cache entry and immediately reuses it; when diagnosing build logic, keep
`--configuration-cache-problems=fail` enabled rather than allowing incompatible tasks to fall back
silently. Use `--no-configuration-cache` only for an intentional comparison or diagnosis.

CI holds total line coverage at 80% and requires at least 60% changed-line coverage in the core
modules, `app-logic`, and app-owned ViewModels, coordinators, workflows, repositories, services,
stores, translators and probes. The reviewed `config/quality/coverage-boundaries.json` selects app ownership packages with narrow
rendering-only exclusions; logic eligibility does not depend on filename suffixes, and the gate
does not apply a JVM threshold to every Composable. Missing eligible report
entries fail the gate. Pass `--working-tree` to `scripts/check_changed_coverage.py` for a local
pre-commit check that includes untracked production files. Test-only fixture packages are excluded
from production coverage. Hotspot, duplication and non-growing Detekt debt budgets remain enforced.

The fixture-backed device journeys use actual screens, navigation, owners, Room and DataStore.
They cover grouped Search, Viewer return, Activity recreation, cold graph reopen, exact Multi-Search
Recents replay, the For You deck and its grid, collection actions, Undo, related shelves and Creator navigation. Cold graph
reopen creates fresh application dependencies over the same files; it is distinct from killing the
instrumented process. External provider responses and local media are controlled. Structural tests
are reserved for narrow architecture and packaged-artifact boundaries, not counted as feature proof.

Build before installing or running on a device/emulator:

```sh
./gradlew :app:installDebug --dry-run
./gradlew :app:assembleDebug
python3 scripts/verify_device_apk.py app/build/outputs/apk/debug/app-debug.apk \
  --package com.theoriacodex.debug
./gradlew :app:installDebug
```

Compile the device journeys and platform tests when app behavior changes:

```sh
./gradlew :app:compileDebugAndroidTestKotlin
```

The canonical connected lane builds, verifies every APK, and runs each owner's tests serially:

```sh
scripts/verify_debug_device.sh all
# Focus a failure without repeating the other owners:
DEVICE_TEST_CLASS=com.theoriacodex.app.journeys.SearchNavigationJourneyTest scripts/verify_debug_device.sh app
```

It runs on the connected emulator, never on a phone, which may stay connected. `scripts/device_target.sh`
prints that emulator's serial, or says why there is none; with several emulators, name one in `ANDROID_SERIAL`.

Use `data` to run only the Room device owner. `DEVICE_TEST_SHARD=k/n` runs the k-th of n disjoint
slices of the selected owners; CI uses it to split each API level across three emulators. The wrapper retains its task graph and build log under
`build/reports/device-preflight/` and delegates all packaged checks to `scripts/verify_device_apk.py`.

To measure a flaky test, repeat its class and count the passes, on a local emulator or on both API levels
in CI. A run counts only when every test in it ran and passed, and a probe replaces the full lane for that
workflow run, so it records no result:

```sh
scripts/repeat_device_test.sh app com.theoriacodex.app.journeys.SearchNavigationJourneyTest 20
gh workflow run device-validation.yml --ref <branch> -f owner=app \
  -f test_class=com.theoriacodex.app.journeys.SearchNavigationJourneyTest -f repeat=20
```

Each run's report stays under `build/reports/device-probe/`, which CI uploads as `probe-api-<level>`.

For limited benchmark storage, set `BENCHMARK_SCENARIO` to a method from
`python3 scripts/benchmark_results.py contract` when running `scripts/verify_performance_device.sh`.
Calibrate and compare that same workload before proceeding to the next. This preserves its normal
iterations, metrics, three-run calibration and packaged preflight. The default remains the full suite.
Raw evidence must remain available through comparison; deleting it afterwards preserves the small
comparison reports but prevents later trace inspection or independent revalidation of those runs.

`scripts/check.sh` is the single definition of a verified change. With `--record` it publishes the
pass under `refs/verified/<tree>`, keyed by the exact code tested, so GitHub's Verify and Release
reuse it instead of repeating it. Device tests run on Android 16 and 17 (API 36 and 37) in every
release, weekly, and on request with `gh workflow run device-validation.yml --ref <branch>`,
including isolated minified acceptance. That
lane verifies package ID, debuggability and the actual debug signing certificate before install,
then checks startup/callback and persisted JSON data across two separate process launches.
Provider-live instrumentation remains opt-in.

Physical performance validation has its own evidence-producing command:

```sh
ANDROID_SERIAL=YOUR_PHONE_SERIAL scripts/verify_performance_device.sh calibrate /path/to/new-baseline-evidence
ANDROID_SERIAL=YOUR_PHONE_SERIAL scripts/verify_performance_device.sh compare \
  /path/to/new-baseline-evidence/baseline.json /path/to/new-candidate-evidence
```

Every device command in it names `ANDROID_SERIAL`, so other devices, such as a shared emulator, may stay
connected; the serial must still be a physical device. Calibration runs the full workload three times on the same APK/device. Comparison requires a new
complete run with the same fixture code/assets, runner, device, OS and compilation mode. It fails on
regressed startup, frame-tail, peak-memory, player-churn or transport metrics, and rejects incomplete
or incompatible evidence. Limits derive from observed baseline dispersion, not a fixed percentage.
Keep each complete evidence directory, including all Perfetto traces, for future comparisons. See
[macrobenchmark/README.md](../macrobenchmark/README.md) for workload and metric meanings.

Media buffering benchmark (video first frame, rebuffering, bytes and re-downloaded bytes, seeks, scrub
previews, gallery paging) runs the app's real media stack against generated media served from a throttled
loopback server inside Theoria Debug; it needs `ffmpeg`. Compare builds interleaved in one session, because
separate sessions drift as the phone warms:

```sh
scripts/media_bench_device.py run --serial YOUR_PHONE_SERIAL --label my-change --runs 3
scripts/media_bench_device.py run --serial YOUR_PHONE_SERIAL --label ab --skip-build \
  --variant base=build/media-bench/apks/base --variant head=build/media-bench/apks/head
scripts/media_bench_device.py record --round N build/media-bench/my-change/results.json
```

Results land in `build/media-bench/<label>/results.json`; rounds are tracked locally in
`.docs/exec/media-buffering-metrics.json`.

For a quick cold-start loop, measure only that workload on a real library. Export Theoria Debug's library
once as a profile backup (no credentials or media), then calibrate and compare with it. Each run clears only
the isolated benchmark app and restores the snapshot before measuring. The snapshot's hash is part of the
workload contract, so a different snapshot needs a new calibration. The file holds your personal library;
keep it outside the repository.

```sh
ANDROID_SERIAL=YOUR_PHONE_SERIAL scripts/real_data_device.sh export-library /path/to/library.json
export BENCHMARK_SCENARIO=coldStartup BENCHMARK_LIBRARY=/path/to/library.json
ANDROID_SERIAL=YOUR_PHONE_SERIAL scripts/verify_performance_device.sh calibrate /path/to/cold-start-baseline
ANDROID_SERIAL=YOUR_PHONE_SERIAL scripts/verify_performance_device.sh compare \
  /path/to/cold-start-baseline/baseline.json /path/to/new-cold-start-run
```

Benchmarks serve fixture media from the app, so they cannot show network savings. To measure data use,
debug builds count what each of the app's HTTP clients downloads, and an opt-in session browses For You,
Search and the Viewer on Theoria Debug's real accounts. It reports the app's total network use, with image and
video bytes, whole-file downloads (Viewer GIFs, Pixiv animations, offline saves), provider API traffic
(including video-length probes), image cache sources, and video read from cache. Each run first clears Debug's
disposable media caches, as Settings does, so runs start alike; `DATA_USAGE_KEEP_CACHES=1` keeps them. Live
feeds change between runs, so compare medians of several runs per build on the same network. Both commands
update Debug in place and keep its data.

```sh
ANDROID_SERIAL=YOUR_PHONE_SERIAL DATA_USAGE_RUNS=3 scripts/real_data_device.sh data-usage /path/to/new-usage-dir
```

Opt-in live provider health report:

```sh
./gradlew :core-sources:providerHealthCheck -Ptheoria.liveProviders=true
```

Target only Hitomi's live provider probes:

```sh
./gradlew :core-sources:providerHealthCheck -Ptheoria.liveProviders=true -Ptheoria.liveSources.sources=HITOMI
```

A scheduled workflow (`.github/workflows/provider-health.yml`) runs this check daily. Because the
repository is public, it passes `-Ptheoria.providerHealth.publicSafe=true`: the Hitomi media byte-range
probes are skipped, and stdout shows only `<source id>: <status> <reason>` per provider. The full JSON
report is written but never uploaded. Providers that fail are re-checked after five minutes;
`scripts/report_provider_health.py` opens one `provider-health`-labelled issue per provider that is
degraded in both passes, edits it only when the failing checks change, and closes it when the provider
is healthy again. A step that fails behind a browser challenge reports `CANNOT_CHECK` because the
provider's health is unknown. `CANNOT_CHECK` and skipped providers leave their issues alone. Issues and the step summary contain only
allowlisted fields (source id, status, reason enum, normalised check name). Gelbooru and Rule34.xxx are
probed only when the optional repository secrets `THEORIA_GELBOORU_USER_ID`, `THEORIA_GELBOORU_API_KEY`,
`THEORIA_RULE34XXX_USER_ID`, and `THEORIA_RULE34XXX_API_KEY` are set; Pixiv is always skipped.

Strict live provider health report:

```sh
./gradlew :core-sources:providerHealthCheck -Ptheoria.liveProviders=true -Ptheoria.liveSources.strict=true
```

Opt-in live app source-route smoke:

```sh
./gradlew :app:testDebugUnitTest -Ptheoria.liveSources=true --tests '*LiveSearchCoordinatorRouteTest*'
```

Target only the Hitomi app route and media-header smoke:

```sh
./gradlew :app:testDebugUnitTest -Ptheoria.liveSources=true -Ptheoria.liveSources.sources=HITOMI --tests '*LiveSearchCoordinatorRouteTest*'
```

Override provider probe seeds when needed:

```sh
./gradlew :core-sources:providerHealthCheck -Ptheoria.liveProviders=true -Ptheoria.providerProbeCases=/absolute/path/to/cases.json
```

Tag store update helper:

```sh
python3 scripts/update_tag_store.py --source PIXIV --input /path/to/tags.txt
python3 scripts/update_tag_store.py --source PIXIV --pixiv-tags-url
python3 scripts/update_tag_store.py --source PIXIV --pixiv-tags-html /path/to/pixiv-tags-page.html
```
