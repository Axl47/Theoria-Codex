# 0344. Similar searches a post's rarest tags where the source has no related posts

Status: Accepted

## Context

Only Pixiv, nhentai and the gelbooru.com family answer a related-posts request, so every other source, custom sites
included, had no Similar at all. Each of them can search its own tags.

## Decision

`RelatedPostsLoader` supports every registered adapter. One that is not a `RelatedPostsSourceAdapter` gets
`RareTagSearch`: the post's two rarest general, character or series tags, its stored predictions among them, searched
newest first within the source's term limit through the shared single-source search. A listing post with no tags of
its own is read in full first. Every tag is counted, the post's named creators, file and image-text tags and the
`original` series placeholder are left out, and a tag on fewer than 10 posts ranks behind the usable ones. A short
result widens to each of the two tags alone. The tagger looks at a post only when it has fewer than two tags of its
own, and its predictions are spelled the source's way, characters as characters.

For You tops up from the creator when Similar yields fewer cards than it asks for.

## Consequences

A new source gets Similar from `search` alone; tag counts make its choice better. A source without counts takes
character tags first and then post order. Asking costs a count lookup (one request per tag on sources that count
through autocomplete, bounded by the count lookup's timeout), up to three searches, and for a post without tags one
post read and possibly a tagger look. An artist that a source lists as a plain tag is not recognised as the creator. The search does not
filter by media kind, so For You in Animated mode relies on the creator top-up more on image-heavy sources.

## Applies to

- `feed-kit/src/main/kotlin/com/theoriacodex/app/related/RelatedPostsLoader.kt`: `RelatedPostsLoader`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/related/RareTagSearch.kt`: `RareTagSearch`

## Guarded by

- `feed-kit/src/test/kotlin/com/theoriacodex/app/related/RareTagSearchTest.kt`: `a source without related posts searches the two rarest telling tags (ADR 0344)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/related/RareTagSearchTest.kt`: `a short pair result widens to each tag alone (ADR 0344)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/related/RareTagSearchTest.kt`: `a one term source searches single tags only (ADR 0344)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/related/RareTagSearchTest.kt`: `every tag is counted however many the post has`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/related/RareTagSearchTest.kt`: `a listing without tags reads them from the post itself`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/related/RareTagSearchTest.kt`: `predictions are spelled for the source and keep their kind`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouDeckViewModelTest.kt`: `a short Similar list is topped up from the creator (ADR 0344)`
