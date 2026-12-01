package com.theoriacodex.app.media.spool

import android.content.Context
import android.net.Uri
import coil.ImageLoader
import coil.annotation.ExperimentalCoilApi
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.request.ImageRequest
import coil.request.Options
import coil.request.Parameters
import com.theoriacodex.app.diagnostics.MediaContainer
import com.theoriacodex.app.diagnostics.MediaFailure
import com.theoriacodex.app.diagnostics.MediaKind
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.NetworkUsage
import com.theoriacodex.app.media.PreparedGifMetadata
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.copyCachedImageEntry
import com.theoriacodex.app.viewer.MAX_VIEWER_GIF_BYTES
import com.theoriacodex.app.viewer.viewerSpool
import java.io.Closeable
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okio.FileSystem
import okio.Path.Companion.toOkioPath

class SpoolGifFetcher private constructor(
    private val data: Uri,
    private val options: Options,
    private val imageLoader: ImageLoader,
    private val factory: Factory,
) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        val request = SpoolRequest(data.toString(), options.headers.associate { (name, value) -> name to value }, usage = NetworkUsage.Stack.IMAGE)
        if (!factory.knownTooLarge(request.key)) {
            when (val result = factory.fetchFromSpool(request, options, imageLoader)) {
                is SpoolFetch.Fetched -> return result.source
                is SpoolFetch.Failed -> throw result.failure
                SpoolFetch.TooLarge -> factory.rememberTooLarge(request.key)
                SpoolFetch.Fallback -> Unit
            }
        }
        return null
    }

    class Factory internal constructor(
        private val spool: () -> MediaSpool,
        private val holdTimeoutMs: Long = SPOOL_GIF_HOLD_TIMEOUT_MS,
        private val newStart: (MediaSurface) -> MediaStart? = ::feedGifStart,
    ) : Fetcher.Factory<Uri> {
        constructor(context: Context) : this({ viewerSpool(context.applicationContext) })

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
        private val tooLarge = LinkedHashSet<String>()
        private val served = LinkedHashMap<Execution, Served>()
        private val discarding = mutableMapOf<String, Job>()

        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            if (options.parameters.value<ProgressiveGif>(PROGRESSIVE_GIF_PARAMETER) == null) return null
            if (data.scheme != "http" && data.scheme != "https") return null
            if (!options.networkCachePolicy.readEnabled) return null
            return SpoolGifFetcher(data, options, imageLoader, this)
        }

        internal fun knownTooLarge(key: String): Boolean = synchronized(tooLarge) { key in tooLarge }

        internal fun rememberTooLarge(key: String) = synchronized(tooLarge) {
            tooLarge += key
            if (tooLarge.size > TOO_LARGE_MEMORY) tooLarge.remove(tooLarge.first())
        }

        fun discardUndecodable(request: ImageRequest) {
            if (request.parameters.value<ProgressiveGif>(PROGRESSIVE_GIF_PARAMETER) == null) return
            val last = synchronized(served) { served.remove(Execution(request.parameters)) } ?: return
            synchronized(discarding) {
                val discard = scope.launch(start = CoroutineStart.LAZY) { spool().discard(last.entry, last.transferId) }
                discarding[last.entry.key] = discard
                discard.invokeOnCompletion { synchronized(discarding) { discarding.remove(last.entry.key, discard) } }
                discard.start()
            }
        }

        private fun remember(parameters: Parameters, lease: SpoolLease) = synchronized(served) {
            served[Execution(parameters)] = Served(lease.entry, lease.view.transferId)
            if (served.size > SERVED_MEMORY) served.remove(served.keys.first())
        }

        private class Served(val entry: SpoolEntry, val transferId: Long)

        private class Execution(private val parameters: Parameters) {
            override fun equals(other: Any?): Boolean = other is Execution && other.parameters === parameters

            override fun hashCode(): Int = System.identityHashCode(parameters)
        }

        internal suspend fun fetchFromSpool(request: SpoolRequest, options: Options, imageLoader: ImageLoader): SpoolFetch {
            synchronized(discarding) { discarding[request.key] }?.join()
            val kind = checkNotNull(options.parameters.value<ProgressiveGif>(PROGRESSIVE_GIF_PARAMETER))
            val start = kind.timedSurface?.let(newStart)
            val outcome = CompletableDeferred<SpoolFetch>()
            val released = CompletableDeferred<Unit>()
            val seed = { file: java.io.File -> copyCachedImageEntry(imageLoader, request.url, file, MAX_VIEWER_GIF_BYTES) }
            val holder = scope.launch {
                spool().open(request, kind.role, seed) { lease ->
                    val path = lease.startPath()
                    start?.path = path
                    val prepared = try {
                        lease.timingFirstBytes(start) { lease.awaitPreparedGif() }
                    } catch (failure: IOException) {
                        outcome.complete(classify(failure))
                        return@open
                    }
                    start?.run { byteSize = prepared.file.length(); loaded() }
                    remember(options.parameters, lease)
                    outcome.complete(SpoolFetch.Fetched(sourceResult(prepared, path) { released.complete(Unit) }))
                    withTimeoutOrNull(holdTimeoutMs) { released.await() }
                }
            }
            holder.invokeOnCompletion { cause -> outcome.completeExceptionally(cause ?: IOException("The GIF spool ended without a result")) }
            val result = try {
                outcome.await()
            } finally {
                if (!currentCoroutineContext().isActive) {
                    holder.cancel()
                    start?.discard()
                }
            }
            when (result) {
                is SpoolFetch.Fetched -> start?.finish()
                is SpoolFetch.Failed -> start?.finish(MediaFailure.HTTP_STATUS)
                else -> start?.discard()
            }
            return result
        }
    }
}

