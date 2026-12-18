# 0344. Similar searches a post's rarest tags where the source has no related posts

Status: Accepted

## Context

Only Pixiv, nhentai and the gelbooru.com family answer a related-posts request, so every other source, custom sites
included, had no Similar at all. Each of them can search its own tags.

## Decision

`RelatedPostsLoader` supports every registered adapter. One that is not a `RelatedPostsSourceAdapter` gets
`RareTagSearch`: the post's two rarest general, character or series tags, its stored predictions among them, searched
newest first within the source's term limit. Creator names and file or image-text tags are left out, and a tag on
fewer than 10 posts ranks behind the usable ones. A short result widens to each of the two tags alone. The tagger
looks at a post only when it has fewer than two tags of its own.

For You tops up from the creator when Similar yields fewer cards than it asks for.

## Consequences

A new source gets Similar from `search` alone; tag counts make its choice better. A source without counts takes
character tags first and then post order. Asking costs a count lookup and up to three searches. The search does not
filter by media kind, so For You in Animated mode relies on the creator top-up more on image-heavy sources.

## Applies to

- `feed-kit/src/main/kotlin/com/theoriacodex/app/related/RelatedPostsLoader.kt`: `RelatedPostsLoader`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/related/RareTagSearch.kt`: `RareTagSearch`

## Guarded by

- `feed-kit/src/test/kotlin/com/theoriacodex/app/related/RareTagSearchTest.kt`: `a source without related posts searches the two rarest telling tags (ADR 0344)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/related/RareTagSearchTest.kt`: `a short pair result widens to each tag alone (ADR 0344)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/related/RareTagSearchTest.kt`: `a one term source searches single tags only (ADR 0344)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouDeckViewModelTest.kt`: `a short Similar list is topped up from the creator (ADR 0344)`
