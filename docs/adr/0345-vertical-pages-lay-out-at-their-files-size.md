# 0345. A vertical page lays out at its file's size once the file is on disk, before it paints

Status: Accepted

## Context

A vertical-reader page that has not painted has no shape, so it borrowed the latest known shape or the post's (ADR 0179), and the column moved when it painted. Most pages a reader meets are already on the device before they paint: downloaded chapters, pages read before, and the six the reader prefetches ahead and three behind. Source metadata gives per-page sizes only on nhentai and Hitomi.

## Decision

- Each page's size is read from its file with a bounds-only decode (`readViewerImageSize`): a local file or content URI, or Coil's disk entry under the location's URL, which is the key Coil writes it under. A page not on disk, a file that cannot be read, and a file with an EXIF orientation have no size, the last because Coil may turn it and the column must never take a wrong shape.
- Each vertical gallery reads sizes for every page of its post once, nearest the page the reader is on or resuming to first, on the IO dispatcher (`VerticalPageSizes`). Each time the selection moves it reads the unknown pages in the prefetch window again, then once a second for ten seconds while the selection holds, because the prefetcher fetches those pages only after the move and nothing observes when it finishes. It reads only the page's own locations (renditions, original, mirrors), never the post's cover or preview, so a page whose original is on disk is sized while a lighter rendition is still downloading. A failed read is not reported: the renderer reports a file that cannot be decoded when it paints it.
- `VerticalPageShapes` holds one shape per page, by index: a painted picture's shape always wins, except where it differs from the shape held only by the rounding of its decode (1.5 px on one edge), a file's size counts only while nothing has painted, and a page with neither borrows the latest painted shape (else the post's) and keeps it until it learns its own (ADR 0179). The post's preview standing in for a page that failed is not that page's picture, so it does not set the page's shape. Shapes stay keyed by index, not by `ImageRef`, so a page whose URL recovery swaps keeps its shape while it reloads. A page whose size is known counts as sized for restoring and reporting the reader's place inside it (ADR 0192). The shapes start over when a gallery's remaining pages resolve, and a page whose file stayed the same does not paint again, so it reports its painted size to the new ones.
- A page not yet on disk still borrows; it learns its size within about a second of its file landing while it is in the prefetch window, or when it paints, whichever comes first.
- `buildViewerPageRequest` stays (ADR 0120): its decode bounds keep a tall strip inside the GPU's edge and 64 MiB whatever its layout, pages not yet on disk still lay out at a borrowed shape, and the prefetched bitmap must be the one the page shows.
- A page whose media declares its size (`ImageRef.width` and `height`, both or neither) lays out at it from its first frame, before any read, and the post's stored copy keeps it. The gallery seeds those sizes when it builds its shapes and again whenever its pages change, so a size that arrives with a later copy of the post is taken too. The rule follows the media, not the source: today nhentai pages and Hitomi files declare sizes, while Pixiv's `meta_pages`, and Mihon extension pages give none, so those pages are sized from disk; single-image posts (boorus, Iwara, KVS sites, Custom Sites) already lay out at the post's own size. A source's later copy of a page without a size keeps the stored size only while it names the same file.

## Consequences

A page that paints from a file the device already has no longer moves the column. That holds for a strip scaled to fit one bitmap too: a 720x40000 strip on a 1080 px screen decodes to 280x15534, whose own shape is about 80 px off the file's. The picture is stretched over that difference (`ContentScale.FillBounds`); a preview standing in for a failed page keeps its own shape. A page fetched only as it comes on screen, or that lands more than ten seconds after the reader stopped, still moves the column once.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerImageFile.kt`: `readViewerImageSize`, `readViewerImageFile`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerVerticalPageShapes.kt`: `VerticalPageShapes`, `VerticalPageSizes`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerVerticalGallery.kt`: `ViewerVerticalGallery`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerImageRenderer.kt`: `ViewerImageRenderer`
- `core-data/src/main/kotlin/com/theoriacodex/data/storage/PostStorageRecords.kt`: `ImageRefStorageRecord`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/PostMergePolicy.kt`: `mergeSparsePost`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/nhentai/NhentaiGalleryParser.kt`: `parseNhentaiGallery`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/hitomi/HitomiPostMapper.kt`: `HitomiPostMapper`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/ViewerImageSizeTest.kt`: `a local page's size is read from its file in every form the app names it (ADR 0345)`, `a downloaded page's size is read from the disk cache, and a page not downloaded has none (ADR 0345)`, `a rotated, unreadable or missing file has no size (ADR 0345)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/VerticalPageShapesTest.kt`: `a painted shape always wins, a file's size counts only before it, and unknown pages borrow the latest painted one (ADR 0345)`, `a painted picture whose shape is its file's but for rounding leaves the file's shape alone (ADR 0345)`, `a page first asked about while a composition is under way can be read inside it (ADR 0345)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerVerticalGalleryTest.kt`: `a page that has painted keeps its shape when the rest of its gallery resolves (ADR 0345)`, `a strip scaled to fit one bitmap paints edge to edge without changing its height (ADR 0345)`, `pages lay out at their files' sizes before painting, so painting moves nothing (ADR 0345)`, `a page whose file lands while the reader stays put is sized before it paints (ADR 0345)`, `a page whose media declares its size lays out at it from the first frame, with no file to read (ADR 0345)`
- `core-data/src/test/kotlin/com/theoriacodex/data/storage/PostStorageRecordsTest.kt`: `a page's size is stored when both edges are known, and absent in older files (ADR 0345)`, `a page without a size keeps the stored one only while it names the same file (ADR 0345)`
- `core-sources/src/test/kotlin/com/theoriacodex/sources/nhentai/NhentaiGalleryParserTest.kt`: `each page carries its own size, and a page without one has none (ADR 0345)`
- `core-sources/src/test/kotlin/com/theoriacodex/sources/hitomi/HitomiFacetHydrationSourceAdapterTest.kt`: `each page carries its own file's size (ADR 0345)`
- `app/src/androidTest/java/com/theoriacodex/app/journeys/ViewerPageSizeJourneyTest.kt`: `aPageKeepsItsPlaceWhilePagesAboveItPaint_adr_0345`
