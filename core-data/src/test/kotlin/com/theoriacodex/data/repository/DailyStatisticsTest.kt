package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.newDataStoreScope
import com.theoriacodex.data.storage.closeDataStores
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DailyStatisticsTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun `midnight slices retain foreground Other and respect a DST day (ADR 0030)`() {
        val zone = ZoneId.of("America/New_York")
        val start = LocalDate.of(2026, 3, 7).atTime(23, 59, 59).atZone(zone).toInstant()
        val slices = splitDailyUsage(start, zone, UsageDurationDelta(totalMs = 3_000L))
        assertEquals(listOf(1_000L, 2_000L), slices.map { it.usage.totalMs })
        assertTrue(slices.all { it.usage.browsingMs + it.usage.watchingMs + it.usage.codexMs == 0L })
        val dstStart = LocalDate.of(2026, 3, 8).atStartOfDay(zone).toInstant()
        val dst = splitDailyUsage(dstStart, zone, UsageDurationDelta(totalMs = 24 * 3_600_000L,
            watchingMs = 24 * 3_600_000L))
        assertEquals(listOf(23 * 3_600_000L, 3_600_000L), dst.map { it.usage.watchingMs })
        val series = splitDailyUsage(start, zone, UsageDurationDelta(totalMs = 3_000L, animeMs = 3_000L))
        assertEquals(listOf(1_000L, 2_000L), series.map { it.usage.animeMs })
        assertTrue(series.all { it.usage.readingMs == 0L && it.usage.watchingMs == 0L })
    }

    @Test fun `long sessions split across every day up to a decade and never beyond it`() {
        val start = LocalDate.of(2024, 1, 1).atStartOfDay(ZoneOffset.UTC).toInstant()
        val twoYears = splitDailyUsage(start, ZoneOffset.UTC, UsageDurationDelta(totalMs = 731 * DAY_MS))
        assertEquals(731, twoYears.size)
        assertEquals(LocalDate.of(2024, 1, 1), twoYears.first().date)
        val hostile = splitDailyUsage(start, ZoneOffset.UTC, UsageDurationDelta(totalMs = Long.MAX_VALUE / 1_000L))
        assertEquals(3_660, hostile.size)
    }

    @Test fun `a session over New Year splits general and Codex time into both years`() = runTest {
        val zone = ZoneId.of("America/Puerto_Rico")
        val clock = Clock.fixed(LocalDate.of(2027, 1, 1).atTime(0, 10).atZone(zone).toInstant(), zone)
        val repository = InMemoryStatisticsRepository(clock = clock)
        val start = LocalDate.of(2026, 12, 31).atTime(23, 55).atZone(zone).toInstant()
        val slices = splitDailyUsage(start, zone, UsageDurationDelta(totalMs = 900_000L, watchingMs = 900_000L))

        repository.addUsage(DEFAULT_MAIN_PROFILE_ID, slices, CodexUsageTarget("codex", "PIXIV:1", video = true, codexName = "Cats"))

        val first = repository.observeYear(DEFAULT_MAIN_PROFILE_ID, 2026).first()!!.statistics
        val second = repository.observeYear(DEFAULT_MAIN_PROFILE_ID, 2027).first()!!.statistics
        assertEquals(300_000L to 600_000L, first.watchingMs to second.watchingMs)
        assertEquals(300_000L to 600_000L, first.totalForegroundMs to second.totalForegroundMs)
        val post = { statistics: LifetimeStatistics -> statistics.codexStatistics.getValue("codex").posts.getValue("PIXIV:1").videoMs }
        assertEquals(300_000L to 600_000L, post(first) to post(second))
        assertEquals("Cats", second.codexStatistics.getValue("codex").name)
        val lifetime = repository.observeLifetime(DEFAULT_MAIN_PROFILE_ID).first()
        assertEquals(900_000L, lifetime.codexStatistics.getValue("codex").watchingMs)
        assertEquals(setOf(LocalDate.of(2026, 12, 31), LocalDate.of(2027, 1, 1)), lifetime.history.keys)
    }

    @Test fun `history is bounded by calendar age and count without changing lifetime totals (ADR 0030)`() = runTest {
        val directory = temporary.newFolder()
        val today = LocalDate.of(2026, 11, 2)
        val scope = newDataStoreScope()
        try {
            val repository = DataStoreStatisticsRepository(directory, scope,
                clock = Clock.fixed(today.atStartOfDay(ZoneId.of("UTC")).toInstant(), ZoneId.of("UTC")))
            val slices = (0L..450L).map { DailyUsageDuration(today.minusDays(it), UsageDurationDelta(totalMs = 10L)) }
            repository.addUsage(DEFAULT_MAIN_PROFILE_ID, slices)
            val result = repository.observeLifetime(DEFAULT_MAIN_PROFILE_ID).first()
            assertEquals(400, result.history.size)
            assertEquals(today.minusDays(399), result.history.keys.min())
            assertEquals(4510L, result.totalForegroundMs)
            assertEquals(4000L, result.history.values.sumOf { it.totalForegroundMs })
            assertEquals(listOf(2026, 2025), repository.observeAvailableYears(DEFAULT_MAIN_PROFILE_ID).first())
            val earlier = repository.observeYear(DEFAULT_MAIN_PROFILE_ID, 2025).first()!!
            assertEquals(LocalDate.of(2025, 8, 9), earlier.coverage.firstDatedActivity)
            assertEquals(145, earlier.statistics.history.size)
            val stored = Json.parseToJsonElement(directory.resolve(DATASTORE_STATISTICS_FILE_NAME).readText()).jsonObject
                .getValue("profiles").jsonObject.getValue(DEFAULT_MAIN_PROFILE_ID).jsonObject
            assertEquals(0, stored.getValue("lifetime").jsonObject.getValue("history").jsonObject.size)
            assertEquals(451, stored.getValue("years").jsonObject.values.sumOf { it.jsonObject.getValue("history").jsonObject.size })
        } finally {
            scope.closeDataStores()
        }
    }

    private companion object {
        const val DAY_MS = 86_400_000L
    }
}
