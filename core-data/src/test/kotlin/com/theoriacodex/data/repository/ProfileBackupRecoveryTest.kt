package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.PageLayout
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProfileBackupRecoveryTest {
    @get:Rule val temporary = TemporaryFolder()
    private val codec = ProfileBackupCodec()

    @Test fun `an interrupted restore still finishes after the device reached its limits`() = runTest {
        val settings = InMemorySettingsRepository()
        val pins = InMemorySavedSearchRepository()
        val journal = temporary.newFolder().resolve("restore.json")
        val store = object : ProfileBackupStore {
            var full = true
            val kept = FakeBackupStore()
            override suspend fun snapshot(includeRecents: Boolean) = kept.snapshot(includeRecents)
            override suspend fun merge(library: BackupLibrary): Int = if (full) error("Disk full") else kept.merge(library)
        }
        val service = ProfileBackupService(settings, store, pins, InMemoryReadingPositionRepository(), journal)
        assertTrue(runCatching { service.restore(codec.encode(backup())) }.isFailure)
        assertTrue(journal.exists())

        settings.updateSettings { current ->
            val fillers = List(MAX_PERSISTED_RECOMMENDATION_PROFILES - current.recommendationProfiles.size) { RecommendationProfile("filler-$it", "Filler $it") }
            current.copy(recommendationProfiles = current.recommendationProfiles + fillers)
        }
        pins.replaceAll(List(MAX_SAVED_SEARCHES) { SavedSearchEntry("full-$it", "Full $it", search("full $it"), 1L) })
        store.full = false

        assertTrue(service.recoverPendingRestore())

        assertFalse(journal.exists())
        assertEquals(MAX_PERSISTED_RECOMMENDATION_PROFILES, settings.observeSettings().first().recommendationProfiles.size)
        assertEquals(MAX_SAVED_SEARCHES, pins.observeSavedSearches().first().size)
    }

    @Test fun `a restore waits for an unfinished profile removal, which would delete what it brings back`() = runTest {
        var removing = true
        val journal = temporary.newFolder().resolve("restore.json")
        val store = FakeBackupStore()
        val service = ProfileBackupService(
            InMemorySettingsRepository(), store, InMemorySavedSearchRepository(), InMemoryReadingPositionRepository(), journal,
            profileRemovalPending = { removing },
        )

        assertTrue(runCatching { service.restore(codec.encode(backup())) }.isFailure)
        assertFalse(journal.exists())
        assertEquals(0, store.merges)

        removing = false
        service.restore(codec.encode(backup()))
        assertEquals(1, store.merges)
    }

    @Test fun `gallery reading choices travel in a backup and never replace this device's own`() = runTest {
        val exporting = InMemoryGalleryReadingModeRepository()
        exporting.set(id("1"), GalleryReadingMode.VERTICAL)
        exporting.set(id("2"), GalleryReadingMode.VERTICAL)
        exporting.setLayout(id("2"), PageLayout.SPREAD)
        val bytes = service(exporting).export()
        val restoring = InMemoryGalleryReadingModeRepository()
        restoring.set(id("1"), GalleryReadingMode.RIGHT_TO_LEFT)

        service(restoring).restore(bytes)

        assertEquals(mapOf(id("1") to GalleryReadingMode.RIGHT_TO_LEFT, id("2") to GalleryReadingMode.VERTICAL), restoring.observe().first())
        assertEquals(mapOf(id("2") to PageLayout.SPREAD), restoring.observeLayouts().first())
    }

    private fun service(galleries: GalleryReadingModeRepository) = ProfileBackupService(
        InMemorySettingsRepository(), FakeBackupStore(), InMemorySavedSearchRepository(), InMemoryReadingPositionRepository(),
        temporary.newFolder().resolve("restore.json"), galleryReadingModes = galleries,
    )

    private fun search(tag: String) =
        RecentSearchEntry(Query(QueryMode.Source(SourceKey.PIXIV), listOf(tag), emptyList(), SortMode.NEWEST, null), tag, 1L)

    private fun id(post: String) = PostId(SourceKey.PIXIV, post)
}
