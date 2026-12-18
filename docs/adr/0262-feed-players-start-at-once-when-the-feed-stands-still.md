# 0262. Feed players start at once when the feed stands still

Status: Accepted

## Context

Two delays sit in front of every feed video start. A card waits `FEED_PLAYER_ACTIVATION_DELAY_MS` (180 ms) after
becoming active before it leases a player (ADR 0090), and the same wait gates the card's whole-file animation
upgrade and its card-size ugoira. `FeedPreviewPlayerPool` then prepares one leased player every
`FEED_PREVIEW_PREPARE_SPACING_MS` (60 ms), so the k-th card of a burst asks for its file about 60·k ms late.

Both came from a long-scroll crash (August 2026). Without them, a rapid fling let every card that crossed the
screen lease a player: one trace inflated 291 card hosts, prepared 102 players and created 202 decoders; another
reached the 16-codec ceiling and the 256 MiB heap. The activation wait keeps cards that pass through in less
than 180 ms on their poster, and the paced queue keeps a fling from starting every new hardware decoder in one
frame; a recycled lease drops out of the queue before it prepares.

Neither protects anything while nothing moves. On a cold start, a newly opened feed or tab, results replacing a
list, or a return to a feed, the set of active cards is what fits on screen, and every card in it plays anyway.
There the delays were pure waiting: 180 ms for every card plus up to 240 ms for the later ones, on top of a
network-bound start of about one second. The owner's diagnostics did not show this wait, because a feed video's
timing record started when the pool gave the player its media.

## Decision

- **Motion.** Every scroll container that holds feed cards reports whether it is scrolling through
  `ProvideFeedMotion` (feed-kit, beside `ProvideFeedViewport`): the feed grids (`AdaptivePostGrid`), shelf columns and rows
  (`ViewerReturnColumn`, `ViewerReturnShelf`), the home tab pager, and Wrapped's pager and slide columns. Scopes
  nest, so a card is moving when its own container or any container around it reports `isScrollInProgress`: a
  drag at any speed, a fling, or an animated scroll such as a tab jump or scroll-to-top. A container still counts
  as moving for two frames after its scroll ends, because a drag's scroll ends before its fling's begins and a
  frame can fall between them; a card that became active there would otherwise start mid-fling. A feed stands
  still only when none of them moves. Codex select-painting holds one scroll for as long as it scrolls at the edge, so its
  frame-by-frame steps read as motion too. A screen transition is not motion: it brings in one screen of cards,
  and the old delay moved the same attach work later into the same 320 ms animation rather than out of it.
- **One shared wait.** `FeedCardGate` decides for all three card starts (video lease, animated upgrade, card
  ugoira). It first holds while a closing Viewer's media settles (`mediaSettling`), which only the video lease
  honoured before, and keeps holding if the Viewer starts returning mid-wait. Then, with the feed standing still,
  it returns at once. While the feed moves it waits up to 180 ms, and returns early once the motion stops, since
  the card is then on a resting screen. A card
  outside every motion scope (lifted copy, Codex detail's list) keeps the full 180 ms, because nothing says whether
  it moves. The triage deck reports its swipe as motion, so a resting card starts at once in For You and in
  Triage alike, and the peek card, which exists only while a swipe drags the deck, keeps the wait.
- **Prepare pacing.** The card asks the pool to pace its prepare only if the feed moves at the moment it leases
  (`FeedCardGate.pacesPlayerStart`); otherwise the pool prepares in the same call. Pacing exists for flings, which can lease
  many players in a burst; a resting screen is bounded by what fits. The Viewer-return resume path and every
  other caller keep the paced queue.
- **Viewer return.** Cards start nothing while the closing Viewer's media settles, and keep the players they
  already hold; once it has settled, the returned feed is a standing feed.
- **Timing.** A feed video's timing record and its `TheoriaPreviewDemandToFirstFrame` trace slice start when the
  card becomes active (`FeedVideoActivation`), so `firstFrame=` in Diagnostics is what the user waited, including
  any activation or settling wait and, for a post whose video comes from its details, the detail lookup. A card
  that leaves before leasing ends its slice abandoned and writes no record. A stopped player that the pool
  prepares later opens its record at that prepare, so `MediaStartListener` keeps a demand noted before then until
  the card pauses the player, and a card resuming its player after the Viewer notes the resume as its demand. A
  player reused warm without a stop keeps the record it has. A card whose preview fails before its first frame keeps
  its activation while the details are looked up again, so the refreshed video's record starts at the first demand
  and `resolveMs` runs up to the lookup's answer; after a shown frame the wait starts over at the failure. The attach slice
  ends with the surface that failed. A card that stops playing before its first frame drops the wait, and a lookup that yields no video ends it.

## Consequences

On a standing first screen of six 1080p cards against the media bench's loopback server (80 Mbps, 150 ms per
new connection; six alternating runs per variant on the owner's phone, debug APKs of this change and of its base
with the same benchmark), the median time from a card being placed to its first frame fell from 843 ms to 591 ms,
and the last card's first frame from 1017 ms to 630 ms. Requests left 250 ms after placement instead of 628 ms.
Six hardware decoders were created in one frame without failing, all six kept playing together, and the longest
main-thread frame stayed about the same (median 112 ms against 108 ms). The recorded `firstFrame=` now tracks the
measured wait: 556 ms against 591 ms from placement, the rest being placement to activation, where before it read
582 ms against 843 ms. The
pool-level `feedScroll` scenario, which never sees the card gate, is unchanged within noise. Scrolling behaves as
before.

