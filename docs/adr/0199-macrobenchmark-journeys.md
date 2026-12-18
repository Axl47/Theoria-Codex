# 0199. Benchmark journeys use the real UI and judge playback from sampled pixels, skipping autoplay checks on emulator decoders

Status: Accepted

## Context

The performance journeys exist to prove that every visibly presented animated card plays at once. Player state flags and synthetic navigation can report success while nothing moves on screen, and the emulator's video decoders cannot play the fixture's twelve videos together.

## Decision

- `completeFiveFeedJourney` uses the real bottom navigation, collection card and creator action; there is no synthetic feed switching. After the journey sends the app Home, it resumes by reordering the existing fixture activity to the front (`FLAG_ACTIVITY_REORDER_TO_FRONT`); there is no `CLEAR_TASK` and no production launcher activity, and the journey checks the session identity is unchanged so route owners were retained.
- `requireChangingMedia`, which the five-feed journeys (`mixedMediaFiveFeedJourney`, `durationAcquisitionFiveFeedJourney`) use, samples the actual image surface of every visible preview (`screenshotSamples`), so paused frames, spinner-only previews and `isPlaying`-only reports cannot satisfy it; all visible identities must advance, siblings included. The Search autoplay scenarios (`searchConcurrentAutoplayScroll`, `searchDurationEnrichmentConcurrentAutoplayScroll`) and the Viewer benchmarks (`viewerRepeatedSwipes`, `viewerChromeToggle`) still judge playback from the player's `Playing` content description (`reportsPlaying`). The For You deck presents one card, which must play like any visible preview; Feed previews (`requireMovingFeedPreviews`) require at least two visible. The Viewer snapshot comes from the benchmark-only receiver in the app and gives the canonical identity and fitted image bounds, so moving controls cannot satisfy pixel sampling. `requirePreviewLeaseCount` asks that same receiver, which answers from the application-owned player pool.
- `visiblePreviews` retries the whole snapshot when a node goes stale, since dropping one stale node could omit a visibly playing sibling.
- `assumeSearchAutoplayDecodersAvailable` skips the Search autoplay scenarios on emulators (`Build.HARDWARE` of `goldfish` or `ranchu`): the goldfish H.264 decoder has four host slots, Media3 falls back to the software decoder for the rest, and from about six software decoders on at least one card stops playing. Phones decode them all in hardware, so the simultaneous-autoplay assertion runs there unchanged.
- `agedStatisticsViewerSwipes` measures Viewer swipes against a lifetime-sized statistics store, which fresh fixture profiles never reach. `AgedStatistics` generates it from a fixed seed and writes it through `DataStoreStatisticsRepository` before the container starts, instead of committing a file: the seeded file always has the store's current schema and cap, and since the generator lives in `app/src/fixtures` the workload hash changes whenever the data does.
- The baseline-profile generator drives the paths users repeat most through the offline fixture app, so no provider is contacted.
- The journey's codex holds copies of the feed posts with their own ids and a known duration. For You hides liked and saved posts, so a codex holding the feed's own posts left the deck with nothing to deal; the known duration keeps Codex detail from starting duration probes the duration journey does not count.
- The `journey_series` scenario adds the offline series fixtures (solid-colour pages, a generated episode) so the generator and `seriesReaderAndDeck` cover the Series tab, a series page, the vertical reader and For You deck swipes, which the five-feed journeys never reach. The fixture sets the manga to the vertical reader because its default, left-to-right paging, would profile the paged reader the Viewer already covers. The steps live once, in `benchmark-journeys/`, which both test modules depend on, so the profile records the path the benchmark times. Each step waits for its result (a later reader page, the previous deck card gone), so a gesture that did nothing fails instead of yielding a thinner profile. The benchmark kills the process before each iteration so every one starts the reader and deck cold, as a first visit does.
- Adding this journey changed no measured speed. On the phone (S24+, Android 17, six iterations each, 2026-12-18), the profile with it and the profile before it gave the same frame times; either profile against none cut each iteration's slowest frame from about 44 ms to about 30 ms and its frames over 16.7 ms from 15 to 6. Its value is coverage of screens the profile did not reach before.

## Consequences

Emulators cannot establish simultaneous autoplay; only a phone can. A new journey step that checks playback should assert on sampled pixels or the lease receiver, not on player state. `AgedStatisticsTest` checks that the aged file reopens through the store unchanged, that every source holds exactly the watched-tag cap, and that viewing the journey's first eight posts evicts more than once.

## Applies to

- `macrobenchmark/src/main/java/com/theoriacodex/macrobenchmark/MixedMediaFeedJourney.kt`: `completeFiveFeedJourney`, `requireChangingMedia`, `requireMovingFeedPreviews`, `viewerPreviewSnapshot`, `visiblePreviews`, `requirePreviewLeaseCount`, `completeViewerSwipes`
- `macrobenchmark/src/main/java/com/theoriacodex/macrobenchmark/TheoriaMacrobenchmark.kt`: `assumeSearchAutoplayDecodersAvailable`, `agedStatisticsViewerSwipes`, `seriesReaderAndDeck`
- `benchmark-journeys/src/main/kotlin/com/theoriacodex/journeys/SeriesDeckJourney.kt`: `seriesReaderAndDeck`, `awaitSeriesJourney`, `fixtureJourneyIntent`
- `app/src/benchmarkRelease/java/com/theoriacodex/app/benchmark/BenchmarkAppJourney.kt`: `codexCopy`, `BenchmarkAppJourney.create`
- `app/src/fixtures/java/com/theoriacodex/app/fixtures/AgedStatistics.kt`: `AgedStatistics.write`, `AgedStatistics.statistics`, `AgedStatistics.postTags`
- `baseline-profile/src/main/java/com/theoriacodex/baselineprofile/BaselineProfileGenerator.kt`: `feedViewerAndSearchEditor`, `seriesReaderAndForYouDeck`

## Guarded by

- `macrobenchmark/src/main/java/com/theoriacodex/macrobenchmark/TheoriaMacrobenchmark.kt`: `private fun UiObject2.reportsPlaying(): Boolean`, `private val EMULATOR_HARDWARE = setOf("goldfish", "ranchu")`, `Build.HARDWARE in EMULATOR_HARDWARE`
- `scripts/benchmark_results.py`: `"seriesReaderAndDeck": (5, frames),`
- Left to prose: the journeys run only on a device, so a host check sees declarations, not behaviour; the pins catch an emulator set or skip condition widened on its own line, not one continued on the next line. The player-state reader staying private to the Search and Viewer benchmarks keeps the five-feed journey on pixel samples, but a hand-written content-description check there would pass unseen. Real navigation, the `REORDER_TO_FRONT` resume and session identity, the per-feed visible minimums, stale-node retries, that every Search autoplay scenario calls the emulator skip, and that the baseline-profile variant ships without network access (the fixture verifier checks only the benchmark APK) are device or build-output facts.
