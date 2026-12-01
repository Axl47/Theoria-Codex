package com.theoriacodex.app.viewer

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.spool.MediaSpool
import com.theoriacodex.app.media.spool.SpoolBudget
import com.theoriacodex.app.media.spool.SpoolFailure
import com.theoriacodex.app.media.spool.SpoolLease
import com.theoriacodex.app.media.spool.SpoolOrigin
import com.theoriacodex.app.media.spool.SpoolPolicy
import com.theoriacodex.app.media.spool.SpoolRequest
import com.theoriacodex.app.media.spool.SpoolRestartedException
import com.theoriacodex.app.media.spool.SpoolView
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient

class PixivUgoiraClient constructor(
    credentialsProvider: SourceCredentialsProvider,
    httpClient: SourceHttpClient,
    authApi: PixivAuthApi = PixivAuthApi(httpClient),
    private val tokenCoordinator: PixivTokenCoordinator = PixivTokenCoordinator(
        credentialsProvider = credentialsProvider,
        authApi = authApi,
    ),
    archiveDirectory: File = File(
        System.getProperty("java.io.tmpdir").orEmpty(),
        "theoria_codex/pixiv/ugoira-spool",
    ),
    private val metadataFetcher: ((String, String) -> TextResponse)? = null,
    private val decode: UgoiraFrameDecoder = ::decodeUgoiraFrames,
    private val operationTimeoutMs: Long = 30_000L,
    private val offlineArchiveLookup: suspend (String) -> File? = { null },
    private val metadataCache: PixivUgoiraMetadataCache = PixivUgoiraMetadataCache(),
    private val downloadClient: OkHttpClient = OkHttpClient(),
    private val admission: MediaAdmission = MediaAdmission.shared,
    retiredArchiveDirectory: File? = null,
    archiveCacheMaxFiles: Int = UGOIRA_ARCHIVE_CACHE_MAX_FILES,
) {
    private val transport = PixivUgoiraTransport(downloadClient)
    private val cacheLock = Any()
    private val loadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val metadataDirectory = File(archiveDirectory, "metadata")
    private val metadataLock = Any()
    private val openArchives = HashMap<String, Int>()
    private val spool = MediaSpool(
        File(archiveDirectory, "archives"),
        downloadClient,
        SpoolPolicy(maxBytes = UGOIRA_MAX_COMPRESSED_BYTES),
        SpoolBudget(maxBytes = UGOIRA_ARCHIVE_CACHE_MAX_BYTES, maxFiles = archiveCacheMaxFiles, maxAgeMs = Long.MAX_VALUE),
        scope = loadScope,
        admission = admission,
        accepts = ::checkZipSignature,
    )
    private val playbackCache = LinkedHashMap<UgoiraLoadKey, UgoiraPlayback>(
        4,
        0.75f,
        true,
    )
    private val loadFlights = mutableMapOf<UgoiraLoadKey, SharedUgoiraLoad>()
    private val metadataFlights = SharedFlights<String, Pair<ParsedMetadata, PixivAuthTokens>>()
    private var decodedCacheBytes = 0L

    init {
        retiredArchiveDirectory?.let { retired -> loadScope.launch { retired.deleteRecursively() } }
    }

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

    suspend fun warmArchive(
        postId: String,
        role: StateFlow<AdmissionRole> = MutableStateFlow(AdmissionRole.DISTANT_PREFETCH),
        hold: suspend () -> Unit = {},
    ): Boolean = withContext(Dispatchers.IO) {
        runCatchingPreservingCancellation {
            if (offlineArchive(postId) != null) return@runCatchingPreservingCancellation
            withCompleteDeadline {
                withArchive(postId, role, hold) { lease, frames ->
                    val file = lease.awaitComplete()
                    val read = lease.view
                    if (!isStructurallyValidArchive(file, frames)) {
                        lease.discardArchive(read)
                        throw InvalidUgoiraArchive()
                    }
                }
            }
        }.isSuccess
    }

    suspend fun sampleFrames(postId: String, count: Int, sizePx: Int, budget: NetworkBudget): FrameSample =
        withContext(Dispatchers.IO) {
            try {
                val frames = offlineArchive(postId)?.let { (file, specs) -> sampleUgoiraFrames(file, specs, count, sizePx) }
                    ?: sampledSpoolArchive(postId, count, sizePx)
                    ?: downloadedFrames(postId, count, sizePx, budget)
                frameSample(frames, failure = null)
            } catch (error: IOException) {
                frameSample(emptyList(), error)
            }
        }

    private suspend fun sampledSpoolArchive(postId: String, count: Int, sizePx: Int): List<Bitmap>? {
        val metadata = storedMetadata(postId) ?: return null
        return spool.openIfComplete(ugoiraArchiveRequest(metadata.zipUrl, accessToken = "")) { lease ->
            val file = lease.awaitComplete()
            val read = lease.view
            try {
                if (!isStructurallyValidArchive(file, metadata.frames)) throw InvalidUgoiraArchive()
                sampleUgoiraFrames(file, metadata.frames, count, sizePx)
            } catch (error: IOException) {
                lease.discardArchive(read)
                throw error
            }
        }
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
        role: StateFlow<AdmissionRole> = MutableStateFlow(ugoiraRole(sizeBucket, active = true)),
    ): Flow<Result<UgoiraPlayback>> = flow {
        cached(postId, sizeBucket)?.let { emit(Result.success(it)); return@flow }
        val key = UgoiraLoadKey(postId, sizeBucket)
        val shared = synchronized(cacheLock) {
            loadFlights[key]?.also { load -> load.roles.update { it + role } } ?: createLoad(key, role)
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
                if (shared.roles.updateAndGet { it - role }.isEmpty()) {
                    if (loadFlights[key] === shared) loadFlights.remove(key)
                    shared.deferred.cancel()
                }
            }
        }
    }

    private fun createLoad(key: UgoiraLoadKey, role: StateFlow<AdmissionRole>): SharedUgoiraLoad {
        val updates = MutableStateFlow<Result<UgoiraPlayback>?>(null)
        val roles = MutableStateFlow(listOf(role))
        val deferred = loadScope.async(start = CoroutineStart.LAZY) {
            runCatchingExceptionsPreservingCancellation {
                val playback = withFirstFrameDeadline { firstFrameShown ->
                    cached(key.postId, key.sizeBucket) ?: followingRoles(roles) { loadRole ->
                        loadOrThrow(key.postId, key.sizeBucket, loadRole) { partial ->
                            if (firstFrameShown() && !partial.isComplete) {
                                updates.value = Result.success(partial)
                            }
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
        return SharedUgoiraLoad(deferred, updates, roles).also { loadFlights[key] = it }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun <T> followingRoles(
        roles: StateFlow<List<StateFlow<AdmissionRole>>>,
        block: suspend (StateFlow<AdmissionRole>) -> T,
    ): T = coroutineScope {
        val highest = roles.flatMapLatest { flows -> combine(flows) { values -> values.max() } }
            .stateIn(this, SharingStarted.Eagerly, roles.value.maxOfOrNull { it.value } ?: AdmissionRole.DISTANT_PREFETCH)
        block(highest).also { coroutineContext.cancelChildren() }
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
        offlineArchive(postId)?.let { (file, frames) -> return@withContext writeOfflineCopy(file, frames, destination) {} }
        withCompleteDeadline {
            withArchive(postId, MutableStateFlow(AdmissionRole.DISTANT_PREFETCH)) { lease, frames ->
                val file = lease.awaitComplete()
                val read = lease.view
                writeOfflineCopy(file, frames, destination) { lease.discardArchive(read) }
            }
        }
    }

    private suspend fun writeOfflineCopy(source: File, frames: List<UgoiraFrameSpec>, destination: File, discardSource: suspend () -> Unit) {
        if (source.canonicalPath != destination.canonicalPath) source.copyTo(destination, overwrite = true)
        if (!isValidArchive(destination, frames)) {
            destination.delete()
            discardSource()
            throw InvalidUgoiraArchive()
        }
        writeUgoiraFrameMetadata(destination, frames)
        check(readUgoiraFrameMetadata(destination) != null) { "Could not save animation timing" }
    }

    private suspend fun <T> withCompleteDeadline(block: suspend () -> T): T =
        withTimeoutOrNull(UGOIRA_COMPLETE_TIMEOUT_MS) { block() } ?: throw IOException("Pixiv animation download timed out")

    suspend fun clearDisposableCache(): Boolean = withContext(Dispatchers.IO) {
        releaseMemoryCaches()
        spool.clear()
        synchronized(metadataLock) {
            val held = spool.keysOnDisk() + openArchives.keys
            metadataDirectory.listFiles().orEmpty().filterNot { file -> archiveKey(file) in held }.forEach(File::delete)
            held.isEmpty()
        }
    }

    fun releaseMemoryCaches() = synchronized(cacheLock) {
        playbackCache.clear()
        decodedCacheBytes = 0L
    }

    suspend fun disposableCacheBytes(): Long = withContext(Dispatchers.IO) {
        spool.byteCount() + metadataDirectory.listFiles().orEmpty().filter(File::isFile).sumOf(File::length)
    }

    private suspend fun loadOrThrow(
        postId: String,
        sizeBucket: UgoiraSizeBucket,
        role: StateFlow<AdmissionRole>,
        publish: suspend (UgoiraPlayback) -> Unit,
    ): UgoiraPlayback = withContext(Dispatchers.IO) {
        offlineArchive(postId)?.let { (file, frames) ->
            return@withContext ZipFileUgoiraFrames(file).use { source -> decode(source, frames, sizeBucket, publish) }
        }
        try {
            withArchive(postId, role) { lease, frames -> decodeArchive(lease, frames, sizeBucket, publish) }
        } catch (_: CachedArchiveInvalid) {
            withArchive(postId, role) { lease, frames -> decodeArchive(lease, frames, sizeBucket, publish) }
        }
    }

    private suspend fun decodeArchive(
        lease: SpoolLease,
        frames: List<UgoiraFrameSpec>,
        sizeBucket: UgoiraSizeBucket,
        publish: suspend (UgoiraPlayback) -> Unit,
    ): UgoiraPlayback {
        var fromPrefix = true
        while (true) {
            val source = StreamedUgoiraFrames(lease.asUgoiraArchive(), frames, fromPrefix) { file -> openCompleteArchive(file, frames) }
            try {
                source.use { decode(it, frames, sizeBucket, publish).takeIf { source.finish() } }?.let { return it }
            } catch (_: SpoolRestartedException) {
                currentCoroutineContext().ensureActive()
                continue
            } catch (failure: SpoolFailure) {
                throw failure
            } catch (damaged: UgoiraFrameDamaged) {
                lease.discardArchive(checkNotNull(source.readFrom))
                throw damaged
            } catch (error: IOException) {
                if (source.readsComplete || !fromPrefix) throw lease.rejected(source, error)
            }
            fromPrefix = false
        }
    }

    private suspend fun SpoolLease.rejected(source: StreamedUgoiraFrames, error: IOException): IOException {
        if (!source.readsComplete) return error
        discardArchive(checkNotNull(source.readFrom))
        return if (error is InvalidUgoiraArchive && origin == SpoolOrigin.COMPLETE) CachedArchiveInvalid(error) else error
    }

    private suspend fun openCompleteArchive(file: File, frames: List<UgoiraFrameSpec>): CompleteUgoiraFrames {
        if (!isStructurallyValidArchive(file, frames)) throw InvalidUgoiraArchive()
        return ZipFileUgoiraFrames(file)
    }

    private suspend fun SpoolLease.discardArchive(read: SpoolView) = withContext(NonCancellable) { discard(read) }

    private suspend fun <T> withArchive(
        postId: String,
        role: StateFlow<AdmissionRole>,
        hold: suspend () -> Unit = {},
        block: suspend (SpoolLease, List<UgoiraFrameSpec>) -> T,
    ): T {
        val (metadata, initialTokens) = archiveMetadata(postId, role)
        val key = archiveKey(metadata.zipUrl)
        synchronized(metadataLock) { openArchives.merge(key, 1, Int::plus) }
        try {
            synchronized(metadataLock) { persistMetadata(postId, metadata) }
            return openArchive(metadata, initialTokens, role, hold, block)
        } finally {
            synchronized(metadataLock) { openArchives.computeIfPresent(key) { _, count -> (count - 1).takeIf { it > 0 } } }
        }
    }

    private suspend fun <T> openArchive(
        metadata: ParsedMetadata,
        initialTokens: PixivAuthTokens?,
        role: StateFlow<AdmissionRole>,
        hold: suspend () -> Unit,
        block: suspend (SpoolLease, List<UgoiraFrameSpec>) -> T,
    ): T {
        var tokens = initialTokens
        var didRefreshAfterAuthFailure = false
        repeat(UGOIRA_NETWORK_MAX_ATTEMPTS) { attempt ->
            val failure = try {
                return spool.open(ugoiraArchiveRequest(metadata.zipUrl, tokens?.accessToken.orEmpty()), role, hold = hold) { lease ->
                    block(lease, metadata.frames)
                }
            } catch (failure: SpoolFailure) {
                failure
            }
            val status = (failure as? SpoolFailure.Http)?.code
            when {
                failure is SpoolFailure.TooLarge -> throw UgoiraArchiveTooLarge()

                status == 401 || status == 403 -> {
                    val current = tokens
                    tokens = tokensAfterAuthFailure(current, didRefreshAfterAuthFailure, status)
                    didRefreshAfterAuthFailure = didRefreshAfterAuthFailure || current != null
                }

                attempt < UGOIRA_NETWORK_MAX_ATTEMPTS - 1 && (status == null || isRetryableUgoiraStatus(status)) -> {
                    delay(ugoiraRetryDelayMs(attempt))
                }

                status != null && refusesMedia(status) -> throw MediaRefused("Pixiv ugoira zip request failed ($status)")

                else -> throw failure
            }
        }
        throw IOException("Pixiv ugoira zip request failed (retry limit reached)")
    }

    private suspend fun archiveMetadata(postId: String, role: StateFlow<AdmissionRole>): Pair<ParsedMetadata, PixivAuthTokens?> {
        val stored = storedMetadata(postId)
        if (stored != null && isArchiveCached(stored.zipUrl)) return stored to null
        val tokens = tokenCoordinator.activeTokens()
        cachedMetadata(postId)?.let { return it to tokens }
        return if (role.value.onScreen) fetchMetadataWithRetry(postId, tokens) else admission.admitted(role) { fetchMetadataWithRetry(postId, tokens) }
    }

    private suspend fun isArchiveCached(zipUrl: String): Boolean =
        spool.openIfComplete(ugoiraArchiveRequest(zipUrl, accessToken = "")) { true } == true

    private suspend fun tokensAfterAuthFailure(current: PixivAuthTokens?, refreshed: Boolean, status: Int): PixivAuthTokens = when {
        current == null -> tokenCoordinator.activeTokens()
        refreshed -> throw IOException("Pixiv ugoira zip request failed ($status)")
        else -> tokenCoordinator.refreshAfterAuthFailure(current)
    }

    private suspend fun offlineArchive(postId: String): Pair<File, List<UgoiraFrameSpec>>? {
        val offline = offlineArchiveLookup(postId) ?: return null
        val frames = readUgoiraFrameMetadata(offline) ?: return null
        return (offline to frames).takeIf { isStructurallyValidArchive(offline, frames) }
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

    private fun cachedMetadata(postId: String): ParsedMetadata? =
        metadataCache.get(postId)?.let { runCatching { parseMetadata(it) }.getOrNull() }

    private fun storedMetadata(postId: String): ParsedMetadata? = cachedMetadata(postId)
        ?: metadataFile(postId).takeIf(File::isFile)?.let { file -> runCatching { parseMetadata(file.readText()) }.getOrNull() }

    private fun persistMetadata(postId: String, metadata: ParsedMetadata) {
        val file = metadataFile(postId)
        val record = metadata.record().takeIf { it.length <= UGOIRA_METADATA_MAX_CHARS }
        if (record == null || file.isFile && runCatching(file::readText).getOrNull() == record) {
            file.setLastModified(System.currentTimeMillis())
            return
        }
        metadataDirectory.mkdirs()
        val temporary = File(metadataDirectory, ".${file.name}.${System.nanoTime()}.tmp")
        try {
            runCatching {
                temporary.writeText(record)
                temporary.renameTo(file)
                val cached = spool.keysOnDisk()
                metadataDirectory.listFiles().orEmpty().sortedByDescending(File::lastModified)
                    .drop(UGOIRA_METADATA_MAX_FILES).filterNot { archiveKey(it) in cached }.forEach(File::delete)
            }
        } finally {
            temporary.delete()
        }
    }

    private fun archiveKey(metadataFile: File): String? = runCatching { archiveKey(parseMetadata(metadataFile.readText()).zipUrl) }.getOrNull()

    private fun archiveKey(zipUrl: String): String = ugoiraArchiveRequest(zipUrl, accessToken = "").key

    private fun metadataFile(postId: String): File = File(metadataDirectory, "${postId.safeCacheComponent()}.json")

    private suspend fun fetchMetadataWithRetry(
        postId: String,
        initialTokens: PixivAuthTokens,
    ): Pair<ParsedMetadata, PixivAuthTokens> {
        cachedMetadata(postId)?.let { cached -> return cached to initialTokens }
        return metadataFlights.share(postId) {
            cachedMetadata(postId)?.let { cached -> return@share cached to initialTokens }
            val (response, tokens) = withUgoiraAuthRetry("metadata", initialTokens, TextResponse::statusCode) { accessToken ->
                metadataFetcher?.let { fetch ->
                    runInterruptible(Dispatchers.IO) { fetch(postId, accessToken) }
                } ?: transport.fetchMetadata(postId, accessToken)
            }
            val parsed = parseMetadata(response.body)
            metadataCache.put(postId, response.body)
            parsed to tokens
        }
    }

    private suspend fun downloadZipWithRetry(
        url: String,
        initialTokens: PixivAuthTokens,
        destination: File,
        through: PixivUgoiraTransport = transport,
    ) {
        withUgoiraAuthRetry("zip", initialTokens, BinaryResponse::statusCode) { accessToken ->
            through.downloadZip(url, accessToken, destination)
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
            playbackCache.put(key, playback.copy(streamed = false))?.let { previous ->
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
}

data class UgoiraPlayback(
    val frames: List<UgoiraFrame>,
    val frameDelaysMs: List<Int> = frames.map(UgoiraFrame::delayMs),
    val streamed: Boolean = false,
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
) {
    fun record(): String = buildJsonObject {
        putJsonObject("ugoira_metadata") {
            putJsonObject("zip_urls") { put("medium", zipUrl) }
            putJsonArray("frames") {
                frames.forEach { frame ->
                    addJsonObject {
                        put("file", frame.fileName)
                        put("delay", frame.delayMs)
                    }
                }
            }
        }
    }.toString()
}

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

private data class UgoiraLoadKey(
    val postId: String,
    val sizeBucket: UgoiraSizeBucket,
)

private class SharedUgoiraLoad(
    val deferred: Deferred<Unit>,
    val updates: MutableStateFlow<Result<UgoiraPlayback>?>,
    val roles: MutableStateFlow<List<StateFlow<AdmissionRole>>>,
)

private const val UGOIRA_NETWORK_MAX_ATTEMPTS = 3
private const val UGOIRA_ARCHIVE_CACHE_MAX_FILES = 128
internal const val UGOIRA_METADATA_MAX_FILES = 256
private const val UGOIRA_METADATA_MAX_CHARS = 64 * 1024
private const val UGOIRA_COMPLETE_TIMEOUT_MS = 120_000L
private const val UGOIRA_RETRY_BASE_DELAY_MS = 350L
internal const val UGOIRA_DECODED_CACHE_MAX_BYTES = 96L * 1024L * 1024L
internal const val UGOIRA_ARCHIVE_CACHE_MAX_BYTES = 512L * 1024L * 1024L

private class InvalidUgoiraArchive : UnreadableMedia("Pixiv ugoira archive is invalid")

private class CachedArchiveInvalid(cause: IOException) : IOException(cause.message, cause)

fun ugoiraRole(sizeBucket: UgoiraSizeBucket, active: Boolean): AdmissionRole = when (sizeBucket) {
    UgoiraSizeBucket.CARD -> if (active) AdmissionRole.VISIBLE_CARD else AdmissionRole.DISTANT_PREFETCH
    UgoiraSizeBucket.VIEWER -> if (active) AdmissionRole.ACTIVE else AdmissionRole.NEXT_SWIPE
    UgoiraSizeBucket.EXPORT -> AdmissionRole.ACTIVE
}

internal fun ugoiraArchiveRequest(zipUrl: String, accessToken: String): SpoolRequest =
    SpoolRequest(zipUrl, ugoiraRequestHeaders(accessToken), unkeyedHeaders = setOf(UGOIRA_AUTHORIZATION_HEADER))

private fun checkZipSignature(file: File) {
    val signature = ByteArray(ZIP_SIGNATURE.size)
    val read = file.inputStream().use { it.read(signature) }
    if (read != signature.size || !signature.contentEquals(ZIP_SIGNATURE)) throw IOException("Pixiv ugoira archive is not a ZIP file")
}

private val ZIP_SIGNATURE = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
