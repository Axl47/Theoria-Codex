# 0355. On a sideways phone, the For You card shows the whole picture beside its details

Status: Accepted

## Context

A sideways phone is about 411 dp tall. The For You bar, the card's title and its row of pills took so much of that height that the card became a wide strip, and it cropped most of any square or tall picture.

## Decision

- A window at least 600 dp wide and under 480 dp tall is a sideways phone (`windowIsSidewaysPhone`). Upright phones, large screens and a phone sharing its screen keep the stacked layout.
- There, the deck's card takes the full height on the left. A column beside it holds the profile and source chips, a trail's crumbs or the failed sources, the card's title and pills, and Undo, Filters and the menu. The pills wrap, and scroll with the title when they do not fit.
- The card keeps the picture's own shape inside it (`CardMediaFrame.Whole`), and media of unknown size is fitted into the whole card, so nothing is cropped. The Viewer opens from and closes to the picture, or to the card when the size is unknown.
- Turning the phone keeps the card's media node, so a playing video or animation carries on.
- The details belong to the column, not the card, so they stay put while the card is dragged and change once the card is decided. A decided card flies across the whole window, in front of the column.
- The For You grid and the Triage deck keep their layouts.

## Consequences

Whatever is added to the For You bar or under its card needs a place in both layouts: `ForYouScopeChips`, `ForYouDeckButtons` and `rememberForYouPills` are shared by the two. A new way to draw a feed card's media must follow `LocalCardMediaScale`, or it crops there.

## Applies to

- `ui-kit/src/main/kotlin/com/theoriacodex/app/ui/components/Windows.kt`: `windowIsSidewaysPhone`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/ForYouDeckScreen.kt`: `ForYouDeckScreen`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/ForYouCardDetails.kt`: `ForYouCardDetails`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/SearchResultCard.kt`: `CardMediaFrame`, `LocalCardMediaScale`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/triage/TriageDeckScreen.kt`: `TriageDeckScreen`

## Guarded by

- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouDeckScreenTest.kt`: `a sideways phone holds everything but the card in a column beside it (ADR 0355)`, `on a sideways phone a pill opens its trail in the column and the grid keeps its bar on top (ADR 0355)`, `a large screen keeps the pills under the card (ADR 0355)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/triage/TriageCardsTest.kt`: `a card beside its details fills the height and shows the whole picture at any shape (ADR 0355)`, `a picture of unknown size gets the whole card (ADR 0355)`, `turning the phone keeps the card's media, so it plays on (ADR 0355)`
