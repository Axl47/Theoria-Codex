# 0301. Feed cards retry errors that can pass

Status: Accepted

## Context

A feed card gave up on video at its first player error and stayed on its poster until it left composition, so one
transient decoder error could stop a visible card from autoplaying. Many cards decode at once and Android may
reclaim a codec from any of them. The Viewer already retries decoder errors once.

The same fallback held for every other error. A host that refuses more than a few downloads at once answers the rest
with an error, Media3 gives up after four tries, and the card then waited for nothing until it was scrolled away or a
post was opened and closed. On an API 36 emulator, with a host refusing more than six downloads at once and five pages
scrolled fast, three or four of ten visible cards never played in 2.2.0, 2.3.0 and 2.4.0.

## Decision

- One list of decoder errors and one retry delay (`isRetryableDecoderError`, `VIDEO_DECODER_RETRY_DELAY_MS`,
  media-kit) serve the Viewer and the feed.
- A card prepares its player again, once per lease. A second error, or any other error, falls back to the poster and
  gives the player back.
- A visible card on its poster then asks again after 1, 2, 4, 8 and at most 15 seconds, or later when the host names a
  time (`feedCardRetryDelayMs`). A rate limit that names no time waits 15, 30, then 60 seconds. It does so for errors
  that can pass: decoder errors, network errors, 408, 429 and 5xx. A refusal such as 404, or a file that cannot be
  decoded, keeps the poster. A card off screen or behind the Viewer waits.
- Animated images and Pixiv animations follow the same rule. A Pixiv frame list waiting out a rate limit keeps its own
  ([0112](0112-pixiv-ugoira-playback.md)).
- The card owns the pending retry. It runs only while the card's playback is active, so a card behind the Viewer or
  in the background takes no decoder for it, and a recycled lease drops it.
- The start timing record stays open across the retry, so the retried start is measured from the card's demand
  instead of ending as a failure.

## Consequences

A card whose decoder cannot start gives up 250 ms later than before. A host that stays down gets one round of requests
per visible card every 15 seconds. A video's count of failures does not reset when it plays, so a file whose decoder
fails partway each time cannot restart in a tight loop.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoDecoderRetry.kt`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/FeedCardRetry.kt`: `feedCardRetryDelayMs`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/SearchResultCard.kt`: `CardVideoFailure`, `SearchCardImageProgress`, `SearchCardImageUpgradeEffect`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/viewer/PixivUgoiraPlayerUi.kt`: `PixivUgoiraPlayer`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/FeedMediaComponents.kt`: `FeedPreviewPlayerState`, `feedPreviewPlayerListener`
- `media-kit/src/main/kotlin/com/theoriacodex/app/diagnostics/MediaStartListener.kt`: `noteMediaRetry`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/FeedCardRetryTest.kt`: `only a failure that can pass is retried, whichever player or loader reports it (ADR 0301)`, `each failure in a row waits longer, and longest at a rate limit that names no time (ADR 0301)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedCardRecoveryTest.kt`: `a visible video card the host keeps refusing plays once it answers, untouched (ADR 0301)`, `a video the host does not have is not asked for again after the player gives up (ADR 0301)`, `a refused card that left the screen asks again only when it is back (ADR 0301)`, `an animated card whose download fails animates once it loads, with or without a poster (ADR 0301)`, `a Pixiv animation whose frame list fails is asked for again while its card shows (ADR 0301)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedVideoDecoderRetryTest.kt`: `a card retries a decoder error once and falls back on the second (ADR 0301)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedVideoDecoderRetryTest.kt`: `a card falls back at once on an error a retry cannot fix (ADR 0301)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedVideoDecoderRetryTest.kt`: `a different error while a retry waits falls back (ADR 0301)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedVideoDecoderRetryTest.kt`: `a card that stops playing holds its retry until it plays again (ADR 0301)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedVideoDecoderRetryTest.kt`: `a retry dropped with its lease leaves the next lease its own (ADR 0301)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedVideoDecoderRetryTest.kt`: `any order of errors, stops and releases gives each lease one retry (ADR 0301)`
