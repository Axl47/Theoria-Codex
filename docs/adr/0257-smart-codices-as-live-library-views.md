# 0257. A Smart Codex is a live view of the Library, never a copy

Status: Accepted

## Context

A Smart Codex gathers posts by a rule: source tags, predicted Picture Tags, a source, a creator and their aliases, animated only, language, full color, and a picture to match by likeness. It has to follow the Library as posts are liked, saved and tagged, work offline, and sort, filter and back up like a hand-made Codex. Storing its members would need every write path (likes, saves, tagging, alias links, picture analysis, restores) to update them, and any path that forgot would leave the Codex quietly wrong.

## Decision

- A Smart Codex is a `codices` row whose id carries the Smart marker (`ProfileLibraryIds.smartCodex`) and whose `smart_rule` column holds the rule. It owns no `codex_posts` rows: Room, the in-memory repository and backups all refuse items in it, and `ProfileLibraryIds.holdsItems` is false for it.
- Its members are always computed, by one function, `smartCodexMembers`: posts in the look-alike set when the rule has an anchor, then the collection filters, then the tag index, every tag required. The look-alike set comes from `smartLookAlikes`, which all three callers share: each matched picture counts once, through the first of its best-ranked post and its collapsed copies (`LibraryMatch.copies`, [0245](0245-library-likeness.md)) that passes the rule's other conditions, so a rule such as look-alike plus Animated only keeps a picture whose best-ranked copy is a still. Those conditions decide which copy stands in, so the screen recomputes the set when any part of the rule, or the tag index a tag condition reads, changes. `CodexMembers` runs it for the Library tiles and for `posts(codexId)`, and the Codex screen runs it on the rows it already shows, so the three cannot disagree. `posts` answers once, so it waits for `PictureTags.loadedLibrary`: the `library` flow is empty until its first load, and reading it early would drop every member that matches through a Picture Tag or a look-alike. Tiles and screen compute again when the Library, the alias groups, the predicted tags or the picture signature revision ([0278](0278-picture-signatures-carry-a-revision.md)) change, so look-alikes follow a re-analysed picture even when its tags stay the same.
- A look-alike rule keeps the anchor and Library posts at or above `LOOK_ALIKE_LIKENESS`, at most `LOOK_ALIKE_LIMIT`. An anchor gone from the Library matches nothing. An anchor not yet analysed, or picture matching that is not ready, has no answer: the screen says so and the tile counts 0, so count sorting never waits on it. A search that fails while matching is ready is a separate result (`LookAlikes.Failed`): the tile still counts 0, but the screen says matching failed, since waiting will not help.
- A creator condition is stored by the creator's own key and resolved through the current alias groups when matching (`currentTagKey`), so linking or merging creators never drops a rule's posts.
- A rule is stored strictly: anything this build did not write reads as `SmartRule.Unreadable`, is shown as unreadable and kept as its JSON value, never widened into a broader rule. Only this app writes the column and backups, so hand-made JSON such as duplicate keys is out of scope.
- The Codex screen edits the rule in place: its tag chips and Filters write `SmartRuleEdit`s from the app scope, so leaving the screen never cancels one. Each edit changes one field (a tag, the animated, source, language or full-colour condition, or the look-alike anchor) and the repository applies it to the latest stored rule in one transaction, so an edit sent from a screen that has not yet caught up never undoes an earlier one. Edits are written one at a time in the order sent. The screen shows only the stored rule: a local write reaches it within a frame or two, and guessing which pending edits a snapshot already holds proved ambiguous under coalesced snapshots and undo pairs. A tap acts on the rule shown, so taps made before the screen renders the stored result of an earlier one act on the same stale state, even if that write has finished: two taps on one toggle send the same edit and the result is what the first tap asked for, and a filter changed and then changed back or Reset before the screen updates (All, Pixiv, All or Reset) keeps the change, since the filter sheet and its Reset send only the fields that differ from the screen. The screen always shows what is stored, and a tap made after it renders that state corrects it. Its Filters offer every source and language of the profile's Library plus whatever the rule already holds, so a condition that emptied the Codex can still be removed. Sort and duration stay per-view, as on any Codex: the filter button's Clear and its undo touch only the duration, while the sheet's Reset also resets the rule's filters.
- Everything that puts items into a Codex or takes them out skips Smart ids: save targets (`codexTakesSaves`), cleaning, Remove (on the Codex screen and in the Viewer), Share, Download and offline copies. Statistics keep a Smart Codex's usage and leave it out only of saved-post counts.
- Library tiles: stored summaries skip Smart ids, so a Smart tile is pending until `CodexMembers.summaries` gives its count. A re-opened grid shows the last-known counts of this app run at once, then the corrected ones. Count sorting waits while any count is pending (`awaitingSortInputs`), so a tile moves at most once. Nothing evaluates while no grid collects.

## Consequences

Liking, saving or tagging a post updates every Smart Codex with no extra write, offline included, and a backup carries rules rather than member lists.

