# 0346. Blocking network reads cancel their calls when their coroutine is cancelled

Status: Accepted

## Context

Some media work reads the network on a blocked thread inside a coroutine: the frame sampler hands Media3 data sources
to `MediaMetadataRetriever`, clip export reads a subtitle file through a data source, and the stalled-page rescue
(ADR 0102) runs a second OkHttp call inside the first call's interceptor. Cancelling the coroutine, or the original
call, does not interrupt a socket read, so the thread stayed blocked until the server answered or a 10 to 24 second
read timeout fired, holding its connection and its share of the network the whole time.

`Job.invokeOnCompletion` cannot unblock such a read: a cancelled `withContext` completes only after its block returns,
which is the read it is waiting on. The variant that fires on cancelling is internal coroutines API.

## Decision

- `withCancellableCalls` runs a blocking block next to an unconfined watcher coroutine. The block's data sources make
  their OkHttp calls through `CancellableCalls`, which records every call; when the scope is cancelled the watcher
  cancels them on the cancelling thread, which fails the blocked read at once. A call made after that is cancelled as
  it is made, and the read's resulting `IOException` surfaces as the cancellation.
- The frame sampler and the clip export's subtitle read build their clients with it.
- The stalled-page rescue registers an `EventListener` on the original call, so cancelling the original cancels the
  rescue call too, also while it still waits for headers.

## Consequences

A new blocking read that runs under a coroutine should use `withCancellableCalls` rather than check `isActive`
between reads. Running the watcher unconfined means a cancel never waits for a free dispatcher thread, which matters
when many reads are blocked at once.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/network/CancellableCalls.kt`: `CancellableCalls`, `withCancellableCalls`
- `media-kit/src/main/kotlin/com/theoriacodex/app/network/StalledPageRescue.kt`: `executeRescue`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoPlaybackInfrastructure.kt`: `sampleFrames`, `dataSourceFactory`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/EpisodeClipExport.kt`: `loadSubtitleCues`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/CancellableReadsTest.kt`: `cancelling a frame sample abandons its read at once, even while the server stalls (ADR 0346)`, `cancelling a read with cancellable calls abandons it at once, even while the server stalls (ADR 0346)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/network/StalledPageRescueTest.kt`: `cancelling the call abandons a rescue that is still waiting for its headers (ADR 0346)`
