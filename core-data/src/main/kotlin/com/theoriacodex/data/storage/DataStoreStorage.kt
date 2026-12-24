package com.theoriacodex.data.storage

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.coroutines.runCatchingUnlessCallerCancelled
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException

val DATASTORE_CLOSE_TIMEOUT: Duration = 5.seconds

interface AsynchronousStore {
    val storageStatus: StateFlow<DurableStoreStatus>
    suspend fun awaitReady()
    suspend fun close()
}

fun <T> AsynchronousStore.whenOpened(values: Flow<T>): Flow<T> = flow {
    storageStatus.first { it.phase == DurableStorePhase.READY }
    emitAll(values)
}

data class CorruptionRecovery(
    val reason: String,
    val backupPath: String?,
    val logicalStore: String = "",
    val logicalFile: String = "",
    val sha256: String = "",
    val byteCount: Long = 0L,
)

enum class DurableStorePhase {
    PENDING,
    READY,
    FAILED,
}

data class DurableStoreStatus(
    val phase: DurableStorePhase = DurableStorePhase.PENDING,
    val failureReason: String? = null,
)

class UnsupportedStoreSchemaException(
    storeName: String,
    actual: Int,
    supported: Int,
) : IOException("$storeName schema $actual is newer than supported schema $supported")

internal class JsonDataStoreSerializer<T : Any>(
    private val storeName: String,
    private val schemaVersion: Int,
    override val defaultValue: T,
    private val serializer: KSerializer<T>,
    private val validate: (T) -> Unit = {},
    private val oldestSchemaVersion: Int = schemaVersion,
) : Serializer<T> {
    override suspend fun readFrom(input: InputStream): T {
        val json = try {
            input.readBytes().decodeToString(throwOnInvalidSequence = true)
        } catch (invalid: CharacterCodingException) {
            throw CorruptionException("$storeName is not valid UTF-8", invalid)
        }
        if (json.isBlank()) {
            throw CorruptionException("$storeName is empty")
        }
        try {
            val tree = DurableJson.parseToJsonElement(json)
            val stored = tree.storedVersion("schemaVersion") ?: schemaVersion
            if (stored > schemaVersion) {
                throw UnsupportedStoreSchemaException(storeName, stored, schemaVersion)
            }
            require(stored >= oldestSchemaVersion) { "Unsupported $storeName schema $stored" }
            return DurableJson.decodeFromJsonElement(serializer, tree).also(validate)
        } catch (malformed: SerializationException) {
            throw CorruptionException("$storeName contains malformed JSON", malformed)
        } catch (invalid: IllegalArgumentException) {
            throw CorruptionException("$storeName failed schema validation", invalid)
        } catch (invalid: IllegalStateException) {
            throw CorruptionException("$storeName failed schema validation", invalid)
        }
    }

    override suspend fun writeTo(t: T, output: OutputStream) {
        validate(t)
        output.write(DurableJson.encodeToString(serializer, t).encodeToByteArray())
    }
}

internal class JsonDataStore<T>(
    private val store: DataStore<T>,
    private val file: File,
    private val storeJob: Job,
    private val storage: CoroutineContext,
    private val releaseTimeout: Duration,
    private val canonical: (T) -> T = { it },
) : AsynchronousStore, StateCell<T> {
    private val status = MutableStateFlow(DurableStoreStatus())
    private val opening = Mutex()
    private val closed: Job = Job().also { done -> storeJob.invokeOnCompletion { done.complete() } }
    private val lease = FileLeases.Lease(file, closed)

    override val storageStatus: StateFlow<DurableStoreStatus> = status.asStateFlow()

    override val data: Flow<T> = flow {
        awaitReady()
        emitAll(store.data)
    }

    override suspend fun awaitReady() {
        checkOpen()
        if (status.value.phase != DurableStorePhase.READY) open()
    }

    private suspend fun checkOpen() {
        if (storeJob.isActive) return
        currentCoroutineContext().ensureActive()
        error("${file.name} is closed")
    }

    private suspend fun open() = opening.withLock {
        if (status.value.phase == DurableStorePhase.READY) return@withLock
        runCatchingExceptionsPreservingCancellation {
            checkOpen()
            lease.acquire(releaseTimeout)
            whileOpen { store.data.first() }
        }.onFailure { failure ->
            status.value = DurableStoreStatus(DurableStorePhase.FAILED, failure.message ?: failure::class.simpleName)
            throw failure
        }
        status.value = DurableStoreStatus(DurableStorePhase.READY)
    }

    suspend fun update(transform: suspend (T) -> T): T {
        awaitReady()
        return whileOpen {
            store.updateDataInBackground(storage) { current ->
                val next = transform(current)
                if (next == current) current else canonical(next)
            }
        }
    }

    private suspend inline fun <R> whileOpen(block: () -> R): R =
        runCatchingUnlessCallerCancelled(block).getOrElse { failure ->
            if (failure is CancellationException && !storeJob.isActive) {
                throw IllegalStateException("${file.name} is closed", failure)
            }
            throw failure
        }

    override suspend fun close() {
        storeJob.cancel()
        val done = withContext(NonCancellable + Dispatchers.IO) { withTimeoutOrNull(releaseTimeout) { closed.join() } }
        checkNotNull(done) { "${file.name} did not close within $releaseTimeout" }
    }

    override suspend fun value(): T = data.first()

    override suspend fun <R> updateReturning(transform: (T) -> Pair<T, R>): R {
        var outcome: Pair<T, R>? = null
        update { current -> transform(current).also { outcome = it }.first }
        return checkNotNull(outcome).second
    }
}

