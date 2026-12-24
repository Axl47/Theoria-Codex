package com.theoriacodex.data.storage

import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.FileStorage
import com.theoriacodex.data.repository.DataStoreSettingsRepository
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.serializer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataStoreLeaseTest {
    @get:Rule val temporary = TemporaryFolder()

    @Serializable
    private data class NoteRecord(
        @SerialName("schemaVersion") val schemaVersion: Int = 1,
        @SerialName("text") val text: String = "",
    )

    private val held = CountDownLatch(1)
    private val release = CountDownLatch(1)
    private val parents = mutableListOf<CoroutineScope>()

    @After fun cancelParents() {
        release.countDown()
        parents.forEach { it.cancel() }
    }

    @Test fun `a reopen while the last store is still releasing waits for it and then reads what it wrote (ADR 0335)`() = runBlocking {
        val file = temporary.root.resolve("note.json")
        val first = open(file)
        first.awaitReady()
        val writing = async(Dispatchers.IO) { runCatching { first.update { it.copy(text = HOLD) } }.isSuccess }
        assertTrue(held.await(5, TimeUnit.SECONDS))
        val closing = launch(Dispatchers.IO) { first.close() }
        val second = open(file)
        val read = async { second.value() }
        delay(200.milliseconds)

        assertFalse(read.isCompleted)
        release.countDown()
        closing.join()
        val text = withTimeout(5.seconds) { read.await() }.text
        if (writing.await()) assertEquals(HOLD, text) else assertTrue(text in setOf("", HOLD))
        second.close()
    }

    @Test fun `a reopen at any moment of the last store's close never collides and keeps every write it acknowledged (ADR 0335)`() = runBlocking {
        val directory = temporary.newFolder()
        val seed = Random.nextLong()
        val random = Random(seed)
        repeat(ROUNDS) { round ->
            val value = round % 2 == 0
            val label = "seed $seed round $round"
            val firstParent = parent()
            val first = DataStoreSettingsRepository(directory, firstParent)
            first.awaitReady()
            val writing = async(Dispatchers.IO) {
                runCatching { first.updateSettings { it.copy(oldSearchBar = value) } }.isSuccess
            }
            delay(random.nextLong(0, 4).milliseconds)
            val closing = launch(Dispatchers.IO) { if (random.nextBoolean()) first.close() else firstParent.cancel() }
            if (random.nextBoolean()) closing.join()
            val second = DataStoreSettingsRepository(directory, parent())
            val touch = runCatching {
                withTimeout(10.seconds) {
                    if (random.nextBoolean()) {
                        second.observeSettings().first().oldSearchBar
                    } else {
                        var seen: Boolean? = null
                        second.updateSettings { current -> current.also { seen = it.oldSearchBar } }
                        checkNotNull(seen)
                    }
                }
            }

            assertTrue("$label: ${touch.exceptionOrNull()}", touch.isSuccess)
            if (writing.await()) assertEquals(label, value, touch.getOrThrow())
            closing.join()
            second.close()
        }
    }

    @Test fun `a store that was built but never opened does not hold its file (ADR 0335)`() = runBlocking {
        val file = temporary.root.resolve("note.json")
        val first = open(file)
        first.update { it.copy(text = "first") }
        val closing = launch(Dispatchers.IO) { first.close() }
        open(file)
        val third = open(file, releaseTimeout = 2.seconds)

        assertEquals("first", third.value().text)
        closing.join()
        third.close()
    }

    @Test fun `a reopen fails with a clear error when the last store on its file never closes (ADR 0335)`() = runBlocking {
        val file = temporary.root.resolve("note.json")
        val first = open(file)
        first.awaitReady()
        val second = open(file, releaseTimeout = 100.milliseconds)

        val failure = runCatching { second.awaitReady() }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure?.message.orEmpty().contains("still held by an earlier store"))
        assertEquals(DurableStorePhase.FAILED, second.storageStatus.value.phase)
        first.close()
        second.awaitReady()
        assertEquals(DurableStorePhase.READY, second.storageStatus.value.phase)
        second.close()
    }

    @Test fun `a store whose open gave up waiting or was cancelled does not hold its file for the stores after it (ADR 0335)`() = runBlocking {
        val file = temporary.root.resolve("note.json")
        val first = open(file)
        first.update { it.copy(text = "first") }
        val second = open(file, releaseTimeout = 100.milliseconds)
        assertTrue(runCatching { second.awaitReady() }.exceptionOrNull() is IllegalStateException)
        val cancelled = open(file)
        val waiting = launch { cancelled.awaitReady() }
        delay(100.milliseconds)
        waiting.cancelAndJoin()

        first.close()
        val third = open(file, releaseTimeout = 2.seconds)

        assertEquals("first", third.value().text)
        third.close()
    }

    @Test fun `closing a store twice is harmless, opening or using it after fails clearly, and the file reopens with its value (ADR 0335)`() = runBlocking {
        val file = temporary.root.resolve("note.json")
        val first = open(file)
        first.update { it.copy(text = "kept") }
        first.close()
        first.close()

        listOf<suspend () -> Unit>({ first.update { it.copy(text = "late") } }, { first.value() }, { first.awaitReady() })
            .forEach { call ->
                val afterClose = runCatching { call() }.exceptionOrNull()
                assertTrue("$afterClose", afterClose is IllegalStateException)
                assertTrue(afterClose?.message.orEmpty().contains("is closed"))
            }
        val second = open(file)
        assertEquals("kept", second.value().text)
        second.close()
    }

    @Test fun `a caller cancelled before it reaches a closed store gets its own cancellation, not "is closed" (ADR 0335)`() = runBlocking {
        val store = open(temporary.root.resolve("note.json"))
        store.update { it.copy(text = "kept") }
        store.close()
        val caller = parent()
        val outcome = CompletableDeferred<Throwable?>()
        val reached = CompletableDeferred<Unit>()
        caller.launch {
            try {
                reached.complete(Unit)
                awaitCancellation()
            } finally {
                outcome.complete(runCatching { store.value() }.exceptionOrNull())
            }
        }
        reached.await()
        caller.cancel()

        val failure = withTimeout(2.seconds) { outcome.await() }
        assertTrue("$failure", failure is CancellationException)
    }

    @Test fun `a store closed while its open waits fails to open with a clear error instead of its caller's cancellation (ADR 0335)`() = runBlocking {
        val file = temporary.root.resolve("note.json")
        val first = open(file)
        first.awaitReady()
        val second = open(file)
        val opening = async { runCatching { second.awaitReady() }.exceptionOrNull() }
        delay(100.milliseconds)

        second.close()
        val failure = withTimeout(2.seconds) { opening.await() }

        assertTrue("$failure", failure is IllegalStateException)
        assertTrue(failure?.message.orEmpty().contains("is closed"))
        assertEquals(DurableStorePhase.FAILED, second.storageStatus.value.phase)
        first.close()
    }

    @Test fun `closing a store from the scope it was opened in neither hangs nor cancels that scope (ADR 0335)`() = runBlocking {
        withTimeout(2.seconds) {
            withContext(Dispatchers.IO) {
                coroutineScope {
                    val store = open(temporary.root.resolve("note.json"), this)
                    store.update { it.copy(text = "own scope") }
                    launch { store.close() }.join()
                    store.close()
                    assertTrue(isActive)
                }
            }
        }
    }

    @Test fun `closing a store whose write never ends fails instead of hanging (ADR 0335)`() = runBlocking {
        val store = open(temporary.root.resolve("note.json"), releaseTimeout = 100.milliseconds)
        store.awaitReady()
        val writing = launch(Dispatchers.IO) { runCatching { store.update { it.copy(text = HOLD) } } }
        assertTrue(held.await(5, TimeUnit.SECONDS))

        val failure = runCatching { store.close() }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure?.message.orEmpty().contains("did not close within"))
        release.countDown()
        writing.join()
        store.close()
    }

    @Test fun `DataStore lets go of a file before completion handlers registered after the store was built run (ADR 0335)`() = runBlocking {
        val file = temporary.root.resolve("note.json")
        val job = SupervisorJob()
        val serializer = JsonDataStoreSerializer("note.json", 1, NoteRecord(), serializer<NoteRecord>())
        val store = DataStoreFactory.create(serializer = serializer, scope = CoroutineScope(job + Dispatchers.IO)) { file }
        store.data.first()
        val reclaimed = CompletableDeferred<Result<Unit>>()
        job.invokeOnCompletion {
            reclaimed.complete(runCatching { FileStorage(serializer) { file }.createConnection().close() })
        }

        job.cancel()

        assertTrue("${reclaimed.await().exceptionOrNull()}", reclaimed.await().isSuccess)
    }

    private fun parent() = CoroutineScope(SupervisorJob() + Dispatchers.IO).also(parents::add)

    private fun open(file: File, scope: CoroutineScope = parent(), releaseTimeout: Duration = DATASTORE_CLOSE_TIMEOUT) =
        openJsonDataStore(
            file, "Note", 1, NoteRecord(), serializer<NoteRecord>(), scope, FileStoreRecoveryRegistry(),
            validate = { record ->
                if (record.text == HOLD && held.count > 0) {
                    held.countDown()
                    release.await()
                }
            },
            releaseTimeout = releaseTimeout,
        )

    private companion object {
        const val HOLD = "hold"
        const val ROUNDS = 40
    }
}
