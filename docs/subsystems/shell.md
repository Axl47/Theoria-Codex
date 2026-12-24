# Startup, shell and navigation

How the app starts and holds itself together: the application container, the Activity and its shell, the home
pager and every route around it, Settings, Undo, the updater and the app lock, plus the shared UI kit and the test,
benchmark and Detekt tooling. What the screens show is their own subsystem's: [feed.md](feed.md),
[viewer.md](viewer.md), [library.md](library.md), [discovery.md](discovery.md) and [series.md](series.md).

## Owns

- Startup: `TheoriaApplication`, the one `DefaultTheoriaAppContainer` and its readiness, and job IDs (`AppJob`).
- The Activity (`MainActivity`) and what reaches it from outside (`IncomingDeliveries`, `LatestDelivery`).
- The shell (`TheoriaShell`): Activity-scoped owners, route-owner slots, retained read models, overlays and dialogs.
- Home: the tab pager, the bottom bar and rail, tab restore and launch reporting (`HomePager`).
- Settings: its owner, pages, sheets and entry points (`SettingsViewModel`, `openSettings`).
- Undo and deferred removals (`UndoSlot`, `DeferredRemovals`), and the route-owner contract (`RouteStateOwner`).
- The updater: release discovery, the one update target, the APK files and the installer handoff (`AppUpdater`).
- The app lock and its redacted notifications (`AppLockGate`).
- The shared UI kit (`ui-kit/`) and its test fixtures, the device and benchmark lanes, the `baseline-profile/`, `macrobenchmark/` and
  `benchmark-journeys/` modules, the project's Detekt rules (`TheoriaRuleSetProvider`) and the subsystem docs check.
- Not owned: source adapters ([sources.md](sources.md)); the settings store, backups and statistics storage
  ([persistence.md](persistence.md)); the offline catalog and Codices ([library.md](library.md)); extensions
  ([series.md](series.md)); HTTP clients and players ([media.md](media.md)); picture matching
  ([discovery.md](discovery.md)).

## Flow

1. `TheoriaApplication` builds the HTTP clients, then a readiness owner that builds `DefaultTheoriaAppContainer`
   on the IO dispatcher, restores saved rate limits while it builds ([sources.md](sources.md)), and waits for
   `DefaultTheoriaAppContainer.awaitDurableStores`, which also restores the
   last tab (`HomeTabStore.restore`) but never waits for the offline catalog scan.
2. `MainActivity` hands each intent to `IncomingDeliveries`, then composes `TheoriaApp`: `AppLockGate` wraps
   everything, and the startup surface shows until the container is ready.
3. `TheoriaAppContent` provides the Activity's `UndoSlot`; `rememberTheoriaShell` builds `TheoriaShell` from the
   container and the Activity-scoped owners (`ShellOwners`, `AppShellViewModel`, `ViewerSessionRetentionViewModel`).
4. `TheoriaNavigationSurface` hosts the screens (`TheoriaScreen`) through `TheoriaScreenHost`. Home
   wraps `HomePager` in `TheoriaNavigationChrome`; the first frame is the saved tab, and `ReportsLaunchContent`
   reports full display once that tab has drawn real content.
5. After entry, `ShellStartupEffects` refreshes accounts, `ShellIncomingUriEffects` hands a link to
   `IncomingUriWorkflow`, and `AppShellViewModel.beginStartup` asks the process-wide `AppUpdater`.
6. `ReleaseDiscovery` publishes the cached release list (`AppUpdater.feed`); a download or install claims
   `AppUpdater.target`, and `ShellUpdateHost` draws the one updater dialog and owns the installer launchers.

## Invariants

### Startup and entry

- Entry waits only for the container and the unlock. No shell effect keys on update state. [0332](../adr/0332-app-entry-never-waits-on-the-updater.md)
- Readiness never includes the offline catalog scan; every catalog reader handles the unscanned state.
  [0213](../adr/0213-startup-offline-catalog-and-full-display.md)
- The first frame shows the saved tab, and saved instance state still wins on recreation.
  [0332](../adr/0332-app-entry-never-waits-on-the-updater.md)
- Full display is reported once, from `HomePager`, when the restored tab renders what it really shows; every home tab
  calls `ReportLaunchContent` from the branch that draws its content, never from a loader. [0213](../adr/0213-startup-offline-catalog-and-full-display.md)
