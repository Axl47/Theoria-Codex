# 0085. Affinity inputs are built once per profile from its library and rebuilt only when the library changes

Status: Accepted

## Context
Building affinity reads every kept post's tags, and watched posts change constantly. Old Likes were saved with only some tags, and profile switches must not mix one profile's data with another's.

## Decision
- `shareTagAffinityInputs` builds `SharedTagAffinity` in a scope from the first reader, following profile switches. Likes, Codex posts and saved tags are read under the active profile (`flatMapLatest` on the profile), so a switch drops the previous profile's reads; saved searches carry no profile, so each profile counts only the tags it has a signal of its own for ([0297](0297-saved-search-interest-needs-the-profiles-own-signal.md)). A failed read gives empty inputs and retries with backoff from 1 s doubling to about a minute.
- The kept-library part (`KeptTagEvidence`) rebuilds only when the library changes; statistics are mapped to the counters affinity reads, so writes of usage time or other counters rebuild nothing.
- Inputs are built in two stages. Kept posts are weighted by date when the kept-library part or the picture predictions change (`DatedKeptTags`); a statistics write then only attaches watched counts, searches and the saved tags that count, as of that same moment, so watching a post never re-weights the kept ones. A reader that needs weights as of now calls `agedTo`.
- Library posts and their save dates come from the profile's one shared snapshot ([0296](0296-the-library-is-one-incremental-snapshot.md)), so a Like, a save or a removal rereads only the posts it changed, and a post always arrives with its date. The snapshot says which posts are liked, so every like and unlike moves it, even one with no stored copy. Like rows are read once per snapshot, for their tags and times, instead of observed beside it: a second stream made every Like weigh the whole Library twice.
- A liked post counts the tags of its stored copy and of its Like row. A Like saved before every tag was stored kept only the provider's first ones, alphabetically, and a Like restored by an older build's Undo of Clear Likes can have no stored copy at all, only its row. Reading the rows costs far less than the weighing, so they stay the safety net on any phone, with no back-fill and no done-flag; filling the rows on every write (#1446) was rejected as permanent work for the same tags.
- A post both Liked and in a Codex is one kept post. A search counts once under every source it ran on, so a tag's busiest source is its search count; its spellings on a source add up and an artist and a general tag of one name count apart (`searchedTagTotals`, [0279](0279-one-tag-identity.md)).
- `respellChosen` re-spells saved tags and searches for the source For You fills, since they carry no source.
- `latest` is empty until built, and for a moment after a profile switch holds the last profile's; `forProfile` waits out the switch. Only predictions on kept posts count, so analysing a For You candidate changes nothing.

## Consequences
On a 5,000-post Room library (Robolectric, 30 Likes after warm-up), a Like reached the shared inputs in a median 107 ms against 201 ms with separate reads. The first build of the inputs took about as long as before. From its first reader on, affinity keeps the active profile's snapshot in memory; it held its own copy of the same posts before.

Stored Like data shapes from earlier releases stay supported.

## Applies to
- `app-logic/src/main/kotlin/com/theoriacodex/app/recommend/TagAffinity.kt`: `tagAffinityInputs`, `KeptTagEvidence`, `DatedKeptTags`, `respellChosen`, `SharedTagAffinity`, `shareTagAffinityInputs`, `retryDelayMs`

## Guarded by

- `app-logic/src/test/kotlin/com/theoriacodex/app/recommend/SharedTagAffinityTest.kt`: `a profile's inputs wait out a switch that has not reached them (ADR 0085)`, `inputs follow the active profile and read only its own Codices (ADR 0085)`, `a failing library read gives empty inputs at once and retries after a pause that doubles up to its cap (ADR 0085)`, `a read still running for the previous profile never reaches the latest inputs after a switch (ADR 0085)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/recommend/SharedTagAffinityTest.kt`: `a Like the Library holds no copy of, or a poorer copy, counts every tag it was saved with (ADR 0085)`, `a Like row read ahead of the snapshot that holds it counts only once the snapshot does (ADR 0085)`, `watching a post does not re-weight the kept posts (ADR 0085)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/recommend/TagAffinityTest.kt`: `a Like learns every tag of the Library's copy of its post, not only the ones it stored (ADR 0085)`, `a post both Liked and in a Codex is one point of interest (ADR 0085, 0087)`, `one search across several sources is not a repeated search (ADR 0085)`, `two spellings of one searched tag make a repeated search, and an artist and a tag of the same name do not (ADR 0085, 0279)`, `a chosen tag's weight, scaled by how recently it was searched, moves to its spelling on the source For You fills (ADR 0085)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/recommend/ForYouInterestsTest.kt`: `picture evidence counts kept posts' confident predictions, weighted by score (ADR 0072, 0085)`
- Left to prose: that a usage-time write rebuilds nothing and the kept-library part rebuilds only when the library changes is unguarded: it is a cost choice and the inputs come out the same either way.
