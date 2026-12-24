# 0344. Similar searches a post's rarest tags where the source has no related posts

Status: Accepted

## Context

Only Pixiv, nhentai and the gelbooru.com family answer a related-posts request, so every other source, custom sites
included, had no Similar at all. Each of them can search its own tags.

## Decision

`RelatedPostsLoader` supports every registered adapter. One that is not a `RelatedPostsSourceAdapter` gets
`RareTagSearch`: the post's two rarest general, character or series tags, its stored predictions among them, searched
newest first within the source's term limit through the shared single-source search. A listing post with no tags at
all is read in full first, through the shared post resolutions. The post's named creators, file and image-text tags,
the `original` series placeholder and predictions the tagger finds on most pictures are left out, and so is any tag the source's count answer files under
artists or upkeep (`TagKind.ARTIST`, `TagKind.META`).

Counts come from the post itself, from the source's tag-count lookup for general tags, and, on a source with typed
search, from its typed lookup for character, series and namespaced tags, so typed counts never enter the plain tag
store; elsewhere a character is counted as the plain tag it is there. Tags on at least 10 posts come
first, rarest first; then tags on 2 to 9 posts, largest first; then uncounted tags, the post's own before predictions,
then those the tagger finds on fewer pictures, characters before general tags before series. A short result widens to
each of the two tags alone, both at once, and a failed search only fails Similar when every search failed. The whole
search has 12 seconds (`BUDGET_MS`), less than its callers allow, and then returns the posts found so far; with none it
fails as timed out. The tagger looks at a post
only when it has fewer than two tags of its own, and its predictions are spelled the source's way. Similar gives up
after `TRAIL_PAGE_TIMEOUT_MS`.

For You tops up from the creator when Similar yields fewer cards than it asks for, skipping copies of the cards
Similar already gave.

## Consequences

A new source gets Similar from `search` alone; tag counts make its choice better. Asking costs up to three searches,
a count lookup (one request per tag on sources without a batch tag list, bounded by the lookup's timeout, which
keeps the counts that arrived), and
for a post without tags one post read and possibly a tagger look. An artist that a source lists as a plain tag is
recognised only where its count answer gives a kind: Danbooru and Gelbooru sites. `RelatedPostsLoading.within` limits
Similar to a media kind: For You in Animated mode, and a Similar trail opened from a Viewer showing only animated
posts, search with the source's animated term where the term budget allows, and the shared search drops the stills
either way.

Because every registered source now supports Similar, its Similar chip runs the online search first even when the
Library model is ready (Similar in Library stays on hold and in More), and a like in Search, Codex, Recents or Library
opens a related shelf on these sources too.

## Applies to

- `feed-kit/src/main/kotlin/com/theoriacodex/app/related/RelatedPostsLoader.kt`: `RelatedPostsLoader`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/related/RareTagSearch.kt`: `RareTagSearch`
- `app/src/main/java/com/theoriacodex/app/ui/trails/TrailSpecs.kt`: `similarTrailPager`
- `feature-discover/src/main/kotlin/com/theoriacodex/app/recommend/ForYouDeckViewModel.kt`: `askForMore`, `similarTo`

## Guarded by

- `feed-kit/src/test/kotlin/com/theoriacodex/app/related/RareTagSearchTest.kt`: `a source without related posts searches the two rarest telling tags (ADR 0344)`, `tags the source files under artists or upkeep are never searched (ADR 0344)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/related/RareTagSearchTest.kt`: `a short pair result widens to each tag alone (ADR 0344)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/related/RareTagSearchTest.kt`: `a one term source searches single tags only (ADR 0344)`, `an animated only search asks the source for animated posts (ADR 0344)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/related/RareTagSearchTest.kt`: `every tag is counted however many the post has (ADR 0344)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/related/RareTagSearchTest.kt`: `a listing without tags reads them from the post itself (ADR 0344)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/related/RareTagSearchTest.kt`: `predictions are spelled for the source and keep their kind (ADR 0344)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/related/RareTagSearchTest.kt`: `a failed pair search still widens to each tag (ADR 0344)`, `the two single tag searches run side by side (ADR 0344)`, `posts already found are kept when another search never answers (ADR 0344)`, `Similar that found nothing in time says it timed out (ADR 0344)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/related/RareTagSearchTest.kt`: `a source without a count lookup ranks by how rarely the tagger sees each tag (ADR 0344)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/related/RareTagSearchTest.kt`: `typed tags are counted by their own lookup, never the plain tag store (ADR 0344)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/related/RareTagSearchTest.kt`: `a character on a source without typed search is counted as a plain tag (ADR 0344)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/related/RareTagSearchTest.kt`: `a tagless post whose read fails reports the failure (ADR 0344)`
- `core-sources/src/test/kotlin/com/theoriacodex/sources/danbooru/DanbooruSourceAdapterTest.kt`: `tag counts carry the category the site files each tag under (ADR 0041, 0344)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouAskForMoreTest.kt`: `a short Similar list is topped up from the creator (ADR 0344)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouAskForMoreTest.kt`: `the creator top-up skips a copy of the Similar card (ADR 0344)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouStillsTest.kt`: `Animated only makes the shelf and the similar posts a like asks for search animated posts (ADR 0344)`
- `app/src/test/java/com/theoriacodex/app/ui/trails/TrailSpecsTest.kt`: `Similar from a feed showing only animated posts searches animated posts (ADR 0344)`
