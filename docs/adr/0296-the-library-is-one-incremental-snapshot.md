# 0296. The Library is one incremental snapshot per profile

Status: Accepted

## Context

[0257](0257-smart-codices-as-live-library-views.md) made every Library-wide view a live computation and recorded its cost: at 20,000 posts, about 4.0 s cold and 3.4 s on re-open. Each evaluation ran one statement that returned and decoded every saved post, although a like or a viewed post changes one of them. The Save suggestion then read the Library a second time and scanned every Codex's items for each post.

## Decision

- `RoomCodexLikesRepository` keeps one decoded `LibrarySnapshot` per profile: each saved or liked post with its Codices and save times, and the profile's Like times. `observeLibrary` is the snapshot's posts, so the Smart Codex tiles, the Smart Codex screen and Library search share one copy, and a post that did not change stays the same object.
- Membership is always read, never inferred: a change to Codices, their items or likes rereads the profile's keys and save times in one statement that carries no payloads. It covers every item-holding Codex of the profile and each collector filters to its own scope, so collectors that disagree for a moment about a new or deleted Codex are each answered correctly.
- A changed `posts` row is found through `PostChangeJournal`. `SharedPosts` is the only writer of post rows and notes each key just before its statement. A sync reads the journal inside a write transaction, where no other writer is halfway through, then reads those rows outside it. The journal position and the posts it produced are stored together, so a cancelled or failed sync repeats rather than skips. A write that rolls back costs one needless row read.
- The first build, more than 2,000 changed keys, or a journal that dropped entries (it holds 4,096) runs the full statement once instead.
- Each new collector asks for a sync and receives only answers at least that new, so a one-shot reader never gets the replayed state from before its own write. A failed read is passed to the collectors and the next one reads again. So is a failure of the change stream itself: it answers the requests the failed run had taken, and a newer request starts the stream again, so a later reader never gets a replayed failure. Readers that follow the Library retry a failed read themselves (`retryingLibraryRead`), after 1 s and doubling to 30 s, and report the first failure of a streak to `Diagnostics`; an `Error` is not retried. So do the Codex-list reads of the Library tab, Smart Codices, Save and search, and the saved-post reads behind save relevance; while the Library tab's Codex list cannot be read, the tab stays blank. Until one succeeds, the Library and Smart Codex screens say the read failed and count no posts (`CodexLoadState.Failed`), Save suggestion and save relevance rank against an empty Library, and Smart counts keep their last known values or show none. A failure after a good read keeps that Library shown while the same collection lasts. One-off reads, Play and More like this, say the Codex couldn't be read. What the loop has answered belongs to that run of the loop: a state it sends as the last collector leaves is dropped with it, so a restarted loop answers again. A request marks membership stale before it raises the request count, so an answer carrying its ticket has read membership since that request.
- The Save suggestion reads the same snapshot: `codicesHolding` says which Codices hold a post, `lastSavedAtByCodex` orders recent saves, and `postsByCodex` is what relevance scores the active profile's Codices on.
- The holder reads nothing while nothing collects. After its last collector leaves, the latest profile's snapshot stays in memory; it goes when another profile takes that place or `releaseMemoryCaches` runs. The Save suggestion collects once shortly after a start and keeps what it read ([0309](0309-save-suggestions-are-read-ahead-of-the-first-open.md)).

## Consequences

