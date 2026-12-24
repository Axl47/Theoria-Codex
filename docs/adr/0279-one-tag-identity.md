# 0279. A tag is its source, its type and a token, and its searched spellings add up

Status: Accepted

## Context

Search statistics record a search under the exact spelling that ran, on every source it ran on. Search suggestions kept only the most searched spelling's count, and For You applied its repeated-search threshold to each spelling on each source, so searching `wolf` once and `Wolf` once counted as two unrelated single searches. Other features that ask whether two tags are the same answer it their own way.

## Decision

- A tag is identified by its source, its `SearchTagType` and a token (`TagIdentity`). The token is the match token wherever tags are compared across sources or against a post's tags (`matchIdentity`), and the source key wherever a stored tag is compared inside one source (`sourceIdentity`). The two tokens agree on case, underscores and spacing; on underscore sources only the source key decodes HTML entities and keeps doubled underscores.
- `searchedTagTotals` is the one reading of searched-tag counts. Spellings of one identity add up, since each was a separate search. Sources then combine by the largest, since one search across several sources is recorded once under each. An artist and a general tag with the same text stay apart. The spelling shown is the most searched one, ties broken by `SEARCHED_TERM_ORDER`. A tag's last search is the latest day any of its spellings was searched on any source, so a recent search on one source renews a repeated search counted on another ([0249](0249-for-you-follows-recent-activity-and-the-lanes-you-tune.md)).
- The stored counts keep their per-spelling shape; only reading changes.
- The watched-tag table holds one row per match token on each source, so a tag absent from a full table was watched at most one floor ([0030](0030-statistics-recording.md)). Backup restore and statistics merging collapse legacy split spellings per side under that same match token before combining counts (`mergeWatchedTags`), so restoring an older backup never reintroduces removed spellings or double-counts views.
- A saved tag is its source and source key (`savedTagKeys`, `isSavedTag`), the comparison the saved-tag store makes, so the post tag sheet and the trail menus offer Remove for every spelling the store would remove.
- A trail tag chip keeps the source its tag was recorded on when that differs from the post's, so retrying or saving a replayed step uses that source. A chip from the post's own source carries none, so it keeps the key an affinity chip for the same tag has.
- Codex Search sites groups its terms into the post tag sheet's sections (`tagTypeSections`, by `SearchTagType`: the general namespace folds only on the tag facet, and namespaces ignore case) and counts a source's terms by `sourceIdentity`. A selected linked creator is seeded by the names their alias group has on the chosen source (`CodexSearchSeed`), and by the group's label where it has none there.
- A Codex tag list shows a creator once. Danbooru sites, nhentai and Hitomi put the artist's tag on the post as well as in its creator, so a creator whose profile id and name share the tag's match token is listed only as the tag, which also finds that artist's posts on sources that name no creator. The creator is listed instead when linked profiles give it posts beyond the tag's, and both stay when neither covers the other's posts, or when they find different posts and the tag also occurs under another `SearchTagType`. Hiding is only in the list: every key still matches, so stored Smart rules keep working.

## Consequences

Search suggestions ([0083](0083-search-suggestions-and-omnibox.md)) and For You's repeated searches ([0085](0085-shared-tag-affinity-inputs.md)) agree on what one searched tag is. Each read costs a grouping pass over the searched tags. Rekeying the stored counts by identity would turn the helper into a lookup, at the cost of a statistics format change and a one-time merge of existing records.

## Applies to

- `core-domain/src/main/kotlin/com/theoriacodex/domain/tags/TagIdentity.kt`: `TagIdentity`, `matchIdentity`, `sourceIdentity`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/SearchedTagTotals.kt`: `searchedTagTotals`, `SearchedTagTotal`, `SEARCHED_TERM_ORDER`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/WatchedTagCounts.kt`: `recordWatchedTags`, `mergeWatchedTags`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/tags/SourceTagNormalization.kt`: `savedTagKeys`, `isSavedTag`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/tags/SavedTagAction.kt`: `rememberSavedTagAction`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/tags/PostTagActionSection.kt`: `rememberTagChip`
- `ui-kit/src/main/kotlin/com/theoriacodex/app/ui/navigation/TrailFork.kt`: `TrailFork.Tag`, `request`
- `feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerTrailRow.kt`: `ViewerTrailReplay`, `ViewerForkChip`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/tags/PostTagActionTerms.kt`: `tagTypeSections`, `postActionTermGroups`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexTagSearchSheet.kt`: `codexTermSections`, `seededTerms`, `seededSource`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexSearchSourceOptions.kt`: `codexSearchTerms`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexDetailChips.kt`: `CodexSearchSeed`, `searchSeeds`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexTagFilter.kt`: `repeatedCreatorNames`, `artistTagOf`

## Guarded by

- `core-domain/src/test/kotlin/com/theoriacodex/domain/tags/TagIdentityTest.kt`: `spellings that differ in case, underscores or spacing share one identity on every dialect (ADR 0279)`, `an artist and a general tag with the same text are different tags (ADR 0279)`, `the general namespace on the tag facet is the same type as no namespace (ADR 0279)`, `on underscore sources the source key decodes HTML entities and the match token does not (ADR 0279)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/SearchedTagTotalsTest.kt`: `a searched tag is its type and match token, and a blank spelling is no tag (ADR 0279)`, `spellings of one tag on a source add up without overflowing (ADR 0279)`, `sources combine by the busiest one and an artist and a tag of one name stay apart (ADR 0279)`, `the shown spelling is the most searched one, ties preferring lowercase in any order (ADR 0279)`, `the last searched day is the latest of any spelling on any source (ADR 0279)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/search/TagSuggestionRankingTest.kt`: `spellings of one searched tag add up, so it outranks a tag searched more than either spelling (ADR 0083, 0279)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/recommend/TagAffinityTest.kt`: `two spellings of one searched tag make a repeated search, and an artist and a tag of the same name do not (ADR 0085, 0279)`
- `core-data/src/test/kotlin/com/theoriacodex/data/repository/WatchedTagCountsTest.kt`: `two spellings of one tag on a source share one row and one view counts once (ADR 0279)`, `rows that already split one tag's spellings merge the next time that source is watched (ADR 0279)`, `restoring a legacy split backup after live rows merged keeps one row and never double counts (ADR 0279)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/recommend/HeavyWatchedTagsTest.kt`: `a tag watched under two spellings on a full source never reads fewer views than it had (ADR 0279)`
- `core-domain/src/test/kotlin/com/theoriacodex/domain/tags/SourceTagNormalizationTest.kt`: `a tag saved under one spelling is saved under every spelling of it on that source (ADR 0279)`
- `ui-kit/src/test/kotlin/com/theoriacodex/app/ui/navigation/TrailForkTest.kt`: `a trail tag recorded on another source keeps that source in its chip identity and its request (ADR 0279)`
- `feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerTrailTagActionsTest.kt`: `a suggested tag saved under another spelling offers Remove from saved tags (ADR 0279)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexTagFilterTest.kt`: `Search sites sections follow the post tag sheet, folding the general namespace only on tags and ignoring namespace case (ADR 0279)`, `a linked creator seeds Search sites under their own name on the chosen source (ADR 0279)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/CodexCreatorKeysTest.kt`: `a creator whose artist tag is on their posts is listed once, under the tag, and their creator key still matches (ADR 0279)`, `an artist stays listed beside a general tag of the same name (ADR 0279)`, `a linked creator with posts beyond their artist tag is listed once, as the creator (ADR 0279)`
