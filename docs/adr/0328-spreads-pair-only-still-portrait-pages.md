# 0328. A spread pairs only still portrait pages, and holds its pairing through a swipe

Status: Accepted

## Context

In landscape a portrait page leaves wide bars, and double-page art is split over two turns. A page's shape and whether it animates are only known once it has decoded, so a pairing made from guesses has to change under the reader.

## Decision

A media pager page is a unit of one media index or two. Two neighbouring images pair when neither is known to be wide or animated; a page not yet decoded counts as portrait and still. A page that has failed to load stays single for as long as the Viewer is open, so a retry cannot flip the layout. The pairing in use when a swipe starts is kept until it settles. The reducer still selects a media index: a turn forward selects the unit's first page and a turn back its last, so a pair that splits after the turn keeps the page next to where the reader came from. Spreads apply in landscape, horizontal reading only.

## Consequences

Parity depends on which shapes are known, so a chapter resumed in the middle can pair differently from one read from the start. Code holding a media index converts it through `ViewerUnits`.

## Applies to

- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerUnits.kt`: `ViewerUnits`, `viewerUnits`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerSpreadPage.kt`: `ViewerPageImages`

## Guarded by

- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSpreadTest.kt`: `turning back onto a pair that then splits keeps the page next to where the reader came from (ADR 0328)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerSpreadTest.kt`: `a swipe moves by a pair, the wide page stays alone and the label names the pair (ADR 0328)`
