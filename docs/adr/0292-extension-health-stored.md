# 0292. Extension health is stored on the device and refreshed in the background, and a missing extension resolves across every repo's copy

Status: Accepted

## Context

The badge on the Settings gear ([0221](0221-series-settings-entry.md)) counted updates from the repo listing, so the first open of Series, Library or Settings after a cold start fetched every repo's index, up to 8 MiB each, metered networks included (#612). The listing also keeps one copy of each package, the first repo's ([0063](0063-extension-repos-and-install.md)), and the Missing extensions sheet resolved on that list: when two repos offered a package under different keys, the sheet offered the first repo's copy even though another repo had an update signed with the installed extension's key (#562).

## Decision

- `ExtensionHealth` keeps `extension_health.json` in no-backup storage: for each extension on the device that is an installed package or a private copy, the highest version code that a repo signed with that extension's key offers among the entries the host can run, with that key, and `checkedAtEpochMs`, the oldest fetch time of the indexes it was built from. A write goes to a `.new` file and is moved into place atomically; a missing or unreadable file reads as empty, and a failed write keeps the new state for the rest of the process.
- `ExtensionRepos.updateCount()` compares the stored versions with the packages on the device and makes no request. `observeExtensionAlerts` calls it where it called `available()`, so the badge still recounts on installs, removals and `changes`, and an installed update stops counting at once.
- Every `available()` merges what the answering repos offered. A repo that failed to answer leaves the stored value of each extension signed with its key as it was, a listing where every repo failed changes nothing, and a change to the stored versions signals `changes`. Indexes held in memory keep the time they were fetched, so a listing answered from memory never makes the stored state look newer than its data.
- `refreshIfStale(metered)` reads every index again when the stored state is at least a day old, or, on a metered network, at least a week old. `SeriesUpdateJobService` calls it after `runBackgroundChecks`, with the app's metered rule (`isMediaNetworkMetered`); a failure is reported on its own and never changes the job's result. It is not in `BackgroundChecks.kt`. The Extensions page still reads the indexes again when it opens.
- `RepoListing.offers` holds every repo's copy of every package. The store keeps showing `extensions`, one copy per package; `missingExtensions` resolves on `offers`, so 0063's preference (the copy the device runs, then an update, then an installable copy, then another key) chooses across repos.

## Consequences

Amends 0221: opening Series, Library or Settings reads a small file and no repo index, and the update count can be up to a day old (a week on metered networks) unless the Extensions page was opened. When the series update interval is off the job is cancelled, so only the Extensions page refreshes health. A repo that stays unreachable keeps its last stored versions. Amends 0063: the store still lists a package two repos offer from the first, but the sheet sees every copy. Debug file extensions get no update count, as before.

## Applies to

- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionHealth.kt`: `ExtensionHealth`, `Record`, `Offer`
- `extension-host/src/main/kotlin/com/theoriacodex/extensionhost/ExtensionCatalog.kt`: `available`, `updateCount`, `refreshIfStale`, `remember`, `Fetched`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/series/ExtensionRepos.kt`: `RepoListing`, `updateCount`, `refreshIfStale`
- `feature-series/src/main/kotlin/com/theoriacodex/app/series/MissingExtensions.kt`: `observeExtensionAlerts`, `missingExtensions`
- `app/src/main/java/com/theoriacodex/app/series/SeriesUpdateJobService.kt`: `refreshExtensionHealth`
- `app/src/main/java/com/theoriacodex/app/extensions/ExtensionSourceHost.kt`: `HEALTH_FILE`

## Guarded by

- `extension-host/src/test/kotlin/com/theoriacodex/extensionhost/ExtensionHealthTest.kt`: `the update count compares the stored repo versions with the device and makes no request (ADR 0292)`, `stored health is refreshed after a day, on a metered network only after a week, and a failed refresh keeps the state and its age (ADR 0292)`, `a health file that cannot be read counts no update until the next index read (ADR 0292)`, `every repo's copy of a package is offered while the store lists the first, and an update counts from a repo signed like the device's copy (ADR 0063, 0292)`
- `feature-series/src/test/kotlin/com/theoriacodex/app/series/MissingExtensionsTest.kt`: `a missing series goes to the repo copy the installed extension can update from, though the store lists another repo's copy (ADR 0063, 0292)`, `extension alerts add series missing their extension to extensions with an update, recount when extensions change, keep the last count when a read fails, and read no repo index (ADR 0221, 0292)`
- Left to prose: that the update job refreshes after its checks and reports a failure on its own is read from the code; that Series, Library and Settings open without a repo request on a real network needs the owner's phone.
