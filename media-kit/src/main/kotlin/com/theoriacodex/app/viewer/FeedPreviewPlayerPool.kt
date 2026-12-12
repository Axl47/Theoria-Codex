@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.os.Handler
import com.theoriacodex.app.diagnostics.MediaStartListener
import com.theoriacodex.app.diagnostics.MediaSurface
import android.os.Looper
import android.os.SystemClock
import android.os.Trace
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.WrappingMediaSource
import java.util.ArrayDeque
import java.util.IdentityHashMap
import java.util.LinkedHashMap

internal const val FEED_PREVIEW_MAX_IDLE_PLAYERS = 8
internal const val FEED_PREVIEW_MAX_WARM_IDLE_PLAYERS = 2
internal const val FEED_PREVIEW_WARM_IDLE_GRACE_MS = 750L
internal const val FEED_PREVIEW_COOL_SPACING_MS = 250L
internal const val FEED_PREVIEW_PREPARE_SPACING_MS = 60L
internal const val FEED_PREVIEW_IDLE_TIMEOUT_MS = 30_000L
internal const val FEED_PREVIEW_EXCESS_RELEASE_DELAY_MS = 5_000L
internal const val FEED_PREVIEW_RELEASE_SPACING_MS = 1_000L

class FeedPreviewPlayerPool(
    private val infrastructure: VideoPlaybackInfrastructure,
    private val handler: Handler = Handler(Looper.getMainLooper()),
    clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private val slots = ReusableVideoSlotPool<ExoPlayer, VideoPlaybackRequest>(
        maxIdleResources = FEED_PREVIEW_MAX_IDLE_PLAYERS,
        idleTimeoutMs = FEED_PREVIEW_IDLE_TIMEOUT_MS,
        clock = clock,
        releasesExcessWhileActive = true,
        preferWarmReuse = true,
        createResource = ::createPlayer,
    )
    private var cleanupScheduled = false
    private var cleanupAtMs = 0L
    private var coolingScheduled = false
    private var prepareScheduled = false
    private val pendingPrepares = LinkedHashMap<ExoPlayer, ReusableVideoSlotPool.Lease<ExoPlayer>>()
    private val pendingWarmRebinds = IdentityHashMap<ExoPlayer, PendingWarmRebind>()
    private val prepareRunnable = Runnable {
        prepareScheduled = false
        val iterator = pendingPrepares.entries.iterator()
        if (!iterator.hasNext()) return@Runnable
        val entry = iterator.next()
        iterator.remove()
        val didPrepare = slots.isActive(entry.value)
        if (didPrepare) {
            traceMediaSection(MediaTraceSections.PREVIEW_PLAYER_PREPARE) {
                entry.key.prepare()
            }
        }
        schedulePrepare(if (didPrepare) FEED_PREVIEW_PREPARE_SPACING_MS else 0L)
    }
    private val coolingRunnable = Runnable {
        coolingScheduled = false
        slots.pollIdleBindingToClear(
            maxWarmIdleResources = FEED_PREVIEW_MAX_WARM_IDLE_PLAYERS,
            graceMs = FEED_PREVIEW_WARM_IDLE_GRACE_MS,
        )?.let { player ->
            pendingWarmRebinds.remove(player)
            traceMediaSection(MediaTraceSections.PREVIEW_PLAYER_COOL) {
                player.stop()
                player.clearMediaItems()
            }
        }
        scheduleCooling(FEED_PREVIEW_COOL_SPACING_MS)
    }
    private val cleanupRunnable = Runnable {
        cleanupScheduled = false
        (if (infrastructure.hasActiveViewerPlayer) null else slots.pollExpired())?.let { player ->
            pendingWarmRebinds.remove(player)
            traceMediaSection(MediaTraceSections.PREVIEW_PLAYER_RELEASE) { player.release() }
            publishTraceCounters()
        }
        scheduleCleanup(FEED_PREVIEW_RELEASE_SPACING_MS)
    }

    fun acquire(
        location: String,
        headers: Map<String, String>,
        paced: Boolean = true,
        mime: String? = null,
    ): VideoPlayerLease {
        checkMainThread()
        val playback = VideoPlaybackRequest(location, headers, mime = streamMimeType(mime))
        val slotLease = slots.acquire(playback)
        val player = slotLease.resource
        if (slotLease.requiresBinding || player.playerError != null) {
            val request = infrastructure.bind(
                playback,
                boundedLocks = true,
                transfers = MediaStartListener.transferListenerFor(player),
                idleDrainOwner = player,
            )
            val mediaSource = request.mediaSourceFactory.createMediaSource(request.mediaItem)
            val hadError = player.playerError != null
            val hadItem = player.mediaItemCount > 0
            val wasWarm = !paced && !hadError && player.playbackState == Player.STATE_READY
            if (wasWarm) {
                val warmSource = WarmRebindMediaSource(mediaSource)
                pendingWarmRebinds[player] = PendingWarmRebind(slotLease, warmSource)
                traceMediaSection(MediaTraceSections.PREVIEW_PLAYER_REBIND) {
                    player.setMediaSource(warmSource, true)
                }
            } else {
                pendingWarmRebinds.remove(player)
                if (hadError || hadItem) {
                    traceMediaSection(MediaTraceSections.PREVIEW_PLAYER_REBIND) {
                        player.stop()
                        player.clearMediaItems()
                        player.setMediaSource(mediaSource, true)
                    }
                } else {
                    player.setMediaSource(mediaSource, true)
                }
                startPrepare(slotLease, paced)
            }
        } else {
            pendingWarmRebinds[player]?.lease = slotLease
            if (player.playbackState == Player.STATE_IDLE) {
                startPrepare(slotLease, paced)
            }
        }
        publishTraceCounters()
        scheduleCooling()
        scheduleCleanup()
        return VideoPlayerLease(slotLease)
    }

    fun recycle(
        lease: VideoPlayerLease,
        retainBinding: Boolean,
    ) {
        checkMainThread()
        traceMediaSection(MediaTraceSections.PREVIEW_PLAYER_RECYCLE) {
            val cancelledPendingPrepare = cancelPrepare(lease.slotLease)
            runCatching {
                lease.player.playWhenReady = false
                lease.player.pause()
            }
            val retained = retainBinding && !cancelledPendingPrepare
            if (slots.recycle(lease.slotLease, retained)) {
                if (!retained) pendingWarmRebinds.remove(lease.player)
                infrastructure.nudgeIdleFeedChunks(lease.player)
                publishTraceCounters()
                scheduleCooling()
                scheduleCleanup()
            }
        }
    }

    fun stopForViewer() {
        checkMainThread()
        pendingPrepares.clear()
        pendingWarmRebinds.clear()
        if (prepareScheduled) {
            handler.removeCallbacks(prepareRunnable)
            prepareScheduled = false
        }
        traceMediaSection(MediaTraceSections.PREVIEW_STOP_FOR_VIEWER) {
            slots.resources.forEach { player ->
                if (player.playbackState != Player.STATE_IDLE) player.stop()
            }
        }
    }

    fun resume(lease: VideoPlayerLease) {
        checkMainThread()
        traceMediaSection(MediaTraceSections.PREVIEW_PLAYER_RESUME) {
            val player = lease.player
            if (slots.isActive(lease.slotLease) && player.playbackState == Player.STATE_IDLE &&
                player.mediaItemCount > 0 && player.playerError == null
            ) {
                enqueuePrepare(lease.slotLease)
            }
        }
    }

    fun activePlayerCount(): Int = slots.activeResourceCount

    private fun createPlayer(): ExoPlayer {
        return traceMediaSection(MediaTraceSections.PREVIEW_PLAYER_CREATE) {
            infrastructure.buildPlayer(VideoPlaybackProfile.FEED_PREVIEW, MediaSurface.FEED)
                .apply {
                    repeatMode = Player.REPEAT_MODE_ONE
                    setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT)
                    volume = 0f
                    trackSelectionParameters = trackSelectionParameters
                        .buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                        .build()
                    addListener(object : Player.Listener {
                        private var restarted: MediaItem? = null

                        override fun onPlayerErrorChanged(error: PlaybackException?) {
                            if (error == null) return
                            if (generateSequence<Throwable>(error) { it.cause }.any { it is VideoChangedException } &&
                                currentMediaItem !== restarted && slots.isActive(this@apply)
                            ) {
                                restarted = currentMediaItem
                                MediaStartListener.of(this@apply)?.suppressRecoveredError(error)
                                seekToDefaultPosition()
                                prepare()
                                return
                            }
                            val pending = pendingWarmRebinds.remove(this@apply) ?: return
                            if (pending.source.prepared || !slots.isActive(pending.lease) || playbackState != Player.STATE_IDLE) return
                            MediaStartListener.of(this@apply)?.suppressRecoveredError(error)
                            traceMediaSection(MediaTraceSections.PREVIEW_PLAYER_PREPARE) { prepare() }
                        }
                    })
                }
        }
    }

    private fun scheduleCleanup(minimumDelayMs: Long = 0L) {
        val nextDelayMs = slots.nextCleanupDelayMs() ?: return
        val atMs = SystemClock.uptimeMillis() + maxOf(minimumDelayMs, nextDelayMs)
        if (cleanupScheduled && cleanupAtMs <= atMs) return
        if (cleanupScheduled) handler.removeCallbacks(cleanupRunnable)
        cleanupScheduled = true
        cleanupAtMs = atMs
        handler.postAtTime(cleanupRunnable, atMs)
    }

    private fun scheduleCooling(minimumDelayMs: Long = 0L) {
        val nextDelayMs = slots.nextBindingClearDelayMs(
            maxWarmIdleResources = FEED_PREVIEW_MAX_WARM_IDLE_PLAYERS,
            graceMs = FEED_PREVIEW_WARM_IDLE_GRACE_MS,
        ) ?: run {
            if (coolingScheduled) handler.removeCallbacks(coolingRunnable)
            coolingScheduled = false
            return
        }
        if (coolingScheduled) handler.removeCallbacks(coolingRunnable)
        coolingScheduled = true
        handler.postDelayed(coolingRunnable, maxOf(minimumDelayMs, nextDelayMs))
    }

    private fun startPrepare(lease: ReusableVideoSlotPool.Lease<ExoPlayer>, paced: Boolean) {
        if (paced) return enqueuePrepare(lease)
        traceMediaSection(MediaTraceSections.PREVIEW_PLAYER_PREPARE) { lease.resource.prepare() }
    }

    private fun enqueuePrepare(lease: ReusableVideoSlotPool.Lease<ExoPlayer>) {
        pendingPrepares.remove(lease.resource)
        pendingPrepares[lease.resource] = lease
        schedulePrepare()
    }

    private fun cancelPrepare(lease: ReusableVideoSlotPool.Lease<ExoPlayer>): Boolean {
        if (pendingPrepares[lease.resource]?.token != lease.token) return false
        pendingPrepares.remove(lease.resource)
        if (pendingPrepares.isEmpty() && prepareScheduled) {
            handler.removeCallbacks(prepareRunnable)
            prepareScheduled = false
        }
        return true
    }

    private fun schedulePrepare(minimumDelayMs: Long = 0L) {
        if (pendingPrepares.isEmpty()) return
        if (prepareScheduled) return
        prepareScheduled = true
        handler.postDelayed(prepareRunnable, minimumDelayMs)
    }

    private fun publishTraceCounters() {
        Trace.setCounter(MediaTraceCounters.PREVIEW_ACTIVE_PLAYERS, slots.activeResourceCount.toLong())
        Trace.setCounter(MediaTraceCounters.PREVIEW_TOTAL_PLAYERS, slots.totalResourceCount.toLong())
    }

    private fun checkMainThread() {
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "Feed preview players must be leased on the main thread"
        }
    }

    private class PendingWarmRebind(
        var lease: ReusableVideoSlotPool.Lease<ExoPlayer>,
        val source: WarmRebindMediaSource,
    )

    private class WarmRebindMediaSource(mediaSource: MediaSource) : WrappingMediaSource(mediaSource) {
        @Volatile var prepared = false
            private set

        override fun prepareSourceInternal() {
            prepared = true
            super.prepareSourceInternal()
        }
    }
}

