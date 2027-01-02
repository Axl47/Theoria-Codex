package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.FileStateCell
import com.theoriacodex.data.storage.FileStoreRecoveryRegistry
import com.theoriacodex.data.storage.MemoryStateCell
import com.theoriacodex.data.storage.withDataStoreScope
import com.theoriacodex.data.storage.WRITE_BEHIND_DELAY
import com.theoriacodex.data.storage.WriteBehind
import com.theoriacodex.data.storage.withDataStoreScope
import com.theoriacodex.data.storage.writeBehind
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StatisticsWriteBehindTest {
    @get:Rule val temporary = TemporaryFolder()

    private val writeClock = TestCoroutineScheduler()
    private val writeScope = CoroutineScope(StandardTestDispatcher(writeClock))

    @Test
    fun `many viewed posts write once with the newest counts (ADR 0215)`() = runTest {
        val writes = mutableListOf<Map<String, ProfileStatisticsSnapshot>>()
        val repository = CellStatisticsRepository(
            FileStateCell(emptyMap<String, ProfileStatisticsSnapshot>()) { writes += it }.writeBehind(WriteBehind(writeScope)),
        )
        repeat(VIEWS) { index -> repository.recordWatchedPost(MAIN, SourceKey.GELBOORU, setOf("tag-$index", "shared")) }
        writeClock.runCurrent()
        assertEquals(0, writes.size)
        assertEquals(VIEWS.toLong(), repository.observeLifetime(MAIN).first().activity.watchedPostCount)

        writeClock.advanceTimeBy(WRITE_BEHIND_DELAY.inWholeMilliseconds + 1)

        assertEquals(1, writes.size)
        val written = writes.single().getValue(MAIN).lifetime
        assertEquals(VIEWS.toLong(), written.activity.watchedPostCount)
        assertEquals(VIEWS.toLong(), written.watchedByTag.getValue(StatisticsTagKey(SourceKey.GELBOORU, "shared")))
    }

    @Test
    fun `a stop flush persists exactly what observers saw (ADR 0215)`() = runTest {
        val directory = temporary.newFolder()
        val seen = withDataStoreScope { storeScope ->
            val pendingWrites = WriteBehind(writeScope)
            val repository = DataStoreStatisticsRepository(directory, storeScope, writeBehind = pendingWrites)
            repository.recordWatchedPost(MAIN, SourceKey.GELBOORU, setOf(" padded ", "plain"))
            repository.recordSearch(ALT, setOf(SourceKey.GELBOORU), setOf(SearchTerm("plain")))
            repository.addUsage(MAIN, listOf(DailyUsageDuration(LocalDate.of(2025, 12, 31), DailyActivity(totalForegroundMs = 4_000L))))
            val seen = repository.observeAllProfiles().first()

            pendingWrites.flushAll()
            seen
        }

        assertEquals(seen, reopened(directory))
    }

    @Test
    fun `the statistics store writes values without a decode-encode round trip (ADR 0215)`() = runTest {
        val directory = temporary.newFolder()
        val seen = withDataStoreScope { storeScope ->
            val store = openStatisticsDataStore(directory, storeScope, FileStoreRecoveryRegistry())
            val pendingWrites = WriteBehind(writeScope)
            val repository = CellStatisticsRepository(store.writeBehind(pendingWrites))
            repository.recordWatchedPost(MAIN, SourceKey.GELBOORU, setOf("plain"))
            repository.recordSearch(MAIN, setOf(SourceKey.GELBOORU), setOf(SearchTerm("plain")))
            val seen = repository.observeAllProfiles().first()

            pendingWrites.flushAll()

            assertSame(seen, store.value())
            seen
        }
        assertEquals(seen, reopened(directory))
    }

    @Test
    fun `normalized statistics survive the file encoding unchanged (ADR 0215)`() = runTest {
        val custom = SourceKey.parseOrThrow("custom_example_com")
        val repository = CellStatisticsRepository(MemoryStateCell(emptyMap()))
        repository.recordAppOpen(MAIN)
        repository.addUsage(MAIN, listOf(DailyUsageDuration(LocalDate.of(2026, 3, 1),
            DailyActivity(totalForegroundMs = 9_000L, browsingMs = 4_000L, readingMs = 2_000L))), CodexUsageTarget("codex-a", codexName = "A"))
        repository.recordWatchedPost(MAIN, SourceKey.GELBOORU, setOf("Plain", " padded ", "shared"), CodexPostOpen("codex-a", "post-1", "First"))
        repository.recordWatchedPost(ALT, custom, setOf("shared"))
        repeat(TAGGED_VIEWS) { index -> repository.recordWatchedPost(MAIN, SourceKey.PIXIV, setOf("tag-$index", "tag-${index / 2}")) }
        repository.recordSearch(
            MAIN,
            setOf(SourceKey.GELBOORU, custom),
            setOf(
                SearchTerm("Plain"),
                SearchTerm("Some Artist", SearchFacet.ARTIST),
                SearchTerm("meta", SearchFacet.TAG, " Meta "),
                SearchTerm("Hero", SearchFacet.CHARACTER),
            ),
        )
        repository.recordCodexEntry(ALT, " codex-b ", "B")
        repository.recordForYouSave(MAIN)
        repository.recordPostUrlCopy(ALT)
        val recorded = repository.observeAllProfiles().first()
        val main = recorded.getValue(MAIN)
        val normalized = recorded + (MAIN to main.updateLifetime { it.copy(watchedTagFloors = mapOf(SourceKey.PIXIV to 1L)) })

        assertEquals(recorded, StatisticsDataStoreFile.fromDomain(recorded).toDomain())
        assertEquals(normalized, StatisticsDataStoreFile.fromDomain(normalized).toDomain())
    }

    @Test
    fun `cancelling during the delay keeps the last written statistics readable (ADR 0215)`() = runTest {
        val directory = temporary.newFolder()
        withDataStoreScope { storeScope ->
            val pendingWrites = WriteBehind(writeScope)
            val repository = DataStoreStatisticsRepository(directory, storeScope, writeBehind = pendingWrites)
            repository.recordWatchedPost(MAIN, SourceKey.GELBOORU, setOf("first"))
            pendingWrites.flushAll()
            repository.recordWatchedPost(MAIN, SourceKey.GELBOORU, setOf("second"))

            writeScope.cancel()
            writeClock.advanceTimeBy(STATISTICS_WRITE_DELAY.inWholeMilliseconds + 1)
        }

        val stored = reopened(directory).getValue(MAIN).lifetime
        assertEquals(1L, stored.activity.watchedPostCount)
        assertEquals(setOf(StatisticsTagKey(SourceKey.GELBOORU, "first")), stored.watchedByTag.keys)
    }

    @Test
    fun `restored statistics are on disk before restore returns (ADR 0215)`() = runTest {
        val directory = temporary.newFolder()
        withDataStoreScope { storeScope ->
            val stoppedScope = CoroutineScope(Job().apply { cancel() })
            val repository = DataStoreStatisticsRepository(directory, storeScope, writeBehind = WriteBehind(stoppedScope))

            repository.mergeRestoredLegacy(LifetimeStatistics(activity = DailyActivity(watchedPostCount = 7L), watchedBySource = mapOf(SourceKey.GELBOORU to 7L)))
        }

        assertEquals(7L, reopened(directory).getValue(MAIN).lifetime.activity.watchedPostCount)
    }

    @Test
    fun `a backup with recents saves pending positions and statistics first (ADR 0215)`() = runTest {
        val directory = temporary.newFolder()
        withDataStoreScope { storeScope ->
            val stoppedScope = CoroutineScope(Job().apply { cancel() })
            val pendingWrites = WriteBehind(stoppedScope)
            val positions = FileBackedReadingPositionRepository(directory, writeBehind = pendingWrites)
            val statistics = DataStoreStatisticsRepository(directory, storeScope, writeBehind = pendingWrites)
            positions.record(ReadingPosition(PostId(SourceKey.PIXIV, "book"), RecentPostSection.WATCHED, 4, 400L))
            statistics.recordWatchedPost(MAIN, SourceKey.PIXIV, setOf("tag"))

            ProfileBackupService(
                InMemorySettingsRepository(), FakeBackupStore(), InMemorySavedSearchRepository(), positions,
                directory.resolve("restore.json"), statistics = statistics, flushPendingWrites = pendingWrites::flushAll,
            ).export(includeRecents = true)
        }

        assertEquals(4, FileBackedReadingPositionRepository(directory).snapshot().single().mediaNumber)
        assertEquals(1L, reopened(directory).getValue(MAIN).lifetime.activity.watchedPostCount)
    }

    @Test
    fun `closing a statistics store writes the revisions still waiting and leaves its scheduled write nothing to do (ADR 0335)`() = runTest {
        val directory = temporary.newFolder()
        withDataStoreScope { storeScope ->
            val repository = DataStoreStatisticsRepository(directory, storeScope, writeBehind = WriteBehind(writeScope))
            repository.recordWatchedPost(MAIN, SourceKey.GELBOORU, setOf("tag"))

            repository.close()
        }
        writeClock.advanceUntilIdle()

        assertEquals(STATISTICS_WRITE_DELAY.inWholeMilliseconds, writeClock.currentTime)
        assertEquals(1L, reopened(directory).getValue(MAIN).lifetime.activity.watchedPostCount)
    }

    private suspend fun reopened(directory: java.io.File): Map<String, ProfileStatisticsSnapshot> {
        return withDataStoreScope { scope ->
            DataStoreStatisticsRepository(directory, scope).observeAllProfiles().first()
        }
    }

    private companion object {
        const val VIEWS = 50
        const val TAGGED_VIEWS = 40
        const val MAIN = DEFAULT_MAIN_PROFILE_ID
        const val ALT = "profile-alt"
    }
}
