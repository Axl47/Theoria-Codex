# 0313. A page scaled to fit one bitmap decodes the part on screen again, over the scaled picture

Status: Accepted

## Context

A vertical-reader page is one bitmap, bounded by the GPU's largest texture edge and 64 MiB (ADR 0120), so a very tall strip is scaled down and reads blurry, and a picture wider than the screen stays soft when zoomed. Coil 2.7 cannot decode a region.

## Decision

- The scaled picture stays as it is: same request, memory-cache entry, prefetch and return to the card. `ViewerSharpLayer` draws one decoded window over it, so nothing is ever blank while a decode runs. Failure at any step leaves the scaled picture and never touches page readiness, shape or recovery.
- A window is wanted only where it shows more than the painted bitmap has (`viewerNeedsSharpWindow`), which covers both a scaled-down strip and a zoomed wide picture.
- `viewerSharpWindow` holds the viewport plus half a viewport each way and keeps it until the screen comes within a quarter viewport of an edge or the sample level changes. It is one region, not a grid of tiles: a JPEG or PNG region decode reads every row above it, so several deep tiles repeat that work.
- A window decodes to at most 48 MiB of pixels; past that the sample doubles, giving up sharpness rather than memory. While drawn, the GPU holds a second copy. A 16-bit PNG decodes at twice the size.
- `ViewerRegionImage` reads the file the picture was painted from: Coil's disk entry, opened while its snapshot is held, or a local file. The open descriptor keeps reading after the entry is evicted or replaced. A missing entry means no window, not another download.
- Windows decode as ordinary `ARGB_8888` bitmaps with `prepareToDraw`. The region decoder reads through a failed hardware upload into a native crash that Kotlin cannot catch.
- A file with an EXIF orientation gets no window: the region decoder ignores it.
- The window is stretched into the rectangle the scaled picture fills, so both put a source row on the same screen row. The box keeps the scaled picture's rounded shape, which can differ from the source by a fraction of a percent; correcting it after the first paint would move a reader who is already deep in the page.
- Only a picture Coil reports as sampled gets a window. An unsampled one already holds every source pixel.
- A page keeps its load, and with it the picture a window decodes from, while its file stays the same (`ViewerMediaState.displayLocation`). A refresh that only adds details, such as a size, paints nothing again, so nothing would report that picture a second time.
- `ViewerSharpWindows` owns every decoded window: the one shown, and one that finishes decoding after its page stopped wanting it. Each is recycled at once. Left to the garbage collector, a fling over a strip held about 140 MB more graphics memory on a Galaxy S24+.
- A decode that fails stops windows for that page until it is composed or brought to the foreground again, so an image that cannot be decoded in parts is not retried on every frame.
- Windows exist only while the Viewer is started, so backgrounding or covering it releases them.
- Only the current post's pages decode, on two threads shared by all pages, and the decoder is recycled by the effect that opened it.
- AVIF and progressive JPEG get windows too. On a Galaxy S24+ a window of an 800x40000 progressive JPEG took about 150 ms against 30 ms for a baseline one, and about 100 MB of native memory while it ran, because each window reads the whole file.

## Consequences

Scrolling faster than a decode shows the scaled picture until the window arrives. Paged reading is unchanged.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerSharpWindow.kt`: `ViewerRegionImage`, `viewerSharpWindow`, `viewerNeedsSharpWindow`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerSharpLayer.kt`: `ViewerSharpLayer`, `ViewerSharpWindows`, `viewerSharpSource`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerVerticalGallery.kt`: `VerticalGalleryPage`

## Guarded by

- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerVerticalGalleryTest.kt`: `a strip stays sharp when a refresh changes only its page's details (ADR 0313)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSharpWindowsTest.kt`: `every decoded window is released once, whatever replaces or cancels it (ADR 0313)`, `a window that fails to decode ends the follow and keeps nothing (ADR 0313)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSharpWindowTest.kt`: `scrolling, zooming and slow decodes keep what is shown inside the window and the budget (ADR 0313)`, `an open image still decodes after the cache drops its file (ADR 0313)`, `a downloaded image is read from the disk cache and outlives its eviction (ADR 0313)`, `a rotated, unreadable or missing image gets no window (ADR 0313)`
- `app/src/androidTest/java/com/theoriacodex/app/journeys/ViewerTallStripJourneyTest.kt`: `aStripTooTallForOneBitmapStaysSharpWhileScrolledAndAfterLeavingMidDecode_adr_0313`
