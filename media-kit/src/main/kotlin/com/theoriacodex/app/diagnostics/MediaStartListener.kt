@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.diagnostics

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import com.theoriacodex.app.viewer.MediaTraceSections
import com.theoriacodex.app.viewer.recordMediaTraceEvent
import com.theoriacodex.domain.diagnostics.Diagnostics
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.WeakHashMap

interface MediaTransport {
    val mediaProtocol: MediaProtocol?
    val openedConnection: Boolean
    val joinedInFlight: Boolean get() = false
    val responseStatus: Int? get() = null
    val responseContentType: String? get() = null
}

class MediaStartListener(
    player: Player,
    private val surface: MediaSurface,
    private val prefetched: (cacheKey: String) -> Boolean = { false },
    private val newStart: (MediaSurface, demandedAtMs: Long) -> MediaStart = { surface, demandedAtMs ->
        MediaStart(MediaKind.VIDEO, surface, demandedAtMs = demandedAtMs)
    },
) : AnalyticsListener, TransferListener {
    private val window = Timeline.Window()
    @Volatile private var current: MediaStart? = null
    private var playbackState = Player.STATE_IDLE
    private var playWhenReady = false
    private var playing = false
    private var readyOnce = false
    private var seeking = false
    private var firstPass: Long? = null
    private val loads = HashMap<Long, Load>()
    private val queuedBytes = HashMap<Any, Long>()
    private val player = WeakReference(player)
    private var currentItem: Any? = null
    private var nextFramePass: Long? = null
    private var nextFrameAt = 0L
    @Volatile private var sourceId: String? = null
    @Volatile private var activeTransfers: Transfers? = null
    private var queuedTransfers: Transfers? = null
    private var suppressedError: PlaybackException? = null
    private var suppressRecoveredIdle = false
    private var unopenedDemandAt: Long? = null

    private class Load(val item: Any?, val pass: Long?, var counted: Long = 0L)

    init {
        synchronized(listeners) { listeners[player] = this }
    }

    internal fun noteDemand(demandedAtMs: Long?, resolvedAtMs: Long?, kind: MediaKind, path: MediaStartPath?, debug: (() -> MediaDebugRef?)?) {
        val start = current
        if (start != null) {
            start.demanded(demandedAtMs, resolvedAtMs, kind, path, debug)
        } else if (demandedAtMs != null) {
            unopenedDemandAt = minOf(demandedAtMs, unopenedDemandAt ?: demandedAtMs)
        }
    }

    internal fun suppressRecoveredError(error: PlaybackException) {
        suppressedError = error
        suppressRecoveredIdle = true
    }

    @Synchronized
    fun newTransferListener(): Transfers {
        queuedTransfers = null
        return Transfers().also { activeTransfers = it }
    }

    @Synchronized
    internal fun queueTransfers(): Transfers = Transfers().also { queuedTransfers = it }

    inner class Transfers internal constructor() {
        internal var queuedByteAt: Long? = null

        internal fun capturingResponse(): Boolean = activeTransfers === this && current?.hasFirstFrame == false

        internal fun noteResponse(response: MediaResponse) {
            val start = current
            if (activeTransfers === this) start?.noteResponse(response)
        }

        internal fun delivery(source: DataSource, spec: DataSpec, network: Boolean): () -> Unit {
            val path = transferPath(source, spec, network)
            val protocol = (source as? MediaTransport)?.mediaProtocol
            return {
                synchronized(this@MediaStartListener) {
                    when {
                        activeTransfers === this -> current?.transferStarted(path, protocol)
                        queuedTransfers === this && queuedByteAt == null -> queuedByteAt = SystemClock.elapsedRealtime()
                    }
                }
            }
        }
    }

    override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

    override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
        if (bytesTransferred <= 0) return
        current?.transferStarted(transferPath(source, dataSpec, isNetwork), (source as? MediaTransport)?.mediaProtocol)
    }

    override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

    internal fun noteSource(id: String) {
        sourceId = id
    }

    override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

    private fun transferPath(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean): MediaStartPath? {
        val transport = source as? MediaTransport
        return when {
            transport?.joinedInFlight == true -> MediaStartPath.JOINED
            isNetwork && transport?.openedConnection == false -> MediaStartPath.WARM_CONNECTION
            isNetwork -> MediaStartPath.NETWORK
            dataSpec.key?.let(prefetched) == true -> MediaStartPath.PREFETCH
            dataSpec.key != null -> MediaStartPath.CACHE
            else -> null
        }
    }

    @Synchronized
    override fun onMediaItemTransition(eventTime: EventTime, mediaItem: MediaItem?, reason: Int) {
        when (reason) {
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED -> {
                finish()
                sourceId = null
                if (mediaItem != null) start(eventTime)
            }
            Player.MEDIA_ITEM_TRANSITION_REASON_AUTO, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> {
                val kind = current?.mediaKind
                finish(atMs = eventTime.realtimeMs)
                if (mediaItem != null) startQueued(eventTime, alreadyReady = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO, kind)
            }
        }
    }

    override fun onTimelineChanged(eventTime: EventTime, reason: Int) {
        val start = current ?: return
        noteDuration(start, eventTime)
    }

    override fun onPlaybackStateChanged(eventTime: EventTime, state: Int) {
        playbackState = state
        when (state) {
            Player.STATE_BUFFERING -> {
                if (current == null) start(eventTime, minOf(eventTime.realtimeMs, unopenedDemandAt ?: eventTime.realtimeMs))
                stallIfWaiting(eventTime)
            }
            Player.STATE_READY -> {
                readyOnce = true
                seeking = false
                current?.loaded(eventTime.realtimeMs)
                current?.stallEnded(eventTime.realtimeMs)
            }
            Player.STATE_IDLE -> if (suppressRecoveredIdle) suppressRecoveredIdle = false else finish(atMs = eventTime.realtimeMs)
            else -> current?.stallEnded(eventTime.realtimeMs)
        }
    }

    override fun onPlayWhenReadyChanged(eventTime: EventTime, playWhenReady: Boolean, reason: Int) {
        this.playWhenReady = playWhenReady
        if (playWhenReady) return stallIfWaiting(eventTime)
        unopenedDemandAt = null
        current?.stallEnded(eventTime.realtimeMs)
    }

    override fun onPositionDiscontinuity(
        eventTime: EventTime,
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        if (reason != Player.DISCONTINUITY_REASON_SEEK) return
        seeking = true
        current?.stallEnded(eventTime.realtimeMs)
    }

    override fun onIsPlayingChanged(eventTime: EventTime, isPlaying: Boolean) {
        playing = isPlaying
        if (isPlaying) current?.firstMotion(eventTime.realtimeMs)
    }

    override fun onRenderedFirstFrame(eventTime: EventTime, output: Any, renderTimeMs: Long) {
        val start = current ?: return
        val pass = eventTime.mediaPeriodId?.windowSequenceNumber
        if (pass != null && firstPass != null && pass != firstPass) {
            nextFramePass = pass
            nextFrameAt = eventTime.realtimeMs
            return
        }
        start.firstFrame(eventTime.realtimeMs)
        if (playing) start.firstMotion(eventTime.realtimeMs)
    }

    override fun onLoadStarted(eventTime: EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData, retryCount: Int) {
        recordMediaTraceEvent(MediaTraceSections.MEDIA_LOAD)
        val start = current ?: return
        val pass = eventTime.mediaPeriodId?.windowSequenceNumber
        val item = itemOf(eventTime)
        if (currentItem == null && eventTime.windowIndex == eventTime.currentWindowIndex) currentItem = item
        loads.putIfAbsent(loadEventInfo.loadTaskId, Load(item, pass))
        if (item != currentItem) return
        if (firstPass == null) firstPass = pass
        protocolOf(loadEventInfo.uri.scheme)?.let(start::noteProtocol)
        if (start.container == null) {
            start.container = when (Util.inferContentTypeForUriAndMimeType(loadEventInfo.uri, mimeTypeOf(eventTime))) {
                C.CONTENT_TYPE_HLS -> MediaContainer.HLS
                C.CONTENT_TYPE_DASH -> MediaContainer.DASH
                else -> null
            }
        }
    }

    override fun onLoadCompleted(eventTime: EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData) =
        addFirstPassBytes(loadEventInfo, ended = true)

    override fun onLoadCanceled(eventTime: EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData) =
        addFirstPassBytes(loadEventInfo, ended = true)

    override fun onLoadError(
        eventTime: EventTime,
        loadEventInfo: LoadEventInfo,
        mediaLoadData: MediaLoadData,
        error: IOException,
        wasCanceled: Boolean,
    ) = addFirstPassBytes(loadEventInfo, ended = wasCanceled)

    override fun onVideoInputFormatChanged(eventTime: EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
        val start = current ?: return
        val pass = eventTime.mediaPeriodId?.windowSequenceNumber
        if (start.container == null && (pass == null || pass == firstPass)) start.container = containerOf(format.containerMimeType)
    }

    override fun onPlayerError(eventTime: EventTime, error: PlaybackException) {
        if (suppressedError === error) {
            suppressedError = null
            return
        }
        val failure = mediaFailureOf(error.errorCode)
        if (failure.readsTheResponse()) current?.takeIf { failure == MediaFailure.PARSE || it.response != MediaResponse() }?.let { reportUnreadable(it, error) }
        finish(failure, eventTime.realtimeMs)
    }

    private fun reportUnreadable(start: MediaStart, error: PlaybackException) {
        val details = listOfNotNull(
            sourceId?.let { "source=$it" },
            "surface=$surface",
            start.path?.let { "path=$it" },
            start.response.describe().takeIf(String::isNotEmpty),
            "error=${error.errorCodeName}",
        )
        Diagnostics.report("playback", "Video response could not be read: ${details.joinToString(" ")}")
    }

    override fun onPlayerReleased(eventTime: EventTime) {
        finish(atMs = eventTime.realtimeMs)
    }

    private fun addFirstPassBytes(loadEventInfo: LoadEventInfo, ended: Boolean) {
        val start = current ?: return
        val load = (if (ended) loads.remove(loadEventInfo.loadTaskId) else loads[loadEventInfo.loadTaskId]) ?: return
        val added = loadEventInfo.bytesLoaded - load.counted
        if (added <= 0L) return
        load.counted = loadEventInfo.bytesLoaded
        when {
            load.item == currentItem -> if (load.pass == null || load.pass == firstPass) start.addBytes(added)
            load.item != null -> queuedBytes[load.item] = (queuedBytes[load.item] ?: 0L) + added
        }
    }

    private fun itemOf(eventTime: EventTime, index: Int = eventTime.windowIndex): Any? {
        val timeline = eventTime.timeline
        return if (timeline.isEmpty || index >= timeline.windowCount) null else timeline.getWindow(index, window).uid
    }

    private fun noteDuration(start: MediaStart, eventTime: EventTime) {
        val timeline = eventTime.timeline
        if (timeline.isEmpty || eventTime.windowIndex >= timeline.windowCount) return
        val durationMs = timeline.getWindow(eventTime.windowIndex, window).durationMs
        if (durationMs != C.TIME_UNSET) start.mediaDurationMs = durationMs
    }

    private fun stallIfWaiting(eventTime: EventTime) {
        val start = current ?: return
        if (playbackState == Player.STATE_BUFFERING && readyOnce && playWhenReady && !seeking && start.hasFirstFrame) {
            start.stallStarted(eventTime.realtimeMs)
        }
    }

    private fun start(eventTime: EventTime, atMs: Long = eventTime.realtimeMs): MediaStart =
        newStart(surface, atMs).also { start ->
            current = start
            unopenedDemandAt = null
            readyOnce = false
            seeking = false
            firstPass = null
            currentItem = itemOf(eventTime, eventTime.currentWindowIndex)
            loads.clear()
            queuedBytes.clear()
            nextFramePass = null
            suppressedError = null
            suppressRecoveredIdle = false
        }

    private fun startQueued(eventTime: EventTime, alreadyReady: Boolean, kind: MediaKind?) {
        val pass = eventTime.mediaPeriodId?.windowSequenceNumber
        val item = itemOf(eventTime)
        val carried = item?.let(queuedBytes::get)
        val kept = loads.filterValues { it.item != null && it.item == item }
        val shownAt = nextFrameAt.takeIf { pass != null && nextFramePass == pass }
        val beganAt = minOf(eventTime.realtimeMs, shownAt ?: eventTime.realtimeMs)
        val start = start(eventTime, beganAt)
        start.demanded(kind = kind ?: MediaKind.VIDEO, path = MediaStartPath.QUEUED)
        activeTransfers = queuedTransfers
        queuedTransfers = null
        activeTransfers?.queuedByteAt?.let { start.transferStarted(MediaStartPath.QUEUED, null, it) }
        noteDuration(start, eventTime)
        currentItem = item
        firstPass = pass
        loads.putAll(kept)
        carried?.let(start::addBytes)
        if (alreadyReady && player.get()?.playbackState == Player.STATE_READY) {
            readyOnce = true
            start.loaded(beganAt)
        }
        if (shownAt != null) {
            start.firstFrame(shownAt)
            if (playing) start.firstMotion(shownAt)
        }
    }

    private fun finish(failure: MediaFailure? = null, atMs: Long? = null) {
        suppressedError = null
        suppressRecoveredIdle = false
        unopenedDemandAt = null
        val start = current ?: return
        current = null
        if (atMs == null) start.finish(failure) else start.finish(failure, atMs)
    }

    private fun mimeTypeOf(eventTime: EventTime): String? {
        val timeline = eventTime.timeline
        if (timeline.isEmpty || eventTime.windowIndex >= timeline.windowCount) return null
        return timeline.getWindow(eventTime.windowIndex, window).mediaItem.localConfiguration?.mimeType
    }

    internal companion object {
        private val listeners = WeakHashMap<Player, MediaStartListener>()

        fun of(player: Player): MediaStartListener? = synchronized(listeners) { listeners[player] }

        fun transferListenerFor(player: Player): Transfers? = of(player)?.newTransferListener()
    }
}