class VideoPlayerLease internal constructor(
    internal val slotLease: ReusableVideoSlotPool.Lease<ExoPlayer>,
) {
    val player: ExoPlayer
        get() = slotLease.resource
}

class ReusableVideoSlotPool<Resource : Any, Identity : Any>(
    private val maxIdleResources: Int,
    private val idleTimeoutMs: Long,
    private val clock: () -> Long,
    private val releasesExcessWhileActive: Boolean = false,
    private val preferWarmReuse: Boolean = false,
    private val createResource: () -> Resource,
) {
    data class Lease<Resource : Any>(
        val resource: Resource,
        internal val token: Long,
        val requiresBinding: Boolean,
    )

    private class Slot<Resource : Any, Identity : Any>(
        val resource: Resource,
        var boundIdentity: Identity? = null,
        var token: Long = 0L,
        var active: Boolean = false,
        var idleSinceMs: Long = 0L,
    )

    private val slotsByResource = IdentityHashMap<Resource, Slot<Resource, Identity>>()
    private val idleSlots = ArrayDeque<Slot<Resource, Identity>>()

    val activeResourceCount: Int
        get() = slotsByResource.size - idleSlots.size

    val idleResourceCount: Int
        get() = idleSlots.size

    val totalResourceCount: Int
        get() = slotsByResource.size

    val resources: Collection<Resource>
        get() = slotsByResource.keys

    init {
        require(maxIdleResources >= 0) { "Idle resource bound must not be negative" }
        require(idleTimeoutMs > 0L) { "Idle timeout must be positive" }
    }

    fun acquire(identity: Identity): Lease<Resource> {
        val slot = removeFirstIdle { candidate -> candidate.boundIdentity == identity }
            ?: (if (preferWarmReuse) removeFirstIdle { candidate -> candidate.boundIdentity != null } else null)
            ?: idleSlots.pollFirst()
            ?: Slot<Resource, Identity>(createResource()).also { created ->
                slotsByResource[created.resource] = created
            }
        check(!slot.active) { "A reusable slot cannot be leased twice" }
        val requiresBinding = slot.boundIdentity != identity
        slot.boundIdentity = identity
        slot.active = true
        slot.token += 1L
        return Lease(slot.resource, slot.token, requiresBinding)
    }

    fun recycle(lease: Lease<Resource>, retainBinding: Boolean = true): Boolean {
        val slot = slotsByResource[lease.resource] ?: return false
        if (!slot.active || slot.token != lease.token) return false
        slot.active = false
        if (!retainBinding) slot.boundIdentity = null
        slot.idleSinceMs = clock()
        idleSlots.addLast(slot)
        return true
    }

    fun isActive(resource: Resource): Boolean = slotsByResource[resource]?.active == true

    fun isActive(lease: Lease<Resource>): Boolean {
        val slot = slotsByResource[lease.resource] ?: return false
        return slot.active && slot.token == lease.token
    }

    fun pollExpired(nowMs: Long = clock()): Resource? {
        val candidate = when {
            activeResourceCount > 0 && !releasesExcessWhileActive -> null
            idleSlots.size > maxIdleResources -> idleSlots.pollFirst()
            activeResourceCount > 0 -> null
            idleSlots.firstOrNull()?.let { nowMs - it.idleSinceMs >= idleTimeoutMs } == true ->
                idleSlots.pollFirst()
            else -> null
        } ?: return null
        slotsByResource.remove(candidate.resource)
        return candidate.resource
    }

    fun pollIdleBindingToClear(
        maxWarmIdleResources: Int,
        graceMs: Long,
        nowMs: Long = clock(),
    ): Resource? {
        require(maxWarmIdleResources >= 0) { "Warm idle resource bound must not be negative" }
        require(graceMs >= 0L) { "Warm idle grace must not be negative" }
        var warmIdleCount = 0
        var candidate: Slot<Resource, Identity>? = null
        idleSlots.forEach { slot ->
            if (slot.boundIdentity != null) {
                warmIdleCount += 1
                if (candidate == null && nowMs - slot.idleSinceMs >= graceMs) {
                    candidate = slot
                }
            }
        }
        if (warmIdleCount <= maxWarmIdleResources) return null
        val selected = candidate ?: return null
        selected.boundIdentity = null
        return selected.resource
    }

    fun nextBindingClearDelayMs(
        maxWarmIdleResources: Int,
        graceMs: Long,
        nowMs: Long = clock(),
    ): Long? {
        require(maxWarmIdleResources >= 0) { "Warm idle resource bound must not be negative" }
        require(graceMs >= 0L) { "Warm idle grace must not be negative" }
        var warmIdleCount = 0
        var oldestWarmSlot: Slot<Resource, Identity>? = null
        idleSlots.forEach { slot ->
            if (slot.boundIdentity != null) {
                warmIdleCount += 1
                if (oldestWarmSlot == null) oldestWarmSlot = slot
            }
        }
        if (warmIdleCount <= maxWarmIdleResources) return null
        val oldest = oldestWarmSlot ?: return null
        return (graceMs - (nowMs - oldest.idleSinceMs)).coerceAtLeast(0L)
    }

    fun nextCleanupDelayMs(nowMs: Long = clock()): Long? {
        if (activeResourceCount > 0 && !releasesExcessWhileActive) return null
        if (idleSlots.size > maxIdleResources) return FEED_PREVIEW_EXCESS_RELEASE_DELAY_MS
        if (idleSlots.isEmpty() || activeResourceCount > 0) return null
        val oldest = idleSlots.first()
        return (idleTimeoutMs - (nowMs - oldest.idleSinceMs)).coerceAtLeast(0L)
    }

    private inline fun removeFirstIdle(
        predicate: (Slot<Resource, Identity>) -> Boolean,
    ): Slot<Resource, Identity>? {
        val iterator = idleSlots.iterator()
        while (iterator.hasNext()) {
            val slot = iterator.next()
            if (predicate(slot)) {
                iterator.remove()
                return slot
            }
        }
        return null
    }
}
