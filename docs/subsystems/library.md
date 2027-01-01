# Library

What the user keeps and comes back to: Codices (stored and Smart), Likes, follows and saved searches with their live
collections and new-post marks, every path that saves a post, History and its In progress list, Codex share files, post
downloads and offline copies, and Library search. Cards, grids and the triage deck are [feed.md](feed.md); the Viewer
is [viewer.md](viewer.md); tables, profiles and backups are [persistence.md](persistence.md).

## Owns

- Codices, Likes and their Undo payloads (`CodexLikesTransactions`, `LikesCodexSyncService`, `CodexCommandViewModel`),
  Smart Codex rules and members (`SmartRule`, `smartCodexMembers`), and the Library's sections (`LibrarySection`).
- Follows, saved searches, their new-post marks and the live Followed and Searches collections
  (`CreatorFollowsRepository`, `SavedSearchRepository`, `NewPostMarks`, `LiveCodexFeedController`).
- Every save into a Codex: the picker, quick save and target ranking (`CodexSaver`, `QuickSave`, `rankSaveTargets`).
- Codex share files, History with its In progress list, and Library search (`CodexTransferService`,
  `RecentsEntryRemoval`, `inProgressItems`, `LibraryAccessViewModel`).
- Offline copies and post downloads (`OfflineMediaStore`, `OfflineMediaCoordinator`, `PostDownloads`).
- Not owned: the Undo slot and deferred removals ([shell.md](shell.md)); lift and triage contracts ([feed.md](feed.md));
  likeness, Picture Tags and creator aliases ([discovery.md](discovery.md)); series downloads ([series.md](series.md));
  caches and the spool ([media.md](media.md)); Custom Site setup ([sources.md](sources.md)).

## Flow

### Saving a post

1. A save surface ranks targets with `rankSaveTargets` over relevance kept warm by `CodexSaveRelevanceLoader`.
2. A Codex picked or named there is only a `ChosenCodex`; `QuickSave` or `CodexSaver` creates it as part of the save.
3. `CodexTransferService` commits the memberships atomically, then passes every committed save to
   `OfflineMediaCoordinator.keepOffline`, so a Codex kept offline also keeps the new posts.
4. The surface confirms from the `QuickSaveRecord` its own save returned; its Undo removes exactly what was added.

### New posts in Followed and Searches

1. Each time the app comes to the foreground, `NewPostsCheckEffect` checks the follows and saved searches whose last
   check is stale, stamping each as attempted when its request starts (`claimCheck`, `SavedSearchNewPostsChecker`).
2. The check stores each one's latest and seen ids (`NewPostMarks`); a first check sets the baseline, but posts since a follow stay new.
3. The Saved section's shelves and the live collections (`LiveCodexFeedController`, retained by `SavedCodexSession`)
   mark a card new when a copy in it is new and none, nor a site copy it mirrors, was seen (`CardMarks`); a post another unit only listed when it began does not count as seen.
4. A card mostly on screen (`SeenPostsEffect`), the Viewer showing it (`markViewedNewPost`) or a deck decision there,
   in Search or on a creator page marks it and its copies, later ones too (`SeenPosts`), seen in Followed and every saved search at once.

### Keeping offline and downloading

1. Saving into a kept Codex, or Make available offline, admits a job through `OfflineMediaCoordinator.enqueueOffline`.
2. The job reuses bytes already cached or downloads to a staging file (`OfflineMediaAcquisition`), then commits the
   copy by writing its manifest (`OfflineMediaStore`).
3. A post download joins the one durable queue (`PostDownloads`); its workers wait for sources, then hand transfers to
   Android's download service or publish an animation export.

### Library search

1. Library search reads one row per post across the profile's Library (`ProfileLibraryIds.libraryScope`), its stored
   Codices plus its likes, and shows them in `CodexDetailScreen` with a header that turns off editing and removal.

## Invariants

### Codices and Likes

- A left swipe in Sort unfiled leaves that Like out of later decks until only such Likes remain. The mark is
  phone-only. [0248](../adr/0248-continue-strip-and-swipe-new.md)
