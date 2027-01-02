package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.FileStoreRecoveryRegistry
import com.theoriacodex.data.storage.assertStoredFormat
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.PageLayout
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GalleryReadingModeRepositoryTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun `a choice replaces the gallery's previous one and survives reopening`() = runTest {
        val directory = temporary.newFolder()
        val repository = FileBackedGalleryReadingModeRepository(directory)
        repository.set(id("book"), GalleryReadingMode.RIGHT_TO_LEFT)
        repository.set(id("strip"), GalleryReadingMode.VERTICAL)
        repository.set(id("book"), GalleryReadingMode.LEFT_TO_RIGHT)

        assertEquals(
            mapOf(id("book") to GalleryReadingMode.LEFT_TO_RIGHT, id("strip") to GalleryReadingMode.VERTICAL),
            FileBackedGalleryReadingModeRepository(directory).observe().first(),
        )
    }

    @Test
    fun `a page layout is kept beside the reading mode without setting one (ADR 0328)`() = runTest {
        val directory = temporary.newFolder()
        val repository = FileBackedGalleryReadingModeRepository(directory)
        repository.set(id("strip"), GalleryReadingMode.VERTICAL)
        repository.setLayout(id("book"), PageLayout.SPREAD)
        repository.setLayout(id("book"), PageLayout.SPREAD_COVER_ALONE)

        val reopened = FileBackedGalleryReadingModeRepository(directory)
        assertEquals(mapOf(id("strip") to GalleryReadingMode.VERTICAL), reopened.observe().first())
        assertEquals(mapOf(id("book") to PageLayout.SPREAD_COVER_ALONE), reopened.observeLayouts().first())
    }

    @Test
    fun `only the most recent choices are kept`() = runTest {
        val repository = FileBackedGalleryReadingModeRepository(temporary.newFolder(), entryLimit = 2)
        repository.set(id("old"), GalleryReadingMode.VERTICAL)
        repository.set(id("middle"), GalleryReadingMode.VERTICAL)
        repository.set(id("new"), GalleryReadingMode.VERTICAL)

        assertEquals(setOf(id("middle"), id("new")), repository.observe().first().keys)
    }

    @Test
    fun `unreadable and extension-source entries are skipped and any other schema fails without touching the file (ADR 0021)`() = runTest {
        val directory = temporary.newFolder()
        val file = directory.resolve(GALLERY_READING_MODES_FILE_NAME)
        file.writeText(
            """{"schemaVersion":1,"choices":[{"source":"PIXIV","postId":"valid","mode":"VERTICAL"},""" +
                """{"source":"PIXIV","postId":"future","mode":"SPREAD"},{"source":"FUTURE","postId":"x","mode":"VERTICAL"},""" +
                """{"source":"custom_mihon_7","postId":"L3M","mode":"VERTICAL"},"junk",null],"layouts":[{"source":"PIXIV","postId":"valid","layout":"SPREAD"},""" +
                """{"source":"PIXIV","postId":"future","layout":"SCROLL"},{"source":"custom_mihon_7","postId":"L3M","layout":"SPREAD"},"junk"]}""",
        )
        assertEquals(mapOf(id("valid") to GalleryReadingMode.VERTICAL), FileBackedGalleryReadingModeRepository(directory).observe().first())
        assertEquals(mapOf(id("valid") to PageLayout.SPREAD), FileBackedGalleryReadingModeRepository(directory).observeLayouts().first())

        listOf(0, 2).forEach { version ->
            val other = """{"schemaVersion":$version,"choices":[]}"""
            file.writeText(other)
            assertTrue(runCatching { FileBackedGalleryReadingModeRepository(directory).observe().first() }.isFailure)
            assertEquals(other, file.readText())
        }
    }

    @Test
    fun `an unreadable file is set aside and reported, and choices start empty (ADR 0035)`() = runTest {
        val directory = temporary.newFolder()
        directory.resolve(GALLERY_READING_MODES_FILE_NAME).writeText("""{"schemaVersion":1,"choices":[""")
        val recoveries = FileStoreRecoveryRegistry()
        val repository = FileBackedGalleryReadingModeRepository(directory, recoveryRegistry = recoveries)
        assertTrue(repository.observe().first().isEmpty())
        assertEquals("Gallery reading modes", recoveries.recoveries.value.single().logicalStore)
    }

    @Test
    fun `the stored format pins every key`() {
        val record = """{"source":"PIXIV","postId":"12345","mode":"RIGHT_TO_LEFT"}"""
        assertStoredFormat(record to GalleryReadingModeRecord("PIXIV", "12345", "RIGHT_TO_LEFT"))
        assertStoredFormat(
            """{"schemaVersion":1,"choices":[]}""" to GalleryReadingModesFile(1, JsonArray(emptyList())),
            """{"schemaVersion":1,"choices":[],"layouts":[]}""" to GalleryReadingModesFile(1, JsonArray(emptyList()), JsonArray(emptyList())),
        )
        val layout = """{"source":"PIXIV","postId":"12345","layout":"SPREAD"}"""
        assertStoredFormat(layout to GalleryPageLayoutRecord("PIXIV", "12345", "SPREAD"))
    }

    private fun id(value: String) = PostId(SourceKey.PIXIV, value)
}
