package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.data.storage.withDataStoreScope
import com.theoriacodex.data.storage.MemoryStateCell
import com.theoriacodex.data.storage.WriteBehind
import com.theoriacodex.data.storage.closeDataStores
import com.theoriacodex.data.storage.newDataStoreScope
import com.theoriacodex.domain.model.SourceKey
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProfileStatisticsTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun `a legacy store splits by profile and year without counting anything twice (ADR 0030)`() = runTest {
        val directory = temporary.newFolder()
        directory.resolve(DATASTORE_STATISTICS_FILE_NAME).writeText(LEGACY_FILE)
        val scope = newDataStoreScope()
        try {
            val repository = DataStoreStatisticsRepository(directory, scope, clock = clockAt(LocalDate.of(2027, 1, 5)))
            val profiles = repository.observeAllProfiles().first()
            assertEquals(setOf(MAIN, ALT), profiles.keys)

            val main = profiles.getValue(MAIN)
            assertEquals(listOf(2025, 2026, 2027), main.years.keys.sorted())
            assertEquals(listOf(2L, 7L, 1L), main.years.values.sortedBy { it.year }.map { it.statistics.appOpenCount })
            assertEquals(listOf(100L, 50L, 25L), main.years.values.sortedBy { it.year }.map { it.statistics.totalForegroundMs })
            assertEquals(10L, main.years.values.sumOf { it.statistics.appOpenCount })
            val legacy = main.years.getValue(2026)
            assertEquals(3L to 2L, legacy.statistics.watchedPostCount to legacy.statistics.forYouSaveCount)
            assertEquals(StatisticsCoverage(LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 1), 1, true), legacy.coverage)
            assertFalse(main.years.getValue(2025).coverage.hasUndatedLegacyActivity)
            assertEquals(setOf("system_likes_codex", "profile_codex_main", "system:saved", "legacy-main"), legacy.statistics.codexStatistics.keys)
            assertEquals(mapOf("system:followed" to 4L), legacy.statistics.codexEntryCounts)

            val lifetime = repository.observeLifetime(MAIN).first()
            assertEquals(10L to 150L, lifetime.appOpenCount to lifetime.totalForegroundMs)
            assertEquals(legacy.statistics.codexStatistics.keys, lifetime.codexStatistics.keys)
            assertEquals(3, lifetime.history.size)

            val alt = profiles.getValue(ALT)
            val altCodices = setOf("system_likes_codex_alt", "profile_codex_alt_x")
            assertEquals(altCodices, alt.lifetime.codexStatistics.keys)
            assertEquals(mapOf("profile_codex_alt_x" to 3L), alt.lifetime.codexEntryCounts)
            assertEquals(altCodices, alt.years.getValue(LEGACY_STATISTICS_YEAR).statistics.codexStatistics.keys)
            assertTrue(alt.years.getValue(LEGACY_STATISTICS_YEAR).coverage.hasUndatedLegacyActivity)
            assertEquals(listOf(LEGACY_STATISTICS_YEAR), repository.observeAvailableYears(ALT).first())
        } finally {
            scope.closeDataStores()
        }
    }

    @Test fun `an empty legacy store decodes to no profiles`() {
        listOf("""{"schemaVersion":2}""", """{"schemaVersion":3,"statistics":{"searchesByTagSeeded":true}}""", "{}").forEach { raw ->
            assertEquals(raw, emptyMap<String, ProfileStatisticsSnapshot>(), decode(raw))
        }
    }

    @Test fun `an invalid profile store is rejected so the store resets and keeps the original aside`() {
        val valid = """{"years":{"2026":{"history":{"2026-01-01":{"appOpenCount":1}},"appOpenCount":1}}}"""
        assertEquals(1L, decode("""{"schemaVersion":4,"profiles":{"$MAIN":$valid}}""").getValue(MAIN).years.getValue(2026).statistics.appOpenCount)
        listOf(
            """{" ":$valid}""",
            """{"$MAIN":{"years":{"26":{}}}}""",
            """{"$MAIN":{"years":{"1969":{}}}}""",
            """{"$MAIN":{"years":{"2026":{"history":{"2025-12-31":{"appOpenCount":1}}}}}}""",
            """{"$MAIN":{"years":{"2026":{"history":{"2026-01-01":{"appOpenCount":-1}}}}}}""",
            """{"$MAIN":{"years":{"2026":{"codexStatistics":{"c":{"posts":{"p":{"opens":-1}}}}}}}}""",
            """{"$MAIN":{"lifetimeWatchedByTag":[{"source":"PIXIV","tag":"cat","count":-1}]}}""",
            """{"$MAIN":{"lifetimeWatchedTagFloors":{"PIXIV":-1}}}""",
            """{"$MAIN":{"undatedLegacyYears":["1969"]}}""",
        ).forEach { profiles ->
            assertTrue(profiles, runCatching { decode("""{"schemaVersion":4,"profiles":$profiles}""") }.isFailure)
        }
    }

    @Test fun `each profile and year records separately and lifetime is the sum (ADR 0030)`() = runTest {
        val cell = MemoryStateCell(emptyMap<String, ProfileStatisticsSnapshot>())
        val lastDay = CellStatisticsRepository(cell, clockAt(LocalDate.of(2026, 12, 31)))
        val newYear = CellStatisticsRepository(cell, clockAt(LocalDate.of(2027, 1, 1)))

        lastDay.recordAppOpen(MAIN)
        newYear.recordAppOpen(MAIN)
        newYear.recordForYouSave(MAIN)
        newYear.recordCodexEntry(ALT, "profile_codex_alt_x", "Alt codex")

        assertEquals(listOf(2027, 2026), newYear.observeAvailableYears(MAIN).first())
        assertEquals(2L, newYear.observeLifetime(MAIN).first().appOpenCount)
        val year = newYear.observeYear(MAIN, 2027).first()!!
        assertEquals(1L to 1L, year.statistics.appOpenCount to year.statistics.forYouSaveCount)
        assertEquals(StatisticsCoverage(LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 1), 1, false), year.coverage)
        val alt = newYear.observeYear(ALT, 2027).first()!!.statistics
        assertEquals("Alt codex", alt.codexStatistics.getValue("profile_codex_alt_x").name)
        assertEquals(setOf(LocalDate.of(2027, 1, 1)), alt.history.keys)
        assertEquals(0L, newYear.observeLifetime(ALT).first().appOpenCount)
        assertNull(newYear.observeYear(ALT, 2026).first())
    }

    @Test fun `yearly watched tags keep their own smaller cap (ADR 0030)`() = runTest {
        val repository = InMemoryStatisticsRepository(clock = clockAt(LocalDate.of(2026, 5, 1)))
        repeat(YEARLY_WATCHED_TAGS_PER_SOURCE + 20) { repository.recordWatchedPost(MAIN, SourceKey.GELBOORU, setOf("tag-$it")) }

        assertEquals(YEARLY_WATCHED_TAGS_PER_SOURCE + 20, repository.observeLifetime(MAIN).first().watchedByTag.size)
        val year = repository.observeYear(MAIN, 2026).first()!!.statistics
        assertTrue(year.watchedByTag.size <= YEARLY_WATCHED_TAGS_PER_SOURCE)
        assertEquals(mapOf(SourceKey.GELBOORU to 1L), year.watchedTagFloors)
    }

    @Test fun `a retired or blank profile drops writes inside the update (ADR 0026)`() = runTest {
        val guard = ProfileLibraryWriteGuard()
        val repository = InMemoryStatisticsRepository(clock = clockAt(LocalDate.of(2026, 5, 1)), writeGuard = guard)
        guard.retire(ALT)

        repository.recordAppOpen(ALT)
        repository.recordAppOpen(" ")
        repository.addUsage(ALT, listOf(DailyUsageDuration(LocalDate.of(2026, 5, 1), UsageDurationDelta(totalMs = 5L))))
        repository.recordAppOpen(MAIN)

        assertEquals(setOf(MAIN), repository.observeAllProfiles().first().keys)
        guard.reinstate(ALT)
        repository.recordAppOpen(ALT)
        assertEquals(setOf(MAIN, ALT), repository.observeAllProfiles().first().keys)
    }

    @Test fun `deleting a profile's statistics reaches disk before it returns (ADR 0026, 0215)`() = runTest {
        val directory = temporary.newFolder()
        val storeScope = newDataStoreScope()
        val stopped = CoroutineScope(Job().apply { cancel() })
        val repository = DataStoreStatisticsRepository(directory, storeScope, writeBehind = WriteBehind(stopped))
        repository.recordAppOpen(MAIN)
        repository.recordAppOpen(ALT)
        repository.flush()

        repository.deleteProfileStatistics(ALT)
        repository.deleteProfileStatistics(ALT)
        storeScope.closeDataStores()

        val reopenedScope = newDataStoreScope()
        try {
            assertEquals(setOf(MAIN), DataStoreStatisticsRepository(directory, reopenedScope).observeAllProfiles().first().keys)
        } finally {
            reopenedScope.closeDataStores()
        }
    }

    @Test fun `thumbnails promote the top posts of every profile and year (ADR 0037)`() {
        fun posts(key: String) = mapOf("c" to CodexStatistics(posts = mapOf(key to CodexPostStatistics(opens = 1L))))
        val profiles = mapOf(
            MAIN to ProfileStatisticsSnapshot(
                LifetimeStatistics(codexStatistics = posts("lifetime")),
                mapOf(2025 to YearlyStatistics(MAIN, 2025, LifetimeStatistics(codexStatistics = posts("old")))),
            ),
            ALT to ProfileStatisticsSnapshot(years = mapOf(2026 to YearlyStatistics(ALT, 2026, LifetimeStatistics(codexStatistics = posts("alt"))))),
        )

        assertEquals(setOf("lifetime", "old", "alt"), promotedStatisticsPostKeys(profiles))
    }

    @Test fun `legacy negative nested counters normalize and flush cleanly as v4`() = runTest {
        val directory = temporary.newFolder()
        directory.resolve(DATASTORE_STATISTICS_FILE_NAME).writeText(
            """{"schemaVersion":3,"statistics":{"history":{"2026-06-01":{"browsingMs":-5,"totalForegroundMs":10}},""" +
                """"codexStatistics":{"c":{"browsingMs":-2,"posts":{"PIXIV:1":{"opens":-1,"videoMs":-3}}}}}}""",
        )
        withDataStoreScope { scope ->
            val repository = DataStoreStatisticsRepository(directory, scope, clock = clockAt(LocalDate.of(2026, 6, 2)))
            repository.recordAppOpen(MAIN)
            repository.flush()
        }
        withDataStoreScope { scope ->
            val reopened = DataStoreStatisticsRepository(directory, scope, clock = clockAt(LocalDate.of(2026, 6, 2)))
            val year = requireNotNull(reopened.observeYear(MAIN, 2026).first())
            assertEquals(1L, year.statistics.appOpenCount)
            assertEquals(0L, year.statistics.history.getValue(LocalDate.of(2026, 6, 1)).browsingMs)
            assertEquals(0L, year.statistics.codexStatistics.getValue("c").browsingMs)
            assertEquals(0L, year.statistics.codexStatistics.getValue("c").posts.getValue("PIXIV:1").opens)
        }
    }

    @Test fun `out of range dates do not poison v4 writes`() = runTest {
        val directory = temporary.newFolder()
        val oldClock = clockAt(LocalDate.of(1969, 12, 31))
        withDataStoreScope { scope ->
            val repository = DataStoreStatisticsRepository(directory, scope, clock = oldClock)
            repository.recordAppOpen(MAIN)
            assertEquals(1L, repository.observeLifetime(MAIN).first().appOpenCount)
            repository.flush()
        }
        withDataStoreScope { scope ->
            val reopened = DataStoreStatisticsRepository(directory, scope, clock = oldClock)
            assertEquals(emptyList<Int>(), reopened.observeAvailableYears(MAIN).first())
        }
    }

    @Test fun `addUsage routes another profile's Codex target to that Codex owner instead of leaking it`() = runTest {
        val repository = InMemoryStatisticsRepository(clock = clockAt(LocalDate.of(2026, 6, 1)))
        val day = DailyUsageDuration(LocalDate.of(2026, 6, 1), UsageDurationDelta(totalMs = 5_000L, watchingMs = 5_000L))
        val altCodex = ProfileLibraryIds.codex(ALT, "secret")

        repository.addUsage(MAIN, listOf(day), CodexUsageTarget(altCodex, "PIXIV:9", video = true, codexName = "Private"))

        val mainYear = requireNotNull(repository.observeYear(MAIN, 2026).first()).statistics
        val altYear = requireNotNull(repository.observeYear(ALT, 2026).first()).statistics
        assertEquals(5_000L, mainYear.totalForegroundMs)
        assertTrue(mainYear.codexStatistics.isEmpty())
        assertEquals(0L, altYear.totalForegroundMs)
        assertEquals("Private", altYear.codexStatistics.getValue(altCodex).name)
        assertEquals(5_000L, altYear.codexStatistics.getValue(altCodex).posts.getValue("PIXIV:9").videoMs)
    }

    @Test fun `statisticsOwner maps legacy unprefixed Codices to Main and only virtual system Codices to active`() {
        assertEquals(MAIN, ProfileLibraryIds.statisticsOwner("legacy-codex", ALT))
        assertEquals(ALT, ProfileLibraryIds.statisticsOwner("system:saved", ALT))
        assertEquals(ALT, ProfileLibraryIds.statisticsOwner("system:followed", ALT))
        assertEquals(ALT, ProfileLibraryIds.statisticsOwner("system:saved-searches", ALT))
        assertEquals(ALT, ProfileLibraryIds.statisticsOwner(ProfileLibraryIds.codex(ALT, "1"), MAIN))
        assertEquals(ALT, ProfileLibraryIds.statisticsOwner(ProfileLibraryIds.likes(ALT), MAIN))
        assertEquals("work_alt", ProfileLibraryIds.statisticsOwner(ProfileLibraryIds.codex("work_alt", "cats"), "work_alt"))
        assertEquals("work_alt", ProfileLibraryIds.statisticsOwner(ProfileLibraryIds.codex("work_alt", "cats"), "work"))
        assertEquals("work_alt", ProfileLibraryIds.ownerOf(ProfileLibraryIds.codex("work_alt", "cats"), setOf("work", "work_alt")))
        assertNull(ProfileLibraryIds.ownerOf(ProfileLibraryIds.codex("work_alt", "cats"), setOf("work")))
        assertFalse(ProfileLibraryIds.belongsTo(ProfileLibraryIds.codex("work_alt", "cats"), "work"))
        assertTrue(ProfileLibraryIds.belongsTo(ProfileLibraryIds.codex("work_alt", "cats"), "work_alt"))
    }

    @Test fun `migrated undated legacy flag persists after a later dated event in the same year`() = runTest {
        val directory = temporary.newFolder()
        directory.resolve(DATASTORE_STATISTICS_FILE_NAME).writeText(
            """{"schemaVersion":3,"statistics":{"codexStatistics":{"profile_codex_alt_x":{"browsingMs":5}}}}""",
        )
        withDataStoreScope { scope ->
            val repository = DataStoreStatisticsRepository(directory, scope, clock = clockAt(LocalDate.of(2026, 12, 5)))
            assertTrue(requireNotNull(repository.observeYear(ALT, 2026).first()).coverage.hasUndatedLegacyActivity)
            repository.recordAppOpen(ALT)
            repository.flush()
            val after = requireNotNull(repository.observeYear(ALT, 2026).first())
            assertEquals(1, after.coverage.recordedDays)
            assertTrue(after.coverage.hasUndatedLegacyActivity)
        }
        withDataStoreScope { scope ->
            val reopened = DataStoreStatisticsRepository(directory, scope, clock = clockAt(LocalDate.of(2026, 12, 5)))
            assertTrue(requireNotNull(reopened.observeYear(ALT, 2026).first()).coverage.hasUndatedLegacyActivity)
        }
    }

    @Test fun `orphaned main legacy statistics recover into an imported primary profile without double-counting or invalid backup keys`() = runTest {
        val directory = temporary.newFolder()
        directory.resolve(DATASTORE_STATISTICS_FILE_NAME).writeText(LEGACY_FILE)
        val imported = "restored-op-0"
        withDataStoreScope { scope ->
            val repository = DataStoreStatisticsRepository(directory, scope, clock = clockAt(LocalDate.of(2026, 12, 5)))
            repository.addUsage(imported, listOf(DailyUsageDuration(LocalDate.of(2026, 12, 5), UsageDurationDelta(totalMs = 40L, watchingMs = 20L))))
            repository.addUsage(imported, listOf(DailyUsageDuration(LocalDate.of(2026, 3, 1), UsageDurationDelta(totalMs = 50L))))
            repository.claimOrphanedMainLegacyStatistics(imported, setOf(imported, ALT))
            repository.claimOrphanedMainLegacyStatistics(imported, setOf(imported, ALT))

            val all = repository.observeAllProfiles().first()
            val snapshot = all.getValue(imported)
            val lifetime = repository.observeLifetime(imported).first()
            assertEquals(215L, lifetime.totalForegroundMs)
            assertEquals(90L, snapshot.years.getValue(2026).statistics.totalForegroundMs)
            assertEquals(10L, lifetime.appOpenCount)
            assertEquals(3L, lifetime.watchedPostCount)
            assertEquals(5L, lifetime.codexStatistics.getValue(ProfileLibraryIds.likes(imported)).browsingMs)
            assertEquals(0L, repository.observeLifetime(MAIN).first().totalForegroundMs)
            assertEquals(listOf(2027, 2026, 2025), repository.observeAvailableYears(imported).first())
            val allCodexKeys = snapshot.lifetime.codexStatistics.keys + snapshot.lifetime.codexEntryCounts.keys +
                snapshot.years.values.flatMap { it.statistics.codexStatistics.keys + it.statistics.codexEntryCounts.keys }
            assertTrue(allCodexKeys.all { it.startsWith(ProfileLibraryIds.VIRTUAL_CODEX_PREFIX) || ProfileLibraryIds.belongsTo(it, imported) })

            val codec = ProfileBackupCodec()
            val exported = ProfileBackup(
                createdAtEpochMs = 1L,
                settings = RepositoryPolicies.normalizeSettings(
                    AppSettings(
                        recommendationProfiles = listOf(RecommendationProfile(imported, "Main"), RecommendationProfile(ALT, "Alt")),
                        activeProfileId = imported,
                    ),
                ),
                library = BackupLibrary(emptyList(), emptyList(), emptyList(), emptyList()),
                profileStatistics = all,
            )
            assertEquals(all, codec.decode(codec.encode(exported)).profileStatistics)
        }
        withDataStoreScope { scope ->
            val reopened = DataStoreStatisticsRepository(directory, scope, clock = clockAt(LocalDate.of(2026, 12, 5)))
            assertEquals(215L, reopened.observeLifetime(imported).first().totalForegroundMs)
            assertTrue(MAIN !in reopened.observeAllProfiles().first())
        }
    }

    @Test fun `claimOrphanedMainLegacyStatistics leaves main untouched while main still exists`() = runTest {
        val directory = temporary.newFolder()
        directory.resolve(DATASTORE_STATISTICS_FILE_NAME).writeText(LEGACY_FILE)
        withDataStoreScope { scope ->
            val repository = DataStoreStatisticsRepository(directory, scope, clock = clockAt(LocalDate.of(2026, 12, 5)))
            repository.claimOrphanedMainLegacyStatistics(ALT, setOf(MAIN, ALT))

            assertEquals(150L, repository.observeLifetime(MAIN).first().totalForegroundMs)
            assertEquals(0L, repository.observeLifetime(ALT).first().totalForegroundMs)
        }
    }

    private fun decode(raw: String) =
        DurableJson.decodeFromString(StatisticsDataStoreFile.serializer(), raw).also(StatisticsDataStoreFile::validate).toDomain()

    private fun clockAt(day: LocalDate): Clock = Clock.fixed(day.atTime(12, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC)

    private companion object {
        const val MAIN = DEFAULT_MAIN_PROFILE_ID
        const val ALT = "alt"
        val LEGACY_FILE = """
            {"statistics":{
              "history":{
                "2025-12-30":{"appOpenCount":2,"totalForegroundMs":100},
                "2026-03-01":{"appOpenCount":1,"totalForegroundMs":50},
                "2027-01-02":{"appOpenCount":1,"totalForegroundMs":25}
              },
              "codexStatistics":{
                "system_likes_codex":{"browsingMs":5},
                "system_likes_codex_alt":{"browsingMs":6},
                "profile_codex_alt_x":{"watchingMs":7},
                "profile_codex_main":{"browsingMs":1},
                "system:saved":{"browsingMs":8},
                "legacy-main":{"browsingMs":9}
              },
              "codexEntryCounts":{"profile_codex_alt_x":3,"system:followed":4},
              "appOpenCount":10,"totalForegroundMs":150,"watchedPostCount":3,"forYouSaveCount":2,
              "watchedBySource":{"PIXIV":3}
            }}
        """.trimIndent()
    }
}
