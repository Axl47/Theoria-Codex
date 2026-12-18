# 0342. A spread is read and fetched as one screen

Status: Accepted

## Context

A spread ([0328](0328-spreads-pair-only-still-portrait-pages.md)) selects its first media index while showing two. Reporting the selection would leave a finished chapter one page short, and counting prefetch in media would leave the next spread half fetched and its shape unknown, so it would slide in paired and then split.

## Decision

Once every half of the selected unit has painted, the Viewer records the unit's last index against that selection (`ViewerReadSpread`). Both progress reports and the restart of a finished chapter use it, so splitting the pair afterwards never reports less. Prefetch counts distance in units and takes both halves, and a decode it makes ahead of the reader records the page's shape. Pages behind are never recorded: pairing runs from the first page, so a fact learned there would re-pair the screen being read.

## Consequences

`selectedMediaIndex` stays what turns and jumps move; `readThroughIndex` is what has been seen. The record is not persisted: after process death the selection stands.

## Applies to

- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerUiState.kt`: `readThroughIndex`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerPrefetchPlanner.kt`: `planAdjacentViewerPrefetch`, `viewerPrefetchAction`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerReadProgress.kt`: `ViewerReadReport`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerReadingMode.kt`: `entryMediaIndex`

## Guarded by

- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSpreadTest.kt`: `a pair counts as read once both pages have painted, and never reads shorter once split (ADR 0342)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSpreadTest.kt`: `a chapter left on a pair holding its last page restarts from the beginning (ADR 0342)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSpreadTest.kt`: `the next spread is fetched and decoded whole (ADR 0342)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerShapePrefetchTest.kt`: `a decoded prefetch records the page shape only when asked to (ADR 0342)`