- The first Activity of a process may fetch the start of the restored Search cards' videos (`StartupFeedPrefetch`).
  Nothing waits for it, and the app lock, an incoming link, another saved tab or a metered network skips it.
  [0269](../adr/0269-cold-start-first-screen-video-prefetch-and-head-adoption.md)
- Every scheduled job takes its fixed ID from `AppJob`; an ID is never renumbered or reused.
  [0182](../adr/0182-app-job-ids.md)

### Shell owners and saved state

- Cross-screen shell state lives in Activity-scoped ViewModels; the container supplies factories and engines and
  never retains a route owner or ViewModel. [0194](../adr/0194-shell-activity-owned-state.md)
  [0098](../adr/0098-route-state-owners.md)
- A route owner publishes one immutable state and one-shot effects, and saves only compact reconstruction inputs;
  shared saved-state keys are listed in `AppRouteSavedStateKeys`. [0098](../adr/0098-route-state-owners.md)
- The Viewer's retained session is Activity-scoped and process-local, never durable, and goes only to the entry
  that claimed it (`ViewerSessionRetentionViewModel.handoffTo`). [0194](../adr/0194-shell-activity-owned-state.md)
- The shell reaches navigation-owned ViewModels through a `RouteOwnerSlot`, which empties itself when its owner is
  cleared. `RouteOwners` is the Activity's, and gives each pushed search its own `SearchScope`.
  [0201](../adr/0201-retained-destination-state.md) [0329](../adr/0329-trail-steps-removed-and-added-by-hand.md)
- Shared read models (`BrowsingMetadataViewModel`, `CodexCollectionViewModel`) belong to the Activity, and a
  retained flow's key names everything it depends on, so a returning screen draws from memory without a new
  query. [0201](../adr/0201-retained-destination-state.md)
- A route publishes its owner to the shell before the resume that uses it, and passes each callback only what it
  reads. [0202](../adr/0202-route-screen-wiring-rules.md)
- Overlays mounted above the navigation host run writes and Undo in application- or Activity-lived scopes, never
  their own composition's. [0195](../adr/0195-shell-overlays-and-library-surfaces.md)

### Incoming deliveries

- One pending link, and a sign-in callback beside it, survive recreation and process death in saved state; the payload
  leaves the intent so it is never delivered twice. A sign-in exchange outlives the activity. [0194](../adr/0194-shell-activity-owned-state.md)
- A delivery is recorded at once, in arrival order; what a content-address one is gets looked up off the main thread and
  only fills in the pending value it was asked for.
  [0243](../adr/0243-custom-site-links-carry-only-an-address-and-codex-imports-confirm.md)
- The latest link, Codex file, picture or tapped notification replaces one still waiting (`LatestDelivery`) and
  withdraws the shell's pending link or file; a Pixiv sign-in does neither. [0246](../adr/0246-shared-pictures-stay-on-the-device.md)
- A shared or grabbed picture never reaches saved state or the network: it is read from a content address or its
  own bytes and hashed by the Library's own still decode. [0246](../adr/0246-shared-pictures-stay-on-the-device.md)

### Home and navigation

- The home tabs are one pager: `tabTap` decides a bar tap, never from the nearest page, and every cross-tab jump
  uses `HomeNavigation.showTab` or `HomeNavigation.goToTab`. [0190](../adr/0190-home-pager-and-tab-navigation.md)
- An unknown stored tab route restores to Search. [0190](../adr/0190-home-pager-and-tab-navigation.md)
- A bottom sheet has no half-height stop, so one Back closes it however late its content loads. [0354](../adr/0354-sheets-have-no-half-height-stop.md)
- The bottom bar and rail belong to Home, so the screen area keeps one size on every route and through every
  transition; each screen takes the bottom inset itself (`screenBottomInsets`).
  [0222](../adr/0222-navigation-chrome-belongs-to-home.md)
- `TheoriaScreenHost` owns the one transition table and draws every screen's frame. [0220](../adr/0220-screens-leave-as-one-opaque-unit.md)
- The Activity, never the host, owns `AppBackStack`, its ViewModel stores and each entry's saved values. A Viewer
  stops what it opens over and itself stops at once when covered; any other screen gives up Back at once and plays
  until the slide over it ends. An `AppScreen` serial name never changes. Pages of one visit to Sites or Extensions share one data owner. [0350](../adr/0350-app-owned-back-stack.md)
