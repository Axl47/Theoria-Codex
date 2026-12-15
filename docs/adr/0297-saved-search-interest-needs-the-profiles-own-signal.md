# 0297. A saved search is a profile's interest only with that profile's own signal

Status: Accepted

## Context

Saved searches are device-wide, while Likes, Codices, saved tags and statistics belong to a profile. Every saved search's tags counted as standing interest, at the full explicit weight, for every profile. A new profile therefore inherited the tags another profile had saved, and since its interests were not empty, For You skipped the trending lanes a new profile starts from.

## Decision

- Saved searches stay device-wide: every profile sees and runs the same list.
- A saved search's tag is standing interest for a profile only when that profile has searched the tag at least once or has kept (Liked or put in a Codex) a post carrying it. With that signal it counts in full, like a saved tag ([0087](0087-tag-affinity-scoring.md)); without it, it counts for nothing.
- Watching a post that carries the tag is not a signal, since a feed shows posts nobody chose.
- A profile's own saved tags need no other signal.

## Consequences

A tag added to a saved search by editing it counts once the search is run or a matching post is kept. One search is enough here, where a searched tag that is in no saved search needs a repeated one ([0085](0085-shared-tag-affinity-inputs.md)). If saved searches ever belong to a profile, this rule can go and all of a profile's saved searches count again.

## Applies to

- `app-logic/src/main/kotlin/com/theoriacodex/app/recommend/TagAffinity.kt`: `KeptTagEvidence`, `savedSearchTags`, `withStatistics`

## Guarded by

- `app-logic/src/test/kotlin/com/theoriacodex/app/recommend/TagAffinityTest.kt`: `a saved search is an explicit interest only for a profile that has searched or kept its tag (ADR 0297)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/recommend/SharedTagAffinityTest.kt`: `another profile's saved search never reaches a new profile's interests (ADR 0297)`
- `feature-discover/src/test/kotlin/com/theoriacodex/app/recommend/ForYouCoordinatorTest.kt`: `a profile with nothing but the device's saved searches starts from trending lanes (ADR 0297)`
