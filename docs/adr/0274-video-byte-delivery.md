# 0274. Time video delivery at the player and count only socket reads as network traffic

Status: Accepted

## Context

HTTP headers can arrive well before the body. A reader can also discard a prefix or finish filling a buffer while playback is idle. Reporting an adopted buffer as network traffic gives the bandwidth estimator a sample of memory copy speed.

## Decision

- Time the first positive read returned by the outer data source on each playback binding, even when response sniffing is off. Keep attribution per source so overlapping playlist, media and separate audio reads cannot borrow each other's path. Discard an empty transfer's candidate and keep a drained buffer's metadata until delivery. The direct listener without a read wrapper uses its first positive transfer callback.
- Give a queued Viewer episode its own binding. Preserve its earliest delivery relative to when the item became current, including negative offsets for preloaded bytes. Replacing a binding excludes its late callbacks.
- Report every callback for the adopted head as local. Retain its joined path, protocol and response metadata. The producer owns the wire traffic. Only actual socket continuations contribute to the player's bandwidth estimate.

## Consequences

The player gets no bandwidth sample for a joined head. Load totals still include the bytes consumed from it. No synthetic transfer time is needed. GIFs keep their separate committed-byte clock.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/diagnostics/MediaResponse.kt`: `SniffingDataSource`
- `media-kit/src/main/kotlin/com/theoriacodex/app/diagnostics/MediaStartListener.kt`: `MediaStartListener`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/EarlyVideoHeads.kt`: `AdoptingHttpDataSource`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerEpisodeHandoff.kt`: `ViewerEpisodeHandoff`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/diagnostics/MediaResponseTest.kt`: `a discarded range prefix and a buffered transfer end cannot signal delivery before the outer read returns bytes (ADR 0274)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/diagnostics/MediaStartListenerTest.kt`: `a queued episode keeps the delivery time before handoff separate from the outgoing episode (ADR 0274)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/EarlyVideoHeadsTest.kt`: `a partly buffered head stays joined and only its continuation counts as network (ADR 0274)`
