# 0086. Statistics keep every recorded post, avoid reading posts on timer ticks, and attribute only direct Codex launches

Status: Accepted

## Context
Usage time updates every tick, while content statistics depend on stored posts and shared copies can leave a post out.

## Decision
- `CodexStatisticsSummary` keeps every recorded post so a shared copy can leave one out and rerank the rest.
- `SavedContentStatistics` is a process-only projection; timer updates never read Posts, and `withLiveUsage` overlays live monotonic time without rebuilding content, source or tag statistics.
- Projections are scoped to one profile: `StatisticsProjection.build` takes the profile's lifetime and `buildYear` one `YearlyStatistics`, adding only the live slices dated in that year. Live usage is a `ScopedUsageDurationDelta`, so it reaches only the summary, and the `ProfileStatistics.overall` row, of the profile it was measured for.
- Only direct Codex launches carry collection attribution (`statisticsCodexId`); Recents keeps its own launch identity.

## Consequences
Opening a post from Recents never counts toward a Codex.

## Applies to
- `app-logic/src/main/kotlin/com/theoriacodex/app/statistics/StatisticsProjection.kt`: `CodexStatisticsSummary`, `SavedContentStatistics`, `withLiveUsage`, `statisticsCodexId`, `buildYear`
- `core-data/src/main/kotlin/com/theoriacodex/data/repository/Repositories.kt`: `ScopedUsageDurationDelta`
- `feature-settings/src/main/kotlin/com/theoriacodex/app/settings/SettingsStatisticsSource.kt`: `SettingsStatisticsSource`

## Guarded by

- `app-logic/src/test/kotlin/com/theoriacodex/app/statistics/StatisticsProjectionTest.kt`: `a Codex summary keeps every recorded post beyond its top five (ADR 0086)`, `only a launch from a Codex carries a Codex id (ADR 0086)`, `live usage reaches only the summary of its own profile (ADR 0086)`, `a past year keeps every recorded day and only that year's live usage (ADR 0086)`
- `app/src/test/java/com/theoriacodex/app/settings/SettingsStatisticsSourceTest.kt`: `profile rows hold their own totals and saved posts and live usage reaches only the tracked profile (ADR 0086)`
