# Feeds and Search

How listed posts become a grid that plays: paging and merging provider pages, the filter pipeline every grid
shares, the cards and when they start their players, and Search (the draft, live runs, settlement, the composer
and suggestions), with the Triage deck, card lift and tag sheets that act on a grid. Bytes, caches and player
pools are [media.md](media.md); the paged Viewer is [viewer.md](viewer.md).

## Owns

- Feed paging and merging: page demand, each source's continuation token, the merged post list (`FeedPageDemand`,
  `FeedCursor`).
- Which posts are the same post: dedup by ID, MD5 and picture hash, and the cross-site copy index (`FeedCards`,
  `FileMirrorIndex`, `PreviewPictureHasher`).
- The pipeline every grid runs: duration reveal, mark and visibility filters, related shelves, and the state it
  keeps while the Viewer covers the feed (`rememberFeedView`, `FeedRetainedState`).
- Feed cards: visibility, motion, and when a card leases a player and gives it back (`SearchResultCard`,
  `FeedCardGate`, `FeedMotion`, `FeedViewport`).
- Search: the draft, live runs, settlement, history, scroll restoration, notices and recovery
  (`SearchViewModel`), and its provider access and Unified fan-out (`SearchCoordinator`).
- The composer sheet, the omnibox, and tag suggestions and their store (`FileBackedTagSuggestionStore`).
- The Triage deck, card lift and post tag sheets (`TriageDeck`, `LiftController`, `PostTagEditor`).
- Not owned: source adapters ([sources.md](sources.md)); Codices, likes and saved searches ([library.md](library.md));
  For You ([discovery.md](discovery.md)); navigation ([shell.md](shell.md)); stored formats ([persistence.md](persistence.md)).

## Flow

A feed:

1. A route owner asks for pages as the grid nears its end (`FeedPageDemand`, `FeedCursor`), and each page merges
   in accepted order (`FeedCards`).
2. `rememberFeedView` reveals posts whose length is decided (`DurationReveal`), filters off the main thread while
   the previous list stays up (`rememberCarriedFilter`), and inserts related shelves.
3. `AdaptivePostGrid` lays out cards inside a feed viewport and a motion scope (`ProvideFeedMotion`), and publishes the
   visible and upcoming videos for prefetch (`FeedVideoWindow`, [media.md](media.md)).
4. A card that is placed, inside its feed and inside the window is visible; once active it passes `FeedCardGate`
   and leases a pooled player ([media.md](media.md)).

A search:

1. A committed edit (a tag added, a source or filter changed) updates the draft through `SearchDraftReducer`, and
   `LiveSearchScheduler` runs it after a pause. Typing alone runs nothing.
2. `SearchViewModel` drops the stale request and asks `SearchCoordinator`; across sources, `UnifiedSearchOrchestrator`
   shapes terms per source, publishes first answers and appends later ones below, copies included; the feed folds them (`FeedCards`).
3. `SearchStateReducer` admits only the in-flight request's answer; results on screen stay until it replaces them.
4. Closing the composer or filter sheet, opening a post or first scrolling the results settles the search
   (`SearchSettlement`): it enters history (`SearchQueryHistory`) and Recents.

A Triage deck:

1. Triage in the filter sheet applies Search's pending filters (`settledTriage`), then hands the deck what the grid
   showed (`TriageSeed`, `TriageHandOffViewModel`, `triageFeed`).
2. A swipe moves the card at once (`TriageDeck.decide`); its write runs afterwards, in order.

## Invariants

### Identity, paging and merging

- A file or picture shows once: posts dedup by ID, then MD5, then a picture hash within 4 bits, which never folds a
  gallery; a match hides a post, never deletes one. [0006](../adr/0006-post-identity-and-dedup.md)
- Merging keeps accepted order: new IDs append, fresher payloads replace in place, and a new ID whose file the feed
  already shows from another site is left out. [0069](../adr/0069-feed-paging.md)