- For You's taste ([0085](0085-shared-tag-affinity-inputs.md)) collects the active profile's snapshot from its first reader on, so from then a memory trim frees only an idle profile's snapshot.
- One profile's decoded Library stays in memory between visits, outside the cap [0013](0013-room-read-paths-and-projections.md) puts on retained posts.
- Relevance also scores other profiles' Codices, because the full Save sheet can switch profile. Those keep their own read (`observeSavedLibrary`), which the warm-up of [0309](0309-save-suggestions-are-read-ahead-of-the-first-open.md) pays ahead of the first suggestion.
- Android tells an app to trim each time it goes to the background, so unless For You is reading it, the first Library view after returning from another app builds the snapshot again.
- A post row written past `SharedPosts` would leave the snapshot stale, which is why an architecture check refuses it.
- Emulator figures at 20,000 posts, from the `library-snapshot` acceptance phase on an Android 16 emulator, release-acceptance build. Six runs of each build alternated against a build from just before this decision. That build carried the phase's first revision, which the decision predates. Re-open to corrected Smart counts fell from a median of 2,031 ms to 484 ms. Cold open went from 1,936 ms to 1,991 ms. Across both builds the cold runs spread from 1,868 to 2,840 ms, and the two slowest were both from the new build, so cold is unchanged within noise but not shown to be faster. The snapshot holds about 40 MB of heap with the phase's fixture posts. The Save suggestion's first answer on a freshly opened database, which includes building the snapshot, stayed about 1.8 s, and a like about 2 ms. [0257](0257-smart-codices-as-live-library-views.md)'s 4.0 s and 3.4 s came from an earlier run under other conditions; compare only figures from the same run. On a Galaxy S24+ (Android 17), with the phase in the isolated benchmark package (a release build) and the phone charging at thermal status 1, three turns each ran one pair of builds. Re-open was 407, 401 and 403 ms against 1,441, 1,411 and 1,419 ms before. Cold open was 1,450, 1,421 and 1,420 ms against 1,445, 1,425 and 1,520 ms.

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/repository/LibraryPosts.kt`: `LibrarySnapshot`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/Repositories.kt`: `observeLibrarySnapshot`, `observeLibrary`, `releaseLibrarySnapshot`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/RoomLibrarySnapshots.kt`: `RoomLibrarySnapshots`, `LibraryHolder`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/PostChangeJournal.kt`: `PostChangeJournal`
- `core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/SharedPosts.kt`: `SharedPosts`
- `core-data-android/src/main/java/com/theoriacodex/data/android/room/CodexLikesDao.java`: `library`, `libraryMembership`, `postsFor`
- `app/src/main/java/com/theoriacodex/app/TheoriaApplication.kt`: `releaseMemoryCaches`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/SaveSuggestionSource.kt`: `SaveSuggestionSource`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexCollectionSource.kt`: `observeSavedLibrary`
- `app/src/main/java/com/theoriacodex/app/ui/TheoriaAppLocals.kt`: `rememberCodexSaveRelevanceLoader`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/LibraryReads.kt`: `retryingLibraryRead`, `libraryReads`, `codexLoad`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexDetailScreen.kt`: `CodexDetailScreen`, `CodexLoadState`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexMembers.kt`: `evaluate`, `smartPosts`
- `app/src/main/java/com/theoriacodex/app/ui/SmartCodexDestination.kt`: `rememberSmartLibraryMembers`
- `app/src/main/java/com/theoriacodex/app/ui/TheoriaViewerLaunch.kt`: `CodexChannel`
- `app/src/main/java/com/theoriacodex/app/ui/TheoriaCodexLane.kt`: `CodexLaneLauncher`
- `app/src/main/java/com/theoriacodex/app/ui/LibrarySearchDestination.kt`: `libraryFlow`

## Guarded by

- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomLibrarySnapshotTest.kt`: `a reader that takes one answer and leaves never strands the next one (ADR 0296)`, `post writes the journal could not hold are caught up by one full read (ADR 0296)`, `a restarted loop answers again what it answered before it stopped (ADR 0296)`, `the incremental Library snapshot equals a full read after every random edit (ADR 0296)`, `after the first build a like decodes at most one payload and never runs the full Library statement (ADR 0296)`, `posts untouched by an edit are the same objects as before it (ADR 0296)`, `an unlike reaches the snapshot even when the Like had no stored copy (ADR 0296)`, `nothing is read while no one collects, and a re-collection catches up on what changed meanwhile (ADR 0296)`, `one idle profile stays in memory until another goes idle or memory is trimmed (ADR 0296)`, `a change committed after a sync began is seen by the next one, and a rolled-back write changes nothing (ADR 0296)`, `a failed read reaches its reader, and the next reader reads again (ADR 0296)`, `a failed change stream answers the requests its run had taken, and later ones read again (ADR 0296)`, `reads, edits, leaving collectors and change-stream failures in random order never strand a reader or replay a failure (ADR 0296)`
- `core-data/src/testFixtures/kotlin/com/theoriacodex/data/repository/LibraryRepositoryContract.kt`: `the Library snapshot lists each saved post once with its Codices and save dates, and follows every edit (ADR 0296)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/SaveSuggestionSourceTest.kt`: `a Library read that failed is read again, and the post's Codex is named once it succeeds (ADR 0296)`, `the Codices holding a post come from the Library snapshot, with no item read per Codex (ADR 0296)`, `saved-in and last-saved match a scan of every Codex's items under random saves and removals (ADR 0296)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexCollectionSourceTest.kt`: `saved posts are read again after a failed read, instead of staying empty (ADR 0296)`, `every profile's Codices keep their posts, with only the other profiles' read outside the snapshot (ADR 0296)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexMembersFlowTest.kt`: `Smart counts read the Codices again after a failed read (ADR 0296)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexReadFailureTest.kt`: `a Library that could not be read says so without counting posts, and shows them once read (ADR 0296)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/LibraryReadsTest.kt`: `a failed Library read says so once, and a retry shows the Library when it can be read (ADR 0296)`, `a failure after the Library was read keeps it shown while it is read again (ADR 0296)`
- `app/src/test/java/com/theoriacodex/app/ui/LibrarySearchFlowTest.kt`: `a Library that could not be read says so and appears once a retry reads it (ADR 0296)`
- `app/src/test/java/com/theoriacodex/app/ui/CodexChannelTest.kt`: `a Codex that could not be read says so and opens nothing (ADR 0296)`
- `app/src/test/java/com/theoriacodex/app/ui/CodexLaneLauncherTest.kt`: `a Codex that could not be read says so instead of blaming its tags (ADR 0296)`
- `scripts/tests/test_check_architecture.py`: `test_reports_post_rows_written_outside_shared_posts_adr_0296`
- Left to prose: memory and timings need a device; the emulator and phone figures are recorded above.