- Every Viewer launch goes through `launchViewer`, a Viewer opened from no card leaves in one frame, and a return
  belongs to the entry that began it; the card return itself is [viewer.md](viewer.md)'s.
  [0220](../adr/0220-screens-leave-as-one-opaque-unit.md)
- A tab header, or the Creator page's bar, hides by shifting its content inside `ScrollChromeBox`, so each list's viewport always equals what
  is visible. It stays shown while its tab is not shown, its screen is stopped, touch exploration is on or a
  header control holds focus. [0330](../adr/0330-tab-headers-hide-on-scroll.md)

### Settings

- `SettingsViewModel` is Activity-retained and holds what Settings shows, never which page: each page is a screen
  opened through `openSettings`, and Back returns to whatever opened it. [0156](../adr/0156-settings-owner-and-pages.md)
  [0193](../adr/0193-settings-and-search-entry-points.md) [0212](../adr/0212-settings-and-tag-term-behaviour.md)
- Library and usage statistics are collected only while a screen shows them.
  [0156](../adr/0156-settings-owner-and-pages.md)
- Every setting definition has exactly one entry in `SETTING_BINDINGS`.
  [0193](../adr/0193-settings-and-search-entry-points.md)
- Series and Library open Settings through the same `SettingsButton`, badged from one extension-alerts flow.
  [0221](../adr/0221-series-settings-entry.md)

### Undo

- A deletion that waits for its Undo hides at once through `DeferredRemovals` and deletes when its lifetime ends,
  so Undo is an un-hide and process death deletes nothing. [0100](../adr/0100-undo-offers-and-deferred-removals.md)
- One `UndoSlot` per Activity holds at most one `UndoOffer`; a newer offer expires the old one, so
  `UndoOffer.onExpire` does no real work. [0100](../adr/0100-undo-offers-and-deferred-removals.md)

### Updater

- One `AppUpdater` per process owns discovery: requests are coalesced, cached with their ETag, bounded by one
  budget, and held after a 403 or 429. [0333](../adr/0333-release-discovery-is-cached-bounded-and-owned-once.md)
- The highest version code wins, and Skip or Remind later never fall back to an older release; a response that is
  not a JSON array is an error, never an empty list. [0333](../adr/0333-release-discovery-is-cached-bounded-and-owned-once.md)
- `UpdateTargetOwner` holds the only claim: download, cancel and install take effect in one compare-and-set before
  they return, and every store write goes through `UpdateTargetOwner.commit`. [0204](../adr/0204-update-feed-and-download-rules.md)
- Every handoff validates the exact file again and stores the changelog and pending target before the installer
  launches. A launched file is kept while the process lives; all other cleanup derives from the target
  (`UpdateTargetOwner.tidy`). [0204](../adr/0204-update-feed-and-download-rules.md)
- The updater shows one dialog at a time, and a visit that arrived through a link, shared picture or notification
  never gets the automatic prompt. [0332](../adr/0332-app-entry-never-waits-on-the-updater.md)
- Android compiles an update while installing it, from a profile inside the APK that is checked against the code
  before release. Benchmark builds carry none. [0357](../adr/0357-updates-compile-at-install-from-a-profile-inside-the-apk.md)

### App lock

- `AppLockGate` composes the app only while unlocked, and counts as locked until the stored choice is read; a
  fresh process always starts locked. [0187](../adr/0187-app-lock.md)
- A device without a screen lock passes the lock; a cancelled or unavailable prompt leaves the app locked.
  [0187](../adr/0187-app-lock.md)
- The lock choice lives outside the settings store, so a backup restore never switches it, and while it is on,
  notifications name no post, series, chapter or episode. [0187](../adr/0187-app-lock.md)
- A notification that hands content to another app, such as sharing a saved clip, asks for the device owner first
  while the lock is on. The system's download notice cannot ask, so downloads, old ones too, show only progress; copies, bar the share sheet's own, stay out of previews. [0187](../adr/0187-app-lock.md)

### Tests, benchmarks and docs

- Host Compose tests wait with `waitUntilSettled`; only the files listed in `NON_IDLING_WAIT_FILES` may skip
  idling. [0210](../adr/0210-host-test-compose-waits.md)