- A picture hash comes from the card's own still preview within one shared listing wait, which skips galleries that
  list several pages; a late hash never reaches the listing that missed it, so no card on screen collapses. [0111](../adr/0111-picture-hashing.md)
- Copies across sites are grouped in memory from hashes learned this session, never by a gallery's picture, and
  never persisted; listed posts are bounded, library and history posts stay for the session. [0125](../adr/0125-file-mirror-index.md)
- Automatic draining stops at a page bound; a saved place loads past it until the place is present or the source
  runs out. [0069](../adr/0069-feed-paging.md)
- A page request is acknowledged only by its route owner's settled generation, never by repeated viewport
  callbacks. A failed page stops scrolling from asking again until a later page completes. [0069](../adr/0069-feed-paging.md)

### Unified search

- Provider calls parse pages off the main thread; first answers publish early and later sources append below, so
  cards on screen never move. [0011](../adr/0011-unified-search-orchestration.md)
- A term-capped source gets only the leading terms; a source without server-side grouping gets one request per
  alternative of the smallest "or" group, matched and merged locally. [0011](../adr/0011-unified-search-orchestration.md)
- Similar without related posts searches a post's two rarest telling tags. [0344](../adr/0344-similar-searches-rare-tags.md)
- Out-of-range posts and an Animated search's stills drop before merging, and posts whose details cannot be parsed
  drop during hydration, so unverified tags never reach local filters. [0011](../adr/0011-unified-search-orchestration.md)
- `SearchCoordinator` owns provider access, durable writes and bounded caches, never route jobs, queries, results or
  UI state; overlapping resolves of one post share one request. [0128](../adr/0128-search-service-rules.md)

### Search runs

- Only committed edits schedule a run: 600 ms for one source, 900 ms for several; a newer edit restarts the wait
  and cancels the request in flight. [0139](../adr/0139-search-live-run-and-settlement.md)
- `SearchViewModel` is the one boundary that schedules route work, publishes render state and emits one-shot
  effects. [0139](../adr/0139-search-live-run-and-settlement.md)
- A search is its query and source scope (`searchExecutionKey`); an answer is admitted only with the in-flight
  request's id and key. [0080](../adr/0080-search-execution-and-cache.md)
- Results on screen stay until the next search's results replace them, any failure above them; their
  continuation is stored with them, so a failed page, a failed refresh or a cancelled search leaves them paging on. [0082](../adr/0082-search-request-lifecycle.md) [0140](../adr/0140-search-results-notices-and-recovery.md)
- History holds settled searches only; one replaced before it settles leaves no trace.
  [0081](../adr/0081-search-history-and-scroll-restoration.md) [0139](../adr/0139-search-live-run-and-settlement.md)
- A search asked for or a tag picked outside Search waits for restoration, since restoration replaces the draft.
  [0139](../adr/0139-search-live-run-and-settlement.md)
- A deliberate drag, opening a post, Reset or tab reselect closes the open restore request; the grid is the user's from
  then on. [0081](../adr/0081-search-history-and-scroll-restoration.md)
- A cached first page holding the saved anchor opens there at first layout; otherwise posts on screen play and a jump
  follows once the anchor loads. A refresh never repeats a jump; one replacing an unscrolled cached page, or shown posts while the grid is at the top, returns to the top. [0082](../adr/0082-search-request-lifecycle.md)
  [0081](../adr/0081-search-history-and-scroll-restoration.md)
  [0269](../adr/0269-cold-start-first-screen-video-prefetch-and-head-adoption.md)
- The saved anchor is written only for a restored grid with no open request, from the canonical projection, so
  layout and restoration never overwrite it. [0081](../adr/0081-search-history-and-scroll-restoration.md)

### Draft, composer and suggestions

- Unified keeps only terms every source understands; an edit that would lose terms says exactly what it loses
  first. [0079](../adr/0079-search-draft-rules.md) [0126](../adr/0126-post-tag-sheet-editing.md)
- An alternative group holds one tag type; the composer offers only suggestions the draft would accept and says
  how many it hid. [0138](../adr/0138-search-composer-tag-editing.md)
