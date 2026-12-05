package com.theoriacodex.app.update

import com.theoriacodex.data.storage.FileStoreRecoveryRegistry
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileBackedUpdateStateStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `corrupt snapshot is quarantined in the recovery registry`() = runTest {
        val file = File(tempFolder.newFolder(), "update_state.json")
        val corruptBytes = "{broken".toByteArray()
        file.writeBytes(corruptBytes)
        val registry = FileStoreRecoveryRegistry()

        assertEquals(
            UpdateStateSnapshot(),
            FileBackedUpdateStateStore(file, recoveryRegistry = registry).snapshot(),
        )
        val recovery = registry.recoveries.value.single()
        assertEquals("Updater state", recovery.logicalStore)
        assertTrue(File(recovery.backupPath!!).readBytes().contentEquals(corruptBytes))
        assertFalse(file.exists())
    }

    @Test
    fun `a failed or cancelled atomic replacement preserves the complete prior snapshot`() = runTest {
        val file = File(tempFolder.newFolder(), "update_state.json")
        FileBackedUpdateStateStore(file).update { current ->
            current.copy(
                lastSeenReleaseId = 800L,
                ignoredReleaseId = 900L,
                remindLaterReleaseId = 900L,
                remindLaterUntilEpochMs = 123_456L,
            )
        }
        val priorBody = file.readText()
        val store = FileBackedUpdateStateStore(file)
        val prior = store.snapshot()

        check(file.parentFile.setWritable(false))
        val failure = try {
            runCatching { store.update { current -> current.copy(ignoredReleaseId = 801L) } }.exceptionOrNull()
        } finally {
            file.parentFile.setWritable(true)
        }
        assertTrue(failure is IOException)
        assertEquals(priorBody, file.readText())
        assertEquals(prior, store.snapshot())

        val caller = Job()
        val cancellation = runCatching {
            withContext(caller) {
                store.update { current ->
                    caller.cancel()
                    current.copy(
                        ignoredReleaseId = null,
                        remindLaterReleaseId = null,
                        remindLaterUntilEpochMs = null,
                    )
                }
            }
        }.exceptionOrNull()
        assertTrue(cancellation is CancellationException)
        assertEquals(priorBody, file.readText())
        assertEquals(prior, FileBackedUpdateStateStore(file).snapshot())
        assertEquals(prior, store.snapshot())
    }
}
