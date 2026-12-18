package com.theoriacodex.data.storage

import androidx.datastore.core.FileStorage
import androidx.datastore.core.Serializer
import com.theoriacodex.data.repository.DATASTORE_SETTINGS_FILE_NAME
import com.theoriacodex.data.repository.DataStoreSettingsRepository
import java.io.InputStream
import java.io.OutputStream
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataStoreScopesTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun `a scope's stores have let go of their files when the scope returns, even with a write in flight (ADR 0032)`() = runBlocking {
        val directory = temporary.newFolder()
        repeat(REOPENS) { round ->
            withDataStoreScope { scope ->
                val settings = DataStoreSettingsRepository(directory, scope)
                settings.awaitReady()
                val writing = CompletableDeferred<Unit>()
                scope.launch {
                    settings.updateSettings { current ->
                        writing.complete(Unit)
                        current.copy(oldSearchBar = round % 2 == 0)
                    }
                }
                withTimeout(DATASTORE_CLOSE_TIMEOUT) { writing.await() }
            }
            FileStorage(Unused) { directory.resolve(DATASTORE_SETTINGS_FILE_NAME) }.createConnection().close()
        }
    }

    @Test fun `a scope whose work never ends fails to close instead of hanging (ADR 0032)`() = runBlocking {
        val release = CompletableDeferred<Unit>()
        try {
            val failure = runCatching {
                withDataStoreScope(closeTimeout = 100.milliseconds) { scope -> scope.stuckChild(release, stuckFor = 2.seconds) }
            }.exceptionOrNull()
            assertTrue("$failure", failure is IllegalStateException)
        } finally {
            release.complete(Unit)
        }
    }

    @Test fun `a block that fails keeps its own failure when its scope also fails to close (ADR 0032)`() = runBlocking {
        val stuck = CompletableDeferred<Unit>()
        var opened: CoroutineScope? = null
        val failure = try {
            runCatching {
                withDataStoreScope(closeTimeout = 100.milliseconds) { scope ->
                    opened = scope
                    scope.stuckChild(stuck, stuckFor = 2.seconds)
                    throw IllegalArgumentException("the block's own failure")
                }
            }.exceptionOrNull()
        } finally {
            stuck.complete(Unit)
        }

        assertEquals("the block's own failure", failure?.message)
        assertTrue(opened?.coroutineContext?.job?.isCancelled == true)
    }

    private suspend fun CoroutineScope.stuckChild(release: CompletableDeferred<Unit>, stuckFor: Duration): Job {
        val started = CompletableDeferred<Unit>()
        val child = launch { withContext(NonCancellable) { started.complete(Unit); withTimeoutOrNull(stuckFor) { release.await() } } }
        started.await()
        assertFalse(child.isCompleted)
        return child
    }

    private object Unused : Serializer<Unit> {
        override val defaultValue = Unit
        override suspend fun readFrom(input: InputStream) = Unit
        override suspend fun writeTo(t: Unit, output: OutputStream) = Unit
    }

    private companion object {
        const val REOPENS = 30
    }
}
