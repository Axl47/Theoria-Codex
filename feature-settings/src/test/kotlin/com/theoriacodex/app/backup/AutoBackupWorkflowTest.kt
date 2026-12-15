package com.theoriacodex.app.backup

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AutoBackupWorkflowTest {
    private val day = AUTO_BACKUP_INTERVAL_MS

    @Test fun `leaving the app backs up only when a day has passed`() = runTest(UnconfinedTestDispatcher()) {
        val harness = harness()
        harness.workflow.enable("folder", "Backups").join()
        assertEquals(1, harness.folder.files.size)

        harness.now += day - 1
        harness.workflow.onAppBackgrounded()
        assertEquals(1, harness.folder.files.size)

        harness.now += 1
        harness.workflow.onAppBackgrounded()
        assertEquals(2, harness.folder.files.size)
        assertEquals(harness.now, harness.workflow.status.value.lastSuccessEpochMs)
    }

    @Test fun `nothing runs until a folder is chosen`() = runTest(UnconfinedTestDispatcher()) {
        val harness = harness()
        harness.workflow.onAppBackgrounded()
        harness.workflow.backUpNow().join()
        assertEquals(0, harness.exports)
    }

    @Test fun `only the newest automatic backups are kept and other files are never touched`() = runTest(UnconfinedTestDispatcher()) {
        val harness = harness()
        harness.folder.files["holiday-photo.json"] = ByteArray(1)
        harness.folder.files["theoria-backup.json"] = ByteArray(1)
        harness.workflow.enable("folder", null).join()
        val first = autoBackupFileName(harness.now)
        repeat(AUTO_BACKUP_KEEP_COUNT) {
            harness.now += day
            harness.workflow.backUpNow().join()
        }
        val automatic = harness.folder.files.keys.filter { it.startsWith("theoria-auto-backup-") }
        assertEquals(AUTO_BACKUP_KEEP_COUNT, automatic.size)
        assertFalse(first in automatic)
        assertTrue("holiday-photo.json" in harness.folder.files)
        assertTrue("theoria-backup.json" in harness.folder.files)
    }

    @Test fun `a failed run keeps older backups, reports why, and retries next time`() = runTest(UnconfinedTestDispatcher()) {
        val harness = harness()
        harness.workflow.enable("folder", null).join()
        val kept = harness.folder.files.keys.toSet()

        harness.now += day
        harness.folder.failure = SecurityException("revoked")
        harness.workflow.onAppBackgrounded()
        assertEquals(kept, harness.folder.files.keys.toSet())
        assertEquals("Theoria lost access to the backup folder. Choose it again.", harness.workflow.status.value.failure)

        harness.folder.failure = null
        harness.workflow.onAppBackgrounded()
        assertNull(harness.workflow.status.value.failure)
        assertEquals(2, harness.folder.files.size)
    }

    @Test fun `an interrupted run's partial file is removed by the next one`() = runTest(UnconfinedTestDispatcher()) {
        val harness = harness()
        val abandoned = autoBackupFileName(1L) + AUTO_BACKUP_PART_SUFFIX
        harness.folder.files[abandoned] = ByteArray(1)
        harness.folder.files["mine.part"] = ByteArray(1)
        harness.workflow.enable("folder", null).join()
        assertFalse(abandoned in harness.folder.files)
        assertTrue("mine.part" in harness.folder.files)
    }

    @Test fun `schedule survives a restart and turning it off clears it`() = runTest(UnconfinedTestDispatcher()) {
        val harness = harness()
        harness.workflow.enable("folder", "Backups").join()
        val reopened = AutoBackupWorkflow(harness.store, { harness.folder }, { ByteArray(1) }, this, { harness.now })
        assertEquals("Backups", reopened.status.value.folderName)
        assertNotNull(reopened.status.value.lastSuccessEpochMs)

        reopened.disable()
        assertFalse(harness.store.read().enabled)
    }

    @Test fun `a clock set back before the last backup still backs up on leaving (ADR 0155)`() = runTest(UnconfinedTestDispatcher()) {
        val harness = harness()
        harness.workflow.enable("folder", null).join()

        harness.now -= HOUR_MS
        harness.workflow.onAppBackgrounded()

        assertEquals(2, harness.exports)
        assertEquals(harness.now, harness.workflow.status.value.lastSuccessEpochMs)
    }

    @Test fun `a clock set back before a full folder keeps each new backup and drops an older one (ADR 0155)`() = runTest(UnconfinedTestDispatcher()) {
        val harness = harness()
        harness.now += 30 * day
        harness.workflow.enable("folder", null).join()
        repeat(AUTO_BACKUP_KEEP_COUNT - 1) {
            harness.now += day
            harness.workflow.backUpNow().join()
        }
        val stampedLater = harness.folder.files.keys.toList()
        assertEquals(AUTO_BACKUP_KEEP_COUNT, stampedLater.size)

        harness.now -= 20 * day
        harness.workflow.onAppBackgrounded()
        val firstAfter = autoBackupFileName(harness.now)
        assertEquals((stampedLater.drop(1) + firstAfter).toSet(), harness.folder.files.keys.toSet())

        harness.now += day
        harness.workflow.onAppBackgrounded()
        val secondAfter = autoBackupFileName(harness.now)
        assertEquals((stampedLater.drop(2) + firstAfter + secondAfter).toSet(), harness.folder.files.keys.toSet())
    }

    @Test fun `an export that times out is a failed backup and the next one still runs`() = runTest {
        val harness = harness()
        harness.export = { withTimeout(1) { awaitCancellation() } }
        harness.workflow.enable("folder", null)
        advanceUntilIdle()

        assertFalse(harness.workflow.status.value.running)
        assertEquals("Could not save the automatic backup.", harness.workflow.status.value.failure)

        harness.export = { ByteArray(4) }
        harness.workflow.onAppBackgrounded()
        runCurrent()
        assertEquals(2, harness.exports)
        assertNull(harness.workflow.status.value.failure)
        assertEquals(1, harness.folder.files.size)
    }

    @Test fun `stopping the workflow mid-export clears running and stamps nothing`() = runTest {
        val work = CoroutineScope(StandardTestDispatcher(testScheduler))
        val harness = Harness(work)
        harness.export = { awaitCancellation() }
        harness.workflow.enable("folder", null)
        runCurrent()
        assertTrue(harness.workflow.status.value.running)

        work.cancel()
        runCurrent()

        assertFalse(harness.workflow.status.value.running)
        assertNull(harness.workflow.status.value.lastSuccessEpochMs)
        assertNull(harness.store.read().lastSuccessEpochMs)
        assertTrue(harness.folder.files.isEmpty())
    }

    @Test fun `turning backups off mid-export leaves them off and unstamped`() = runTest {
        val harness = harness()
        val exporting = CompletableDeferred<ByteArray>()
        harness.export = { exporting.await() }
        harness.workflow.enable("folder", "Backups")
        runCurrent()

        harness.workflow.disable()
        exporting.complete(ByteArray(4))
        runCurrent()

        assertEquals(AutoBackupStatus(), harness.workflow.status.value)
        assertEquals(AutoBackupStatus(), harness.store.read())
    }

    @Test fun `choosing a new folder mid-export backs up there without crediting the old run`() = runTest {
        val harness = harness()
        val toFirst = CompletableDeferred<ByteArray>()
        val toSecond = CompletableDeferred<ByteArray>()
        val pending = ArrayDeque(listOf(toFirst, toSecond))
        harness.export = { pending.removeFirst().await() }
        harness.workflow.enable("first", null)
        runCurrent()
        harness.workflow.enable("second", null)
        runCurrent()

        toFirst.complete(ByteArray(4))
        runCurrent()
        assertEquals(1, harness.folders.getValue("first").files.size)
        assertNull(harness.workflow.status.value.lastSuccessEpochMs)
        assertTrue(harness.workflow.status.value.running)

        toSecond.complete(ByteArray(4))
        runCurrent()
        assertEquals(1, harness.folders.getValue("second").files.size)
        assertEquals("second", harness.workflow.status.value.folderUri)
        assertEquals(harness.now, harness.workflow.status.value.lastSuccessEpochMs)
        assertFalse(harness.workflow.status.value.running)
    }

    private fun TestScope.harness() = Harness(this)

    private inner class Harness(scope: CoroutineScope) {
        var now = 1_000_000L
        var exports = 0
        var export: suspend () -> ByteArray = { ByteArray(4) }
        val folders = mutableMapOf("folder" to FakeFolder())
        val folder get() = folders.getValue("folder")
        val store = MemoryStore()
        val workflow = AutoBackupWorkflow(
            store,
            { uri -> folders.getOrPut(uri) { FakeFolder() } },
            { exports++; export() },
            scope,
            { now },
        )
    }

    private class MemoryStore : AutoBackupStore {
        private var value = AutoBackupStatus()
        override fun read() = value
        override fun write(status: AutoBackupStatus) { value = status }
    }

    private class FakeFolder : AutoBackupFolder {
        val files = linkedMapOf<String, ByteArray>()
        var failure: Exception? = null
        override fun names() = failure?.let { throw it } ?: files.keys.toList()
        override fun write(name: String, bytes: ByteArray) { files[name] = bytes }
        override fun delete(name: String) { files.remove(name) }
    }

    private companion object {
        const val HOUR_MS = 60L * 60L * 1000L
    }
}
