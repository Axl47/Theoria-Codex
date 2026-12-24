# 0141. The tag suggestion store seeds from a bundled asset, bounds its size, and survives damaged files and failed writes

Status: Accepted

## Context

Search autocomplete reads tags and counts from a local store that is filled by providers, seeded from a bundled asset, and persisted to `tag_suggestions.json`. Compose reads counts while merges run, files written by older builds (Gson) must keep loading, and a damaged file or entry must not cost the user the whole cache.

## Decision

- `loadSeedTagSuggestions` reads the bundled `tag_store.json`; an unreadable asset yields no suggestions rather than failing. `parseSeedTagSuggestions` decodes each source list and each entry on its own, so a malformed list or entry skips only itself.
- The persisted snapshot (`TagStoreSnapshot`) uses nullable lists so a damaged source list or entry does not discard the whole cache.
- `FileBackedTagSuggestionStore` charges every entry's approximate persisted size (`estimatedBytes`, never persisted, recomputed by `copy`) against a total byte budget. After seeding, the estimate is rebuilt from scratch (`rebuildByteEstimateLocked`) so a seed past the budget gets trimmed.
- Counts and series types are read from an immutable index (`factsBySource`, `@Volatile`) published under the store lock, so Compose-driven `getCount` and `namesSeries` reads never wait on merges. Entries sharing a lookup key fill each other's gaps there, the newest one winning. Trimmed sources republish their index, because otherwise `getCount` would keep answering for tags the store dropped.
- Each source's trending refresh time is persisted with the trending tags (`trendingRefreshedAt`). `SearchSuggestionCoordinator` and the For You lanes stamp it when a fetch starts (`markTrendingRefreshed`), whatever the fetch returns, so the `TRENDING_REFRESH_INTERVAL_MS` window holds across process restarts and a failed or rate-limited fetch is not repeated on every cold start; an empty cache still forces a fetch.
- A stored count is how many posts a tag has on its source. Iwara and Paheal never say, and their trending tags are only what one listing page repeats, so those carry no count. Their order is what ranks them, as with Pixiv, so a tag seen again moves up until the next trending refresh. Loading drops the page-sampled counts older builds saved for these two sources (`SOURCES_WITHOUT_COUNTS`); remove that once two releases have shipped after v2.4.0.
- A persistence failure keeps the dirty version pending so `flush`, the write-behind retry or the next lifecycle flush can retry it, and the failure reaches whoever flushed (ADR 0215); cancellation still propagates.
- A suggestion that arrives without a facet gets one only for nhentai (`legacySuggestionTaxonomy`), whose tag types are the namespaces its searches use. Every other source's untyped suggestion stays a plain tag.

## Consequences

Autocomplete keeps working with a missing asset, a half-damaged cache or a failing disk, at the cost of a stale on-disk copy until a later write succeeds. Changing the persisted schema must keep loading the Gson-era and sparse files pinned by the goldens.

## Applies to

- `feature-search/src/main/kotlin/com/theoriacodex/app/search/TagSuggestionSeedData.kt`: `loadSeedTagSuggestions`, `parseSeedTagSuggestions`, `TagSeedFile`
- `feature-search/src/main/kotlin/com/theoriacodex/app/search/TagSuggestionStore.kt`: `FileBackedTagSuggestionStore`, `factsBySource`, `persistPending`, `rebuildByteEstimateLocked`, `TagStoreSnapshot`, `CachedSuggestion.estimatedBytes`, `trendingRefreshedAt`, `legacySuggestionTaxonomy`, `SOURCES_WITHOUT_COUNTS`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/iwara/IwaraSourceAdapter.kt`: `trendingTags`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/rule34/Rule34PahealSourceAdapter.kt`: `trendingTags`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/SearchSuggestionCoordinator.kt`: `shouldRefreshTrending`, `fetchTrendingForSource`

## Guarded by

- `feature-search/src/test/kotlin/com/theoriacodex/app/search/TagSuggestionStoreTest.kt`: `counts an older build sampled from one page are dropped on load (ADR 0141)`
- `core-sources/src/test/kotlin/com/theoriacodex/sources/iwara/IwaraSourceAdapterTest.kt`: `trending tags are ordered by one page of posts and carry no post count (ADR 0141)`
- `core-sources/src/test/kotlin/com/theoriacodex/sources/rule34/Rule34PahealSourceAdapterTest.kt`: `trending tags are ordered by one page of posts and carry no post count (ADR 0141)`