internal fun <T : Any> openJsonDataStore(
    file: File,
    logicalStore: String,
    schemaVersion: Int,
    defaultValue: T,
    serializer: KSerializer<T>,
    scope: CoroutineScope,
    recoveries: FileStoreRecoveryRegistry,
    validate: (T) -> Unit = {},
    releaseTimeout: Duration = DATASTORE_CLOSE_TIMEOUT,
): JsonDataStore<T> = openDecodedJsonDataStore(
    file, logicalStore, schemaVersion, defaultValue, serializer, scope, recoveries, validate,
    decode = { it },
    encode = { it },
    releaseTimeout = releaseTimeout,
)

internal fun <S : Any, T : Any> openDecodedJsonDataStore(
    file: File,
    logicalStore: String,
    schemaVersion: Int,
    defaultValue: S,
    serializer: KSerializer<S>,
    scope: CoroutineScope,
    recoveries: FileStoreRecoveryRegistry,
    validate: (S) -> Unit = {},
    decode: (S) -> T,
    encode: (T) -> S,
    oldestSchemaVersion: Int = schemaVersion,
    canonical: (T) -> T = { value -> decode(encode(value)) },
    releaseTimeout: Duration = DATASTORE_CLOSE_TIMEOUT,
): JsonDataStore<T> {
    val fileSerializer = JsonDataStoreSerializer(file.name, schemaVersion, defaultValue, serializer, validate, oldestSchemaVersion)
    val decodedDefault = decode(defaultValue)
    val storeJob = SupervisorJob(scope.coroutineContext[Job])
    val store = DataStoreFactory.create(
            serializer = object : Serializer<T> {
                override val defaultValue: T = decodedDefault
                override suspend fun readFrom(input: InputStream): T = decode(fileSerializer.readFrom(input))
                override suspend fun writeTo(t: T, output: OutputStream) = fileSerializer.writeTo(encode(t), output)
            },
            corruptionHandler = ReplaceFileCorruptionHandler { corruption ->
                val reason = corruption.message ?: "${file.name} was unreadable"
                recoveries.record(setAsideCorruptFile(file, file.readBytes(), logicalStore, reason))
                decodedDefault
            },
            scope = CoroutineScope(scope.coroutineContext + storeJob),
            produceFile = {
                recoveries.registerStore(logicalStore, file)
                file
            },
        )
    val storage = scope.coroutineContext[ContinuationInterceptor] ?: Dispatchers.IO
    return JsonDataStore(store, file, storeJob, storage, releaseTimeout, canonical)
}

internal object FileLeases {
    private val holders = ConcurrentHashMap<String, Job>()

    class Lease(private val file: File, private val released: Job) {
        private val key = file.absoluteFile.normalize().path

        init {
            released.invokeOnCompletion { holders.remove(key, released) }
        }

        suspend fun acquire(timeout: Duration) {
            if (holders[key] === released) return
            var acquired = false
            try {
                val won = withContext(Dispatchers.IO) { withTimeoutOrNull(timeout) { awaitSlot() } }
                checkNotNull(won) {
                    "${file.name} is still held by an earlier store that did not release it within $timeout"
                }
                acquired = true
            } finally {
                if (!acquired) holders.remove(key, released)
            }
        }

        private suspend fun awaitSlot() {
            while (true) {
                val holder = holders.putIfAbsent(key, released) ?: return
                select {
                    holder.onJoin {}
                    released.onJoin {}
                }
                check(released.isActive) { "${file.name} is closed" }
                holders.remove(key, holder)
            }
        }
    }
}

internal fun ByteArray.sha256(): String {
    return MessageDigest.getInstance("SHA-256")
        .digest(this)
        .toHexString()
}
