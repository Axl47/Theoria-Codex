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
- The recap block (`StatsShareRecap`) is optional, on by default only for year files, and rebuilt from the posts that survive the profile, Codex and post selection (`buildStatsShareRecap`) using the same creator and rhythm rules as the recap. Its tags are ranked from the surviving posts alone with no lifetime tag affinity (`wrappedSavedHighlights`), so a save or Codex left out can never change which tags win; file, image-text and over-half-share tags are still dropped, and only the top three are sent, exactly as the preview and the Summary card show them. It never carries Series or Anime counts, and its source is a built-in `SourceKey` id or nothing. `parseStatsShare` bounds the year, month, tags and creator, and drops a recap with nothing left.
- A Custom Site's id encodes its host, so a year file also leaves every Custom Site post out of its Codex post lists, along with its opens and viewing time (`shareCodex` with `builtInPostsOnly`), whether or not the recap is included. Without the recap, the preview lists only those built-in Codex posts (keeping unchecked ones visible so they can be rechecked); lifetime files are unchanged and follow [0159](0159-stats-sharing.md).
- With the recap included, a Codex's post list in the year preview also lists that year's saves without viewing stats (including Custom Site saves whose tags, creator or date feed the recap, via `recapSavedPostLabels`), even though those save-only or Custom Site posts are omitted from the exported Codex post list, so every save behind the recap can be left out one by one and a save-only Codex stays reopenable after all its saves are unchecked.
- The entry sits at the top of Stats from December through January, featuring the current year in December and the previous year in January only when that year has data (`wrappedEntryPlacement`), with any other years in a quiet row below Codices; the rest of the year every year is in that quiet row. The entry carries the profile it was computed for and shows only while Stats shows that profile, and it refreshes when Codex membership or, on the primary profile, Series read activity timestamps change (`SeriesRepository.observeReadActivityTimestamps`).
- The open recap, its slide, and whether Back from its Share or Compare handoff returns to it live in the Settings owner (`OpenWrappedRecap`), so opening a post or a handoff and coming back restores the same slide. Leaving Stats or switching profiles closes it, and a recap that finishes loading for a profile no longer active is dropped.
- The recap is built from stored posts without asking any adapter, so `WrappedRecapTags` names the two sources whose artist terms need their own identity rules, nhentai and Hitomi, and takes those rules from core-domain. For every other source an artist's name is also the query for their uploads.

## Consequences

Comparing a year file pairs it with your own figures for the same year. A shared recap's tags can differ from the on-device Tags slide, which weighs lifetime affinity. Giving Series a profile column would let non-primary profiles show their own reading instead of the shared note.

## Applies to

- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/WrappedRecapSource.kt`: `WrappedRecapSource`, `loadRecapSnapshot`, `loadYearShareBundle`, `observeEntryState`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/statistics/StatsShareRecap.kt`: `StatsShareRecap`, `buildStatsShareRecap`, `recapSavedPostLabels`, `sanitizedRecap`, `compareRecaps`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/statistics/StatsShare.kt`: `shareCodex`, `buildStatsShareForProfiles`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/SettingsState.kt`: `OpenWrappedRecap`, `openingPage`, `settingComparison`
- `app-logic/src/main/kotlin/com/theoriacodex/app/statistics/WrappedRecapProjection.kt`: `WrappedRecapProjection`, `wrappedSavedHighlights`, `wrappedEntryPlacement`, `wrappedAvailableYears`, `topCodexSlide`
- `app-logic/src/main/kotlin/com/theoriacodex/app/statistics/WrappedRecapTags.kt`: `normalizedArtistToken`, `artistTermCreatorProfile`
- `app-logic/src/main/kotlin/com/theoriacodex/app/statistics/StatisticsProjection.kt`: `withLiveUsage`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/StatsSharePreview.kt`: `StatsSharePreview`, `ShareRecapToggle`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/StatsScreen.kt`: `StatsScreen`, `StatsOverview`

## Guarded by

- `feature-settings/src/test/kotlin/com/theoriacodex/app/statistics/StatsShareTest.kt`: `an excluded Codex, post or profile never reaches the recap (ADR 0242)`
- `feature-settings/src/test/kotlin/com/theoriacodex/app/statistics/StatsShareTest.kt`: `a custom site that tops the saves is left out instead of named (ADR 0242)`
- `feature-settings/src/test/kotlin/com/theoriacodex/app/statistics/StatsShareTest.kt`: `a year file never carries a Custom Site post key, even without a recap (ADR 0242)`
- `feature-settings/src/test/kotlin/com/theoriacodex/app/statistics/StatsShareTest.kt`: `saves left out of the selection never change the exported top tags (ADR 0242)`
- `feature-settings/src/test/kotlin/com/theoriacodex/app/statistics/StatsShareTest.kt`: `a save-only post is listed in its Codex and unticking it drops its creator and tags (ADR 0242)`
- `feature-settings/src/test/kotlin/com/theoriacodex/app/settings/WrappedRecapSourceTest.kt`: `a year share holds only that year and each profile's own saves (ADR 0242)`
- `feature-settings/src/test/kotlin/com/theoriacodex/app/settings/StatsScreenTest.kt`: `december shows the recap card on top and june moves it to a quiet row below Codices (ADR 0242)`
- `app-logic/src/test/kotlin/com/theoriacodex/app/statistics/WrappedRecapProjectionTest.kt`: `the seasonal card shows in december and in january only for a year with data (ADR 0242)`
- Left to prose: Series reads are global and dated by their last read, which no test can make profile-specific.
