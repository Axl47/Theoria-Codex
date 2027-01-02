package com.theoriacodex.data.storage

import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class JsonFileStateCellTest {
    @get:Rule val temporary = TemporaryFolder()
    private val recoveries = FileStoreRecoveryRegistry()

    @Test
    fun `a file a newer build wrote is refused and left in place (ADR 0035)`() = runTest {
        val file = temporary.newFile("names.json")
        val newer = """{"schemaVersion":3,"names":["a"]}"""
        file.writeText(newer)

        val failure = runCatching { cell(file).value() }.exceptionOrNull()

        assertTrue(failure is UnsupportedStoreSchemaException)
        assertEquals(newer, file.readText())
        assertTrue(recoveries.recoveries.value.isEmpty())
    }

    @Test
    fun `an unreadable file is set aside and reported, and the next write starts a new one (ADR 0035)`() = runTest {
        val file = temporary.newFile("names.json")
        file.writeText("{broken")
        val cell = cell(file)

        assertEquals(emptyList<String>(), cell.value())
        cell.update { it + "a" }

        assertEquals("Names", recoveries.recoveries.value.single().logicalStore)
        assertEquals(listOf("a"), cell(file).value())
    }

    private fun cell(file: File) = jsonFileStateCell(
        file = file,
        logicalStore = "Names",
        schemaVersion = 2,
        empty = NamesFile(),
        serializer = serializer(),
        recoveries = recoveries,
        files = AtomicJsonFileStore(),
        decode = NamesFile::names,
        encode = { NamesFile(names = it) },
    )
}

@Serializable
private data class NamesFile(
    @SerialName("schemaVersion") val schemaVersion: Int = 2,
    @SerialName("names") val names: List<String> = emptyList(),
)