fun Player.noteMediaDemand(
    demandedAtMs: Long? = null,
    resolvedAtMs: Long? = null,
    kind: MediaKind = MediaKind.VIDEO,
    path: MediaStartPath? = null,
    debug: (() -> MediaDebugRef?)? = null,
) {
    MediaStartListener.of(this)?.noteDemand(demandedAtMs, resolvedAtMs, kind, path, debug)
}

fun Player.noteMediaRetry(error: PlaybackException) {
    MediaStartListener.of(this)?.suppressRecoveredError(error)
}

fun Player.noteMediaSource(source: String) {
    MediaStartListener.of(this)?.noteSource(source)
}

internal fun MediaFailure?.readsTheResponse(): Boolean = this == MediaFailure.PARSE || this == MediaFailure.IO

fun mediaFailureOf(errorCode: Int): MediaFailure = when (errorCode) {
    PlaybackException.ERROR_CODE_TIMEOUT, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> MediaFailure.TIMEOUT
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> MediaFailure.CONNECTION
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE -> MediaFailure.HTTP_STATUS
    in IO_ERRORS -> MediaFailure.IO
    in PARSE_ERRORS -> MediaFailure.PARSE
    in DECODE_ERRORS -> MediaFailure.DECODE
    in DRM_ERRORS -> MediaFailure.DRM
    else -> MediaFailure.OTHER
}

private fun protocolOf(scheme: String?): MediaProtocol? = when (scheme?.lowercase()) {
    "http", "https" -> MediaProtocol.HTTP
    "file", "content", "asset", "android.resource", "data" -> MediaProtocol.LOCAL
    else -> null
}

private fun containerOf(mimeType: String?): MediaContainer? = when (mimeType) {
    null -> null
    MimeTypes.VIDEO_MP4, MimeTypes.AUDIO_MP4 -> MediaContainer.MP4
    MimeTypes.VIDEO_WEBM, MimeTypes.VIDEO_MATROSKA, MimeTypes.AUDIO_WEBM -> MediaContainer.WEBM
    MimeTypes.VIDEO_MP2T -> MediaContainer.MPEG_TS
    else -> MediaContainer.OTHER
}

private val IO_ERRORS = 2000..2999
private val PARSE_ERRORS = 3000..3999
private val DECODE_ERRORS = 4000..5999
private val DRM_ERRORS = 6000..6999
