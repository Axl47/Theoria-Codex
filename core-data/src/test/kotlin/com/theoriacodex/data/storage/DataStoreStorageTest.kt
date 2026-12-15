package com.theoriacodex.data.storage

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataStoreStorageTest {
    @get:Rule val temporary = TemporaryFolder()

    @Serializable
    private data class NoteRecord(
        @SerialName("schemaVersion") val schemaVersion: Int = 1,
        @SerialName("text") val text: String = "",
    )

    @Test fun `an update is held in the form a later read of the file gives (ADR 0032)`() = runBlocking {
        val live = withDataStoreScope { scope ->
            val store = open(scope)
            store.awaitReady()
            store.update { "  padded  " }
            store.value()
        }

        assertEquals("padded", live)
        assertEquals(live, withDataStoreScope { scope -> open(scope).value() })
    }

    @Test fun `a file that is not valid UTF-8 is set aside instead of read with replacement characters (ADR 0032)`() = runBlocking {
        val bytes = """{"schemaVersion":1,"text":"a""".encodeToByteArray() + 0xFF.toByte() + """b"}""".encodeToByteArray()
        temporary.root.resolve("note.json").writeBytes(bytes)
        val recoveries = FileStoreRecoveryRegistry()

        val live = withDataStoreScope { scope -> open(scope, recoveries).value() }

        assertEquals("", live)
        assertArrayEquals(bytes, File(checkNotNull(recoveries.recoveries.value.single().backupPath)).readBytes())
    }

    private fun open(scope: CoroutineScope, recoveries: FileStoreRecoveryRegistry = FileStoreRecoveryRegistry()) = openDecodedJsonDataStore(
        temporary.root.resolve("note.json"), "Note", 1, NoteRecord(), NoteRecord.serializer(), scope, recoveries,
        decode = { it.text.trim() },
        encode = { NoteRecord(text = it) },
    )
}
