package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.newDataStoreScope
import com.theoriacodex.data.storage.closeDataStores
import com.theoriacodex.data.storage.AsynchronousStore
import com.theoriacodex.data.storage.DurableStorePhase
import com.theoriacodex.data.storage.FileStoreRecoveryRegistry
import com.theoriacodex.data.storage.UnsupportedStoreSchemaException
import com.theoriacodex.data.storage.sha256
import com.theoriacodex.data.storage.whenOpened
import com.theoriacodex.domain.source.SiteAddress
import com.theoriacodex.domain.source.SiteAddressParse
import com.theoriacodex.domain.source.SiteProfile
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataStoreOpenFailureTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class Opened(val store: AsynchronousStore, val values: Flow<*>, val write: suspend () -> Unit)

    private val stores: Map<String, (File, CoroutineScope, FileStoreRecoveryRegistry) -> Opened> = mapOf(
        DATASTORE_SETTINGS_FILE_NAME to { directory, scope, recoveries ->
            DataStoreSettingsRepository(directory, scope, recoveries).let {
                Opened(it, it.observeSettings()) { it.setCacheFullImageOnSave(true) }
            }
        },
        DATASTORE_STATISTICS_FILE_NAME to { directory, scope, recoveries ->
            DataStoreStatisticsRepository(directory, scope, recoveries).let {
                Opened(it, it.observeAllProfiles()) { it.recordAppOpen(DEFAULT_MAIN_PROFILE_ID) }
            }
        },
        DATASTORE_UI_RESTORE_FILE_NAME to { directory, scope, recoveries ->
            DataStoreUiRestoreRepository(directory, scope, recoveries).let {
                Opened(it, it.observeViewerLaunchContext()) { it.setLastTab("search") }
            }
        },
        SITE_PROFILES_FILE_NAME to { directory, scope, recoveries ->
            val address = (SiteAddress.parse("booru.example") as SiteAddressParse.Valid).address
            val profile = SiteProfile(address.derivedSourceId, address, "Booru", "DANBOORU", addedAtEpochMs = 1L)
            DataStoreSiteProfileRepository(directory, scope, recoveries).let {
                Opened(it, it.observeProfiles()) { it.add(profile) }
            }
        },
    )

    @Test
    fun `a store a newer build wrote fails to open, keeps its file, and opens on retry once readable (ADR 0021, 0032, 0033)`() {
        stores.forEach { (fileName, open) ->
            val directory = tempFolder.newFolder()
            val file = directory.resolve(fileName).apply { writeText("""{"schemaVersion":99}""") }
            val original = file.readBytes()

            assertRefusesThenRetries(fileName, directory, open, unblock = { file.delete() }, attemptWrite = true) {
                assertArrayEquals(fileName, original, file.readBytes())
                assertTrue(fileName, directory.setAsideCopiesOf(fileName).isEmpty())
            }
        }
    }

    @Test
    fun `a reader of a store that cannot open fails instead of waiting for a retry nobody starts (ADR 0032)`() {
        stores.forEach { (fileName, open) ->
            val directory = tempFolder.newFolder()
            directory.resolve(fileName).writeText("""{"schemaVersion":99}""")
            val scope = newDataStoreScope()
            try {
                val opened = open(directory, scope, FileStoreRecoveryRegistry())

                val failure = runCatching { runBlocking { withTimeout(TIMEOUT_MS) { opened.values.first() } } }.exceptionOrNull()

                assertTrue("$fileName: $failure", generateSequence(failure) { it.cause }.any { it is UnsupportedStoreSchemaException })
                assertEquals(fileName, DurableStorePhase.FAILED, opened.store.storageStatus.value.phase)
            } finally {
                runBlocking { scope.closeDataStores() }
            }
        }
    }

    @Test
    fun `a store whose unreadable file cannot be set aside fails to open and keeps its file (ADR 0032)`() {
        stores.forEach { (fileName, open) ->
            val directory = tempFolder.newFolder()
            val broken = "{broken".encodeToByteArray()
            val file = directory.resolve(fileName).apply { writeBytes(broken) }
            val blocker = directory.resolve("$fileName.corrupt-${broken.size}-${broken.sha256()}").apply { mkdir() }

            assertRefusesThenRetries(fileName, directory, open, unblock = { blocker.delete() }) {
                assertArrayEquals(fileName, broken, file.readBytes())
            }
            assertArrayEquals(fileName, broken, directory.setAsideCopiesOf(fileName).single().readBytes())
        }
    }

    @Test
    fun `a set-aside file that no longer matches its name is left unlisted and its store still opens (ADR 0032)`() {
        stores.forEach { (fileName, open) ->
            val directory = tempFolder.newFolder()
            val named = "{set aside".encodeToByteArray()
            val damaged = directory.resolve("$fileName.corrupt-${named.size}-${named.sha256()}")
                .apply { writeText("{changed!!") }
            val intact = "{also set aside".encodeToByteArray()
            val verified = directory.resolve("$fileName.corrupt-${intact.size}-${intact.sha256()}").apply { writeBytes(intact) }
            val recoveries = FileStoreRecoveryRegistry()
            val scope = newDataStoreScope()
            try {
                val opened = open(directory, scope, recoveries)

                runBlocking { withTimeout(TIMEOUT_MS) { opened.values.first() } }

                assertEquals(fileName, DurableStorePhase.READY, opened.store.storageStatus.value.phase)
                assertEquals(fileName, listOf(verified.absolutePath), recoveries.recoveries.value.map { it.backupPath })
                assertEquals(fileName, "{changed!!", damaged.readText())
            } finally {
                runBlocking { scope.closeDataStores() }
            }
        }
    }

    private fun assertRefusesThenRetries(
        fileName: String,
        directory: File,
        open: (File, CoroutineScope, FileStoreRecoveryRegistry) -> Opened,
        unblock: () -> Unit,
        attemptWrite: Boolean = false,
        unchanged: () -> Unit,
    ) {
        val scope = newDataStoreScope()
        try {
            val opened = open(directory, scope, FileStoreRecoveryRegistry())
            val collector = scope.async { opened.store.whenOpened(opened.values).first() }

            assertTrue(fileName, runCatching { runBlocking { opened.store.awaitReady() } }.isFailure)
            if (attemptWrite) {
                assertTrue(fileName, runCatching { runBlocking { opened.write() } }.isFailure)
            }
            val status = opened.store.storageStatus.value
            assertEquals(fileName, DurableStorePhase.FAILED, status.phase)
            assertNotNull(fileName, status.failureReason)
            runBlocking { kotlinx.coroutines.delay(SETTLE_MS) }
            assertFalse(fileName, collector.isCompleted)
            unchanged()

            unblock()
            runBlocking { withTimeout(TIMEOUT_MS) { opened.store.awaitReady() } }
            assertEquals(fileName, DurableStorePhase.READY, opened.store.storageStatus.value.phase)
            runBlocking { withTimeout(TIMEOUT_MS) { collector.await() } }
        } finally {
            runBlocking { scope.closeDataStores() }
        }
    }



    private companion object {
        const val TIMEOUT_MS = 5_000L
        const val SETTLE_MS = 200L
    }
}