- Cross-Codex and Likes operations commit atomically, and a reorder applies only a complete, duplicate-free permutation
  of known ids (`resolveCompleteCodexOrder`). [0018](../adr/0018-codex-library-transactions.md)
- Undo payloads are process-only and restore without overwriting newer memberships or Likes; clearing Likes removes
  only the Likes memberships. [0018](../adr/0018-codex-library-transactions.md)
- Codex commands run one at a time in a retained owner, and their Undo or Retry survives until acknowledged.
  [0144](../adr/0144-codex-library-commands.md)
- Deleting a Codex hides it at once and deletes it, with its offline copy, when the Library is left; only clearing
  Likes asks first. [0144](../adr/0144-codex-library-commands.md)
- Like writes are serialized, and every site's copy of one file is one like: toggling a filled heart empties all
  copies. [0151](../adr/0151-likes-codex-sync-writes.md)
- Likes is filled only by liking: never a save target, no auto-save rules, and no review or triage removal, since
  removing there would unlike. [0146](../adr/0146-codex-save-targets.md)
  [0144](../adr/0144-codex-library-commands.md) [0143](../adr/0143-codex-detail-filtering-and-selection.md)
- Library and detail sorts are stable, pin Likes first in automatic Library sorts, and hold the first frame until
  counts or usage are known (`awaitingSortInputs`). Play on a tile uses the Codex's saved sort. [0145](../adr/0145-codex-library-sorting-and-reorder.md)
- Manual reorder is a long-press drag owned by the grid, so a disposed tile never cancels it, and releasing a changed
  order always commits. [0145](../adr/0145-codex-library-sorting-and-reorder.md)
- Collection reads decode covers and payloads once per change, and full tag projections stay off the browsing path. The
  active profile's Smart counts, Library search and Save suggestion share one decoded `LibrarySnapshot`, which rereads
  only what changed; the Library and Smart screens say when a read fails and retry it. [0142](../adr/0142-codex-collection-source-reads.md)
  [0296](../adr/0296-the-library-is-one-incremental-snapshot.md)

### Smart Codices

- A Smart Codex is a live view that owns no items (`holdsItems`): stores and backups refuse items in it, and every
  path that adds or removes items skips it (`codexTakesSaves`).
  [0257](../adr/0257-smart-codices-as-live-library-views.md)
- Members come only from `smartCodexMembers`, for Library tiles, `CodexMembers.posts` and the Codex screen alike, and
  are computed again when the Library, predicted tags or stored picture signatures change.
  [0257](../adr/0257-smart-codices-as-live-library-views.md) [0278](../adr/0278-picture-signatures-carry-a-revision.md)
- A rule this build did not write reads as unreadable and is kept as stored, never widened.
  [0257](../adr/0257-smart-codices-as-live-library-views.md)
- Each rule edit changes one field of the latest stored rule, written in send order from the app scope; the screen
  shows only the stored rule. A drop that cannot be tapped back has Undo, which keeps later edits. [0257](../adr/0257-smart-codices-as-live-library-views.md)

### Saving

- The picker and quick save share one save path (`CodexSaver`) and one ranking (`rankSaveTargets`), computed once.
  [0146](../adr/0146-codex-save-targets.md) [0078](../adr/0078-save-target-ranking.md)
- Codices that took a save from the same search this session outrank every tag score; recent saves only narrow the
  gap (`SearchSaveMemory`). [0078](../adr/0078-save-target-ranking.md)
- A Codex awaiting deletion is neither offered nor saved to, and the search memory learns only from saves that land.
  [0146](../adr/0146-codex-save-targets.md)
- Relevance is shared per posts and search, read ahead after start, kept 5 s after its last collector, and null, never a
  placeholder, until scored. [0121](../adr/0121-codex-save-relevance.md) [0309](../adr/0309-save-suggestions-are-read-ahead-of-the-first-open.md)
- A chosen Codex is created only when the save runs, and Undo removes only the membership and Codex that save added
  (`QuickSaveRecord`). [0127](../adr/0127-quick-save-and-undo.md)
