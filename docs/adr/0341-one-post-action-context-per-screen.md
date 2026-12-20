# 0341. One post action context per screen for card hearts and hold menus

Status: Accepted

## Context

A post card's heart and its hold menu both like a post, and the menu also saves it. Each screen wired the two separately: the card heart came from a per-screen `onToggleLike` on `FeedCardEnvironment`, and the hold menu took optional `onToggleLike` and `onSaveToCodex` overrides that fell back to the shell's app-wide `PostMenuActions`. The two could disagree. On For You and Triage, the heart counted a like still being written, but the menu did not. A screen that forgot to pass its override got the app-wide like, which does not refresh the feed's More like this shelf. Search and For You also passed their save context (the applied query, `fromForYou`) as a whole replacement action.

## Decision

Each screen says once how a like and a save work there. Its destination wraps the screen in `ProvidePostActions`, passing the feed-aware like (`TheoriaShell.feedLikeAction`, or Recents' and live Codex detail's like that also refreshes their related shelf) and, where the save has context, the save. A missing argument keeps the app-wide action. `ProvidePostActions` provides a screen copy (`PostMenuActions.copy`) of `LocalPostMenuActions` built once per app-wide instance. It always calls the latest lambdas, so a parent recomposition doesn't replace the static local and doesn't recompose the subtree.

`rememberFeedCardEnvironment` reads the heart's action and the liked set from that context, and `PostActionSheet` reads Like, Liked and Save from it. Neither takes them as parameters any more. Where a screen hides the heart (Saved shelves and Codex detail without a live feed), it passes `showCardLike = false`, and its hold menu still offers Like. Stats cards show no heart and have no hold menu. Codex detail provides "Add to another Codex" as its save, around its own hold menu.

The app-wide liked set is the stored likes with `PostMutationViewModel`'s like targets applied (`rememberShownLikes`). On every tap, `PostMutationViewModel` records in `LikeTargets` the state the user asked for: the opposite of what that post shows now. It records this at once, before the write waits its turn. So every heart and menu changes at the tap, and a pending unlike reads as not liked everywhere. When its write commits, the target becomes what the write actually stored, which differs from the request only if the shown state was stale. It then lasts until the stored likes agree with it (`settleLikes`, fed from the same state the liked set reads, so a target never goes before the stored likes it waited for are on screen). It goes away early when its own write fails, which `PostMutationViewModel` reports as before. Five seconds after its write commits, it goes away even if the stored likes never agreed. A newer tap on the same post replaces it, and an older write's result no longer touches it. Because a target outlives its write until the stored likes catch up, the heart never shows its old state in between, whatever order the write's Room updates arrive in. Each card environment keeps its own copy of the set and updates it after composition, as before ([0216](0216-feed-cards-skip-parent-passes.md)): a tap both changes the set and recomposes the screens that read pending likes, and if the cards read the shared set directly, that one pass would recompose every card instead of the liked one.

Screens keep every post with a target, liked or unliked, on screen under Hide liked, saved or watched (`TheoriaShell.pendingLikePostIds`). An unlike's commit drops a related shelf seed's retention before the stored likes catch up, and the pending unlike holds the card until they do. Targets are kept per profile, and only the active profile's are applied and settled; a target left on another profile times out unseen. A target covers the tapped post only, so another site's copy of the same file on screen ([0125](0125-file-mirror-index.md)) follows its stored like and changes when the write lands, as it did before.

Recents and Triage have no other use for the browsing metadata, so they wait for it with `rememberLikesLoaded` before drawing cards; otherwise their hearts would draw empty and then fill. Codex detail and Saved used to show no likes for a moment while a profile switch was still reaching their own state. They now read the active profile's likes like every other screen.

The Viewer keeps its own `ViewerAction` like and save, which reach the same `PostMutationViewModel.like`. Its heart reads the same shown set (`ViewerScreenConfig.likedPostIds`), so it changes at the tap and agrees with the card it was opened from.

## Consequences

A new screen with cards or a hold menu gets the app-wide like by default. If its like must also refresh a feed's related shelf, it needs a `ProvidePostActions` at its destination. Inside one screen, a heart and a menu cannot drift apart again, because neither accepts its own action.

Likes are still written as toggles. If an older write fails while a newer tap on the same post waits, the newer write flips the stored state the other way from what that tap asked for, and the heart shows that stored state from the commit. That was also true before; writing the requested state instead of a toggle would remove it.

Moving the Viewer's like onto the same context would remove its separate action path. That needs its own change, because the Viewer's stream filtering follows each session's saved-and-liked policy.

## Applies to

- `ui-kit/src/main/kotlin/com/theoriacodex/app/ui/components/PostMenuActions.kt`: `ProvidePostActions`, `PostMenuActions`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/post/`: `LikeTargets`, `rememberShownLikes`, `PostMutationViewModel.like`, `PostMutationViewModel.settleLikes`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/ui/components/FeedPostCard.kt`: `rememberFeedCardEnvironment`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/ui/components/PostActionSheet.kt`: `PostActionSheet`
- `app/src/main/java/com/theoriacodex/app/ui/TheoriaApp.kt`: `rememberPostMenuActions`
- `app/src/main/java/com/theoriacodex/app/ui/routes/DestinationStateBoundaries.kt`: `rememberLikesLoaded`

## Guarded by

- `feed-kit/src/test/kotlin/com/theoriacodex/app/ui/components/PostActionContextTest.kt`: `the heart and the hold menu like through the screen's action and read one liked set (ADR 0341)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/ui/components/PostActionContextTest.kt`: `a screen keeps the app's save when it gives only a like, and its context survives new lambdas (ADR 0341)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/ui/components/PostActionContextTest.kt`: `a pending like fills the heart and the menu at the tap, and a failed write empties both and says so (ADR 0341)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/ui/components/PostActionContextTest.kt`: `a committed like or unlike keeps the heart and the menu on it until the stored likes catch up (ADR 0341)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/post/PostMutationViewModelTest.kt`: `a tapped like holds the state asked for from the tap until the stored likes agree (ADR 0341)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/post/PostMutationViewModelTest.kt`: `a second tap owns the post's target, a commit shows what was written, and an unconfirmed one times out (ADR 0341)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/ui/components/PostActionContextTest.kt`: `a pending unlike reads as not liked on the heart and the menu at once (ADR 0341)`
- `feature-search/src/test/kotlin/com/theoriacodex/app/search/SearchPostActionsTest.kt`: `a result's heart and its hold menu like and save through Search's one context and agree (ADR 0341)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouDeckScreenTest.kt`: `a grid card's heart and its hold menu like and save through For You's one context and agree (ADR 0341)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/creator/CreatorRelatedPostsScreenTest.kt`: `the creator page's heart and its hold menu like through one context and agree (ADR 0341)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexLikeControlsTest.kt`: `a live Codex's heart and its hold menu like through one context and agree (ADR 0341)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexLikeControlsTest.kt`: `a Codex without hearts keeps Like in the hold menu and saves to another Codex (ADR 0341)`
- Left to prose: which like each destination provides (`TheoriaHomeDestinations`, `TriageDestination`, `LibraryDestination`, `TheoriaNavDestinations`). `PostMenuJourneyTest` (also liking and unliking through the Viewer heart) and `ForYouPostActionsJourneyTest` exercise that wiring on a device.
