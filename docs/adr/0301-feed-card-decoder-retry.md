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
- A visible card on its poster then asks again after 1, 2, 4 and up to 60 seconds, doubling, or later when the host
  names a time (`feedCardRetryDelayMs`). A rate limit that names no time waits 15, 30, then 60 seconds. One retry asks
  for each of the card's files again, so it waits as long as the longest of their waits. Every media path therefore
  keeps the host's headers with its failure: `SpoolFailure.Http` and `MediaHttpException` carry them, as Coil's and
  Media3's errors do. It does so for errors
  that can pass: decoder errors, network errors, 408, 429 and 5xx. A refusal such as 404, or a file that cannot be
  decoded, keeps the poster. A card off screen or behind the Viewer waits.
- A retry never starts or prolongs a rate-limit hold ([0050](0050-source-host-outages-and-challenges.md)), which would
  keep the site's search refused for as long as a refused card stays on screen. A card's retry therefore marks its
  requests (`UnrecordedRateLimits`), and a marked request's 429 is not recorded. The mark travels as a tag on Coil's
  request, on the spool's request for a GIF, and on every request of the player's data source, so it covers segments
  and separate audio. A download several users share is unmarked as soon as one of them is not a retry. Any other
  request for a picture, GIF or video records every 429: a card the user scrolls to, a prefetch, the Viewer, and the
  picture tagger, which pauses on the hold. The address alone cannot decide this, since the tagger asks for the same
  files as the cards. A Pixiv archive loads through one download that several cards share, so none is recorded when
  a card or page on screen asked for it.
- A card does not wait for the hold to end. Most refusals seen in feeds are bursts, such as a media host that takes six
  downloads at once, which pass in seconds, while a hold without a named time is a ten-minute guess. One request a
  minute per visible card finds out soon after the host answers.
- A card whose video address could not be looked up asks again on the same waits. A rate-limited lookup is a source
  call, so it waits until the card is shown again.
- Animated images and Pixiv animations follow the same rule. A Pixiv frame list is a source call, so it sends nothing
  during a hold; one refused for a card holds the other frame lists only, never the source
  ([0112](0112-pixiv-ugoira-playback.md)).
- The card owns the pending retry. It runs only while the card's playback is active, so a card behind the Viewer or
  in the background takes no decoder for it, and a recycled lease drops it.
- The start timing record stays open across the retry, so the retried start is measured from the card's demand
  instead of ending as a failure.

## Consequences

A card whose decoder cannot start gives up 250 ms later than before. A host that stays down gets one round of requests
per visible card every minute, so after a long outage, of the host or of the phone's connection, a card can take a
minute to notice; scrolling it away and back asks at once. A first try can move a hold's end by the few seconds in
which the player or the spool repeats it, and the one decoder retry of a lease can record a 429 of its own. A video's
count of failures does not reset when it plays, so a file whose decoder fails partway each time cannot restart in a
tight loop.

## Applies to

- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoDecoderRetry.kt`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/FeedCardRetry.kt`: `feedCardRetryDelayMs`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/SearchResultCard.kt`: `CardVideoFailure`, `SearchCardImageProgress`, `SearchCardImageUpgradeEffect`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/viewer/PixivUgoiraPlayerUi.kt`: `PixivUgoiraPlayer`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/FeedMediaComponents.kt`: `FeedPreviewPlayerState`, `feedPreviewPlayerListener`
- `media-kit/src/main/kotlin/com/theoriacodex/app/diagnostics/MediaStartListener.kt`: `noteMediaRetry`
- `core-sources/src/main/kotlin/com/theoriacodex/sources/http/RateLimitInterceptor.kt`: `UnrecordedRateLimits`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/FeedCardRetryTest.kt`: `only a failure that can pass is retried, whichever player or loader reports it (ADR 0301)`, `each failure in a row waits longer, and longest at a rate limit that names no time (ADR 0301)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/network/AppHttpClientsTest.kt`: `a picture or video asked for again still marks its host, since only a card's own retry is left out (ADR 0301)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/CardRetryRateLimitTest.kt`: `a picture, GIF or video a card asks for again leaves a 429 out of the site's hold, and any other request records it (ADR 0301)`, `a GIF download started by a card's retry records a 429 once someone else takes it over, and the other way round (ADR 0301)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/PixivUgoiraRateLimitTest.kt`: `the tagger's own 429 holds the source even while a card is asking for the same frame list (ADR 0301)`, `a 429 for an archive holds its host when a warm-up meets it, not when a card on screen does (ADR 0301)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/media/spool/MediaSpoolRefusalTest.kt`: `a 429 that names a long wait ends the download at once, and a card waits that long (ADR 0233, 0301)`, `a 503 that names a wait is tried four times, and a card waits that long (ADR 0233, 0301)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedCardRecoveryTest.kt`: `a visible video card the host keeps refusing plays once it answers, untouched (ADR 0301)`, `a video the host does not have is not asked for again after the player gives up (ADR 0301)`, `a visible card keeps asking a site that answers 429 without prolonging its hold, and plays within a minute of its answer (ADR 0301)`, `a card whose first try fails another way starts no hold when its retries meet a 429 (ADR 0301)`, `a refused card that left the screen asks again only when it is back (ADR 0301)`, `an animated card whose download fails animates once it loads, with or without a poster (ADR 0301)`, `a Pixiv animation whose frame list fails is asked for again while its card shows (ADR 0301)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedVideoDecoderRetryTest.kt`: `a card retries a decoder error once and falls back on the second (ADR 0301)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedVideoDecoderRetryTest.kt`: `a card falls back at once on an error a retry cannot fix (ADR 0301)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedVideoDecoderRetryTest.kt`: `a different error while a retry waits falls back (ADR 0301)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedVideoDecoderRetryTest.kt`: `a card that stops playing holds its retry until it plays again (ADR 0301)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedVideoDecoderRetryTest.kt`: `a retry dropped with its lease leaves the next lease its own (ADR 0301)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedVideoDecoderRetryTest.kt`: `any order of errors, stops and releases gives each lease one retry (ADR 0301)`
