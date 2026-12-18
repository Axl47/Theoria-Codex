# 0301. Feed cards retry a decoder error once

Status: Accepted

## Context

A feed card gave up on video at its first player error and stayed on its poster until it left composition, so one
transient decoder error could stop a visible card from autoplaying. Many cards decode at once and Android may
reclaim a codec from any of them. The Viewer already retries decoder errors once.

## Decision

- One list of decoder errors and one retry delay (`isRetryableDecoderError`, `VIDEO_DECODER_RETRY_DELAY_MS`,
  media-kit) serve the Viewer and the feed.
- A card prepares its player again, once per lease. A second error, or any other error, falls back to the poster.
- The card owns the pending retry. It runs only while the card's playback is active, so a card behind the Viewer or
  in the background takes no decoder for it, and a recycled lease drops it.
- The start timing record stays open across the retry, so the retried start is measured from the card's demand
  instead of ending as a failure.

## Consequences

A card whose decoder cannot start gives up 250 ms later than before. A card that plays for a long time gets one
retry until it is leased again.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoDecoderRetry.kt`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/FeedMediaComponents.kt`: `FeedPreviewPlayerState`, `feedPreviewPlayerListener`
- `media-kit/src/main/kotlin/com/theoriacodex/app/diagnostics/MediaStartListener.kt`: `noteMediaRetry`

## Guarded by

- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedVideoDecoderRetryTest.kt`: `a card retries a decoder error once and falls back on the second (ADR 0301)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedVideoDecoderRetryTest.kt`: `a card falls back at once on an error a retry cannot fix (ADR 0301)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedVideoDecoderRetryTest.kt`: `a different error while a retry waits falls back (ADR 0301)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedVideoDecoderRetryTest.kt`: `a card that stops playing holds its retry until it plays again (ADR 0301)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedVideoDecoderRetryTest.kt`: `a retry dropped with its lease leaves the next lease its own (ADR 0301)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedVideoDecoderRetryTest.kt`: `any order of errors, stops and releases gives each lease one retry (ADR 0301)`
