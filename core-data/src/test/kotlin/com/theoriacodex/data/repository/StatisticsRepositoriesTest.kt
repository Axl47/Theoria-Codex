package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.data.storage.newDataStoreScope
import com.theoriacodex.data.storage.closeDataStores
import com.theoriacodex.data.storage.FileStoreRecoveryRegistry
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StatisticsRepositoriesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `in memory repository records each lifetime dimension without cross counting`() = runTest {
        val repository = InMemoryStatisticsRepository(clock = CLOCK)

        repository.recordAppOpen(MAIN)
        repository.addUsage(MAIN, today(UsageDurationDelta(totalMs = 4_000L, browsingMs = 1_500L, watchingMs = 2_000L)))
        repository.recordWatchedPost(MAIN, SourceKey.PIXIV, setOf(" blue_hair ", "blue_hair", ""))
        repository.recordSearch(MAIN, setOf(SourceKey.PIXIV, SourceKey.GELBOORU), setOf(SearchTerm(" animation "), SearchTerm("animation"), SearchTerm("")))
        repository.recordForYouSave(MAIN)
        repository.recordPostUrlCopy(MAIN)
        repository.recordCodexEntry(MAIN, " codex-1 ")

        val statistics = repository.observeLifetime(MAIN).first()
        assertEquals(1L, statistics.appOpenCount)
        assertEquals(4_000L, statistics.totalForegroundMs)
        assertEquals(1_500L, statistics.browsingMs)
        assertEquals(2_000L, statistics.watchingMs)
        assertEquals(0L, statistics.codexMs)
        assertEquals(1L, statistics.watchedPostCount)
        assertEquals(1L, statistics.watchedBySource.getValue(SourceKey.PIXIV))
        assertEquals(1L, statistics.watchedByTag.getValue(StatisticsTagKey(SourceKey.PIXIV, "blue_hair")))
        assertEquals(1L, statistics.searchCount)
        assertEquals(1L, statistics.searchesBySource.getValue(SourceKey.PIXIV))
        assertEquals(1L, statistics.searchesBySource.getValue(SourceKey.GELBOORU))
        assertEquals(
            mapOf(searched(SourceKey.PIXIV, "animation") to 1L, searched(SourceKey.GELBOORU, "animation") to 1L),
            statistics.searchesByTag,
        )
        assertEquals(1L, statistics.forYouSaveCount)
        assertEquals(1L, statistics.postUrlCopyCount)
        assertEquals(mapOf("codex-1" to 1L), statistics.codexEntryCounts)
        assertEquals(statistics, repository.observeYear(MAIN, TODAY.year).first()?.statistics)
        assertEquals(LifetimeStatistics(), repository.observeLifetime("profile-alt").first())
    }

    @Test
    fun `searches count typed terms with their type and only what ran (ADR 0030)`() {
        val artist = SearchTerm(" Shindol ", SearchFacet.ARTIST, " Artist ")
        val sourceQuery = query(QueryMode.Source(SourceKey.NHENTAI), SearchTerm("sky"), artist)
        val counted = StatisticsPolicies.recordSearch(LifetimeStatistics(), setOf(SourceKey.NHENTAI), sourceQuery.searchedTerms(), TODAY)

        assertEquals(
            mapOf(searched(SourceKey.NHENTAI, "sky") to 1L, searched(SourceKey.NHENTAI, "Shindol", SearchFacet.ARTIST, "artist") to 1L),
            counted.searchesByTag,
        )
        assertEquals(setOf(SearchTerm("sky")), query(QueryMode.Unified, SearchTerm("sky"), artist).searchedTerms())
    }

    @Test
    fun `typed counts keep their own list so older records and builds read general counts unchanged (ADR 0030)`() {
        val female = SearchedTagKey(SourceKey.HITOMI, SearchTerm("mika", SearchFacet.TAG, "female"))
        val statistics = LifetimeStatistics(
            searchesByTag = mapOf(searched(SourceKey.HITOMI, "sky") to 2L, female to 5L),
            searchesByTypedTagSeeded = true,
        )

        val record = StatisticsStoreRecord.fromDomain(statistics)

        assertEquals(listOf(StatisticsTagCountRecord("HITOMI", "sky", 2L)), record.searchesByTag)
        assertEquals(listOf(StatisticsTypedTagCountRecord("HITOMI", "mika", "TAG", "female", 5L)), record.searchesByTypedTag)
        assertEquals(statistics, record.toDomain())
        val future = record.copy(searchesByTypedTag = record.searchesByTypedTag + StatisticsTypedTagCountRecord("HITOMI", "x", "STUDIO", null, 1L))
        assertEquals(statistics, future.toDomain())
    }

    @Test
    fun `days and stores written before series time read it as zero (ADR 0030)`() {
        val older = DurableJson.decodeFromString<StatisticsStoreRecord>(
            """{"history":{"2026-01-02":{"totalForegroundMs":5}},"totalForegroundMs":5}""",
        ).toDomain()

        assertEquals(0L to 0L, older.readingMs to older.animeMs)
        assertEquals(0L to 0L, older.history.values.single().let { it.readingMs to it.animeMs })
    }

    @Test
    fun `restoring a backup keeps the larger count of each typed term and both seed flags (ADR 0030)`() {
        val artist = SearchedTagKey(SourceKey.NHENTAI, SearchTerm("shindol", SearchFacet.ARTIST, "artist"))
        val current = LifetimeStatistics(searchesByTag = mapOf(artist to 2L, searched(SourceKey.NHENTAI, "sky") to 4L))
        val backup = LifetimeStatistics(searchesByTag = mapOf(artist to 5L), searchesByTagSeeded = true, searchesByTypedTagSeeded = true)

        val merged = StatisticsPolicies.mergeRestored(current, backup)

        assertEquals(mapOf(artist to 5L, searched(SourceKey.NHENTAI, "sky") to 4L), merged.searchesByTag)
        assertTrue(merged.searchesByTagSeeded && merged.searchesByTypedTagSeeded)
        assertEquals(merged, StatisticsPolicies.mergeRestored(merged, backup))
    }

    @Test
    fun `statistics round trip through typed DataStore and retain source aware tags`() = runTest {
        val directory = tempFolder.newFolder("statistics-round-trip")
        val firstScope = newDataStoreScope()
        val first = DataStoreStatisticsRepository(directory, firstScope, clock = CLOCK)
        first.recordWatchedPost(MAIN, SourceKey.PIXIV, setOf("landscape"), CodexPostOpen("first", "PIXIV:1", "A post", "First"))
        first.recordWatchedPost(MAIN, SourceKey.GELBOORU, setOf("landscape"))
        first.recordSearch(MAIN, setOf(SourceKey.PIXIV), setOf(SearchTerm("animation"), SearchTerm("mika", SearchFacet.ARTIST)))
        first.addUsage(MAIN, today(UsageDurationDelta(totalMs = 12_345L, codexMs = 2_345L)))
        first.recordCodexPostOpen(MAIN, "first", "PIXIV:1", "A post")
        first.addUsage(MAIN, today(UsageDurationDelta(totalMs = 100L)), CodexUsageTarget("first"))
        first.addUsage(MAIN, today(UsageDurationDelta(totalMs = 250L)), CodexUsageTarget("first", "PIXIV:1", video = true))
        first.addUsage(MAIN, today(UsageDurationDelta(totalMs = 50L)), CodexUsageTarget("first", "PIXIV:1"))
        first.addUsage(MAIN, today(UsageDurationDelta(totalMs = 80L)), CodexUsageTarget("second", "PIXIV:1"))
        val seen = first.observeAllProfiles().first()
        firstScope.closeDataStores()

        val secondScope = newDataStoreScope()
        val second = DataStoreStatisticsRepository(directory, secondScope, clock = CLOCK)
        val restored = second.observeLifetime(MAIN).first()
        assertEquals(seen, second.observeAllProfiles().first())

        val codex = restored.codexStatistics.getValue("first")
        assertEquals("First", codex.name)
        assertEquals(100L, codex.browsingMs)
        assertEquals(300L, codex.watchingMs)
        assertEquals(CodexPostStatistics("A post", 2L, 250L, 50L), codex.posts.getValue("PIXIV:1"))
        assertEquals(80L, restored.codexStatistics.getValue("second").watchingMs)
        assertEquals(2L, restored.watchedPostCount)
        assertEquals(1L, restored.watchedByTag.getValue(StatisticsTagKey(SourceKey.PIXIV, "landscape")))
        assertEquals(1L, restored.watchedByTag.getValue(StatisticsTagKey(SourceKey.GELBOORU, "landscape")))
        assertEquals(
            mapOf(searched(SourceKey.PIXIV, "animation") to 1L, searched(SourceKey.PIXIV, "mika", SearchFacet.ARTIST) to 1L),
            restored.searchesByTag,
        )
        assertEquals(12_825L, restored.totalForegroundMs)
        assertEquals(2_345L, restored.codexMs)
        assertTrue(directory.resolve(DATASTORE_STATISTICS_FILE_NAME).isFile)
        secondScope.closeDataStores()
    }

    @Test
    fun `concurrent statistics mutations serialize without lost counts`() = runTest {
        val directory = tempFolder.newFolder("statistics-concurrency")
        val scope = newDataStoreScope()
        val repository = DataStoreStatisticsRepository(directory, scope)

        coroutineScope {
            (0 until 40).map {
                async(Dispatchers.Default) {
                    repository.recordPostUrlCopy(MAIN)
                }
            }.awaitAll()
        }

        assertEquals(40L, repository.observeLifetime(MAIN).first().postUrlCopyCount)
        scope.closeDataStores()
    }

    @Test
    fun `statistics additions saturate and negative deltas are ignored (ADR 0030)`() = runTest {
        val repository = InMemoryStatisticsRepository(
            mapOf(MAIN to ProfileStatisticsSnapshot(LifetimeStatistics(appOpenCount = Long.MAX_VALUE, totalForegroundMs = Long.MAX_VALUE - 1L))),
            clock = CLOCK,
        )

        repository.recordAppOpen(MAIN)
        repository.addUsage(MAIN, today(UsageDurationDelta(totalMs = 50L, browsingMs = -50L)))

        val statistics = repository.observeLifetime(MAIN).first()
        assertEquals(Long.MAX_VALUE, statistics.appOpenCount)
        assertEquals(Long.MAX_VALUE, statistics.totalForegroundMs)
        assertEquals(0L, statistics.browsingMs)
    }

    @Test
    fun `statistics files holding retired translation counters still load and drop them on the next write`() = runTest {
        val directory = tempFolder.newFolder("statistics-with-translation-usage")
        val file = directory.resolve(DATASTORE_STATISTICS_FILE_NAME)
        file.writeText(
            """{"schemaVersion":2,"statistics":{"appOpenCount":4,"translatedPhraseCount":3,"translatedSourceCharacterCount":18}}"""
        )
        val scope = newDataStoreScope()
        val repository = DataStoreStatisticsRepository(directory, scope)

        assertEquals(4L, repository.observeLifetime(MAIN).first().appOpenCount)
        repository.recordAppOpen(MAIN)
        scope.closeDataStores()

        val rewritten = file.readText()
        assertTrue(rewritten.contains("\"appOpenCount\":5"))
        assertFalse(rewritten.contains("translated"))
    }

    @Test
    fun `a history key that is not a date resets the store and keeps the original aside (ADR 0030)`() = runTest {
        val directory = tempFolder.newFolder("statistics-bad-history-key")
        directory.resolve(DATASTORE_STATISTICS_FILE_NAME).writeText(
            """{"schemaVersion":2,"statistics":{"appOpenCount":4,"history":{"not-a-day":{"appOpenCount":1}}}}"""
        )
        val scope = newDataStoreScope()
        val recoveries = FileStoreRecoveryRegistry()
        val repository = DataStoreStatisticsRepository(directory, scope, recoveryRegistry = recoveries)
        val statistics = repository.observeLifetime(MAIN).first()

        assertEquals(0L, statistics.appOpenCount)
        assertRecorded(recoveries, "Statistics", directory.setAsideCopiesOf(DATASTORE_STATISTICS_FILE_NAME).single())
        scope.closeDataStores()
    }

    @Test
    fun `a statistics file older than its oldest readable version resets and is kept aside (ADR 0032)`() = runTest {
        val directory = tempFolder.newFolder("statistics-retired-schema")
        directory.resolve(DATASTORE_STATISTICS_FILE_NAME).writeText("""{"schemaVersion":1,"statistics":{"appOpenCount":4}}""")
        val scope = newDataStoreScope()
        val recoveries = FileStoreRecoveryRegistry()
        val repository = DataStoreStatisticsRepository(directory, scope, recoveryRegistry = recoveries)

        assertEquals(0L, repository.observeLifetime(MAIN).first().appOpenCount)
        assertRecorded(recoveries, "Statistics", directory.setAsideCopiesOf(DATASTORE_STATISTICS_FILE_NAME).single())
        scope.closeDataStores()
    }

    @Test
    fun `newer statistics schema fails closed without replacing the file (ADR 0032)`() = runTest {
        val directory = tempFolder.newFolder("statistics-future-schema")
        val destination = directory.resolve(DATASTORE_STATISTICS_FILE_NAME)
        val future = """{"schemaVersion":99,"statistics":{}}"""
        destination.writeText(future)
        val scope = newDataStoreScope()
        val repository = DataStoreStatisticsRepository(directory, scope)

        assertThrows(Exception::class.java) {
            kotlinx.coroutines.runBlocking { repository.awaitReady() }
        }

        assertEquals(future, destination.readText())
        assertFalse(directory.setAsideCopiesOf(DATASTORE_STATISTICS_FILE_NAME).isNotEmpty())
        scope.closeDataStores()
    }

    private fun today(delta: UsageDurationDelta) = listOf(DailyUsageDuration(TODAY, delta))

    private fun searched(source: SourceKey, value: String, facet: SearchFacet = SearchFacet.TAG, namespace: String? = null) =
        SearchedTagKey(source, SearchTerm(value, facet, namespace))

    private fun query(mode: QueryMode, vararg include: SearchTerm) =
        Query(mode, include.toList(), emptyList(), SortMode.NEWEST, dateRange = null, minScore = null)

    private companion object {
        const val MAIN = DEFAULT_MAIN_PROFILE_ID
        val TODAY: LocalDate = LocalDate.of(2026, 6, 1)
        val CLOCK: Clock = Clock.fixed(TODAY.atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC)
    }
}
