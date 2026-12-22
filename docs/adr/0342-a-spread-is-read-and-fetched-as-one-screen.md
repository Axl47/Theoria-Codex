# 0342. A spread is read and fetched as one screen

Status: Accepted

## Context

A spread ([0328](0328-spreads-pair-only-still-portrait-pages.md)) selects its first media index while showing two. Reporting the selection would leave a finished chapter one page short, and counting prefetch in media would leave the next spread half fetched and its shape unknown, so it would slide in paired and then split.

## Decision

Once every half of the selected unit has painted, the Viewer records the unit's last index against that selection (`ViewerReadThrough`), and drops the record when the selection moves. Both progress reports, the restart of a finished chapter and an automatic advance ([0259](0259-viewer-channel-advance-rules.md)) use it, so splitting the pair afterwards never reports less. Prefetch counts distance in units and takes both halves, and a decode it makes records the page's shape if that page is still ahead of the reader when it finishes. Pages behind are never recorded: pairing runs from the first page, so a fact learned there would re-pair the screen being read.

## Consequences

`selectedMediaIndex` stays what turns and jumps move; `readThroughIndex` is what has been seen. The record is not persisted: an in-session restore opens on the selection, while the saved reading position is the last page seen, so a reopen from the library can land on a pair's second page. A page decoded by prefetch before spreads applied is not recorded again, so the first spread after a rotation may split once shown. A slideshow that is in portrait on the first page of a pair seen whole in landscape, because the phone was turned, goes on from after the pair.

## Applies to

- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerUiState.kt`: `readThroughIndex`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerPrefetchPlanner.kt`: `planAdjacentViewerPrefetch`, `viewerPrefetchAction`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerReadProgress.kt`: `ViewerReadReport`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerReadingMode.kt`: `entryMediaIndex`

## Guarded by

- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSpreadTest.kt`: `a pair counts as read once both pages have painted, and never reads shorter once split (ADR 0342)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSpreadTest.kt`: `a chapter left on a pair holding its last page restarts from the beginning (ADR 0342)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSpreadTest.kt`: `the next spread is fetched and decoded whole (ADR 0342)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerShapePrefetchTest.kt`: `a prefetch records a page shape only when asked to, and only ahead of the reader (ADR 0342)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSpreadTest.kt`: `moving off a read pair drops its record (ADR 0342)`
