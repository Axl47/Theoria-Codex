package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.WriteBehind
import com.theoriacodex.data.storage.writeBehindSaves
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProfileBackupDurabilityTest {
    @get:Rule val temporary = TemporaryFolder()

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
