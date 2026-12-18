# 0341. One post action context per screen for card hearts and hold menus

Status: Accepted

## Context

A post card's heart and its hold menu both like a post, and the menu also saves it. Each screen wired the two separately: the card heart came from a per-screen `onToggleLike` on `FeedCardEnvironment`, and the hold menu took optional `onToggleLike` and `onSaveToCodex` overrides that fell back to the shell's app-wide `PostMenuActions`. The two could disagree. On For You and Triage, the heart counted a like still being written, but the menu did not. A screen that forgot to pass its override got the app-wide like, which does not refresh the feed's More like this shelf. Search and For You also passed their save context (the applied query, `fromForYou`) as a whole replacement action.

## Decision

Each screen says once how a like and a save work there. Its destination wraps the screen in `ProvidePostActions`, passing the feed-aware like (`TheoriaShell.feedLikeAction`, or Recents' and live Codex detail's like that also refreshes their related shelf) and, where the save has context, the save. A missing argument keeps the app-wide action. `ProvidePostActions` provides a screen copy of `LocalPostMenuActions` built once per app-wide instance. It always calls the latest lambdas, so a parent recomposition doesn't replace the static local and doesn't recompose the subtree.

`rememberFeedCardEnvironment` reads the heart's action and the liked set from that context, and `PostActionSheet` reads Like, Liked and Save from it. Neither takes them as parameters any more. Where a screen hides the heart (Saved shelves and Codex detail without a live feed, Stats), it passes `showCardLike = false`, and its hold menu still offers Like. Codex detail provides "Add to another Codex" as its save, around its own hold menu.

The app-wide liked set is `likedWithPending(stored likes, the active profile's pending likes)`: the symmetric difference, so a like being written reads as liked and an unlike being written reads as not liked, everywhere at once. Every heart and menu now changes at the tap. A failed write clears the pending set, so both fall back to the stored state, and `PostMutationViewModel` reports the failure as before. The set is a `derivedStateOf` that nothing writes during composition, so cards still recompose only when their own liked value changes ([0216](0216-feed-cards-skip-parent-passes.md)).

The Viewer keeps its own `ViewerAction` like and save.

## Consequences

A new screen with cards or a hold menu gets the app-wide like by default. If its like must also refresh a feed's related shelf, it needs a `ProvidePostActions` at its destination. Inside one screen, a heart and a menu cannot drift apart again, because neither accepts its own action.

When a write commits, the pending set clears before the stored likes arrive. If Room's update lands a frame after that, the heart can show its old state for one frame, as For You's did before.

Moving the Viewer onto the same context would remove its separate like path. That needs its own change, because the Viewer's liked set follows each session's saved-and-liked policy.

## Applies to

- `ui-kit/src/main/kotlin/com/theoriacodex/app/ui/components/PostMenuActions.kt`: `ProvidePostActions`, `PostMenuActions.forScreen`, `likedWithPending`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/ui/components/FeedPostCard.kt`: `rememberFeedCardEnvironment`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/ui/components/PostActionSheet.kt`: `PostActionSheet`
- `app/src/main/java/com/theoriacodex/app/ui/TheoriaApp.kt`: `rememberPostMenuActions`

## Guarded by

- `feed-kit/src/test/kotlin/com/theoriacodex/app/ui/components/PostActionContextTest.kt`: `the heart and the hold menu like through the screen's action and read one liked set (ADR 0341)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/ui/components/PostActionContextTest.kt`: `a screen keeps the app's save when it gives only a like, and its context survives new lambdas (ADR 0341)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/ui/components/PostActionContextTest.kt`: `a pending like fills the heart and the menu at the tap, and a failed write empties both and says so (ADR 0341)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/ui/components/PostActionContextTest.kt`: `a pending unlike reads as not liked on the heart and the menu at once (ADR 0341)`
- `feature-search/src/test/kotlin/com/theoriacodex/app/search/SearchPostActionsTest.kt`: `a result's heart and its hold menu like and save through Search's one context and agree (ADR 0341)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouDeckScreenTest.kt`: `a grid card's heart and its hold menu like and save through For You's one context and agree (ADR 0341)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/creator/CreatorRelatedPostsScreenTest.kt`: `the creator page's heart and its hold menu like through one context and agree (ADR 0341)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexLikeControlsTest.kt`: `a live Codex's heart and its hold menu like through one context and agree (ADR 0341)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexLikeControlsTest.kt`: `a Codex without hearts keeps Like in the hold menu and saves to another Codex (ADR 0341)`
- Left to prose: which like each destination provides (`TheoriaHomeDestinations`, `TriageDestination`, `LibraryDestination`, `TheoriaNavDestinations`). `PostMenuJourneyTest` and `ForYouPostActionsJourneyTest` exercise that wiring on a device.
