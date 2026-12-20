package com.theoriacodex.app.viewer

import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.app.viewer.state.ViewerPrefetchResult
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.sources.http.RateLimitInterceptor.Companion.standingDownWhileHeld
import java.io.InterruptedIOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

internal val VideoPlaybackRequest.transferKey get() = videoCacheKey(location, headers)

private fun VideoPlaybackRequest.frozen() = copy(headers = headers.toMap())

internal enum class VideoDemand(val warmOnly: Boolean = false, val standsDownWhileHeld: Boolean = true) {
    VISIBLE(standsDownWhileHeld = false),
    LOOKAHEAD,
    NEXT_ROW_WARM(warmOnly = true),
    PRESS(warmOnly = true, standsDownWhileHeld = false),
    VIEWER,
    VIEWER_WARM(warmOnly = true),
}

internal fun Request.Builder.standingDownFor(transfer: VideoTransfers.Transfer?): Request.Builder =
    apply { if (transfer?.reason?.standsDownWhileHeld == true) standingDownWhileHeld() }

class FeedVideoWindow internal constructor(private val transfers: VideoTransfers) {
    internal var visible: List<VideoPlaybackRequest>? = null
    internal var adjacent = emptyList<VideoPlaybackRequest>()

    fun show() = transfers.show(this)
    fun hide() = transfers.hide(this)
    fun visible(requests: List<VideoPlaybackRequest>?) = transfers.visible(this, requests?.map { it.frozen() })
    fun adjacent(requests: List<VideoPlaybackRequest>?) = transfers.adjacent(this, requests.orEmpty().map { it.frozen() })
}

