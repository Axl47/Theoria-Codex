package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.PageLayout
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileBackupShelvesTest {
    private val codec = ProfileBackupCodec()

    @Test fun `a backup holding any shelf, membership, group or layout is version 8, and one without keeps its bytes (ADR 0024)`() {
        val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_7"), "/title/1")
        fun withSeries(series: BackupSeries, shelves: List<String> = emptyList()) =
            backup().let { it.copy(library = it.library.copy(series = listOf(series), shelves = shelves)) }
        val shelfFree = withSeries(BackupSeries(StoredSeries(Series(id, "Title")), emptyList()))

        val free = encodedTree(shelfFree)
        assertEquals(3, free.getValue("version").jsonPrimitive.int)
        assertFalse("shelves" in free.getValue("library").jsonObject)
        assertEquals(
            setOf("source", "address", "title", "genres", "language", "followed", "downloadNewChapters", "entries"),
            free.getValue("library").jsonObject.getValue("series").jsonArray.single().jsonObject.keys,
        )
        listOf(
            withSeries(BackupSeries(StoredSeries(Series(id, "Title")), emptyList()), listOf("Empty")),
            withSeries(BackupSeries(StoredSeries(Series(id, "Title")), emptyList(), listOf("Later")), listOf("Later")),
            withSeries(BackupSeries(StoredSeries(Series(id, "Title"), preferredGroup = "Group A"), emptyList())),
            withSeries(BackupSeries(StoredSeries(Series(id, "Title"), pageLayout = PageLayout.SPREAD), emptyList())),
        ).forEachIndexed { index, written ->
            assertEquals("case $index", 8, encodedTree(written).getValue("version").jsonPrimitive.int)
            assertEquals("case $index", written.library, codec.decode(codec.encode(written)).library)
        }
    }

    @Test fun `a backup older than version 8 refuses shelf fields, and invalid shelves are refused (ADR 0024)`() {
        val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_7"), "/title/1")
        fun written(shelves: List<String>, member: List<String>, layout: PageLayout? = PageLayout.SPREAD) = backup().let {
            it.copy(library = it.library.copy(shelves = shelves, series = listOf(
                BackupSeries(StoredSeries(Series(id, "Title"), preferredGroup = "G", pageLayout = layout), emptyList(), member),
            )))
        }
        val text = codec.encode(written(listOf("Later"), listOf("Later"))).decodeToString()
        assertTrue("\"version\":8" in text)

        assertEquals("Invalid backup field: shelves", runCatching { codec.decode(text.replace("\"version\":8", "\"version\":7").toByteArray()) }.exceptionOrNull()?.message)
        val onlySeriesFields = codec.encode(written(emptyList(), emptyList())).decodeToString()
        assertEquals("Invalid backup field: preferredGroup",
            runCatching { codec.decode(onlySeriesFields.replace("\"version\":8", "\"version\":3").toByteArray()) }.exceptionOrNull()?.message)
        val onlyLayout = onlySeriesFields.replace(",\"preferredGroup\":\"G\"", "").replace("\"version\":8", "\"version\":3")
        assertEquals("Invalid backup field: pageLayout", runCatching { codec.decode(onlyLayout.toByteArray()) }.exceptionOrNull()?.message)

        listOf(listOf(" Later"), listOf(" "), listOf("Later", "Later")).forEach { shelves ->
            assertTrue(shelves.toString(), runCatching { codec.encode(written(shelves, emptyList())) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertTrue(runCatching { codec.encode(written(listOf("Later"), listOf("Other"))) }.exceptionOrNull() is IllegalArgumentException)
        val unknownLayout = text.replace("\"SPREAD\"", "\"TRIPLE\"")
        assertTrue(unknownLayout != text)
        assertEquals(null, codec.decode(unknownLayout.toByteArray()).library.series.single().series.pageLayout)
    }

    private fun encodedTree(backup: ProfileBackup): JsonObject =
        Json.parseToJsonElement(codec.encode(backup).toString(Charsets.UTF_8)).jsonObject
}