- Saves and their Undo finish after the asking surface closes (`QuickSaveViewModel`, `CodexSaveViewModel`).
  [0127](../adr/0127-quick-save-and-undo.md) [0146](../adr/0146-codex-save-targets.md)
- A drag-to-collect release acts on the target shown highlighted, and only a release commits.
  [0122](../adr/0122-drag-gestures-act-on-release.md)

### Follows, saved searches and new posts

- Follows are local, keyed by provider identity (`followKey`), capped at 200, and a refresh never resurrects a removed
  follow. [0019](../adr/0019-followed-and-saved-new-post-marks.md)
- Each follow and saved search is stamped as attempted when its request starts, so a failed or cancelled check waits
  out the interval, and as checked when its result arrives, so a result landing during a refresh still counts as newer.
  [0019](../adr/0019-followed-and-saved-new-post-marks.md) [0152](../adr/0152-live-saved-collections.md)
- A new post stays new until its card is mostly on screen with no sheet over it, the Viewer shows it, or a decision in
  a deck from Followed, Searches, Search or a creator page clears it, each clearing every copy folded into the card.
  Opening a profile or saved search marks nothing; only an Inbox row opens a saved search newest first, not in its saved sort. [0019](../adr/0019-followed-and-saved-new-post-marks.md) [0152](../adr/0152-live-saved-collections.md) [0248](../adr/0248-continue-strip-and-swipe-new.md)
- Clearing marks only removes keys, so no stored mark comes back and none a later check adds is dropped.
  [0152](../adr/0152-live-saved-collections.md)
- Live collections are read-only and append-only: a later page never lands among posts already shown, and shelf posts
  are never promoted into them. [0152](../adr/0152-live-saved-collections.md)
- Saved-search loads never write Search, Recents, statistics or recommendation seeds (`SavedSearchFeedLoader`). [0152](../adr/0152-live-saved-collections.md)
- A failed refresh keeps the last good pages; a finished reload, or fresh posts replacing an unscrolled kept page,
  scrolls to the newest posts, never load-more. At launch a shelf paints its last first page, kept per profile and
  selection, and swaps it like Search's cached page. [0152](../adr/0152-live-saved-collections.md) [0225](../adr/0225-library-pull-to-refresh.md) [0337](../adr/0337-live-shelves-paint-their-last-page.md)
- Two searches are the same saved search when they replay alike (`replaysAs`), or when one is that search as the Inbox
  opened it: saving one again renames it; older duplicates stay. [0152](../adr/0152-live-saved-collections.md) [0218](../adr/0218-editing-saved-searches.md)
- Editing a saved search updates it in place and refuses a search that replays as another pin. Its new-post marks
  start over when its query changes. [0218](../adr/0218-editing-saved-searches.md) [0306](../adr/0306-saved-search-marks-carry-their-query.md)
- Retired For You searches convert to ordinary source searches and never displace existing ones.
  [0020](../adr/0020-for-you-retired-searches.md)

### Filtering and Library search

- Tag filter keys cover source tags, their translations, creators and confident Picture Tags, and chosen keys are never
  pruned. A creator is listed once. [0279](../adr/0279-one-tag-identity.md)
  [0244](../adr/0244-library-search-and-picture-tag-filtering.md) [0143](../adr/0143-codex-detail-filtering-and-selection.md)
- Library search covers the profile's whole Library, likes included, and is never a Codex: no removal and no Codex
  statistics. [0244](../adr/0244-library-search-and-picture-tag-filtering.md)
- One Search chip leads every Codex screen's chips and opens that screen's own tag search (`CodexSearchChip`). Search
  sites edits a query only from options built for the posts on screen, and groups terms by one tag identity.
  [0247](../adr/0247-one-search-chip-opens-each-codexs-own-tag-search.md) [0279](../adr/0279-one-tag-identity.md)

### History and Continue

- A History removal acts at once and its Undo restores the exact entry in place; swipes claim only leftward drags
  (`SwipeToRemove`). Clearing while filtered asks first, since it clears hidden entries too.
  [0154](../adr/0154-recents-history-behavior.md)
