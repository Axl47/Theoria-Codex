# 0292. Extension health is stored on the device and refreshed in the background, and a missing extension resolves across every repo's copy

Status: Accepted

## Context

The badge on the Settings gear ([0221](0221-series-settings-entry.md)) counted updates from the repo listing, so the first open of Series, Library or Settings after a cold start fetched every repo's index, up to 8 MiB each, metered networks included (#612). The listing also keeps one copy of each package, the first repo's ([0063](0063-extension-repos-and-install.md)), and the Missing extensions sheet resolved on that list: when two repos offered a package under different keys, the sheet offered the first repo's copy even though another repo had an update signed with the installed extension's key (#562).

## Decision

- `ExtensionHealth` keeps `extension_health.json` in no-backup storage: for each extension on the device that is an installed package or a private copy, the highest version code that a repo signed with that extension's key offers among the entries the host can run, with that key, and `checkedAtEpochMsByKey`, for each signing key the oldest fetch time of the indexes its versions were built from. A write goes to a `.new` file and is moved into place atomically; a missing or unreadable file reads as empty, and a failed write keeps the new state for the rest of the process.
- `ExtensionRepos.updateCount()` compares the stored versions with the packages on the device and makes no request. `observeExtensionAlerts` calls it where it called `available()`, so the badge still recounts on installs, removals and `changes`, and an installed update stops counting at once.
- Every `available()` merges what the answering repos offered. A repo that failed to answer, or was not read, leaves the stored value of each extension signed with its key and that key's time as they were, so another repo's answer never makes kept versions look fresh. A listing where every repo failed changes nothing, and a change to the stored versions signals `changes`. Indexes held in memory keep the time they were fetched, so a listing answered from memory never makes the stored state look newer than its data.
- `refreshIfStale(metered)` reads again the repos of each signing key whose stored time is at least a day old, or, on a metered network, at least a week old. A failed repo is retried at the next run without reading the fresh ones again; repos that share its key are read with it, because a version is kept per key and a withdrawn one is only dropped when all of them answered. `SeriesUpdateJobService` calls it after `runBackgroundChecks`, with the app's metered rule (`isMediaNetworkMetered`). It returns each repo it could not read with the reason, as `add` and `restore` do, and `refreshExtensionHealth` reports each one to diagnostics, as it does a refresh that throws; neither changes the job's result. It is not in `BackgroundChecks.kt`. The Extensions page still reads the indexes again when it opens.
- The job stays scheduled for extensions alone: `anythingToCheck` (0250) also counts `ExtensionRepos.tracksUpdates()`, true while a repo is added and an extension that health covers is on the device, read again whenever the extensions or repos change. When the device's packages cannot be read it counts as true, so a passing failure does not cancel a pending job and restart its wait.
- `RepoListing.offers` holds every repo's copy of every package. The store keeps showing `extensions`, one copy per package; `missingExtensions` resolves on `offers`, so 0063's preference (the copy the device runs, then an update, then an installable copy, then another key) chooses across repos.

## Consequences

Amends 0221: opening Series, Library or Settings reads a small file and no repo index, and the update count can be up to a day old (a week on metered networks) unless the Extensions page was opened. When the series update interval is off the job is cancelled, so only the Extensions page refreshes health. A repo that stays unreachable keeps its last stored versions and is asked again, and reported, on every job run. Amends 0063: the store still lists a package two repos offer from the first, but the sheet sees every copy. Debug file extensions get no update count, as before.

## Applies to

- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionHealth.kt`: `ExtensionHealth`, `Record`, `Offer`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionCatalog.kt`: `available`, `updateCount`, `tracksUpdates`, `refreshIfStale`, `remember`, `Fetched`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/series/ExtensionRepos.kt`: `RepoListing`, `updateCount`, `tracksUpdates`, `refreshIfStale`
- `feature-series/src/main/kotlin/com/theoriacodex/app/series/MissingExtensions.kt`: `observeExtensionAlerts`, `missingExtensions`
- `app/src/main/java/com/theoriacodex/app/series/SeriesUpdateJobService.kt`: `refreshExtensionHealth`
- `app/src/main/java/com/theoriacodex/app/series/SeriesUpdateSchedule.kt`: `anythingToCheck`, `anyExtensionsToRefresh`
- `app/src/main/java/com/theoriacodex/app/extensions/ExtensionSourceHost.kt`: `HEALTH_FILE`

## Guarded by

- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/ExtensionHealthTest.kt`: `the update count compares the stored repo versions with the device and makes no request (ADR 0292)`, `stored health is refreshed after a day, on a metered network only after a week, and a failed refresh keeps the state and its age (ADR 0292)`, `a repo that fails while another answers keeps its stored versions and their age, and only its key is read again (ADR 0292)`, `a background refresh names every repo it could not read and why (ADR 0292)`, `updates are tracked once a repo is added and an installed or private extension is on the device (ADR 0292)`, `a health file that cannot be read counts no update until the next index read (ADR 0292)`, `every repo's copy of a package is offered while the store lists the first, and an update counts from a repo signed like the device's copy (ADR 0063, 0292)`
- `feature-series/src/test/kotlin/com/theoriacodex/app/series/MissingExtensionsTest.kt`: `a missing series goes to the repo copy the installed extension can update from, though the store lists another repo's copy (ADR 0063, 0292)`, `extension alerts add series missing their extension to extensions with an update, recount when extensions change, keep the last count when a read fails, and read no repo index (ADR 0221, 0292)`
- `app/src/test/java/com/theoriacodex/app/series/RefreshExtensionHealthTest.kt`: `the job reports each repo its refresh could not read, and a refresh that throws does not fail it (ADR 0292)`
- `app/src/test/java/com/theoriacodex/app/series/SeriesUpdateScheduleTest.kt`: `an installed extension with a repo alone keeps the check scheduled, also when the device's packages cannot be read (ADR 0292)`
- Left to prose: that the update job refreshes after its checks is read from the code; that Series, Library and Settings open without a repo request on a real network needs the owner's phone.
