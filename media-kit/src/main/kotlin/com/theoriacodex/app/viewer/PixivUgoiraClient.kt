package com.theoriacodex.app.viewer

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.theoriacodex.app.media.AnimationExportDestination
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
import com.theoriacodex.app.media.spool.failWhenIdle
import com.theoriacodex.domain.coroutines.SharedFlights
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.sources.credentials.SourceCredentialsProvider
import com.theoriacodex.sources.http.HostOutageTracker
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
    private val encode: UgoiraMp4Encoder = ::encodeUgoiraMp4,
    private val operationTimeoutMs: Long = 30_000L,
    private val offlineArchiveLookup: suspend (String) -> File? = { null },
    private val metadataCache: PixivUgoiraMetadataCache = PixivUgoiraMetadataCache(),
    private val downloadClient: OkHttpClient = OkHttpClient(),
    private val admission: MediaAdmission = MediaAdmission.shared,
    private val decodedCacheMaxBytes: Long = UGOIRA_DECODED_CACHE_MAX_BYTES,
    retiredArchiveDirectory: File? = null,
    archiveCacheMaxFiles: Int = UGOIRA_ARCHIVE_CACHE_MAX_FILES,
    private val idleTimeoutMs: Long = UGOIRA_IDLE_TIMEOUT_MS,
    trickleMs: Long = SpoolPolicy().trickleMs,
    private val outages: HostOutageTracker? = null,
    private val firstFrameDeadline: suspend () -> Unit = { delay(operationTimeoutMs) },
) {
    private val shownLimits = HostOutageTracker(outageMs = LONGEST_RETRY_MS)
    private val transport = PixivUgoiraTransport(downloadClient, tokenCoordinator, shownLimits)
    private val holdProbe = UgoiraHoldProbe()
    private val cacheLock = Any()
    private val loadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val metadataDirectory = File(archiveDirectory, "metadata")
    private val metadataLock = Any()
    private val openArchives = HashMap<String, Int>()
    private val spool = MediaSpool(
        File(archiveDirectory, "archives"),
        downloadClient,
        SpoolPolicy(maxBytes = UGOIRA_MAX_COMPRESSED_BYTES, trickleMs = trickleMs),
        SpoolBudget(maxBytes = UGOIRA_ARCHIVE_CACHE_MAX_BYTES, maxFiles = archiveCacheMaxFiles, maxAgeMs = Long.MAX_VALUE),
        scope = loadScope,
        admission = admission,
        accepts = ::checkZipSignature,
    )
    private val metadataStore = PixivUgoiraMetadataStore(metadataDirectory, metadataCache, ::archiveKey) {
        spool.knownKeys() + openArchives.keys
    }
    private val playbackCache = LinkedHashMap<UgoiraLoadKey, UgoiraPlayback>(
        4,
        0.75f,
        true,
    )
    private val loadFlights = mutableMapOf<UgoiraLoadKey, SharedUgoiraLoad>()
    private val metadataFlights = SharedFlights<Pair<String, Boolean>, ParsedMetadata>()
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
            withArchive(postId, role, hold) { lease, frames -> lease.discardingDamage { checkStructure(it, frames) } }
        }.isSuccess
    }

    suspend fun sampleFrames(postId: String, count: Int, sizePx: Int, budget: NetworkBudget): FrameSample =
        withContext(Dispatchers.IO) {
            try {
                val frames = offlineArchive(postId)?.let { (file, specs) ->
                    unlessDamaged { finalUnlessDamaged { sampleUgoiraFrames(file, specs, count, sizePx, verify = false) } }
                }
                    ?: sampledSpoolArchive(postId, count, sizePx)
                    ?: downloadedFrames(postId, count, sizePx, budget)
                frameSample(frames, failure = null)
            } catch (error: IOException) {
                frameSample(emptyList(), error)
            }
        }

    private suspend fun sampledSpoolArchive(postId: String, count: Int, sizePx: Int): List<Bitmap>? {
        val metadata = metadataStore.storedMetadata(postId) ?: return null
        return spool.openIfComplete(ugoiraArchiveRequest(metadata.zipUrl)) { lease ->
            lease.discardingDamage { file -> finalUnlessDamaged { sampleUgoiraFrames(file, metadata.frames, count, sizePx, verify = true) } }
        }
    }

    private suspend fun downloadedFrames(postId: String, count: Int, sizePx: Int, budget: NetworkBudget): List<Bitmap> =
        followingMovedArchive(
            postId, fetchMetadataWithRetry(postId, shown = false), refetch = { fetchMetadataWithRetry(postId, shown = false) },
        ) { metadata ->
            downloadedFrames(metadata, count, sizePx, budget)
        }

    private suspend fun downloadedFrames(metadata: ParsedMetadata, count: Int, sizePx: Int, budget: NetworkBudget): List<Bitmap> {
        val temporary = File.createTempFile("ugoira-sample", ".zip")
        try {
            val budgeted = PixivUgoiraTransport(downloadClient.newBuilder().addNetworkInterceptor(budget.interceptor).build(), tokenCoordinator)
            withTimeoutOrNull(operationTimeoutMs) { budgeted.downloadZipWithRetry(metadata.zipUrl, temporary) }
                ?: throw AnimationDownloadTimedOut()
            if (temporary.length() > budget.maxBytes) throw UgoiraArchiveTooLarge()
            return try {
                sampleUgoiraFrames(temporary, metadata.frames, count, sizePx, verify = true)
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
    ): Flow<Result<UgoiraPlayback>> = holdProbe.reloadingAfterHolds(listOfNotNull(outages, shownLimits), role.map { it >= AdmissionRole.VISIBLE_CARD }) {
        observeOneLoad(postId, sizeBucket, role)
    }

    private fun observeOneLoad(
        postId: String,
        sizeBucket: UgoiraSizeBucket,
        role: StateFlow<AdmissionRole>,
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
                val abandoned = shared.roles.updateAndGet { it - role }.isEmpty()
                if ((abandoned || shared.updates.value?.isFailure == true) && loadFlights[key] === shared) loadFlights.remove(key)
                if (abandoned) shared.deferred.cancel()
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
            firstFrameDeadline()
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
        offlineArchive(postId)?.let { (file, frames) -> return@withContext writeOfflineCopy(file, frames, destination) }
        withArchive(postId, MutableStateFlow(AdmissionRole.DISTANT_PREFETCH)) { lease, frames ->
            lease.discardingDamage { writeOfflineCopy(it, frames, destination) }
        }
    }

    private suspend fun writeOfflineCopy(source: File, frames: List<UgoiraFrameSpec>, destination: File) {
        val copied = source.canonicalPath != destination.canonicalPath
        if (copied) source.copyTo(destination, overwrite = true)
        try {
            checkContents(destination, frames)
        } catch (invalid: IOException) {
            if (copied) destination.delete()
            throw invalid
        }
        writeUgoiraFrameMetadata(destination, frames)
        check(readUgoiraFrameMetadata(destination) != null) { "Could not save animation timing" }
    }

    private suspend fun checkContents(archive: File, frames: List<UgoiraFrameSpec>) {
        val context = currentCoroutineContext()
        runInterruptible(Dispatchers.IO) { validateUgoiraArchive(archive, frames) { context.ensureActive() } }
    }

    suspend fun clearDisposableCache(): Boolean = withContext(Dispatchers.IO) {
        releaseMemoryCaches()
        spool.clear()
        val pruned = synchronized(metadataLock) {
            metadataStore.pruneMetadata(metadataDirectory.listFiles().orEmpty())
            metadataDirectory.listFiles().orEmpty().none(File::isFile)
        }
        pruned && spool.byteCount() == 0L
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
            unlessDamaged { ZipFileUgoiraFrames(file, verify = false).use { source -> decode(source, frames, sizeBucket, publish) } }
                ?.let { return@withContext it }
        }
        retryingDamagedCache {
            withArchive(postId, role) { lease, frames -> decodeArchive(lease, frames, sizeBucket, publish) }
        }
    }

    private inline fun <T> finalUnlessDamaged(block: () -> T): T = try {
        block()
    } catch (damaged: UgoiraArchiveDamaged) {
        throw damaged
    } catch (_: IOException) {
        throw InvalidUgoiraArchive()
    }

    private suspend fun <T> unlessDamaged(block: suspend () -> T): T? = try {
        block()
    } catch (_: UgoiraArchiveDamaged) {
        null
    }

    private suspend fun <T> retryingDamagedCache(block: suspend () -> T): T = try {
        block()
    } catch (_: CachedArchiveInvalid) {
        block()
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
            } catch (damaged: UgoiraArchiveDamaged) {
                lease.discardProven(source, damaged)
            } catch (error: IOException) {
                if (source.readsComplete || !fromPrefix) throw error
            }
            fromPrefix = false
        }
    }

    private suspend fun SpoolLease.discardProven(source: StreamedUgoiraFrames, damaged: UgoiraArchiveDamaged) {
        if (source.readsComplete) discardDamaged(damaged)
    }

    private suspend fun SpoolLease.discardDamaged(damaged: UgoiraArchiveDamaged): Nothing {
        discardArchive()
        throw if (origin == SpoolOrigin.COMPLETE) CachedArchiveInvalid(damaged) else damaged
    }

    private fun openCompleteArchive(file: File, frames: List<UgoiraFrameSpec>): CompleteUgoiraFrames =
        ZipFileUgoiraFrames(openCheckedUgoiraZip(file, frames), verify = true)

    private suspend fun <T> SpoolLease.discardingDamage(block: suspend (File) -> T): T {
        val file = awaitCompleteWhileArriving()
        return try {
            block(file)
        } catch (damaged: UgoiraArchiveDamaged) {
            discardDamaged(damaged)
        }
    }

    private suspend fun SpoolLease.awaitCompleteWhileArriving(): File = coroutineScope {
        val idle = launch { failWhenIdle(views, idleTimeoutMs, ::AnimationDownloadTimedOut) }
        awaitComplete().also { idle.cancel() }
    }

    private suspend fun SpoolLease.discardArchive() = withContext(NonCancellable) { discard(view) }

    private suspend fun <T> withArchive(
        postId: String,
        role: StateFlow<AdmissionRole>,
        hold: suspend () -> Unit = {},
        block: suspend (SpoolLease, List<UgoiraFrameSpec>) -> T,
    ): T = followingMovedArchive(postId, archiveMetadata(postId, role), refetch = { admission.admitted(role) { fetchMetadataWithRetry(postId) } }) {
        withArchiveAt(postId, it, role, hold, block)
    }

    private suspend fun <T> followingMovedArchive(
        postId: String,
        metadata: ParsedMetadata,
        refetch: suspend () -> ParsedMetadata,
        block: suspend (ParsedMetadata) -> T,
    ): T = try {
        block(metadata)
    } catch (refused: MediaRefused) {
        metadataStore.forget(postId, metadata.zipUrl)
        block(refetch().takeIf { it.zipUrl != metadata.zipUrl } ?: throw refused)
    }

    private suspend fun <T> withArchiveAt(
        postId: String,
        metadata: ParsedMetadata,
        role: StateFlow<AdmissionRole>,
        hold: suspend () -> Unit,
        block: suspend (SpoolLease, List<UgoiraFrameSpec>) -> T,
    ): T {
        val key = archiveKey(metadata.zipUrl)
        try {
            synchronized(metadataLock) {
                openArchives.merge(key, 1, Int::plus)
                metadataStore.persistMetadata(postId, metadata)
            }
            return openArchive(metadata, role, hold, block)
        } finally {
            synchronized(metadataLock) { openArchives.computeIfPresent(key) { _, count -> (count - 1).takeIf { it > 0 } } }
        }
    }

    private suspend fun <T> openArchive(
        metadata: ParsedMetadata,
        role: StateFlow<AdmissionRole>,
        hold: suspend () -> Unit,
        block: suspend (SpoolLease, List<UgoiraFrameSpec>) -> T,
    ): T = try {
        spool.open(ugoiraArchiveRequest(metadata.zipUrl, recordsRateLimits = !role.value.onScreen), role, hold = hold) { lease -> block(lease, metadata.frames) }
    } catch (failure: SpoolFailure.TooLarge) {
        throw UgoiraArchiveTooLarge().apply { initCause(failure) }
    } catch (failure: SpoolFailure.Http) {
        throw if (refusesUgoira(failure.code)) MediaRefused("Pixiv ugoira zip request failed (${failure.code})") else failure
    }

    private suspend fun archiveMetadata(postId: String, role: StateFlow<AdmissionRole>): ParsedMetadata {
        metadataStore.cachedMetadata(postId)?.let { return it }
        metadataStore.storedMetadata(postId)?.takeIf { isArchiveCached(it.zipUrl) }?.let { return it }
        return admission.admitted(role) { fetchMetadataWithRetry(postId) }
    }

    private suspend fun isArchiveCached(zipUrl: String): Boolean =
        spool.openIfComplete(ugoiraArchiveRequest(zipUrl)) { true } == true

    private suspend fun offlineArchive(postId: String): Pair<File, List<UgoiraFrameSpec>>? {
        val offline = offlineArchiveLookup(postId) ?: return null
        val frames = readUgoiraFrameMetadata(offline) ?: return null
        return (offline to frames).takeIf { isStructurallyValidArchive(offline, frames) }
    }

    private suspend fun isStructurallyValidArchive(archive: File, frames: List<UgoiraFrameSpec>): Boolean =
        runCatchingPreservingCancellation { checkStructure(archive, frames) }.isSuccess

    private suspend fun checkStructure(archive: File, frames: List<UgoiraFrameSpec>) =
        runInterruptible(Dispatchers.IO) { checkUgoiraArchiveStructure(archive, frames) }

    private fun archiveKey(zipUrl: String): String = ugoiraArchiveRequest(zipUrl).key

    private suspend fun fetchMetadataWithRetry(postId: String, shown: Boolean = true): ParsedMetadata {
        metadataStore.cachedMetadata(postId)?.let { return it }
        return metadataFlights.share(postId to shown) {
            metadataStore.cachedMetadata(postId)?.let { return@share it }
            val response = transport.withUgoiraAuthRetry { accessToken ->
                metadataFetcher?.let { fetch ->
                    runInterruptible(Dispatchers.IO) { fetch(postId, accessToken) }
                } ?: transport.fetchMetadata(postId, accessToken, shown)
            }
            metadataStore.parseMetadata(response.body).also { metadataCache.put(postId, response.body) }
        }
    }

    private suspend fun exportToMp4OrThrow(
        context: Context,
        postId: String,
        title: String?,
        marker: String?,
    ): Uri = withContext(Dispatchers.IO) {
        val destination = AnimationExportDestination(context)
        marker?.let { destination.findCompleted(it)?.let { uri -> return@withContext uri } }
        val fileName = ugoiraMp4FileName(postId = postId, title = title)
        suspend fun save(archive: File, frames: List<UgoiraFrameSpec>): Uri =
            saveUgoiraMp4(destination, fileName, marker, archive, frames, encode)
        offlineArchive(postId)?.let { (file, frames) -> unlessDamaged { save(file, frames) }?.let { return@withContext it } }
        retryingDamagedCache {
            withArchive(postId, MutableStateFlow(AdmissionRole.ACTIVE)) { lease, frames -> lease.discardingDamage { save(it, frames) } }
        }
    }

    private fun cachePlayback(key: UgoiraLoadKey, playback: UgoiraPlayback) {
        synchronized(cacheLock) {
            if (!playback.isComplete) return
            val weight = playback.allocationBytes
            if (weight > decodedCacheMaxBytes) return
            playbackCache.put(key, playback.copy(streamed = false))?.let { previous ->
                decodedCacheBytes -= previous.allocationBytes
            }
            decodedCacheBytes += weight
            while (decodedCacheBytes > decodedCacheMaxBytes) {
                val eldestKey = playbackCache.entries.firstOrNull()?.key ?: break
                playbackCache.remove(eldestKey)?.let { removed ->
                    decodedCacheBytes -= removed.allocationBytes
                }
            }
        }
    }

    internal fun cachedDecodedBytes(): Long = synchronized(cacheLock) { decodedCacheBytes }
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