internal class VideoTransfers(
    val scope: CoroutineScope,
    private val allowed: () -> Boolean,
    changes: Flow<Boolean>,
    val idleDelayMs: Long = IDLE_CHUNK_DRAIN_DELAY_MS,
    val nudgedDelayMs: Long = NUDGED_CHUNK_DRAIN_DELAY_MS,
    val now: () -> Long = System::nanoTime,
    private val runTransfer: suspend (Transfer) -> ViewerPrefetchResult,
) {
    private class Entry {
        var readers = 0
        var work: Transfer? = null
        val speculative get() = work?.takeUnless { it.head?.isAdopted == true }
        var idle: IdleChunkSession? = null
        var released: CompletableDeferred<Unit>? = null
    }

    private val entries = mutableMapOf<String, Entry>()
    private var startup = true
    private val feeds = linkedSetOf<FeedVideoWindow>()
    class Window(val requests: List<VideoPlaybackRequest>, val enabled: Boolean) {
        val nextRow get() = requests.filter { isHttpVideoLocation(it.location) }.take(FEED_VIDEO_WARM_CARDS)
    }
    val window = MutableStateFlow(Window(emptyList(), false))
    private var targets = emptyList<Pair<String, VideoPlaybackRequest>>()
    private var covered = false
    private var networkBlocked = false
    private var viewerPlaying = false
    private var generation = Any()
    private val drains = MutableStateFlow(0)

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var previous: Boolean? = null
            changes.collect { blocked ->
                networkChanged(previous, blocked)
                previous = blocked
            }
        }
    }

    @Synchronized private fun networkChanged(wasBlocked: Boolean?, blocked: Boolean) {
        networkBlocked = blocked
        if (wasBlocked == null) return publishWindow()
        val interrupted = targets.filter { (key, _) -> wasBlocked || entries[key]?.speculative?.reason == VideoDemand.VISIBLE }
        generation = Any()
        reconcile(blocked = true)
        if (!blocked) {
            publishWindow()
            interrupted.forEach { (key, request) -> reserve(request, VideoDemand.VISIBLE, FIRST_SCREEN_HEAD_BYTES, key = key) }
        }
    }

    private val feedOpen get() = !covered && !viewerPlaying && feeds.isNotEmpty()
    private fun eligible(reason: VideoDemand) = reason == VideoDemand.VIEWER || reason == VideoDemand.VIEWER_WARM || feedOpen ||
        (reason == VideoDemand.VISIBLE && startup && !covered && !viewerPlaying)

    @Synchronized fun predict(requests: List<VideoPlaybackRequest>, bytes: Long = FIRST_SCREEN_HEAD_BYTES) {
        if (startup) visible(requests.map { it.frozen() }, bytes)
    }

    @Synchronized fun stopStartup() {
        if (!startup) return
        startup = false
        visible(emptyList())
    }

    @Synchronized fun show(feed: FeedVideoWindow) {
        if (feeds.add(feed)) publish()
    }

    @Synchronized fun hide(feed: FeedVideoWindow) {
        if (feeds.remove(feed)) {
            if (feeds.isEmpty()) startup = false
            publish()
        }
    }

    @Synchronized fun visible(feed: FeedVideoWindow, requests: List<VideoPlaybackRequest>?) {
        feed.visible = requests
        if (current === feed) publish()
    }

    @Synchronized fun adjacent(feed: FeedVideoWindow, requests: List<VideoPlaybackRequest>) {
        feed.adjacent = requests
        if (current === feed) reconcile()
    }

    private var current: FeedVideoWindow? = null

    private fun publish() {
        val feed = feeds.lastOrNull()
        val changed = current !== feed
        if (changed) generation = Any()
        current = feed
        if (feed?.visible != null) startup = false
        if (startup || feed != null && feed.visible == null && changed) reconcile() else visible(feed?.visible.orEmpty())
    }

    private fun visible(requests: List<VideoPlaybackRequest>, bytes: Long = FIRST_SCREEN_HEAD_BYTES) {
        val previous = targets
        targets = requests.asSequence().filter { it.location.toHttpUrlOrNull() != null }
            .map { it.transferKey to it }.distinctBy { it.first }.take(FIRST_SCREEN_PREFETCH_CARDS).toList()
        reconcile()
        targets.forEach { (key, request) ->
            if (previous.none { it.first == key }) reserve(request, VideoDemand.VISIBLE, bytes, key = key)
        }
    }

    @Synchronized fun viewer(route: Boolean? = null, playing: Boolean? = null) {
        val wasBlocked = covered || viewerPlaying
        covered = route ?: covered
        viewerPlaying = playing ?: viewerPlaying
        if (wasBlocked == (covered || viewerPlaying)) return
        generation = Any()
        reconcile()
        if (wasBlocked) targets.forEach { (key, request) -> reserve(request, VideoDemand.VISIBLE, FIRST_SCREEN_HEAD_BYTES, key = key) }
    }

    private fun reconcile(blocked: Boolean = false) {
        publishWindow(blocked)
        entries.toList().forEach { (key, entry) ->
            if (blocked || !feedOpen) entry.idle?.cancelDrain()
            val work = entry.speculative ?: return@forEach
            if (work.reason == VideoDemand.VIEWER) return@forEach
            if (blocked || !eligible(work.reason) || work.superseded()) retire(key, entry)
        }
    }

    private fun Transfer.superseded() = when (reason) {
        VideoDemand.VISIBLE -> targets.none { it.first == key }
        VideoDemand.LOOKAHEAD -> request !in window.value.requests
        VideoDemand.NEXT_ROW_WARM -> request !in window.value.nextRow || token !== generation
        VideoDemand.PRESS -> token !== generation
        VideoDemand.VIEWER, VideoDemand.VIEWER_WARM -> false
    }

    @Synchronized fun press(): ((VideoPlaybackRequest) -> Unit)? {
        if (!feedOpen) return null
        val token = generation
        return { request -> synchronized(this) { if (generation === token) reserve(request.frozen(), VideoDemand.PRESS, 1L) } }
    }

    suspend fun warmNextRow(request: VideoPlaybackRequest): Boolean {
        val work = synchronized(this) {
            if (!window.value.enabled || request !in window.value.nextRow) return false
            reserve(request, VideoDemand.NEXT_ROW_WARM, 1L) ?: return false
        }
        return work.awaitResult(VideoDemand.NEXT_ROW_WARM).outcome == ViewerPrefetchOutcome.WARMED
    }

    suspend fun lookAhead(request: VideoPlaybackRequest): Boolean {
        drains.first { it == 0 }
        val work = synchronized(this) {
            if (!window.value.enabled || request !in window.value.requests) return false
            if ((entries[request.transferKey]?.readers ?: 0) > 0) return true
            reserve(request, VideoDemand.LOOKAHEAD, FEED_VIDEO_PREFETCH_BYTES) ?: return false
        }
        val result = work.awaitResult(VideoDemand.LOOKAHEAD)
        return result.outcome == ViewerPrefetchOutcome.WARMED && result.complete ||
            result.outcome == ViewerPrefetchOutcome.SKIPPED && request.usesSharedCache()
    }

    suspend fun fetch(request: VideoPlaybackRequest, reason: VideoDemand, bytes: Long, waitForWriters: Boolean = false): ViewerPrefetchResult {
        currentCoroutineContext().ensureActive()
        val work = if (waitForWriters) {
            reserveNeighbour(request.frozen(), reason, bytes)
        } else {
            synchronized(this) { reserve(request.frozen(), reason, bytes) }
        }
        return work?.awaitResult(reason) ?: ViewerPrefetchResult(ViewerPrefetchOutcome.FAILED)
    }

    private suspend fun Transfer.awaitResult(requester: VideoDemand): ViewerPrefetchResult {
        return try {
            result.await()
        } finally {
            synchronized(this@VideoTransfers) {
                val entry = entries[key]
                if (reason == requester && !result.isCompleted && entry?.work === this) retire(key, entry)
            }
        }
    }

    private suspend fun reserveNeighbour(request: VideoPlaybackRequest, reason: VideoDemand, bytes: Long): Transfer? {
        val key = request.transferKey
        while (true) {
            val released = synchronized(this) {
                val entry = entries[key] ?: return reserve(request, reason, bytes, wait = true, key = key)
                entry.released ?: CompletableDeferred<Unit>().also { entry.released = it }
            }
            released.await()
        }
    }

    private fun reserve(
        request: VideoPlaybackRequest,
        reason: VideoDemand,
        bytes: Long,
        wait: Boolean = false,
        key: String = request.transferKey,
    ): Transfer? {
        if (!eligible(reason) || !isHttpVideoLocation(request.location)) return null
        val entry = entries.getOrPut(key, ::Entry)
        if (entry.readers > 0 || entry.idle != null) return null
        val existing = entry.work
        if (existing != null && !existing.makesWayFor(reason, request)) return null
        val work = Transfer(key, request, reason, bytes, wait, generation)
        entry.work = work
        var outcome: ViewerPrefetchResult? = null
        work.job = scope.launch(start = CoroutineStart.LAZY) {
            outcome = runCatchingPreservingCancellation { runTransfer(work) }.getOrNull()
        }
        work.job.invokeOnCompletion { finish(entry, work, outcome) }
        existing?.cancel()
        work.job.start()
        return work
    }

    private fun Transfer.makesWayFor(demand: VideoDemand, incoming: VideoPlaybackRequest): Boolean {
        val download = !demand.warmOnly && incoming.usesSharedCache()
        if (reason == VideoDemand.NEXT_ROW_WARM && download) return true
        if (demand != VideoDemand.VISIBLE) return false
        if (reason == VideoDemand.LOOKAHEAD || reason == VideoDemand.NEXT_ROW_WARM) reason = VideoDemand.VISIBLE
        return reason == VideoDemand.PRESS && incoming.usesSharedCache()
    }

    private fun finish(entry: Entry, work: Transfer, outcome: ViewerPrefetchResult?) {
        work.head?.finish()
        synchronized(this) {
            if (entry.work === work) {
                entry.work = null
                prune(work.key, entry)
            }
        }
        work.result.complete(outcome ?: ViewerPrefetchResult(ViewerPrefetchOutcome.FAILED))
    }

    inner class Transfer(
        val key: String,
        val request: VideoPlaybackRequest,
        var reason: VideoDemand,
        val bytes: Long,
        val wait: Boolean,
        val token: Any,
    ) {
        val head = if (reason == VideoDemand.VISIBLE && request.usesSharedCache()) InFlightVideoHead(this, now) else null
        val result = CompletableDeferred<ViewerPrefetchResult>()
        lateinit var job: Job
        @Volatile private var call: Call? = null

        private var sent = false

        private fun permitted(): Boolean {
            val approved = reason == VideoDemand.VIEWER || head?.isAdopted == true || allowed()
            return synchronized(this@VideoTransfers) {
                job.isActive && entries[key]?.work === this && (approved || head?.isAdopted == true)
            }
        }

        fun attach(active: Call): Boolean {
            call = active
            sent = false
            return permitted().also { if (!it) active.cancel() }
        }

        fun allowExchange(): Boolean {
            if (sent) return permitted()
            sent = true
            return job.isActive
        }

        fun abandon() = synchronized(this@VideoTransfers) {
            entries[key]?.takeIf { it.work === this }?.let { entry ->
                entry.work = null
                cancel()
                prune(key, entry)
            }
        }

        fun cancel() {
            job.cancel()
            call?.cancel()
        }
    }

    private fun retire(key: String, entry: Entry, playback: Boolean = false) {
        val work = entry.speculative ?: return
        entry.work = null
        work.cancel()
        prune(key, entry)
        work.result.complete(ViewerPrefetchResult(if (playback) ViewerPrefetchOutcome.SKIPPED else ViewerPrefetchOutcome.FAILED))
    }

    private fun prune(key: String, entry: Entry) {
        if (entry.readers == 0 && entry.work == null && entry.idle == null && entries.remove(key, entry)) {
            entry.released?.complete(Unit)
            entry.released = null
        }
    }

    @Synchronized fun open(key: String, atStart: Boolean, viewerLease: VideoPlayerLease? = null): InFlightVideoHead? {
        if (viewerLease?.viewerReleased == true) throw InterruptedIOException("Viewer player released")
        val entry = entries.getOrPut(key, ::Entry)
        entry.readers++
        if (atStart) entry.work?.head?.let { if (it.tryAdopt()) return it }
        retire(key, entry, playback = true)
        return null
    }

    @Synchronized fun close(key: String) {
        val entry = entries.getValue(key)
        entry.readers--
        prune(key, entry)
    }

    fun canDrain() = synchronized(this) { feedOpen } && allowed()

    @Synchronized fun register(key: String, session: IdleChunkSession): Boolean {
        if (!feedOpen) return false
        val entry = entries.getOrPut(key, ::Entry)
        if (entry.speculative != null || entry.idle != null) return false
        entry.idle = session
        return true
    }

    @Synchronized fun unregister(key: String, session: IdleChunkSession) {
        val entry = entries[key] ?: return
        if (entry.idle === session) entry.idle = null
        prune(key, entry)
    }

    @Synchronized fun nudge(owner: Any) {
        entries.values.forEach { it.idle?.takeIf { session -> session.owner === owner }?.nudge() }
    }

    private fun publishWindow(blocked: Boolean = false) {
        val requests = current?.adjacent.orEmpty()
        val enabled = feedOpen && !blocked && !networkBlocked
        if (window.value.enabled != enabled || window.value.requests != requests) window.value = Window(requests, enabled)
    }

    @Synchronized fun draining(start: Boolean) {
        drains.value += if (start) 1 else -1
    }

    fun drainingSessionCount() = drains.value
    @Synchronized fun isAdopted(key: String) = entries[key]?.work?.head?.isAdopted == true
    @Synchronized fun activeSpeculativeCount() = entries.values.count { it.speculative != null }
}
