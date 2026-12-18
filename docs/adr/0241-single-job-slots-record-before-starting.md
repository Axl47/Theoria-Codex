# 0241. A single-job slot records its job before starting it, whether it skips or replaces

Status: Accepted

## Context

Several owners keep one job in a field: either they skip a launch while that job runs, or they cancel it and start a new one. The obvious shape, `field = scope.launch { ... }`, assigns the field only after `launch` returns. On an immediate dispatcher (`Dispatchers.Main.immediate`, or an undispatched start) the body runs in place before that assignment, so code it calls that checks or cancels the field sees the job before it, not this one: a skip guard starts a second job, and a later cancel misses the running one, which then publishes a stale answer.

## Decision

- `SoleJob` owns such a slot. `launchIfIdle` skips while the recorded job is busy; `launchReplacing` cancels the recorded job, records the new one and only then starts it, so the replaced job is cancelled before the new body runs and a replaced job that had not started never runs. `cancel` cancels the recorded job, and a job that completed, failed or was cancelled leaves the slot free.
- `launchRecorded` is the shared rule for owners that keep jobs elsewhere: it hands the job to `record` before its body runs. A dispatched launch is created lazily, recorded, then started; an undispatched one records itself as the first step of its body, which still runs in place before `launchRecorded` returns. The Viewer's keyed session jobs (`launchSessionJob`) use it, since their prefetches must start undispatched to join the current admission batch and the map's keys are read as the set of live work.
- Skipping slots: Search restoration, Custom Sites' test-all, each open site check, and the feed scroll-settle signal. Replacing slots: a paged series listing, the shell's opening link and the Viewer's trail fork, which now tells a replaced fork by its cancellation instead of by comparing job identity.
- The write-behind state cell keeps its own `scheduled` field. Its slot must free once the delay ends, before the flush reads the latest value, and both happen under the cell's mutex; a `SoleJob` stays busy through the flush and has its own lock, so a write landing as the flush starts could be left unscheduled. Every `schedule` call holds that mutex and the body takes it before clearing the field, so the assignment after `launch` cannot be overtaken.

## Consequences

A new one-job owner uses `SoleJob` (or `launchRecorded` for keyed work) instead of a hand-written field. A slot that must free before its job finishes, like the write-behind cell, still needs its own guard.

## Applies to

- `core-domain/src/main/kotlin/com/theoriacodex/domain/coroutines/SoleJob.kt`: `SoleJob`, `launchIfIdle`, `launchReplacing`, `launchRecorded`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerSessionJobs.kt`: `launchSessionJob`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerTrailForks.kt`: `open`
- `feature-series/src/main/kotlin/com/theoriacodex/app/series/PagedListing.kt`: `load`
- `feature-series/src/main/kotlin/com/theoriacodex/app/series/SeriesFilters.kt`: `load`
- `feature-search/src/main/kotlin/com/theoriacodex/app/search/SearchViewModel.kt`: `restoring`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/sites/CustomSitesViewModel.kt`: `testingAll`
- `media-kit/src/main/kotlin/com/theoriacodex/app/source/SiteChecks.kt`: `OpenSiteCheck.job`
- `ui-kit/src/main/kotlin/com/theoriacodex/app/ui/components/FeedFilters.kt`: `FeedScrollSignal`
- `core-data/src/main/kotlin/com/theoriacodex/data/storage/StateCell.kt`: `scheduled`, `scheduledFlush`

## Guarded by

- `core-domain/src/test/kotlin/com/theoriacodex/domain/coroutines/SoleJobTest.kt`: `a replacing launch from inside the running job before it first suspends cancels that job, and only the newest finishes (ADR 0241)`, `an undispatched recorded launch records its job before its body runs, in place (ADR 0241)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTrailForksTest.kt`: `a fork opened from inside a fork that runs in place owns the chip, and the replaced one leaves it alone (ADR 0241)`
- Left to prose: the write-behind cell's slot stays hand-written because it frees under the cell's mutex before the flush reads; only review keeps it so.
