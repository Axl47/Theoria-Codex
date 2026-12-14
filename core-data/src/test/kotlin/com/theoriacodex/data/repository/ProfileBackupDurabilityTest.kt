package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.WriteBehind
import com.theoriacodex.data.storage.writeBehindSaves
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProfileBackupDurabilityTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun `recovery deletes the temporary journal files an interrupted restore left and nothing else (ADR 0025)`() = runTest {
        val directory = temporary.newFolder()
        val journal = directory.resolve("restore.json")
        listOf("restore-123.tmp", "restore--45.tmp", "restore.json.678.tmp", "restore.json.-9.tmp").forEach { directory.resolve(it).writeText("{") }
        val kept = listOf("restore-notes.tmp", "restore-1.txt", "other.json.1.tmp")
        kept.forEach { directory.resolve(it).writeText("keep") }
        directory.resolve("restore-7.tmp").mkdir()

        assertFalse(service(journal).recoverPendingRestore())

        assertEquals((kept + "restore-7.tmp").sorted(), directory.list()!!.sorted())
    }

    @Test fun `a backup first saves every pending write, including stores registered after it was built (ADR 0215)`() = runTest {
        val pendingWrites = WriteBehind(backgroundScope, timed = false)
        val service = service(temporary.newFolder().resolve("restore.json"), pendingWrites::flushAll)
        var saves = 0
        writeBehindSaves(pendingWrites) { saves += 1 }.changed()

        service.export(includeRecents = false)

        assertEquals(1, saves)
    }

    private fun service(journal: java.io.File, flushPendingWrites: suspend () -> Unit = {}) = ProfileBackupService(
        InMemorySettingsRepository(), FakeBackupStore(), InMemorySavedSearchRepository(), InMemoryReadingPositionRepository(), journal,
        flushPendingWrites = flushPendingWrites,
    )
}
