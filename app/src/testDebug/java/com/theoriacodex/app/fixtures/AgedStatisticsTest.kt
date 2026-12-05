package com.theoriacodex.app.fixtures

import com.theoriacodex.data.repository.WATCHED_TAGS_PER_SOURCE
import com.theoriacodex.data.repository.DATASTORE_STATISTICS_FILE_NAME
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.DataStoreStatisticsRepository
import com.theoriacodex.data.repository.StatisticsTagKey
import com.theoriacodex.data.storage.closeDataStores
import com.theoriacodex.data.storage.newDataStoreScope
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.tags.sourceTagKey
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AgedStatisticsTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun `the aged statistics file reopens unchanged, full at the watched tag cap, and keeps evicting as posts are viewed`() = runTest {
        val directory = temporary.newFolder()
        val today = LocalDate.of(2026, 12, 4)
        val written = AgedStatistics.write(directory, today)
        val scope = newDataStoreScope()
        try {
            val clock = Clock.fixed(today.atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC)
            val repository = DataStoreStatisticsRepository(directory, scope, clock = clock)
            val loaded = repository.observeLifetime(DEFAULT_MAIN_PROFILE_ID).first()

            assertEquals(written, repository.observeAllProfiles().first())
            assertEquals(AgedStatistics.viewsBySource, loaded.watchedBySource)
            assertEquals(
                AgedStatistics.viewsBySource.mapValues { WATCHED_TAGS_PER_SOURCE },
                loaded.watchedByTag.keys.groupingBy(StatisticsTagKey::source).eachCount(),
            )
            assertTrue(directory.resolve(DATASTORE_STATISTICS_FILE_NAME).length() > MINIMUM_AGED_BYTES)

            val floors = AgedStatistics.postTags(VIEWED_POSTS).map { tags ->
                repository.recordWatchedPost(
                    DEFAULT_MAIN_PROFILE_ID, SourceKey.PIXIV, tags.mapTo(linkedSetOf()) { sourceTagKey(SourceKey.PIXIV, it) },
                )
                repository.observeLifetime(DEFAULT_MAIN_PROFILE_ID).first().watchedTagFloors.getValue(SourceKey.PIXIV)
            }
            val evictions = (listOf(loaded.watchedTagFloors.getValue(SourceKey.PIXIV)) + floors).zipWithNext().count { (before, after) -> after > before }
            assertTrue("evictions=$evictions", evictions >= 2)
        } finally {
            scope.closeDataStores()
        }
    }

    private companion object {
        const val MINIMUM_AGED_BYTES = 1_000_000L
        const val VIEWED_POSTS = 8
    }
}
