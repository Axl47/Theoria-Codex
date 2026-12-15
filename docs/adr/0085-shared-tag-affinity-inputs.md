# 0085. Affinity inputs are built once per profile from its library and rebuilt only when the library changes

Status: Accepted

## Context
Building affinity reads every kept post's tags, and watched posts change constantly. Old Likes were saved with only some tags, and profile switches must not mix one profile's data with another's.

## Decision
- `shareTagAffinityInputs` builds `SharedTagAffinity` in a scope from the first reader, following profile switches. Likes, Codex posts and saved tags are read under the active profile (`flatMapLatest` on the profile), so a switch drops the previous profile's reads; saved searches carry no profile, so each profile counts only the tags it has a signal of its own for ([0297](0297-saved-search-interest-needs-the-profiles-own-signal.md)). A failed read gives empty inputs and retries with backoff from 1 s doubling to about a minute.
- The kept-library part (`KeptTagEvidence`) rebuilds only when the library changes; statistics are mapped to the counters affinity reads, so writes of usage time or other counters rebuild nothing.
- Inputs are built in two stages. Kept posts are weighted by date when the kept-library part or the picture predictions change (`DatedKeptTags`); a statistics write then only attaches watched counts, searches and the saved tags that count, as of that same moment, so watching a post never re-weights the kept ones. A reader that needs weights as of now calls `agedTo`.
- Library posts are the profile's own Codices including the Likes collection, whose copies hold each Liked post's every tag. A Like saved before every tag was stored kept only the provider's first ones, alphabetically, so the stored copy's tags are merged with the Like's own; a copy saved later with fewer tags does not drop the Like's tags.
- Library posts and their save dates are read together, and a post without a date is left out until its date arrives (a Like has a date of its own, so it counts from its own tags meanwhile). So a post saved a moment ago never counts as undated and new, and a post whose date never arrives holds back only itself.
- A post both Liked and in a Codex is one kept post. A search counts once under every source it ran on, so a tag's busiest source is its search count; its spellings on a source add up and an artist and a general tag of one name count apart (`searchedTagTotals`, [0279](0279-one-tag-identity.md)).
- `respellChosen` re-spells saved tags and searches for the source For You fills, since they carry no source.
- `latest` is empty until built, and for a moment after a profile switch holds the last profile's; `forProfile` waits out the switch. Only predictions on kept posts count, so analysing a For You candidate changes nothing.

## Consequences
Stored Like data shapes from earlier releases stay supported.

## Applies to
- `app-logic/src/main/kotlin/com/theoriacodex/app/recommend/TagAffinity.kt`: `tagAffinityInputs`, `KeptTagEvidence`, `DatedKeptTags`, `respellChosen`, `SharedTagAffinity`, `shareTagAffinityInputs`, `retryDelayMs`

## Guarded by

- `app-logic/src/test/kotlin/com/theoriacodex/app/recommend/SharedTagAffinityTest.kt`: `a profile's inputs wait out a switch that has not reached them (ADR 0085)`, `inputs follow the active profile and read only its own Codices (ADR 0085)`, `a failing library read gives empty inputs at once and retries after a pause that doubles up to its cap (ADR 0085)`, `a read still running for the previous profile never reaches the latest inputs after a switch (ADR 0085)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/recommend/SharedTagAffinityTest.kt`: `a post saved while its save date is still on the way never counts as new (ADR 0085)`, `a Library post whose save date never arrives is left out and the rest still count (ADR 0085)`, `watching a post does not re-weight the kept posts (ADR 0085)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/recommend/TagAffinityTest.kt`: `a Like learns every tag of the Library's copy of its post, not only the ones it stored (ADR 0085)`, `a post both Liked and in a Codex is one point of interest (ADR 0085, 0087)`, `one search across several sources is not a repeated search (ADR 0085)`, `two spellings of one searched tag make a repeated search, and an artist and a tag of the same name do not (ADR 0085, 0279)`, `a chosen tag's weight, scaled by how recently it was searched, moves to its spelling on the source For You fills (ADR 0085)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/recommend/ForYouInterestsTest.kt`: `picture evidence counts kept posts' confident predictions, weighted by score (ADR 0072, 0085)`
- Left to prose: that a usage-time write rebuilds nothing and the kept-library part rebuilds only when the library changes is unguarded: it is a cost choice and the inputs come out the same either way.