`feedStandingStart` checks the autoplay rule as "every card plays or rebuffers toward playing": 1 s after the last
first frame, no card may have an error, a cleared `playWhenReady`, or an idle or ended player, and every card that
is not playing then must resume playing. It first required all six to be playing at that instant, which fails
whenever a card happens to be rebuffering then, as cards do on a link that cannot carry six streams (issue #901). At
the script's default 16 Mbps, six 4 Mbps clips get about two thirds of their bitrate each, so every card rebuffers
in either start: in ten alternating runs per variant (connect 150 ms, first byte 100 ms), this change and its base
with the prepare queue forced back on both rebuffered about eight times per run across the six cards, with no
errors, every stall over within 3 s, and the old check failing 4 of 10 runs here against 8 of 10 with pacing. At 80
Mbps, eight alternating runs each passed the old check every time with no rebuffering beyond one 217 ms stall, and
the immediate start still led (median first frame 588 ms against 699 ms, last card 651 ms against 908 ms).

A new scroll container that holds cards must wrap its content in `ProvideFeedMotion`, or cards inside it that
also sit inside another motion scope will start mid-scroll without the activation wait. Starting all visible
decoders together relies on a resting screen holding fewer cards than the device's codec ceiling; a layout that
shows many more video cards at once would need the pacing back for standing starts.

## Applies to

- `feed-kit/src/main/kotlin/com/theoriacodex/app/ui/components/FeedMotion.kt`: `FeedMotion`, `ProvideFeedMotion`, `LocalFeedMotion`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/FeedCardActivation.kt`: `FeedCardGate`, `rememberFeedCardGate`, `FeedVideoActivation`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/FeedMediaComponents.kt`: `SearchVideoPreview`, `rememberFeedPreviewPlayerState`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/search/SearchResultCard.kt`: `SearchCardImageUpgradeEffect`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/viewer/PixivUgoiraPlayerUi.kt`: `rememberFeedCardGate`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/triage/TriageDeckArea.kt`: `TriageCards`
- `feature-library/src/main/kotlin/com/theoriacodex/app/codex/CodexDragSelect.kt`: `autoScroll`
- `app/src/benchmarkRelease/java/com/theoriacodex/app/benchmark/BenchmarkFixtureActivity.kt`: `ProvideFeedMotion`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/ui/components/PostStaggeredGrid.kt`: `AdaptivePostGrid`
- `feed-kit/src/main/kotlin/com/theoriacodex/app/viewer/ViewerReturnContract.kt`: `ViewerReturnColumn`, `ViewerReturnShelf`
- `app/src/main/java/com/theoriacodex/app/ui/TheoriaHomeDestinations.kt`: `HomePager`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/WrappedRecapScreen.kt`: `ProvideFeedMotion`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/WrappedRecapParts.kt`: `WrappedSlideColumn`
- `media-kit/src/main/kotlin/com/theoriacodex/app/viewer/FeedPreviewPlayerPool.kt`: `FEED_PREVIEW_PREPARE_SPACING_MS`, `FeedPreviewPlayerPool.acquire`
- `app/src/androidTest/java/com/theoriacodex/app/viewer/FeedStandingStartBenchmarkTest.kt`: `feedStandingStart`

## Guarded by

- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/FeedPreviewPrepareTest.kt`: `a stopped player prepared later times its start from the demand noted at its lease (ADR 0262)`, `a demand dropped by a pause does not count against the start after it (ADR 0262)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedVideoResumeTimingTest.kt`: `a card resuming a stopped player times the start from the resume (ADR 0262)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/SearchCardResolutionTest.kt`: `a video refreshed after a playback error is timed from the card's first demand (ADR 0262)`, `a card that left view during the refresh times the refreshed video from its return (ADR 0262)`, `only a card that showed a frame restarts its wait, and it opens no wait while showing (ADR 0262)`, `a failed surface takes its attach slice with it and the replacement opens its own (ADR 0262)`
- `feed-kit/src/test/kotlin/com/theoriacodex/app/search/FeedCardActivationTest.kt`: `every card of a standing feed leases its player at once (ADR 0262)`, `cards that pass through a fling never lease a player (ADR 0262)`, `a card waiting out a fling starts as soon as the fling ends (ADR 0262)`, `a card outside any tracked scroll container keeps the activation delay (ADR 0262)`, `a card in a still list waits while the pager around it moves (ADR 0262)`, `cards wait for a returning Viewer to land and keep the players they hold (ADR 0262)`, `a Viewer that starts returning while a card waits holds the start until it lands (ADR 0262)`, `the gap between a drag and its fling does not start waiting cards (ADR 0262)`, `a card that becomes active between a drag and its fling waits (ADR 0262)`
- `media-kit/src/test/kotlin/com/theoriacodex/app/viewer/FeedPreviewPrepareTest.kt`: `a standing feed prepares every lease at once while a moving one paces them (ADR 0262)`
- Left to prose: that every scroll container holding cards provides motion is a review rule; a container cannot be detected from the card.
