package com.theoriacodex.app.viewer

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.data.storage.decodeEachOrSkip
import com.theoriacodex.domain.coroutines.SharedFlights
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.OffMainWork
import com.theoriacodex.sources.credentials.PixivAuthTokens
import com.theoriacodex.sources.credentials.SourceCredentialsProvider
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.pixiv.PixivAuthApi
import com.theoriacodex.sources.pixiv.PixivTokenCoordinator
import com.theoriacodex.sources.pixiv.PixivUgoiraMetadataCache
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import okhttp3.OkHttpClient

class PixivUgoiraClient constructor(
    credentialsProvider: SourceCredentialsProvider,
    httpClient: SourceHttpClient,
    authApi: PixivAuthApi = PixivAuthApi(httpClient),
    private val tokenCoordinator: PixivTokenCoordinator = PixivTokenCoordinator(
        credentialsProvider = credentialsProvider,
        authApi = authApi,
    ),
    private val archiveDirectory: File = File(
        System.getProperty("java.io.tmpdir").orEmpty(),
        "theoria_codex/pixiv/ugoira",
    ),
    private val metadataFetcher: ((String, String) -> TextResponse)? = null,
    private val zipDownloader: ((String, String, File) -> BinaryResponse)? = null,
    private val decode: UgoiraFrameDecoder = ::decodeUgoiraFrames,
    private val operationTimeoutMs: Long = 30_000L,
    private val offlineArchiveLookup: suspend (String) -> File? = { null },
    private val metadataCache: PixivUgoiraMetadataCache = PixivUgoiraMetadataCache(),
    private val downloadClient: OkHttpClient = OkHttpClient(),
) {
    private val transport = PixivUgoiraTransport(downloadClient)
    private val cacheLock = Any()
    private val loadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val playbackCache = LinkedHashMap<UgoiraLoadKey, UgoiraPlayback>(
        4,
        0.75f,
        true,
    )
    private val loadFlights = mutableMapOf<UgoiraLoadKey, SharedUgoiraLoad>()
    private val archiveCache = LinkedHashMap<String, UgoiraArchive>(16, 0.75f, true)
    private val archiveFlights = SharedFlights<String, UgoiraArchive>()

    private val archiveWaiters = mutableMapOf<String, MutableList<UgoiraArchivePriority>>()
    private val archiveSlots = UgoiraArchiveSlots(UGOIRA_ARCHIVE_SLOTS)
    private var decodedCacheBytes = 0L
    private var offlineCopyConsumers = 0

    fun cached(
        postId: String,
        sizeBucket: UgoiraSizeBucket,
    ): UgoiraPlayback? = synchronized(cacheLock) {
        playbackCache[UgoiraLoadKey(postId, sizeBucket)]
    }

    suspend fun load(
        postId: String,
        sizeBucket: UgoiraSizeBucket,
    ): Result<UgoiraPlayback> = observeLoad(postId, sizeBucket).first { result ->
        result.isFailure || result.getOrThrow().isComplete
    }

    suspend fun warmArchive(postId: String): Boolean =
        runCatchingPreservingCancellation { archiveFor(postId, UgoiraArchivePriority.PREFETCH) }.isSuccess

    suspend fun sampleFrames(postId: String, count: Int, sizePx: Int, budget: NetworkBudget): FrameSample =
        withContext(Dispatchers.IO) {
            try {
                val held = synchronized(cacheLock) { memoryArchive(postId) } ?: heldArchive(postId, markUsed = false)
                val frames = held?.let { heldFrames(postId, it, count, sizePx) }
                    ?: downloadedFrames(postId, count, sizePx, budget)
                frameSample(frames, failure = null)
            } catch (error: IOException) {
                frameSample(emptyList(), error)
            }
        }

    private suspend fun heldFrames(postId: String, archive: UgoiraArchive, count: Int, sizePx: Int): List<Bitmap> = try {
        sampleUgoiraFrames(archive.file, archive.metadata.frames, count, sizePx)
    } catch (error: IOException) {
        forgetCachedArchive(postId, archive.file)
        throw error
    }

    private suspend fun downloadedFrames(postId: String, count: Int, sizePx: Int, budget: NetworkBudget): List<Bitmap> {
        val (metadata, tokens) = fetchMetadataWithRetry(postId, tokenCoordinator.activeTokens())
        val temporary = File.createTempFile("ugoira-sample", ".zip")
        try {
            val budgeted = PixivUgoiraTransport(downloadClient.newBuilder().addNetworkInterceptor(budget.interceptor).build())
            withTimeoutOrNull(operationTimeoutMs) { downloadZipWithRetry(metadata.zipUrl, tokens, temporary, budgeted) }
                ?: throw IOException("Pixiv animation download timed out")
            if (temporary.length() > budget.maxBytes) throw UgoiraArchiveTooLarge()
            if (!isStructurallyValidArchive(temporary, metadata.frames)) throw InvalidUgoiraArchive()
            return try {
                sampleUgoiraFrames(temporary, metadata.frames, count, sizePx)
            } catch (_: IOException) {
                throw InvalidUgoiraArchive()
            }
        } finally {
            temporary.delete()
        }
    }

    fun observeLoad(
        postId: String,
        sizeBucket: UgoiraSizeBucket,
    ): Flow<Result<UgoiraPlayback>> = flow {
        cached(postId, sizeBucket)?.let { emit(Result.success(it)); return@flow }
        val key = UgoiraLoadKey(postId, sizeBucket)
        val shared = synchronized(cacheLock) {
            loadFlights[key]?.also { it.consumers += 1 } ?: createLoad(key)
        }
        shared.deferred.start()
        try {
            shared.updates.filterNotNull().first { result ->
                (result.exceptionOrNull() as? CancellationException)?.let { throw it }
                emit(result)
                result.isFailure || result.getOrThrow().isComplete
            }
        } finally {
            synchronized(cacheLock) {
                shared.consumers -= 1
                if (shared.consumers == 0) {
                    if (loadFlights[key] === shared) loadFlights.remove(key)
                    shared.deferred.cancel()
                }
            }
        }
    }

    private fun createLoad(key: UgoiraLoadKey): SharedUgoiraLoad {
        val updates = MutableStateFlow<Result<UgoiraPlayback>?>(null)
        val deferred = loadScope.async(start = CoroutineStart.LAZY) {
            runCatchingExceptionsPreservingCancellation {
                val playback = withFirstFrameDeadline { firstFrameShown ->
                    cached(key.postId, key.sizeBucket) ?: loadOrThrow(key.postId, key.sizeBucket) { partial ->
                        if (!partial.isComplete && firstFrameShown()) {
                            updates.value = Result.success(partial)
                        }
                    }
                }
                currentCoroutineContext().ensureActive()
                cachePlayback(key, playback)
                updates.value = Result.success(playback)
            }.getOrElse { error ->
                updates.value = Result.failure(error)
            }
        }
        deferred.invokeOnCompletion { error ->
            if (error != null) updates.value = Result.failure(error)
        }
        return SharedUgoiraLoad(deferred, updates, consumers = 1).also { loadFlights[key] = it }
    }

    private suspend fun <T> withFirstFrameDeadline(block: suspend (firstFrameShown: () -> Boolean) -> T): T = coroutineScope {
        val outcome = AtomicReference(FirstFrameOutcome.PENDING)
        val deadline = launch {
            delay(operationTimeoutMs)
            if (outcome.compareAndSet(FirstFrameOutcome.PENDING, FirstFrameOutcome.TIMED_OUT)) {
                throw IOException("Pixiv animation loading timed out")
            }
        }
        try {
            block {
                outcome.compareAndSet(FirstFrameOutcome.PENDING, FirstFrameOutcome.SHOWN)
                (outcome.get() == FirstFrameOutcome.SHOWN).also { shown -> if (shown) deadline.cancel() }
            }
        } finally {
            deadline.cancel()
        }
    }

    private enum class FirstFrameOutcome { PENDING, SHOWN, TIMED_OUT }

    suspend fun exportToMp4(
        context: Context,
        postId: String,
        title: String?,
        marker: String? = null,
    ): Result<Uri> {
        return runCatchingPreservingCancellation {
            exportToMp4OrThrow(context, postId, title, marker)
        }
    }

    suspend fun copyArchiveForOffline(postId: String, destination: File) = withContext(Dispatchers.IO) {
        synchronized(cacheLock) { offlineCopyConsumers++ }
        try {
            val archive = archiveFor(postId, UgoiraArchivePriority.PREFETCH)
            archive.file.copyTo(destination, overwrite = true)
            if (!isValidArchive(destination, archive.metadata.frames)) {
                destination.delete()
                forgetCachedArchive(postId, archive.file)
                throw InvalidUgoiraArchive()
            }
            writeUgoiraFrameMetadata(destination, archive.metadata.frames)
            check(readUgoiraFrameMetadata(destination) != null) { "Could not save animation timing" }
        } finally {
            synchronized(cacheLock) { offlineCopyConsumers-- }
        }
    }

    suspend fun clearDisposableCache(): Boolean = withContext(Dispatchers.IO) {
        synchronized(cacheLock) {
            if (loadFlights.isNotEmpty() || archiveWaiters.isNotEmpty() || offlineCopyConsumers > 0) return@synchronized false
            playbackCache.clear()
            decodedCacheBytes = 0L
            archiveCache.clear()
            archiveDirectory.listFiles().orEmpty().forEach(File::delete)
            true
        }
    }

    fun releaseMemoryCaches() = synchronized(cacheLock) {
        playbackCache.clear()
        decodedCacheBytes = 0L
        archiveCache.clear()
    }

    suspend fun disposableCacheBytes(): Long = withContext(Dispatchers.IO) {
        archiveDirectory.listFiles().orEmpty().filter(File::isFile).sumOf(File::length)
    }

    private suspend fun loadOrThrow(
        postId: String,
        sizeBucket: UgoiraSizeBucket,
        publish: suspend (UgoiraPlayback) -> Unit,
    ): UgoiraPlayback = withContext(Dispatchers.IO) {
        val archive = archiveFor(postId, sizeBucket.archivePriority())
        try {
            decode(archive.file, archive.metadata.frames, sizeBucket, publish)
        } catch (error: IOException) {
            forgetCachedArchive(postId, archive.file)
            throw error
        }
    }

    private fun forgetCachedArchive(postId: String, file: File) {
        if (file.parentFile != archiveDirectory) return
        synchronized(cacheLock) { archiveCache.remove(postId) }
        ugoiraMetadataFile(file).delete()
    }

    private suspend fun archiveFor(postId: String, priority: UgoiraArchivePriority): UgoiraArchive {
        synchronized(cacheLock) {
            memoryArchive(postId)?.let { return it }
            archiveWaiters.getOrPut(postId, ::mutableListOf) += priority
        }
        try {
            return archiveFlights.share(postId) {
                synchronized(cacheLock) { memoryArchive(postId) }?.let { return@share it }
                val archive = withContext(Dispatchers.IO) {
                    archiveSlots.withSlot({ archivePriority(postId) }) {
                        withTimeoutOrNull(operationTimeoutMs) { loadArchiveOrThrow(postId) }
                    } ?: throw IOException("Pixiv animation download timed out")
                }
                synchronized(cacheLock) {
                    archiveCache[postId] = archive
                    while (archiveCache.size > UGOIRA_ARCHIVE_MEMORY_ENTRY_LIMIT) {
                        archiveCache.remove(archiveCache.entries.first().key)
                    }
                }
                archive
            }
        } finally {
            synchronized(cacheLock) {
                val waiters = archiveWaiters[postId]
                waiters?.remove(priority)
                if (waiters.isNullOrEmpty()) archiveWaiters.remove(postId)
            }
        }
    }

    private fun archivePriority(postId: String): UgoiraArchivePriority = synchronized(cacheLock) {
        archiveWaiters[postId]?.maxOrNull() ?: UgoiraArchivePriority.PREFETCH
    }

    private fun memoryArchive(postId: String): UgoiraArchive? = archiveCache[postId]?.takeIf { it.file.isFile }

    private suspend fun heldArchive(postId: String, markUsed: Boolean): UgoiraArchive? {
        offlineArchiveLookup(postId)?.let { offline ->
            val frames = readUgoiraFrameMetadata(offline)
            if (frames != null && isStructurallyValidArchive(offline, frames)) {
                return UgoiraArchive(ParsedMetadata(zipUrl = "", frames = frames), offline)
            }
        }
        val archive = File(archiveDirectory, "${postId.safeCacheComponent()}.zip")
        val diskFrames = readUgoiraFrameMetadata(archive)?.takeIf { isStructurallyValidArchive(archive, it) } ?: return null
        if (markUsed) {
            archive.setLastModified(System.currentTimeMillis())
            writeUgoiraFrameMetadata(archive, diskFrames)
        }
        return UgoiraArchive(ParsedMetadata(zipUrl = "", frames = diskFrames), archive)
    }

    private suspend fun loadArchiveOrThrow(postId: String): UgoiraArchive {
        heldArchive(postId, markUsed = true)?.let { return it }
        if (!archiveDirectory.isDirectory && !archiveDirectory.mkdirs() && !archiveDirectory.isDirectory) {
            throw IOException("Could not create Pixiv ugoira cache directory")
        }
        val archive = File(archiveDirectory, "${postId.safeCacheComponent()}.zip")
        val currentTokens = tokenCoordinator.activeTokens()
        val (metadata, tokensAfterMetadata) = fetchMetadataWithRetry(postId, currentTokens)
        if (archive.isFile) {
            if (isValidArchive(archive, metadata.frames)) {
                archive.setLastModified(System.currentTimeMillis())
                writeUgoiraFrameMetadata(archive, metadata.frames)
                return UgoiraArchive(metadata = metadata, file = archive)
            }
            archive.delete()
            ugoiraMetadataFile(archive).delete()
        }
        downloadZipWithRetry(
            url = metadata.zipUrl,
            initialTokens = tokensAfterMetadata,
            destination = archive,
        )
        if (!isStructurallyValidArchive(archive, metadata.frames)) {
            archive.delete()
            ugoiraMetadataFile(archive).delete()
            throw IOException("Pixiv ugoira archive is invalid")
        }
        writeUgoiraFrameMetadata(archive, metadata.frames)
        pruneArchiveDirectory(protected = archive)
        return UgoiraArchive(metadata = metadata, file = archive)
    }

    private suspend fun isStructurallyValidArchive(archive: File, frames: List<UgoiraFrameSpec>): Boolean =
        runCatchingPreservingCancellation {
            runInterruptible(Dispatchers.IO) { checkUgoiraArchiveStructure(archive, frames) }
        }.isSuccess

    private suspend fun isValidArchive(archive: File, frames: List<UgoiraFrameSpec>): Boolean {
        val context = currentCoroutineContext()
        return runCatchingPreservingCancellation {
            runInterruptible(Dispatchers.IO) { validateUgoiraArchive(archive, frames) { context.ensureActive() } }
        }.isSuccess
    }

    private suspend fun fetchMetadataWithRetry(
        postId: String,
        initialTokens: PixivAuthTokens,
    ): Pair<ParsedMetadata, PixivAuthTokens> {
        metadataCache.get(postId)
            ?.let { body -> runCatching { parseMetadata(body) }.getOrNull() }
            ?.let { cached -> return cached to initialTokens }
        val (response, tokens) = withUgoiraAuthRetry("metadata", initialTokens, TextResponse::statusCode) { accessToken ->
            metadataFetcher?.let { fetch ->
                runInterruptible(Dispatchers.IO) { fetch(postId, accessToken) }
            } ?: transport.fetchMetadata(postId, accessToken)
        }
        val parsed = parseMetadata(response.body)
        metadataCache.put(postId, response.body)
        return parsed to tokens
    }

    private suspend fun downloadZipWithRetry(
        url: String,
        initialTokens: PixivAuthTokens,
        destination: File,
        through: PixivUgoiraTransport = transport,
    ) {
        withUgoiraAuthRetry("zip", initialTokens, BinaryResponse::statusCode) { accessToken ->
            zipDownloader?.let { download ->
                runInterruptible(Dispatchers.IO) { download(url, accessToken, destination) }
            } ?: through.downloadZip(url, accessToken, destination)
        }
    }

    private suspend fun <R> withUgoiraAuthRetry(
        label: String,
        initialTokens: PixivAuthTokens,
        statusOf: (R) -> Int,
        request: suspend (accessToken: String) -> R,
    ): Pair<R, PixivAuthTokens> {
        var tokens = initialTokens
        var didRefreshAfterAuthFailure = false

        repeat(UGOIRA_NETWORK_MAX_ATTEMPTS) { attempt ->
            val response = try {
                request(tokens.accessToken)
            } catch (error: UnreadableMedia) {
                throw error
            } catch (error: IOException) {
                if (attempt >= UGOIRA_NETWORK_MAX_ATTEMPTS - 1) throw error
                delay(ugoiraRetryDelayMs(attempt))
                return@repeat
            }
            val status = statusOf(response)
            when {
                status in 200..299 -> return response to tokens

                status == 401 || status == 403 -> {
                    if (didRefreshAfterAuthFailure) throw IOException("Pixiv ugoira $label request failed ($status)")
                    tokens = tokenCoordinator.refreshAfterAuthFailure(tokens)
                    didRefreshAfterAuthFailure = true
                }

                isRetryableUgoiraStatus(status) && attempt < UGOIRA_NETWORK_MAX_ATTEMPTS - 1 -> {
                    delay(ugoiraRetryDelayMs(attempt))
                }

                refusesMedia(status) -> throw MediaRefused("Pixiv ugoira $label request failed ($status)")

                else -> throw IOException("Pixiv ugoira $label request failed ($status)")
            }
        }

        throw IOException("Pixiv ugoira $label request failed (retry limit reached)")
    }

    private suspend fun exportToMp4OrThrow(
        context: Context,
        postId: String,
        title: String?,
        marker: String?,
    ): Uri = withContext(Dispatchers.IO) {
        val destination = com.theoriacodex.app.media.AnimationExportDestination(context)
        marker?.let { destination.findCompleted(it)?.let { uri -> return@withContext uri } }
        val playback = load(postId, UgoiraSizeBucket.EXPORT).getOrThrow()
        destination.save(ugoiraMp4FileName(postId = postId, title = title), marker) { descriptor ->
            encodeUgoiraMp4(playback = playback, outputFileDescriptor = descriptor)
        }
    }

    private fun parseMetadata(body: String): ParsedMetadata {
        OffMainWork.note(OffMainWork.SOURCE_PARSE)
        val root = try {
            DurableJson.decodeFromString<UgoiraMetadataResponse>(body)
        } catch (_: SerializationException) {
            throw IOException("Pixiv ugoira metadata was not valid JSON")
        }
        val metadata = root.metadata ?: throw IOException("Pixiv ugoira metadata payload missing")
        val zipUrls = metadata.zipUrls ?: throw IOException("Pixiv ugoira zip_urls missing")
        val zipUrl = zipUrls["medium"] ?: zipUrls.values.firstOrNull() ?: throw IOException("Pixiv ugoira zip URL missing")
        val frameSpecs = metadata.frames.decodeEachOrSkip<UgoiraMetadataFrame>().mapNotNull { frame ->
            val file = frame.file.trim()
            if (file.isBlank()) null else UgoiraFrameSpec(fileName = file, delayMs = frame.delay.coerceAtLeast(16))
        }
        if (frameSpecs.isEmpty()) {
            throw IOException("Pixiv ugoira frames are empty")
        }
        return ParsedMetadata(zipUrl = zipUrl, frames = frameSpecs)
    }

    private fun cachePlayback(key: UgoiraLoadKey, playback: UgoiraPlayback) {
        synchronized(cacheLock) {
            if (!playback.isComplete || key.sizeBucket == UgoiraSizeBucket.EXPORT) return
            val weight = playback.allocationBytes
            if (weight > UGOIRA_DECODED_CACHE_MAX_BYTES) return
            playbackCache.put(key, playback)?.let { previous ->
                decodedCacheBytes -= previous.allocationBytes
            }
            decodedCacheBytes += weight
            while (decodedCacheBytes > UGOIRA_DECODED_CACHE_MAX_BYTES) {
                val eldestKey = playbackCache.entries.firstOrNull()?.key ?: break
                playbackCache.remove(eldestKey)?.let { removed ->
                    decodedCacheBytes -= removed.allocationBytes
                }
            }
        }
    }

    internal fun cachedDecodedBytes(): Long = synchronized(cacheLock) { decodedCacheBytes }

    private fun isRetryableUgoiraStatus(statusCode: Int): Boolean {
        return statusCode == 429 || statusCode in 500..599
    }

    private fun ugoiraRetryDelayMs(attempt: Int): Long {
        val cappedAttempt = attempt.coerceAtLeast(0).coerceAtMost(6)
        return UGOIRA_RETRY_BASE_DELAY_MS * (1L shl cappedAttempt)
    }

    private fun String.safeCacheComponent(): String {
        return replace(Regex("[^A-Za-z0-9._-]"), "_").take(120).ifBlank { "ugoira" }
    }

    private fun pruneArchiveDirectory(protected: File) {
        val inUseNames = synchronized(cacheLock) {
            (loadFlights.keys.map { it.postId } + archiveWaiters.keys).mapTo(mutableSetOf()) {
                "${it.safeCacheComponent()}.zip"
            }
        }
        val archives = archiveDirectory.listFiles { file -> file.isFile && file.extension == "zip" }
            ?.sortedByDescending(File::lastModified)
            .orEmpty()
        var retainedBytes = 0L
        var retainedCount = 0
        archives.forEach { archive ->
            if (archive == protected || archive.name in inUseNames ||
                (retainedCount < 128 && retainedBytes + archive.length() <= UGOIRA_ARCHIVE_CACHE_MAX_BYTES)
            ) {
                retainedBytes += archive.length()
                retainedCount += 1
            } else {
                archive.delete()
                ugoiraMetadataFile(archive).delete()
            }
        }
    }
}