- Composer removal Undo stands only while the draft equals its before or after snapshot.
  [0138](../adr/0138-search-composer-tag-editing.md)
- The composer is an undimmed sheet: results stay readable and keep updating while it owns the keyboard and Back.
  [0137](../adr/0137-search-composer-sheet-and-bar-gestures.md)
- Suggestions interleave providers one relevance band at a time; the first omnibox match lands in the rows above
  the keyboard (`placeOmniboxMatches`). [0083](../adr/0083-search-suggestions-and-omnibox.md)
- The tag store survives a damaged file, a bad seed entry and failed writes; a failed write stays pending for the
  next flush. [0141](../adr/0141-tag-suggestion-store.md)
- Trending refresh time is stamped when a fetch starts and persisted, so a failed fetch is not repeated on every
  cold start. [0141](../adr/0141-tag-suggestion-store.md)

### Filters

- Date, length and animated filters run on the device, with one animated rule for every source; an unknown length
  stays hidden. [0084](../adr/0084-search-visibility-filters.md)
- Visibility filters follow the applied search, not the draft. [0140](../adr/0140-search-results-notices-and-recovery.md)
- A length filter reveals append-only: a post decided late joins below what is showing.
  [0068](../adr/0068-duration-filter.md)
- Refiltering keeps the previous list on screen; each filter keeps or drops a post on its own and compares by
  value, so equality detects change. [0124](../adr/0124-feed-pipeline-and-grid.md)

### Cards and autoplay

- Every visible animated or video card autoplays, asking again when its load fails for a reason that can pass ([0301](../adr/0301-feed-card-decoder-retry.md)), except a Pixiv animation whose frame list waits out a rate limit ([0112](../adr/0112-pixiv-ugoira-playback.md)). Media is visible while placed and partly inside both its feed
  viewport and the window. [0216](../adr/0216-feed-cards-skip-parent-passes.md) [0266](../adr/0266-feed-cards-attach-in-one-pass-and-recycle-when-unplaced.md)
- Card video uses TextureView, not SurfaceView. [0307](../adr/0307-feed-cards-stay-on-textureview.md)
- While a card's video plays in a feed that stands still, the window asks for 60 Hz until any input or another window takes focus. [0317](../adr/0317-standing-feed-asks-for-60-hz.md)
- A card starts at once when the feed stands still; while any enclosing container scrolls, and two frames after,
  it waits up to 180 ms. [0262](../adr/0262-feed-players-start-at-once-when-the-feed-stands-still.md)
- One gate decides video leases, animated upgrades and card Ugoira, and starts nothing while a closing Viewer's
  media settles. [0262](../adr/0262-feed-players-start-at-once-when-the-feed-stands-still.md)
- A card scrolled fully off screen returns its player to the pool at once, dropping a buffering video's download ([0270](../adr/0270-feed-video-connection-reuse-and-idle-chunk-completion.md));
  a visible card covered by an opening Viewer keeps it for 1 s. [0266](../adr/0266-feed-cards-attach-in-one-pass-and-recycle-when-unplaced.md) [0090](../adr/0090-viewer-and-feed-playback.md)
- Detail requests and whole-file upgrades run only for cards whose playback is active, an animation together with its poster ([0352](../adr/0352-feed-animations-start-sooner.md)),
  decided from what the post offers, never from a list of sources. [0090](../adr/0090-viewer-and-feed-playback.md)
- A card keeps its video rendition while it holds a player, else follows the network; visible prefetch skips a card playing Data saver. [0302](../adr/0302-feed-card-rendition.md), [0322](../adr/0322-renditions-follow-the-network-until-played.md)
- Cells receive identity-stable values and cards share state after composition, so a parent pass recomposes no
  card. [0216](../adr/0216-feed-cards-skip-parent-passes.md)
- Hot state reaches cards through stable holders, and cards read the current feed at tap time.
  [0124](../adr/0124-feed-pipeline-and-grid.md) [0140](../adr/0140-search-results-notices-and-recovery.md)
