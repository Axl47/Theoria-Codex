# 0352. A feed card asks for its animation at once, and the animations just ahead load when the visible cards are done

Status: Accepted

## Context

A feed card's GIF plays only once its whole file is there (ADR 0235), so a card waits for as long as its download takes. Two waits came on top. A card asked for its GIF only after its poster had shown, which cost a full request before the download began. And a GIF behind a poster was never preloaded, though its poster was, so every card that scrolled on started its download from nothing. A GIF without a poster was preloaded with the still pictures, up to twelve at a time and while the visible cards were still loading, so it took bandwidth from the cards the user was looking at.

Measured on GitHub's Android 16 and 17 emulators with the real grid and spool, a local server with 150 ms to the first byte, and a two-column feed of generated GIFs of 0.6, 2.9 and 8.5 MB behind posters. The feed scrolls three pages and rests in between. Times run from the moment a card is on screen to the last byte of its GIF, as the median over six rounds each:

| Link | Rest | Version | First screen, middle card | Later cards, mean | Already there, of 19 | Downloaded |
| --- | --- | --- | --- | --- | --- | --- |
| 80 Mbit/s | 8 s | Before | 2.3 s | 2.1 s | 0 | 103 MB |
| | | Asked with the poster | 2.2 s | 2.1 s | 0 | 103 MB |
| | | And preloaded | 2.1 s | 0.7 s | 12 | 115 MB |
| 80 Mbit/s | 4 s | Before | 2.4 s | 2.1 s | 0 | 103 MB |
| | | Asked with the poster | 2.1 s | 2.1 s | 0 | 103 MB |
| | | And preloaded | 2.1 s | 2.0 s | 1.5 | 104 MB |
| 40 Mbit/s | 8 s | Before | 4.1 s | 3.5 s | 0 | 103 MB |
| | | Asked with the poster | 3.9 s | 3.5 s | 0 | 103 MB |
| | | And preloaded | 3.9 s | 2.3 s | 5 | 115 MB |

Most of a card's wait is the link itself, shared by every card on screen. Only bytes that arrive before the card does can shorten it much.

## Decision

- A card asks for its animation as soon as it may play, together with its poster (`SearchCardImageUpgradeEffect`). The feed's motion gate and the visible-only rule are unchanged. The poster showing does not restart the request. A card that lost both files and starts over waits for its poster as before, so its retries keep the pace of ADR 0301. Still quality upgrades keep waiting for the first picture, because they replace it with the same picture.
- The animations of the cards just ahead load one at a time, nearest first (`FeedAnimationLookaheadEffect`): the same four cards, after the same settling time and in the scroll direction, as the video look-ahead (`FeedLookaheadWindows`, ADR 0263). GIFs without a poster are part of it, and the picture preloader leaves them out.
- They load only while what the feed shows has loaded (`feedLoaded`: every feed player is idle and no visible GIF or ugoira, next swipe or open page is downloading, the condition the video look-ahead already had). Posters and animated WebP load through Coil outside admission and do not hold it back. A change takes effect once it has held for the settling time (0.3 s), which outlasts the 180 ms a card on a moving feed waits: a preload whose card scrolls on is joined by that card before it is cancelled. A GIF preload that is cancelled goes on from what the spool has, unless the server gives the file no version (`ETag` or `Last-Modified`).
- Nothing is preloaded on a metered network, or from a host that is rate limiting the app. A refused preload counts as any first request does; a card's own retries keep the rules of ADR 0301. An animation that failed to preload is not tried again while its card stays just ahead.
- What to preload comes from the post's media (`previewMediaDeliveryPlan`), so it covers every source, Custom Sites included, and animated WebP as well as GIF. A cancelled WebP starts over, because only GIFs go through the spool. Pixiv animations stay out: finding an archive's address takes a request to Pixiv's rate-limited API for every post, which only a card on screen is worth (ADR 0112).
- Rejected: parallel ranges for visible cards. On a simulated link they helped only when packets were lost, and a grid opened 24 connections instead of 8.
- Rejected: playing a card from its growing file. It needs the app's own decoder and a full-size canvas per card, which ADR 0230 and 0235 refuse for memory.

## Consequences

On an unmetered network the feed downloads up to four animations that the user may never scroll to, at full size. They stay in the spool's 512 MB, so a card that comes later, or its post opened in the Viewer, uses them.

On a slow link the look-ahead may never run, because the visible cards never finish. That is intended.

## Applies to

- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/SearchResultCard.kt`: `SearchCardImageUpgradeEffect`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/FeedImagePreloader.kt`: `FeedAnimationLookaheadEffect`, `FeedImagePreloadEffect`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/FeedVideoLookaheadEffect.kt`: `FeedLookaheadWindows`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/FeedVideoLookahead.kt`: `feedLoaded`

## Guarded by

- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedCardRecoveryTest.kt`: `an animated card asks for its animation while its poster still loads, and not again once the poster shows (ADR 0352)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/ui/components/FeedImagePreloadTest.kt`: `the animations of the cards ahead load one at a time, only while what the feed shows has loaded, and never on a metered network or from a host that is limiting us (ADR 0352)`, `a plain post grid preloads the still card images just past what it shows, then the nearest animation (ADR 0352)`