Each evaluation reads the Library from [0296](0296-the-library-is-one-incremental-snapshot.md)'s snapshot, which rereads only what changed. Before it, every evaluation decoded the whole Library: about 4.0 s cold and 3.4 s on re-open with 20,000 posts in a release build. [0296](0296-the-library-is-one-incremental-snapshot.md) records a before-and-after pair measured in one run. A like made while no grid is open costs nothing extra.

## Applies to

- `core-data/src/main/kotlin/com/theoriacodex/data/repository/ProfileLibraryIds.kt`: `smartCodex`, `isSmartCodex`, `holdsItems`, `libraryScope`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/model/SmartCodexRule.kt`: `SmartCodexRule`, `SmartRule`, `SmartRuleEdit`, `apply`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SmartCodexRuleCodec.kt`: `SmartCodexRuleRecord.toDomainOrNull`
- `core-data-android/src/main/java/com/theoriacodex/data/android/room/TheoriaRoomDatabase.java`: `MIGRATION_27_28`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/ProfileBackupCodec.kt`: `isSmartCodex`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexMembers.kt`: `smartCodexMembers`, `LookAlikes`, `lookAlikeIds`, `smartLookAlikes`, `CodexMembers.posts`, `CodexMembers.summaries`, `lastKnown`, `LOOK_ALIKE_LIKENESS`, `LOOK_ALIKE_LIMIT`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/vision/PictureTags.kt`: `loadedLibrary`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/SmartCodexScreenState.kt`: `smartFilterEdits`, `rememberSmartCodexMembers`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexCreatorKeys.kt`: `currentTagKey`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/SettingsStatisticsSource.kt`: `holdingIds`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexCollectionSource.kt`: `observe`, `observeSmart`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexListUiState.kt`: `awaitingSortInputs`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/codex/CodexProfileMembership.kt`: `codexTakesSaves`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/transfer/CodexTransferService.kt`: `exportInside`
- `feature-library/src/main/kotlin/com/theoriacodex/app/media/OfflineStorageViewModel.kt`: `makeAvailableOffline`
- `app/src/main/java/com/theoriacodex/app/ui/routes/ViewerRouteWorkflow.kt`: `removableCodexId`
- `app/src/main/java/com/theoriacodex/app/ui/SmartCodexDestination.kt`: `SmartCodexDestination`, `rememberSmartCodexEntries`

## Guarded by

- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/SmartCodexMembersTest.kt`: `members of a random rule are the posts that pass every condition on their own (ADR 0257)`, `look-alikes keep the anchor and matches above the likeness floor, an anchor gone from the Library matches nothing, and an unanalysed one has no answer yet (ADR 0257)`, `a look-alike rule with another condition keeps the copy that passes it (ADR 0257)`, `a creator rule keeps matching after its creator is linked under another primary (ADR 0257)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexMembersFlowTest.kt`: `tile counts match an independent oracle after every like, removal, rule edit, alias change, picture tag change and picture signature change (ADR 0257, 0278)`, `a re-opened grid shows the last-known counts at once and then corrects them (ADR 0257)`, `nothing reads the Library while no grid collects the tiles (ADR 0257)`, `opening a Smart Codex gives the posts its tile counts, starting with its covers, for every kind of rule (ADR 0257)`, `a Smart Codex opened before the picture tags were first published still gives all its posts (ADR 0257)`, `a look-alike search that fails or throws is a failure, not a picture or a model that is not ready, and the Codex counts 0 (ADR 0257)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexCollectionSourceTest.kt`: `a Smart Codex has no stored count, so its tile waits for its members instead of showing 0 (ADR 0257)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/SmartCodexLibraryUiTest.kt`: `a Smart tile is marked and its sheet offers no Share, Download, offline or Clean (ADR 0257)`, `only item-holding Codices of the profile take saves (ADR 0257)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/SmartCodexScreenTest.kt`: `a Smart Codex offers no Remove and its look-alike anchor is a chip that drops it (ADR 0257)`, `a Smart Codex whose anchor left the Library still offers the chip that drops it (ADR 0257)`, `an open Smart Codex says whether picture matching failed or is not ready (ADR 0257)`
- `core-data/src/testFixtures/kotlin/com/theoriacodex/data/repository/LibraryRepositoryContract.kt`: `rule edits change one field of the latest stored rule, so edits sent from a stale screen keep each other's changes (ADR 0257)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomSmartCodexGuardTest.kt`: `empty-Codex cleanup never deletes a Smart Codex, which holds no items by design (ADR 0257)`
- `app/src/test/java/com/theoriacodex/app/ui/routes/SmartCodexViewerTest.kt`: `the Viewer opened from a Smart Codex offers no Remove from Codex (ADR 0257)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/SmartCodexBackupTest.kt`: `a Smart Codex takes neither automatic tags nor items (ADR 0257)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/SmartCodexRuleCodecTest.kt`: `anything this build did not write stays unreadable instead of widening the rule (ADR 0257)`
- `core-data-android/src/test/kotlin/com/theoriacodex/data/android/room/RoomProfileBackupStoreTest.kt`: `a Smart Codex snapshot keeps its rule and merges after local Codices without replacing a local rule (ADR 0257)`
- Left to prose: the release timing figures, which need a 20,000-post Library on a device and cannot run in unit tests.
