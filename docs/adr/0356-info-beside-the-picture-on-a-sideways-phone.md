# 0356. On a sideways phone, Info is a panel beside the picture

Status: Accepted

## Context

A sideways phone is about 411 dp tall, so the Info sheet covered the whole picture and showed little of itself. Large screens already open Info as a panel at the right, over a dimmed Viewer.

## Decision

- A sideways phone (`windowIsSidewaysPhone`, [0355](0355-for-you-card-beside-its-details-on-a-sideways-phone.md)) opens Info in the same 400 dp panel as large screens. There, it is not dimmed, and its close button sits in the header row, which leaves more height for actions and tags.
- While the panel is open, the Viewer's content is inset by the panel's width, so the whole picture stays visible beside it. The vertical reader is not inset: a narrower strip would lose the reading place.
- Back, the close button and a tap on the picture close it. The picture takes no other gestures while Info is open, as on large screens.
- While the tag filter's keyboard is open on a sideways phone, the filter goes to the top and the search row hides, because about 150 dp is left and matching tags matter more. A pending source switch still shows its question. The move to the top is requested for the next layout (`requestScrollToItem`): `scrollToItem` lays the list out at once, which put the previous text back into the field and lost letters typed quickly.
- Turning the phone swaps the panel for the sheet and keeps Info open. The tag section's state is held above both, so a typed filter, the collapsed groups, the OR group being filled and a pending source switch survive the swap.

## Consequences

Anything that must outlive a turn belongs above `AdaptiveViewerInfo`, because its content is rebuilt when the panel and the sheet swap.

## Applies to

- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/AdaptiveViewerInfo.kt`: `AdaptiveViewerInfo`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerScreen.kt`: `besideInfoPanel`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/tags/PostTagActionSection.kt`: `PostTagSectionState`

## Guarded by

- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerInfoPanelTest.kt`: `on a sideways phone Info is an undimmed panel at the right, closed by its button (ADR 0356)`, `the picture moves beside an open Info on a sideways phone and back when it closes (ADR 0356)`, `the vertical reader keeps its width under an open Info, so its place holds (ADR 0356)`, `turning the phone keeps what is typed in the tag filter of an open Info (ADR 0356)`, `typing in the tag filter on a sideways phone shows matching tags instead of the search row (ADR 0356)`, `letters typed while the filter moves to the top on a sideways phone are all kept (ADR 0356)`