- Device, live and benchmark lanes use isolated packages and fixture providers, report text only, and reach live sites
  only on an explicit opt-in. [0185](../adr/0185-device-and-live-test-rules.md)
- Device checks run on an emulator of a supported Android version, never on a phone. A skipped device test fails its CI
  job unless `INTENDED_SKIPS` or `API_SKIPS` names it with a reason, and a decode failure is never a reason.
  Every CI emulator attempt is time-bounded, and a written passing verdict outlives a hung step.
  Preparing an emulator cuts apps off from live providers until it reboots, unless it is asked not to.
  [0286](../adr/0286-emulator-lane-reports-what-it-ran.md)
- Benchmark journeys drive the real UI; the five-feed journeys judge playback from sampled pixels, while the
  Search autoplay and Viewer benchmarks still read the player's Playing description.
  [0199](../adr/0199-macrobenchmark-journeys.md)
- Every live record is linked from the subsystem doc whose rule it supports, and every doc keeps the `HEADINGS`
  sections, stays within `MAX_LINES` and maps only code that exists. [0299](../adr/0299-living-subsystem-docs.md)

## Threading and lifetime

- The container is built on the IO dispatcher and lives for the process; its application scope runs update
  discovery and deferred-removal commits and timers, which must outlive any screen.
- Activity-scoped ViewModels (`ShellOwners`, `AppShellViewModel`, `AppLockViewModel`, the read models) survive
  rotation and end with the Activity or the process. Undo offers run in the scope their owner passes; composables
  use the slot's own, held by `UndoSlotOwner`, so an offer survives a configuration change.
- `TheoriaShell` lives while the unlocked shell is composed, and locking disposes it; the owners it reads from
  `ShellOwners` and `RouteOwners` outlive that.
- Route owners and `RetainedFlowsViewModel` belong to their navigation entry; retained flows stop sharing five
  seconds after their last subscriber.
- Update commands claim on the caller's thread; `UpdateTargetOwner.present` and cancel run on the main thread, and
  one process-long loop runs `UpdateTargetOwner.tidy` under the custody lock.
- The app lock reads its choice on the injected IO context and applies writes on the main thread in call order.

## Saved data