- In progress leads History's All view with at most three unfinished items of the last 14 days (`inProgressItems`).
  Hiding one is undone by reading further, and changes neither history nor progress.
  [0248](../adr/0248-continue-strip-and-swipe-new.md)
- The Library's section is app-wide and stored by enum name (`LibrarySection`).
  [0150](../adr/0150-library-section-persistence.md)

### Share and import

- Share files never carry device paths, each export gets its own folder, and import checks size, depth and value count
  before parsing and bounds every value inside. [0147](../adr/0147-codex-share-and-transfer.md)
- Import reads and validates the whole file, confirms, then writes a new Codex, never overwriting a stored post. A post
  id in a share file or backup must fit a safe pattern, and cached pictures are named by a hash of the whole id.
  [0243](../adr/0243-custom-site-links-carry-only-an-address-and-codex-imports-confirm.md)

### Offline copies and downloads

- A copy's manifest is its commit point, a failed or cancelled download never replaces a completed copy, and owners
  are salvaged from an undecodable manifest, which is kept; a load trusts the catalog index only where a manifest
  keeps its size and time. [0022](../adr/0022-offline-media-store.md) [0314](../adr/0314-offline-catalog-index.md)
- Offline jobs are admitted only through `OfflineMediaCoordinator.enqueueOffline`, which admits nothing while an
  owner's removal or a clear runs, and only a complete, recognized file counts as available, never an HTML or
  error body. A failed save keeps its Retry until the post is saved or removed. [0110](../adr/0110-offline-media-jobs.md)
- Post downloads have one durable queue and writer whose workers wait for sources; no transfer is duplicated, and
  cancel removes only incomplete transfers, never a finished file. [0113](../adr/0113-post-download-queue.md)
- Removing offline copies or downloads hides them at once with Undo and deletes files only when the Undo ends; a
  Codex's offline ring counts only its current posts. [0149](../adr/0149-library-offline-and-download-removals.md)

## Threading and lifetime

- Application-lived: offline jobs (`OfflineMediaCoordinator`), the download queue, which keeps its state on one thread
  while two downloads transfer at once (`PostDownloads`), and the commit scope of every deferred deletion or removal.
- Activity-owned: `QuickSaveViewModel` and `CodexSaveViewModel`. Retained across recreation: `CodexCommandViewModel`
  (one mutex), `CodexImportViewModel`, `RecentsEntryRemoval`, and `SavedCodexSession`, which keeps live feeds across
  navigation. `LikesCodexSyncService` serializes single like writes; bulk clears are one transaction each.
- Off the main thread: membership scoring, cleaning comparisons (`CodexCleaningService`), share document reads, and
  fetching and parsing creator pages.
- New-post checks started by opening the app (`NewPostsCheckEffect`) are cancelled when it leaves; a refresh the user
  started carries on. The periodic background job ([series.md](series.md)) checks creators and saved searches too.
- Smart rule edits run in the app scope, one at a time in the order sent.

## Saved data

- Codices, memberships, Likes and Smart rules are Room rows; a Smart Codex has a rule and no items. Schema,
  migrations and backup rules are [persistence.md](persistence.md).
- Follows and their marks are saved with settings; saved-search marks (device-local, disposable) and the Library's
  section (by enum name) live in the UI-restore store.
- Saved searches are one file-backed snapshot, edited in place under one lock (`SavedSearchRepository`).
- Offline copies are one folder per post, committed by a version 3 manifest, with a disposable catalog index beside
  them; the pending job queue is device-only intent, and an unreadable queue fails rather than empties.
- The post download job file holds operational identities only (versions 1 to 3): no media URLs, credentials or paths.
- Exported share files sit in per-share folders, removed after 24 h or past a count limit.
- Not saved: Undo payloads, per-search save memory (`SearchSaveMemory`), and a Codex screen's chosen tags.

## More decisions

- Also decided in records linked above: named covers [0142](../adr/0142-codex-collection-source-reads.md); triage
  action and drag-select [0143](../adr/0143-codex-detail-filtering-and-selection.md); cleaning and auto-save rules
  [0144](../adr/0144-codex-library-commands.md)
