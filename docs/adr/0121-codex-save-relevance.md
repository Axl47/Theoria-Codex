# 0121. Codex relevance for save surfaces is shared, warm for a few seconds and never shows placeholders

Status: Accepted

## Context

The hold menu, info sheet and one-tap saves ask about the same posts and search at different times.

## Decision

- Requests are keyed by posts and search; the saved library and its tag rarity are observed once and shared, rescoring the retained snapshot only when the library changes. A request stays warm 5 s after its last collector leaves (carrying scores from the hold menu to the picker); the library stops 5 s after the last request.
- `SavedLibrary` reads every saved post's tags once per snapshot, into tag rarity and one tag total per Codex, so ranking a post costs its own tags times the Codices rather than the whole library. How many saved posts match each search group is counted once per search and snapshot and shared by every request: each saved post is matched once however many Codices hold it, by one `IncludeTermMatcher` that normalizes each of its tags once rather than once per search term (on a phone, debug build, 907 posts in 22 Codices: 1.0 s to 0.4 s).
- A request's own posts take freshly read picture tags before the library index holds them. Saved posts are scored from the library's index alone, including a saved copy of the post being asked about; that moves only the score of a Codex already holding it, which the Viewer's dock never suggests (a picker for several posts can still reorder a Codex holding only some of them). Summing per Codex also changes rounding order, so Codices equal on paper can tie exactly and fall to the usual tie-break.
- `scores` is null until the first scoring so collectors never see a placeholder.

## Consequences

Surfaces open on existing scores.

## Applies to

- `feed-kit/src/main/kotlin/com/theoriacodex/app/codex/CodexSaveRelevanceLoader.kt`: `CodexSaveRelevanceLoader`, `Lookup`
- `app-logic/src/main/kotlin/com/theoriacodex/app/codex/CodexSaveRelevance.kt`: `SavedLibrary`, `SavedCodex`, `GroupMatches`
- `core-domain/src/main/kotlin/com/theoriacodex/domain/query/GroupedSearchMatching.kt`: `IncludeTermMatcher`

## Guarded by

- `app-logic/src/test/kotlin/com/theoriacodex/app/codex/CodexSaveRelevanceTest.kt`: `one library snapshot answers each search as a fresh snapshot would (ADR 0121)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/codex/CodexSaveRelevanceLoaderTest.kt`: `a post's freshly read picture tags rank it before the library index holds them (ADR 0121)`
- `core-domain/src/test/kotlin/com/theoriacodex/domain/query/GroupedSearchMatchingTest.kt`: `one matcher per query counts the groups each post matches as a term-by-term scan does (ADR 0121)`
- Left to prose: request sharing and the retention windows predate this section and are covered by untagged tests in `CodexSaveRelevanceLoaderTest.kt`; computing once per snapshot is a cost choice no test observes.