internal sealed interface SpoolFetch {
    class Fetched(val source: SourceResult) : SpoolFetch
    class Failed(val failure: IOException) : SpoolFetch
    data object TooLarge : SpoolFetch
    data object Fallback : SpoolFetch
}

private fun classify(failure: IOException): SpoolFetch = when (failure) {
    is SpoolFailure.Http -> SpoolFetch.Failed(failure)
    is SpoolFailure.TooLarge -> SpoolFetch.TooLarge
    else -> SpoolFetch.Fallback
}

@OptIn(ExperimentalCoilApi::class)
private fun sourceResult(prepared: PreparedGifFile, path: MediaStartPath, release: Closeable) = SourceResult(
    source = ImageSource(
        file = prepared.file.toOkioPath(),
        fileSystem = FileSystem.SYSTEM,
        closeable = release,
        metadata = PreparedGifMetadata.takeIf { prepared.playsFromFile },
    ),
    mimeType = GIF_MIME_TYPE,
    dataSource = if (path == MediaStartPath.CACHE) DataSource.DISK else DataSource.NETWORK,
)

private fun feedGifStart(surface: MediaSurface): MediaStart? =
    if (surface == MediaSurface.FEED) MediaStart(MediaKind.GIF, surface).apply { container = MediaContainer.GIF } else null

enum class ProgressiveGif(internal val role: AdmissionRole, internal val timedSurface: MediaSurface?) {
    FEED_CARD(AdmissionRole.VISIBLE_CARD, MediaSurface.FEED),
    FEED_PRELOAD(AdmissionRole.DISTANT_PREFETCH, null),
    VIEWER_FALLBACK(AdmissionRole.ACTIVE, null),
}

const val PROGRESSIVE_GIF_PARAMETER = "theoria.progressiveGif"
private const val GIF_MIME_TYPE = "image/gif"
private const val SPOOL_GIF_HOLD_TIMEOUT_MS = 60_000L
private const val TOO_LARGE_MEMORY = 256
private const val SERVED_MEMORY = 256