private data class UgoiraLoadKey(
    val postId: String,
    val sizeBucket: UgoiraSizeBucket,
)

private class SharedUgoiraLoad(
    val deferred: Deferred<Unit>,
    val updates: MutableStateFlow<Result<UgoiraPlayback>?>,
    val roles: MutableStateFlow<List<StateFlow<AdmissionRole>>>,
)

private const val UGOIRA_ARCHIVE_CACHE_MAX_FILES = 128
internal const val UGOIRA_IDLE_TIMEOUT_MS = 120_000L
internal const val UGOIRA_DECODED_CACHE_MAX_BYTES = 96L * 1024L * 1024L
internal const val UGOIRA_ARCHIVE_CACHE_MAX_BYTES = 512L * 1024L * 1024L

private class InvalidUgoiraArchive : UnreadableMedia("Pixiv ugoira archive is invalid")

internal class AnimationDownloadTimedOut : IOException("Pixiv animation download timed out")

private class CachedArchiveInvalid(cause: IOException) : IOException(cause.message, cause)

fun ugoiraRole(sizeBucket: UgoiraSizeBucket, active: Boolean): AdmissionRole = when (sizeBucket) {
    UgoiraSizeBucket.CARD -> if (active) AdmissionRole.VISIBLE_CARD else AdmissionRole.DISTANT_PREFETCH
    UgoiraSizeBucket.VIEWER -> if (active) AdmissionRole.ACTIVE else AdmissionRole.NEXT_SWIPE
}

internal fun ugoiraArchiveRequest(zipUrl: String, recordsRateLimits: Boolean = true): SpoolRequest =
    SpoolRequest(zipUrl, UGOIRA_ARCHIVE_HEADERS, recordsRateLimits = recordsRateLimits)

private fun checkZipSignature(file: File) {
    val signature = ByteArray(ZIP_SIGNATURE.size)
    val read = file.inputStream().use { it.read(signature) }
    if (read != signature.size || !signature.contentEquals(ZIP_SIGNATURE)) throw InvalidUgoiraArchive()
}

private val ZIP_SIGNATURE = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