- Lift and triage release rules and accessibility: [0122](../adr/0122-drag-gestures-act-on-release.md)
- New-post check scheduling and batching: [0019](../adr/0019-followed-and-saved-new-post-marks.md)
- Swipe new and Sort unfiled: [0248](../adr/0248-continue-strip-and-swipe-new.md)
- Codex import dialogs and Custom Site links:
  [0243](../adr/0243-custom-site-links-carry-only-an-address-and-codex-imports-confirm.md)
- Download queue restore, gallery pages and exports: [0113](../adr/0113-post-download-queue.md)
- Offline acquisition and cache reuse: [0110](../adr/0110-offline-media-jobs.md)

## Code map

- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/`: `CodexCommandViewModel`, `LikesCodexSyncService`,
  `CodexCleaningService`, `CodexCollectionSource`, `CodexListUiState.awaitingSortInputs`, `CodexMembers.posts`,
  `smartCodexMembers`, `CodexDetailScreen`, `CodexTagIndex`, `CodexSearchChip`, `rememberLibraryPosts`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/`: `CodexSaver`, `CodexSaveViewModel`,
  `QuickSaveViewModel`, `SaveSuggestionSource`, `LiveCodexFeedController`, `SavedCodexSession`,
  `SavedSearchFeedLoader`, `SavedSearchNewPostsChecker`, `LiveCodexRefreshBox`, `StoredShelfPage`, `KeptShelf`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/transfer/`: `CodexTransferService`, `CodexImportViewModel`
- `feature-library/src/main/kotlin/com/theoriacodex/app/library/`: `LibrarySection`, `LibrarySectionStore`
- `feature-library/src/main/kotlin/com/theoriacodex/app/recents/`: `RecentsEntryRemoval`, `SwipeToRemove`,
  `InProgressSection`, `RecentsRelatedViewModel`, `SavedSearchViewModel`
- `feature-library/src/main/kotlin/com/theoriacodex/app/media/`: `OfflineStorageViewModel`, `DownloadRemovals`,
  `codexOfflineStates`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/codex/`: `QuickSave`, `QuickSaveRecord`, `ChosenCodex`,
  `CodexSaveRelevanceLoader`, `codexTakesSaves`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/ui/components/SeenPosts.kt`: `SeenPostsEffect`, `SeenPosts`
- `app-logic/src/main/kotlin/com/theoriacodex/app/codex/`: `rankSaveTargets`, `SaveTargets`, `SearchSaveMemory`,
  `CodexSaveRelevance`
- `app-logic/src/main/kotlin/com/theoriacodex/app/resume/`: `inProgressItems`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/`: `CodexLikesTransactions`, `resolveCompleteCodexOrder`,
  `LibrarySnapshot`, `ProfileLibraryIds.libraryScope`, `ProfileLibraryIds.holdsItems`, `CreatorFollowsRepository`,
  `followKey`, `claimCheck`, `NewPostMarks`, `CardMarks`, `SavedSearchRepository`, `replaysAs`, `OfflineMediaStore`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/model/SmartCodexRule.kt`: `SmartRule`, `SmartRuleEdit`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/OfflineMediaCoordinator.kt`, `OfflineMediaAcquisition.kt`:
  `OfflineMediaCoordinator.enqueueOffline`, `OfflineMediaCoordinator.keepOffline`, `OfflineMediaAcquisition`
- `media-kit/src/main/kotlin/com/theoriacodex/app/media/PostDownloads.kt`, `PostDownloadQueue.kt`: `PostDownloads`,
  `PostDownloadQueue`
- `app/src/main/java/com/theoriacodex/app/ui/LibraryDestination.kt`, `NewPostsEffects.kt`,
  `LibrarySearchDestination.kt`, `InProgressViewModel.kt`: `LibraryDestination`, `NewPostsCheckEffect`,
  `markViewedNewPost`, `LibraryAccessViewModel`, `InProgressViewModel`
