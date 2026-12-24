# 0328. A spread pairs only still portrait pages, and holds its pairing through a swipe

Status: Accepted

## Context

In landscape a portrait page leaves wide bars, and double-page art is split over two turns. A page's shape and whether it animates are only known once it has decoded, so a pairing made from guesses has to change under the reader.

## Decision

A media pager page is a unit of one media index or two. Two neighbouring images pair when neither is known to be wide or animated; a page not yet decoded counts as portrait and still. A page that has failed to load stays single for as long as the Viewer is open, so a retry cannot flip the layout. Its shape and that it failed are facts on `ViewerMediaState`, keyed by post and index, so a refreshed address keeps them. A cover or preview standing in for pages not yet resolved passes nothing on, unless the real page is the same file. The pairing in use when a swipe starts is kept until it settles. The reducer still selects a media index: a turn forward selects the unit's first page and a turn back its last, so a pair that splits after the turn keeps the page next to where the reader came from. Spreads apply in landscape, horizontal reading only, and the page overview offers the layout there where two images sit side by side, saved on the series, or for any other gallery beside its reading mode without choosing one.

## Consequences

Parity depends on which shapes are known, so a chapter resumed in the middle can pair differently from one read from the start. Code holding a media index converts it through `ViewerUnits`.

## Applies to

- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerUnits.kt`: `ViewerUnits`, `viewerUnits`, `spreadsApply`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerScreen.kt`: `pageLayoutChoice`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/GalleryReadingModeRepository.kt`: `decodeGalleryReadingModes`, `setLayout`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerSpreadPage.kt`: `ViewerPageImages`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/state/ViewerStateReducer.kt`: `withPageFacts`

## Guarded by

- `core-data/src/test/kotlin/com/theoriacodex/data/repository/GalleryReadingModeRepositoryTest.kt`: `a page layout is kept beside the reading mode without setting one (ADR 0328)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSpreadTest.kt`: `turning back onto a pair that then splits keeps the page next to where the reader came from (ADR 0328)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSpreadTest.kt`: `a swipe moves by a pair, the wide page stays alone and the label names the pair (ADR 0328)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSpreadTest.kt`: `the label names the pair on the first frame, before the pager is registered (ADR 0328)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSpreadTest.kt`: `pages stay paired under the finger until the turn ends (ADR 0328)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSpreadTest.kt`: `a page that has failed stays single after a retry and a refreshed address (ADR 0328)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSpreadTest.kt`: `a cover standing in for a gallery passes no facts to the real first page (ADR 0328)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSpreadTest.kt`: `a series read in landscape offers the page layout in its overview (ADR 0328)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSpreadTest.kt`: `a gallery outside a series offers the page layout too (ADR 0328)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSpreadTest.kt`: `vertical reading offers no page layout (ADR 0328)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSpreadTest.kt`: `a chapter of one page offers no page layout (ADR 0328)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSpreadTest.kt`: `portrait keeps a saved spread single and offers no layout (ADR 0328)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSpreadTest.kt`: `a gallery with no two images side by side offers no page layout (ADR 0328)`