- The last home tab, through `HomeTabStore` (stored by [persistence.md](persistence.md)'s restore repository).
- Saved instance state: compact route inputs (`AppRouteSavedStateKeys`), the pending link, sign-in callback and
  installed version a visit already checked (`KEY_CHECKED_VERSION`); never pictures, posts or players.
- The updater's state file (`UpdateStateStore`): the cached release list and ETag, check deadlines, the pending
  target, post-install notes and Skip or Remind later; one APK file per release and staging files per job.
- The app lock choice, in its own preferences file outside backups.
- JobScheduler persists jobs by the IDs in `AppJob`.

## More decisions

- Home tab gestures, bar sizing and the Codex open transition: [0190](../adr/0190-home-pager-and-tab-navigation.md)
- Library sections, shell overlays, usage categories and links opened in the browser:
  [0195](../adr/0195-shell-overlays-and-library-surfaces.md)
- Settings navigation, the Series, Extensions and Check for updates rows and their alerts, and post tag chips:
  [0212](../adr/0212-settings-and-tag-term-behaviour.md) [0193](../adr/0193-settings-and-search-entry-points.md) [0221](../adr/0221-series-settings-entry.md)
- Imports kept out of app-logic, core-domain and core-data: [0340](../adr/0340-platform-free-modules.md)
- Compose test fixtures that step background work: [0099](../adr/0099-ui-test-fixtures.md)

## Code map

- `app/src/main/java/com/theoriacodex/app/TheoriaApplication.kt`, `MainActivity.kt`, `AppJob.kt`:
  `TheoriaApplication`, `MainActivity`, `IncomingDeliveries`, `LatestDelivery`, `AppJob`
- `app/src/main/java/com/theoriacodex/app/di/`: `DefaultTheoriaAppContainer`,
  `DefaultTheoriaAppContainer.awaitDurableStores`, `HomeTabStore`, `HomeTabStore.restore`,
  `StartupFeedPrefetch`
- `app/src/main/java/com/theoriacodex/app/ui/TheoriaAppGraph.kt`, `TheoriaApp.kt`: `TheoriaApp`,
  `TheoriaAppContent`, `UndoSlotOwner`, `TheoriaNavigationSurface`, `ShellDialogs`
- `app/src/main/java/com/theoriacodex/app/ui/TheoriaShell.kt`, `TheoriaShellEffects.kt`, `SearchScope.kt`:
  `TheoriaShell`, `rememberTheoriaShell`, `ShellOwners`, `RouteOwners`, `SearchScope`,
  `HomeNavigation.showTab`, `HomeNavigation.goToTab`, `ShellStartupEffects`, `ShellIncomingUriEffects`
- `app/src/main/java/com/theoriacodex/app/ui/AppNavigation.kt`, `NavigationMoves.kt`, `TheoriaNavDestinations.kt`:
  `TheoriaScreenHost`, `ScreenFrame`, `tabTap`, `closeViewers`, `TheoriaScreen`
- `app/src/main/java/com/theoriacodex/app/ui/backstack/`: `AppBackStack`, `AppScreen`
- `app/src/main/java/com/theoriacodex/app/ui/TheoriaAdaptiveScaffold.kt`, `TheoriaHomeDestinations.kt`,
  `TheoriaViewerLaunch.kt`: `TheoriaNavigationChrome`, `screenBottomInsets`, `HomePager`, `launchViewer`
- `ui-kit/src/main/kotlin/com/theoriacodex/app/ui/LaunchContent.kt`: `ReportsLaunchContent`, `ReportLaunchContent`
- `app/src/main/java/com/theoriacodex/app/ui/routes/`: `RouteOwnerSlot`, `RetainedFlowsViewModel`,
  `BrowsingMetadataViewModel`, `CodexCollectionViewModel`
- `app/src/main/java/com/theoriacodex/app/ui/SettingsScreenDestination.kt`: `openSettings`
- `app/src/main/java/com/theoriacodex/app/appshell/`: `AppShellViewModel`, `AppShellViewModel.beginStartup`,
  `KEY_CHECKED_VERSION`, `IncomingUriWorkflow`, `ViewerSessionRetentionViewModel`,
  `ViewerSessionRetentionViewModel.handoffTo`
- `app/src/main/java/com/theoriacodex/app/update/`, `app/src/main/java/com/theoriacodex/app/ui/ShellUpdateHost.kt`:
  `AppUpdater`, `AppUpdater.feed`, `AppUpdater.target`, `ReleaseDiscovery`, `UpdateTargetOwner`,
  `UpdateTargetOwner.commit`, `UpdateTargetOwner.tidy`, `UpdateTargetOwner.present`, `UpdateStateStore`,
  `ShellUpdateHost`
- `app/src/main/java/com/theoriacodex/app/applock/AppLock.kt`: `AppLockGate`, `AppLockViewModel`
- `ui-kit/src/main/kotlin/com/theoriacodex/app/ui/`: `RouteStateOwner`, `AppRouteSavedStateKeys`, `UndoSlot`,
  `UndoOffer`, `UndoOffer.onExpire`, `DeferredRemovals`, `ScrollChromeBox`, `SettingsButton`
- `ui-kit/src/testFixtures/kotlin/com/theoriacodex/app/testing/`, `scripts/check_architecture.py`:
  `waitUntilSettled`, `NON_IDLING_WAIT_FILES`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/`: `SettingsViewModel`, `SETTING_BINDINGS`
- `app/src/fixtures/java/com/theoriacodex/app/fixtures/`,
  `app/src/benchmarkRelease/java/com/theoriacodex/app/benchmark/`: `JourneyAppContainer`, `BenchmarkFixtureActivity`
- `macrobenchmark/src/main/java/com/theoriacodex/macrobenchmark/`: `requireChangingMedia`
- `baseline-profile/src/main/java/com/theoriacodex/baselineprofile/`, `benchmark-journeys/`: `BaselineProfileGenerator`, `seriesReaderAndDeck`
- `detekt-rules/src/main/kotlin/com/theoriacodex/detekt/`: `TheoriaRuleSetProvider`
- `scripts/device_test_skips.py`: `INTENDED_SKIPS`, `API_SKIPS`
- `scripts/check_subsystems.py`: `HEADINGS`, `MAX_LINES`