data class UgoiraPlayback(
    val frames: List<UgoiraFrame>,
    val frameDelaysMs: List<Int> = frames.map(UgoiraFrame::delayMs),
) {
    init {
        require(frames.isNotEmpty() && frames.size <= frameDelaysMs.size)
    }

    val isComplete: Boolean get() = frames.size == frameDelaysMs.size
    val allocationBytes: Long = frames.sumOf { frame -> frame.bitmap.allocationByteCount.toLong() }
}

data class UgoiraFrame(
    val bitmap: Bitmap,
    val delayMs: Int,
)

private data class ParsedMetadata(
    val zipUrl: String,
    val frames: List<UgoiraFrameSpec>,
)

@Serializable
private class UgoiraMetadataResponse(
    @SerialName("ugoira_metadata")
    val metadata: UgoiraMetadataBody? = null,
)

@Serializable
private class UgoiraMetadataBody(
    @SerialName("zip_urls")
    val zipUrls: Map<String, String>? = null,
    @SerialName("frames")
    val frames: List<JsonElement> = emptyList(),
)

@Serializable
private class UgoiraMetadataFrame(
    @SerialName("file")
    val file: String = "",
    @SerialName("delay")
    val delay: Int = 50,
)

data class TextResponse(
    val statusCode: Int,
    val body: String,
)

data class BinaryResponse(
    val statusCode: Int,
)

private data class UgoiraArchive(
    val metadata: ParsedMetadata,
    val file: File,
)

private data class UgoiraLoadKey(
    val postId: String,
    val sizeBucket: UgoiraSizeBucket,
)

private data class SharedUgoiraLoad(
    val deferred: Deferred<Unit>,
    val updates: MutableStateFlow<Result<UgoiraPlayback>?>,
    var consumers: Int,
)

private const val UGOIRA_NETWORK_MAX_ATTEMPTS = 3
private const val UGOIRA_ARCHIVE_SLOTS = 3
private const val UGOIRA_RETRY_BASE_DELAY_MS = 350L
internal const val UGOIRA_DECODED_CACHE_MAX_BYTES = 96L * 1024L * 1024L
internal const val UGOIRA_ARCHIVE_CACHE_MAX_BYTES = 512L * 1024L * 1024L
private const val UGOIRA_ARCHIVE_MEMORY_ENTRY_LIMIT = 32

private class InvalidUgoiraArchive : UnreadableMedia("Pixiv ugoira archive is invalid")