- A card's heart and its hold menu like, save and read likes from one screen context, `ProvidePostActions`. [0341](../adr/0341-one-post-action-context-per-screen.md)

### Viewer round trip

- Feed state (duration projection, computed frames, grid state) outlives the Viewer covering it, a late post stays
  put, and a returning grid measures twice to drop its earlier cards. [0106](../adr/0106-feed-state-retained-across-viewer.md)
- Returning scrolls only as far as the originating card needs to be fully visible, by relative scrolls rather than a
  jump. A grid that does not hold the post scrolls to the feed post that stands for it, and no card is targeted.
  [0131](../adr/0131-viewer-return-scrolling.md)

### Failures and recovery

- Failures separate account problems, browser checks and offline; an account problem opens the place to fix it, offline
  shows one chip, and every feed retries by itself when the network returns. [0123](../adr/0123-failure-presentation.md)
- On reconnect Search retries the whole search if it failed, else each source that could recover, one at a time;
  a source whose browser check passes reloads by itself. [0140](../adr/0140-search-results-notices-and-recovery.md)

### Triage, lift and tag sheets

- A lift that does not start leaves the card its long-click; while one runs, other long presses do nothing.
  [0095](../adr/0095-lift-and-triage-contracts.md)
- Sideways, hold targets wrap in front of the card. [0353](../adr/0353-sheets-and-targets-on-a-sideways-phone.md)
- A deck opens on what its grid showed, after Search's pending filters apply, and follows only the query it
  opened over. [0095](../adr/0095-lift-and-triage-contracts.md)
  [0203](../adr/0203-triage-decks-seeded-from-the-grid.md)
- A decision moves the card at once; writes and reversals run one at a time, in order, in a scope that outlives the
  deck, against the profile active at the swipe. [0129](../adr/0129-triage-deck-ordered-writes.md)
- Tag sheet chips never move when counts arrive late. [0126](../adr/0126-post-tag-sheet-editing.md)

## Threading and lifetime

- Provider calls run on the default dispatcher through the orchestrator's provider context; tests pass an empty
  context to stay on the test dispatcher.
- `SearchViewModel` owns every Search route job; the app container may create it but never keeps it.
  Recording a settled search runs non-cancellable, so it finishes when the user leaves Search.
- `SearchScrollPersistenceController` has its own scheduler, so the final scroll position is written after the
  ViewModel is cleared; its close never waits on storage.
- Feed lists are recomputed off the main thread (`rememberComputedOffMain`) while the previous result stays up; a
  late answer for an older list is dropped. `FeedRetainedState` lives on the navigation entry, under the Viewer.
- `FeedCardGate` waits inside each card's effect, reading motion and Viewer settling as snapshot state; a card
  that already holds its player never reads them during composition.
- `SeenTagRecorder` queues pages in call order and outlives the request; `PreviewPictureHasher` keeps hashing in
  its own scope after a listing stops waiting.
- `TriageHandOffViewModel` is Activity-scoped so a recreated deck finds its seed; it runs each deck's writes, and
  `TriageDeck` closing only stops new ones.
- `FileBackedTagSuggestionStore` serves counts from an immutable index, so reads never wait on merges, and writes
  behind on its own scope.

## Saved data

- Each Search screen's saved state holds its draft and applied search (`SearchSavedQueryCodec`), their sources and the saved
  search being edited, so process death keeps them. [0139](../adr/0139-search-live-run-and-settlement.md) [0218](../adr/0218-editing-saved-searches.md)
- Home's Search also stores the applied search per mode (never a temporary source pick), its scroll anchor, and first pages
  keyed by `searchExecutionKey`, through `SearchCoordinator` in formats [persistence.md](persistence.md) owns.
- Tag suggestions: one file, seeded from a bundled asset, bounded by a byte budget, with trending refresh times.
- Date presets are stored as a number of days and picked dates as fixed dates; ranges stored before presets
  existed stay fixed.
