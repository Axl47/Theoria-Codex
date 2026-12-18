# 0301. Save suggestions are read ahead of the first open

Status: Accepted

## Context

The first post opened after a start waited seconds for its Save suggestion. On a phone with 907 saved posts in 22 Codices (debug build), the median from opening to the suggestion was 3.6 s: reading and decoding the Library snapshot of [0296](0296-the-library-is-one-incremental-snapshot.md) and then indexing its tags for relevance. Every part was paid once, by the first open.

## Decision

- 3 s after the app's content is composed, and only while the app is on screen, the shell warms `SaveSuggestionSource`: the active profile's Library snapshot, cover candidates and relevance index are built once, with no post to rank.
- Both shared flows keep that last value after their upstream stops, so a first open answers from memory and a change made since is applied when the upstream restarts.
- Warming only collects the flows the Viewer already uses. It adds no second read path.
- Since a kept value can now answer the first open after a profile switch, `observe` emits only for the active profile: a tap on another profile's Codex would save there.

## Consequences

- The active profile's decoded Library is in memory from the first seconds of every start, not from the first opened post. This narrows "nothing is read while nothing collects" in 0296.
- A post opened before the delay ends still pays for the read; one opened while warming joins the read in progress.
- For a short moment after a change made with no post open, a first open can show the ranking from before it, as a later open already could.

## Applies to

- `app/src/main/java/com/theoriacodex/app/ui/QuickSaveProvision.kt`: `rememberQuickSave`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/SaveSuggestionSource.kt`: `SaveSuggestionSource.warm`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/codex/CodexSaveRelevanceLoader.kt`: `CodexSaveRelevanceLoader.warm`

## Guarded by

- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/SaveSuggestionSourceTest.kt`: `a warmed source answers the first open from memory, with no Library read left to wait for (ADR 0301)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/SaveSuggestionSourceTest.kt`: `opens settle on a scan of the Library however warm-ups, edits and idle time interleave (ADR 0301)`
- `feature-library/src/test/kotlin/com/theoriacodex/app/codex/SaveSuggestionSourceTest.kt`: `a warmed source never suggests the Codices of a profile that is no longer active (ADR 0301)`
- Left to prose: the delay, and the time saved, need a device.
