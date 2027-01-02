package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchedOnStatisticsTest {
    private val wolf = SearchedTagKey(SourceKey.GELBOORU, SearchTerm("wolf"))
    private val artist = SearchedTagKey(SourceKey.PIXIV, SearchTerm("a", SearchFacet.ARTIST, "artist"))

    @Test fun `each search keeps its last day per year, and the lifetime takes the latest year's day after a reload`() = runTest {
        var today = LocalDate.of(2025, 12, 30)
        val clock = object : Clock() {
            override fun getZone() = ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId?) = this
            override fun instant() = today.atStartOfDay().toInstant(ZoneOffset.UTC)
        }
        val statistics = InMemoryStatisticsRepository(clock = clock)
        statistics.recordSearch(MAIN, setOf(SourceKey.GELBOORU), setOf(SearchTerm("wolf")))
        statistics.recordSearch(MAIN, setOf(SourceKey.PIXIV), setOf(artist.term))
        today = LocalDate.of(2026, 1, 2)
        statistics.recordSearch(MAIN, setOf(SourceKey.GELBOORU), setOf(SearchTerm("wolf")))

        val reloaded = StatisticsDataStoreFile.fromDomain(statistics.observeAllProfiles().first())
            .let { DurableJson.decodeFromString(StatisticsDataStoreFile.serializer(), DurableJson.encodeToString(StatisticsDataStoreFile.serializer(), it)) }
            .also(StatisticsDataStoreFile::validate).toDomain().getValue(MAIN)

        assertEquals(LocalDate.of(2025, 12, 30), reloaded.years.getValue(2025).statistics.searchedOn[wolf])
        assertEquals(LocalDate.of(2026, 1, 2), reloaded.years.getValue(2026).statistics.searchedOn[wolf])
        assertEquals(mapOf(wolf to LocalDate.of(2026, 1, 2), artist to LocalDate.of(2025, 12, 30)), reloaded.lifetime.searchedOn)
        assertEquals(statistics.observeLifetime(MAIN).first().searchedOn, reloaded.lifetime.searchedOn)
        assertEquals(2L, reloaded.lifetime.searchesByTag[wolf])
    }

    @Test fun `a backup carries search days, and restoring keeps the later day for each search`() = runTest {
        val codec = ProfileBackupCodec()
        val imported = mapOf(MAIN to snapshot(searched(wolf to LocalDate.of(2026, 3, 1), artist to LocalDate.of(2026, 4, 1))))
        val decoded = codec.decode(codec.encode(backup(imported))).profileStatistics!!
        val target = InMemoryStatisticsRepository(
            mapOf(MAIN to snapshot(searched(wolf to LocalDate.of(2026, 5, 1), artist to LocalDate.of(2026, 2, 1)))),
        )

        target.mergeRestored(decoded)

        assertEquals(imported, decoded)
        assertEquals(mapOf(wolf to LocalDate.of(2026, 5, 1), artist to LocalDate.of(2026, 4, 1)), target.observeLifetime(MAIN).first().searchedOn)
    }

    @Test fun `a search day outside its year is refused by the store and by a backup`() {
        val inYear = LocalDate.of(2026, 1, 2)
        val misplaced = StatisticsStoreRecord.fromDomain(searched(wolf to LocalDate.of(2025, 12, 31), day = inYear))
        val store = StatisticsDataStoreFile(profiles = mapOf(MAIN to ProfileStatisticsStoreRecord(years = mapOf("2026" to misplaced))))
        val codec = ProfileBackupCodec()
        val raw = codec.encode(backup(mapOf(MAIN to snapshot(searched(wolf to LocalDate.of(2026, 1, 1), day = inYear))))).decodeToString()

        assertTrue(runCatching { store.validate() }.isFailure)
        assertTrue(runCatching { store.toDomain() }.isFailure)
        assertTrue(runCatching { codec.decode(raw.replace("2026-01-01", "2025-12-31").toByteArray()) }.isFailure)
        assertTrue(runCatching { codec.decode(raw.toByteArray()) }.isSuccess)
    }

    @Test fun `search days merge to the later day in either order, a day without a count is dropped, and no days write no new keys`() {
        val older = LifetimeStatistics(searchesByTag = mapOf(wolf to 1L), searchedOn = mapOf(wolf to LocalDate.of(2025, 12, 30)))
        val newer = older.copy(searchedOn = mapOf(wolf to LocalDate.of(2026, 1, 2)))
        val undated = StatisticsStoreRecord.fromDomain(LifetimeStatistics(searchesByTag = mapOf(wolf to 1L, artist to 1L)))
        val json = DurableJson.encodeToString(StatisticsStoreRecord.serializer(), undated)

        listOf(
            StatisticsPolicies.sum(older, newer), StatisticsPolicies.sum(newer, older),
            StatisticsPolicies.mergeRestored(older, newer), StatisticsPolicies.mergeRestored(newer, older),
        ).forEach { merged -> assertEquals(newer.searchedOn, merged.searchedOn) }

        assertEquals(emptyMap<SearchedTagKey, LocalDate>(), StatisticsPolicies.normalize(LifetimeStatistics(searchedOn = mapOf(wolf to LocalDate.of(2026, 1, 1)))).searchedOn)
        assertFalse(json, "searchedOn" in json || "typedSearchedOn" in json)
    }

    private fun searched(vararg dates: Pair<SearchedTagKey, LocalDate>, day: LocalDate = dates.first().second) = LifetimeStatistics(
        history = mapOf(day to DailyActivity(searchCount = 1L)),
        activity = DailyActivity(searchCount = 1L),
        searchesByTag = dates.associate { (key, _) -> key to 2L },
        searchedOn = dates.toMap(),
    )

    private fun snapshot(year: LifetimeStatistics) =
        profileSnapshotFromYears(MAIN, mapOf(year.history.keys.single().year to year), LifetimeStatistics())

    private fun backup(statistics: Map<String, ProfileStatisticsSnapshot>) = ProfileBackup(
        createdAtEpochMs = 1L,
        settings = RepositoryPolicies.normalizeSettings(AppSettings(recommendationProfiles = listOf(RecommendationProfile(MAIN, "Main")), activeProfileId = MAIN)),
        library = BackupLibrary(emptyList(), emptyList(), emptyList(), emptyList()),
        profileStatistics = statistics,
    )

    private companion object {
        const val MAIN = DEFAULT_MAIN_PROFILE_ID
    }
}
