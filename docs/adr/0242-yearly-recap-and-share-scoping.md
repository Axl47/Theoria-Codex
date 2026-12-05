# 0242. The yearly recap mixes profile and global sources deliberately, and a year share's recap comes only from what survives the selection

Status: Accepted

## Context

The yearly recap ("Wrapped") combines four sources with different scopes and clocks. Yearly usage statistics are per profile. Codex saves and likes are per profile, but a like is also written into the profile's Likes Codex, and imports stamp hundreds of saves within seconds. The Series and Anime tables have no profile column, and re-opening a chapter overwrites its `last_read_at`. A shared stats file goes to another person, so anything derived from it must not reveal what the sender left out.

## Decision

- The recap is a frozen snapshot of the active profile's year (`WrappedRecapSource.loadRecapSnapshot`): yearly statistics with live, unsaved usage added only when the tracker is on the same profile and only for slices dated in that year (`YearlyStatistics.withLiveUsage`), that profile's Codex items, its likes in the year, and its lifetime tag affinity. Background updates never reshape an open recap.
- Saved posts count once: a like is a subset of saved posts, never added to them. Saves stamped in bulk (`BULK_IMPORT_MIN_ITEMS` within `BULK_WINDOW_MS`) are left out of the rhythm, peak month and first-save claim. Media formats come from the shared `postFormat`, so Pixiv ugoira is Animated and a Danbooru webm is Video.
- Series and Anime are global. A read entry counts in the year of its `last_read_at`, so a chapter re-opened later moves to the later year. Their slides show on the primary profile, or on another profile only for the kind it spent time on, marked as shared across profiles. Years with only Series reads appear only for the primary profile (`wrappedAvailableYears`).
- Top Codex and Most revisited merge every Codex in the profile's yearly statistics, so a Codex deleted mid-year keeps its snapshotted name. Virtual `system:` Codices and the Likes Codex never win Top Codex.
- A year share (`loadYearShareBundle`) holds only that year: each profile's yearly totals, posts saved that year and that year's Codex activity, never lifetime totals. Codices with saves but no activity are listed so they can be left out.
- The recap block (`StatsShareRecap`) is optional, on by default only for year files, and rebuilt from the posts that survive the profile, Codex and post selection (`buildStatsShareRecap`) using the same tag, creator and rhythm rules as the recap. Tag affinity is used only when exactly one profile is included. It never carries Series or Anime counts, and its source is a built-in `SourceKey` id or nothing, so a Custom Site's host never leaves the device. `parseStatsShare` bounds the year, month, tags and creator, and drops a recap with nothing left.
- The entry sits at the top of Stats from December through January, featuring the current year in December and the previous year in January only when that year has data (`wrappedEntryPlacement`); the rest of the year it is a quiet row below Codices.

## Consequences

Comparing a year file pairs it with your own figures for the same year. A recap across several profiles ranks tags without any profile's affinity. Giving Series a profile column would let non-primary profiles show their own reading instead of the shared note.

## Applies to

- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/WrappedRecapSource.kt`: `WrappedRecapSource`, `loadRecapSnapshot`, `loadYearShareBundle`, `observeEntryState`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/statistics/StatsShareRecap.kt`: `StatsShareRecap`, `buildStatsShareRecap`, `sanitizedRecap`, `compareRecaps`
- `app-logic/src/main/kotlin/com/theoriacodex/app/statistics/WrappedRecapProjection.kt`: `WrappedRecapProjection`, `wrappedSavedHighlights`, `wrappedEntryPlacement`, `wrappedAvailableYears`, `topCodexSlide`
- `app-logic/src/main/kotlin/com/theoriacodex/app/statistics/StatisticsProjection.kt`: `withLiveUsage`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/StatsSharePreview.kt`: `StatsSharePreview`, `ShareRecapToggle`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/StatsScreen.kt`: `StatsScreen`, `StatsOverview`

## Guarded by

- `feature-settings/src/test/kotlin/com/theoriacodex/app/statistics/StatsShareTest.kt`: `an excluded Codex, post or profile never reaches the recap (ADR 0242)`
- `feature-settings/src/test/kotlin/com/theoriacodex/app/statistics/StatsShareTest.kt`: `a custom site that tops the saves is left out instead of named (ADR 0242)`
- `feature-settings/src/test/kotlin/com/theoriacodex/app/settings/WrappedRecapSourceTest.kt`: `a year share holds only that year and each profile's own saves (ADR 0242)`
- `feature-settings/src/test/kotlin/com/theoriacodex/app/settings/StatsScreenTest.kt`: `december shows the recap card on top and june moves it to a quiet row below Codices (ADR 0242)`
- `feature-settings/src/test/kotlin/com/theoriacodex/app/settings/StatsScreenTest.kt`: `january features last year only when it has a recap (ADR 0242)`
- Left to prose: Series reads are global and dated by their last read, which no test can make profile-specific.