- Liked and saved posts get a missing picture hash at the save, or from a charging-only backfill; the copies index,
  listing-only fields and Search history are not persisted.

## More decisions

- Feed chrome without layout jumps or per-frame recomposition: [0091](../adr/0091-feed-chrome-stability.md); grid headers: [0323](../adr/0323-grid-headers-scroll-with-their-posts.md)
- Animated cards and the Viewer share one clock and timeline: [0130](../adr/0130-viewer-animated-playback.md)
- Tag sheets read a post's match words from the one shared extractor: [0258](../adr/0258-one-post-evidence-extractor.md)
- Search and Discover tests step virtual time by hand: [0136](../adr/0136-search-and-discover-test-timing.md)

## Code map

- `app-logic/src/main/kotlin/com/theoriacodex/app/feed/`: `FeedPageDemand`, `FeedCursor`
- `app-logic/src/main/kotlin/com/theoriacodex/app/search/`: `SearchStateReducer`, `SearchDraftReducer`,
  `SearchQueryHistory`, `searchExecutionKey`, `SearchVisibilityFilters`, `rankUnifiedTagSuggestions`,
  `placeOmniboxMatches`, `FEED_PLAYER_ACTIVATION_DELAY_MS`, `FEED_PLAYER_RELEASE_GRACE_MS`
- `app-logic/src/main/kotlin/com/theoriacodex/app/media/DurationReveal.kt`, `DurationDemandScheduler.kt`,
  `DurationFilterReadiness.kt`: `DurationReveal`, `DurationDemandScheduler`, `DurationFilterReadiness`
- `app-logic/src/main/kotlin/com/theoriacodex/app/related/`: `RelatedFeedProjection`, `RelatedPostsUiState`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/`: `SearchCoordinator`, `SearchResultCard`,
  `FeedCardGate`, `FeedCardGate.canStartImmediately`, `rememberCarriedFilter`, `SeenTagRecorder`, `SearchSuggestionCoordinator`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/ui/components/`: `rememberFeedView`, `AdaptivePostGrid`,
  `FeedMotion`, `ProvideFeedMotion`, `FeedViewport`, `FeedCardEnvironment`, `FeedFailureTile`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/post/FileMirrorIndex.kt`: `FileMirrorIndex`
- `ui-kit/src/main/kotlin/com/theoriacodex/app/ui/components/PostMenuActions.kt`: `ProvidePostActions`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/related/`: `RelatedPostsRouteController`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/triage/`: `TriageDeck`, `TriageDeck.decide`, `TriageDeckViewModel`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/lift/`: `LiftSession`, `LiftOverlay`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/tags/`: `PostTagEditor`, `PostTagActionSection`
- `feature-search/src/main/kotlin/com/theoriacodex/app/search/`: `SearchViewModel`, `SearchScreen`,
  `LiveSearchScheduler`, `SearchSettlement`, `SearchScrollPersistenceController`, `SearchSavedQueryCodec`,
  `SearchComposerSheet`, `ComposerRemovalUndo`, `FileBackedTagSuggestionStore`, `retrySearchAfterReconnect`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/orchestration/`: `UnifiedSearchOrchestrator`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/model/Post.kt`, `FeedCards.kt`, `PictureHash.kt`: `FeedCards`,
  `PictureHashIndex`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/PreviewPictureHasher.kt`, `viewer/VideoTransfers.kt`:
  `PreviewPictureHasher`, `FeedVideoWindow`
- `media-kit/src/main/kotlin/com/theoriacodex/app/ui/components/`: `FeedRetainedState`, `rememberComputedOffMain`
- `ui-kit/src/main/kotlin/com/theoriacodex/app/ui/navigation/LiftController.kt`, `TriageOpener.kt`:
  `LiftController`, `TriageSeed`
- `app/src/main/java/com/theoriacodex/app/ui/TriageDestination.kt`, `TriageFeeds.kt`: `TriageHandOffViewModel`,
  `triageFeed`, `settledTriage`
