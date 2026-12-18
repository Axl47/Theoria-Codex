# 0327. A linked creator's feed is in date order

Status: Accepted

## Context

A linked group's page fetches one page from every supported member at a time
([0251](0251-linked-creators-are-local-aliases.md)). Interleaving those pages round-robin put one member's newest
posts beside another member's oldest whenever the members post at different rates, so the page read in no order.
Sorting each batch alone is not enough: a member that still has pages left may hold posts newer than another
member's oldest post in the batch.

## Decision

`releaseByDate` merges a loaded batch with the posts held back from earlier batches and shows only the posts at or
after the floor, newest first. Each member's reach is the oldest dated post it has supplied since the last refresh
(`MergedCreatorPage.suppliers`, kept in `CreatorUiState.suppliers`), and the floor is the newest reach among the
members that still have pages; a member that still pages but has sent nothing yet holds back every dated post. A
member that sends an empty page keeps its earlier reach, so a source that lists a creator's uploads newest first
can never send a post above one already shown. While posts are held the page is not empty. Older posts wait in
`CreatorUiState.heldPosts`; when no member still pages, or every member that still pages has sent only undated
posts, everything held is shown. Undated
posts are shown at once, after the dated ones of their batch. A refresh, opening the page and a failure that
clears the results drop the held posts. Equal dates keep the order the members' pages arrived in. A member whose
reach is already below the floor is not asked for its next page (`membersBelowFloor`, passed as
`CreatorEffect.LoadPage.resting`): its cursor stays as it was until the others reach back that far, since every
post it could send now would only be held. If the members asked all fail while others rest, the page still loads:
the failed members drop out of the cursor as in any partial failure, so the resting members page again.

## Consequences

The feed reads newest first across members, as long as each source lists a creator's uploads newest first. A
source that lists them in another order loses nothing: its posts only show sooner or later than their dates. A
batch can show fewer posts than it loaded, and the grid then asks for the next page sooner. A member that fails
drops out of the cursor and so stops holding posts back.

## Applies to

- `app-logic/src/main/kotlin/com/theoriacodex/app/creator/MergedCreatorPaging.kt`: `releaseByDate`, `DatedRelease`, `membersBelowFloor`, `loadMergedCreatorPage`
- `app-logic/src/main/kotlin/com/theoriacodex/app/creator/state/CreatorStateContract.kt`: `CreatorUiState.heldPosts`, `pageLoaded`

## Guarded by

- `app-logic/src/test/kotlin/com/theoriacodex/app/creator/MergedCreatorPagingTest.kt`: `a linked group's feed stays newest first across pages and ends with every post once (ADR 0327)`, `a linked member already below the date floor keeps its place without fetching until the others reach it (ADR 0327)`, `a member that fails while the others wait below the floor drops out and lets them show (ADR 0327)`
- Left to prose: the emulator journey `CreatorLinkJourneyTest.aLinkedGroupOpensOnItsNewestPostWhicheverProfilePostedIt` runs only after merge to `main`.
