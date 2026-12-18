# 0345. A vertical page lays out at its file's size once the file is on disk, before it paints

Status: Accepted

## Context

A vertical-reader page that has not painted has no shape, so it borrowed the latest known shape or the post's (ADR 0179), and the column moved when it painted. Most pages a reader meets are already on the device before they paint: downloaded chapters, pages read before, and the six the reader prefetches ahead and three behind. Source metadata gives per-page sizes only on nhentai and Hitomi, and neither the domain model nor stored posts carry a size per page.

## Decision

- Each page's size is read from its file with a bounds-only decode (`readViewerImageSize`): a local file or content URI, or Coil's disk entry under the location's URL, which is the key Coil writes it under. A page not on disk, a file that cannot be read, and a file with an EXIF orientation have no size, the last because Coil may turn it and the column must never take a wrong shape.
- The gallery reads sizes for every page of the current post, nearest the selected page first, on the IO dispatcher, and again for the pages still unknown each time the selection moves, by which time the prefetcher has put the next pages on disk (`VerticalPageSizes`). It reads every page location the renderer could paint, the preview fallback excepted, so a page whose original is on disk is sized while a lighter rendition is still downloading.
- `VerticalPageShapes` holds one shape per page: a painted picture's shape always wins, a file's size counts only while nothing has painted, and a page with neither borrows the latest known shape and keeps it until it learns its own (ADR 0179). A page whose size is known counts as sized for restoring and reporting the reader's place inside it (ADR 0192).
- A page not yet on disk still borrows; it learns its size when the selection moves after its file lands, or when it paints, whichever comes first.
- `buildViewerPageRequest` stays (ADR 0120): its decode bounds keep a tall strip inside the GPU's edge and 64 MiB whatever its layout, pages not yet on disk still lay out at a borrowed shape, and the prefetched bitmap must be the one the page shows.
- Per-page sizes from nhentai and Hitomi are not wired: their pages are sized from disk like every other source's, and carrying them would add fields to `ImageRef` and to stored posts for two sources.

## Consequences

A page that paints from a file the device already has no longer moves the column. A strip scaled to fit one bitmap still paints at a shape rounded from its file's, moving the column by at most a fraction of a percent of that page. A page fetched only as it comes on screen still moves the column once.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerImageFile.kt`: `readViewerImageSize`, `readViewerImageFile`, `uprightImage`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerVerticalPageShapes.kt`: `VerticalPageShapes`, `VerticalPageSizes`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerVerticalGallery.kt`: `ViewerVerticalGallery`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/ViewerImageSizeTest.kt`: `a local page's size is read from its file in every form the app names it`, `a downloaded page's size is read from the disk cache, and a page not downloaded has none`, `a rotated, unreadable or missing file has no size`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/VerticalPageShapesTest.kt`: `a painted shape always wins, a file's size counts only before it, and unknown pages borrow the latest (ADR 0345)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerVerticalGalleryTest.kt`: `pages lay out at their files' sizes before painting, so painting moves nothing (ADR 0345)`
- `app/src/androidTest/java/com/theoriacodex/app/journeys/ViewerPageSizeJourneyTest.kt`: `aPageKeepsItsPlaceWhilePagesAboveItPaint_adr_0345`
