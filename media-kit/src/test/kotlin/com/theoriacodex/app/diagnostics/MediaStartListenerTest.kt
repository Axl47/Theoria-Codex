@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.diagnostics

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import java.io.IOException
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class MediaStartListenerTest {
    private val log = MediaTimingLog(debugEnabled = true)
    private var playerState = Player.STATE_IDLE
    private val player = fakePlayer()
    private var now = 0L
    private val listener = MediaStartListener(player, MediaSurface.VIEWER, prefetched = { it == "prefetched-key" }) { surface, demandedAtMs ->
        MediaStart(MediaKind.VIDEO, surface, clock = { now }, log = log, trace = RecordingTrace(), demandedAtMs = demandedAtMs)
    }

    @Test
    fun `a viewer playback is timed from its demand to ready, first frame and motion, with stalls, first-pass bytes and transport (ADR 0227)`() {
        listener.onMediaItemTransition(at(1_000), MediaItem.fromUri("https://cdn.example/clip.mp4"), Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        player.noteMediaDemand(demandedAtMs = 600L, resolvedAtMs = 800L, path = MediaStartPath.PREFETCH) { MediaDebugRef("rule34", "42") }
        listener.onPlaybackStateChanged(at(1_000), Player.STATE_BUFFERING)
        listener.onPlayWhenReadyChanged(at(1_000), true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        listener.onLoadStarted(at(1_010, pass = 0), load(task = 1, bytes = 0), MediaLoadData(C.DATA_TYPE_MEDIA), 0)
        listener.onLoadError(at(1_100, pass = 0), load(task = 1, bytes = 100_000), MediaLoadData(C.DATA_TYPE_MEDIA), IOException(), false)
        listener.onLoadStarted(at(1_110, pass = 0), load(task = 1, bytes = 100_000), MediaLoadData(C.DATA_TYPE_MEDIA), 1)
        listener.onLoadCompleted(at(1_300, pass = 0), load(task = 1, bytes = 400_000), MediaLoadData(C.DATA_TYPE_MEDIA))
        listener.onLoadStarted(at(1_310, pass = 1), load(task = 2, bytes = 0), MediaLoadData(C.DATA_TYPE_MEDIA), 0)
        listener.onLoadCompleted(at(1_400, pass = 1), load(task = 2, bytes = 400_000), MediaLoadData(C.DATA_TYPE_MEDIA))
        listener.onRenderedFirstFrame(at(1_500), Any(), 0L)
        listener.onPlaybackStateChanged(at(1_500), Player.STATE_READY)
        listener.onIsPlayingChanged(at(1_550), true)
        listener.onPlaybackStateChanged(at(2_000), Player.STATE_BUFFERING)
        listener.onPositionDiscontinuity(at(2_200), position(), position(), Player.DISCONTINUITY_REASON_SEEK)
        listener.onPlaybackStateChanged(at(2_300), Player.STATE_READY)
        listener.onPositionDiscontinuity(at(2_400), position(), position(), Player.DISCONTINUITY_REASON_SEEK)
        listener.onPlaybackStateChanged(at(2_400), Player.STATE_BUFFERING)
        listener.onPlaybackStateChanged(at(2_500), Player.STATE_READY)
        listener.onPlayWhenReadyChanged(at(2_600), false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        listener.onPlaybackStateChanged(at(2_700), Player.STATE_BUFFERING)
        listener.onPlayWhenReadyChanged(at(2_800), true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        listener.onPlaybackStateChanged(at(2_900), Player.STATE_READY)
        listener.onPlaybackStateChanged(at(3_000), Player.STATE_IDLE)

        val record = log.snapshot().single()
        assertEquals(
            MediaTimingEvent(
                kind = MediaKind.VIDEO, surface = MediaSurface.VIEWER, protocol = MediaProtocol.HTTP, path = MediaStartPath.PREFETCH,
                bytesLoaded = 400_000L, resolveMs = 200L, loadedMs = 900L, firstFrameMs = 900L, firstMotionMs = 950L,
                stallCount = 2, stallMs = 300L,
            ),
            record.event,
        )
        assertEquals(MediaDebugRef("rule34", "42"), record.debug)
    }

    @Test
    fun `a new item ends the previous playback before its first frame, ignores the old item's late loads, and an error ends with its class (ADR 0227)`() {
        listener.onMediaItemTransition(at(0), MediaItem.fromUri("https://cdn.example/a.mp4"), Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        listener.onLoadStarted(at(10, pass = 0), load(task = 1, bytes = 0), MediaLoadData(C.DATA_TYPE_MEDIA), 0)
        listener.onMediaItemTransition(at(100), MediaItem.fromUri("https://cdn.example/b.mp4"), Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        listener.onLoadCanceled(at(110, pass = 0), load(task = 1, bytes = 300_000), MediaLoadData(C.DATA_TYPE_MEDIA))
        listener.onPlayerError(at(400), PlaybackException("bad", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))

        val events = log.snapshot().map { it.event }
        assertEquals(2, events.size)
        assertNull(events[0].firstFrameMs)
        assertNull(events[0].failure)
        assertNull(events[1].bytesLoaded)
        assertEquals(MediaFailure.HTTP_STATUS, events[1].failure)
    }

    @Test
    fun `an item the player rolls on to or seeks to gets its own record, with its stalls, its first frame even when shown before the transition, and its preloaded bytes (ADR 0227)`() {
        listener.onMediaItemTransition(at(0), MediaItem.fromUri("https://cdn.example/a.mp4"), Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        listener.onPlaybackStateChanged(at(0), Player.STATE_BUFFERING)
        listener.onPlayWhenReadyChanged(at(0), true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        listener.onLoadStarted(at(10, pass = 0), load(task = 1, bytes = 0), MediaLoadData(C.DATA_TYPE_MEDIA), 0)
        listener.onLoadCompleted(at(200, pass = 0), load(task = 1, bytes = 300_000), MediaLoadData(C.DATA_TYPE_MEDIA))
        listener.onRenderedFirstFrame(at(300, pass = 0), Any(), 0L)
        listener.onPlaybackStateChanged(at(300), Player.STATE_READY)
        listener.onIsPlayingChanged(at(300), true)
        listener.onLoadStarted(at(400, pass = 1, window = 1), load(task = 2, bytes = 0), MediaLoadData(C.DATA_TYPE_MEDIA), 0)
        listener.onLoadCompleted(at(500, pass = 1, window = 1), load(task = 2, bytes = 200_000), MediaLoadData(C.DATA_TYPE_MEDIA))
        listener.onLoadStarted(at(600, pass = 1, window = 1), load(task = 3, bytes = 0), MediaLoadData(C.DATA_TYPE_MEDIA), 0)
        listener.onLoadStarted(at(610, window = 1), load(task = 4, bytes = 0), MediaLoadData(C.DATA_TYPE_MANIFEST), 0)
        listener.onLoadCompleted(at(620, window = 1), load(task = 4, bytes = 10_000), MediaLoadData(C.DATA_TYPE_MANIFEST))
        listener.onPlaybackStateChanged(at(700), Player.STATE_BUFFERING)
        listener.onPlaybackStateChanged(at(800), Player.STATE_READY)
        listener.onRenderedFirstFrame(at(950, pass = 1, window = 1), Any(), 0L)
        playerState = Player.STATE_READY
        listener.onMediaItemTransition(at(1_000, pass = 1, window = 1, current = 1), MediaItem.fromUri("https://cdn.example/b.mp4"), Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        listener.onLoadCompleted(at(1_100, pass = 1, window = 1, current = 1), load(task = 3, bytes = 100_000), MediaLoadData(C.DATA_TYPE_MEDIA))
        listener.onPlaybackStateChanged(at(1_200), Player.STATE_BUFFERING)
        listener.onPlaybackStateChanged(at(1_500), Player.STATE_READY)
        listener.onPositionDiscontinuity(at(2_000), position(), position(), Player.DISCONTINUITY_REASON_SEEK)
        listener.onMediaItemTransition(at(2_000, pass = 2, window = 2, current = 2), MediaItem.fromUri("https://cdn.example/c.mp4"), Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        listener.onPlaybackStateChanged(at(2_000), Player.STATE_BUFFERING)
        listener.onPlaybackStateChanged(at(2_300), Player.STATE_READY)
        listener.onRenderedFirstFrame(at(2_350, pass = 2, window = 2, current = 2), Any(), 0L)
        listener.onMediaItemTransition(at(3_000, pass = 3, window = 2, current = 2), MediaItem.fromUri("https://cdn.example/c.mp4"), Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)
        listener.onPlaybackStateChanged(at(3_500), Player.STATE_IDLE)

        val base = MediaTimingEvent(kind = MediaKind.VIDEO, surface = MediaSurface.VIEWER)
        assertEquals(
            listOf(
                base.copy(protocol = MediaProtocol.HTTP, bytesLoaded = 300_000L, loadedMs = 300L, firstFrameMs = 300L, firstMotionMs = 300L, stallCount = 1, stallMs = 100L),
                base.copy(path = MediaStartPath.QUEUED, bytesLoaded = 310_000L, loadedMs = 0L, firstFrameMs = 0L, firstMotionMs = 0L, stallCount = 1, stallMs = 300L),
                base.copy(path = MediaStartPath.QUEUED, loadedMs = 300L, firstFrameMs = 350L, firstMotionMs = 350L),
            ),
            log.snapshot().map { it.event },
        )
    }

    @Test
    fun `a roll-on that enters buffering in the same update is ready only when the player gets there (ADR 0227)`() {
        listener.onMediaItemTransition(at(0), MediaItem.fromUri("https://cdn.example/a.mp4"), Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        listener.onPlaybackStateChanged(at(100), Player.STATE_READY)
        playerState = Player.STATE_BUFFERING
        listener.onMediaItemTransition(at(1_000, pass = 1, window = 1, current = 1), MediaItem.fromUri("https://cdn.example/b.mp4"), Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        listener.onPlaybackStateChanged(at(1_000), Player.STATE_BUFFERING)
        listener.onPlaybackStateChanged(at(1_200), Player.STATE_READY)
        listener.onPlaybackStateChanged(at(1_500), Player.STATE_IDLE)

        assertEquals(200L, log.snapshot().last().event.loadedMs)
    }

    @Test
    fun `the first positive byte callback times the first byte and names the protocol and start path, telling a warm connection, cache and prefetch apart (ADR 0227)`() {
        listener.onMediaItemTransition(at(1_000), MediaItem.fromUri("https://cdn.example/a.mp4"), Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        val network = Transport(MediaProtocol.HTTP_2, openedConnection = true)
        now = 1_050L
        listener.onTransferStart(network, spec(), isNetwork = true)
        now = 1_100L
        listener.onBytesTransferred(network, spec(), true, 0)
        now = 1_250L
        listener.onBytesTransferred(network, spec(), true, 1)
        listener.onLoadStarted(at(1_260, pass = 0), load(task = 1, bytes = 0), MediaLoadData(C.DATA_TYPE_MEDIA), 0)
        now = 1_300L; listener.onBytesTransferred(Transport(MediaProtocol.HTTP_1_1, openedConnection = false), spec(), isNetwork = true, bytesTransferred = 1)
        listener.onMediaItemTransition(at(2_000), MediaItem.fromUri("https://cdn.example/b.mp4"), Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        now = 2_100L; listener.onBytesTransferred(Transport(MediaProtocol.HTTP_1_1, openedConnection = false), spec(), isNetwork = true, bytesTransferred = 1)
        listener.onMediaItemTransition(at(3_000), MediaItem.fromUri("https://cdn.example/c.mp4"), Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        now = 3_020L; listener.onBytesTransferred(Transport(null, openedConnection = false), spec(key = "cached-key"), isNetwork = false, bytesTransferred = 1)
        listener.onMediaItemTransition(at(4_000), MediaItem.fromUri("https://cdn.example/d.mp4"), Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        now = 4_010L; listener.onBytesTransferred(Transport(null, openedConnection = false), spec(key = "prefetched-key"), isNetwork = false, bytesTransferred = 1)
        listener.onMediaItemTransition(at(5_000), MediaItem.fromUri("file:///storage/e.mp4"), Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        now = 5_005L; listener.onBytesTransferred(Transport(null, openedConnection = false), spec(), isNetwork = false, bytesTransferred = 1)
        listener.onMediaItemTransition(at(6_000, pass = 1, window = 1, current = 1), MediaItem.fromUri("https://cdn.example/f.mp4"), Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        now = 6_050L; listener.onBytesTransferred(Transport(MediaProtocol.HTTP_1_1, openedConnection = true), spec(), isNetwork = true, bytesTransferred = 1)
        listener.onPlaybackStateChanged(at(7_000), Player.STATE_IDLE)

        assertEquals(
            listOf(
                Triple(MediaStartPath.NETWORK, MediaProtocol.HTTP_2, 250L),
                Triple(MediaStartPath.WARM_CONNECTION, MediaProtocol.HTTP_1_1, 100L),
                Triple(MediaStartPath.CACHE, null, 20L),
                Triple(MediaStartPath.PREFETCH, null, 10L),
                Triple(null, null, 5L),
                Triple(MediaStartPath.QUEUED, MediaProtocol.HTTP_1_1, 50L),
            ),
            log.snapshot().map { Triple(it.event.path, it.event.protocol, it.event.firstByteMs) },
        )
    }

    @Test
    fun `an episode stays an episode in the queued record it hands over to, and a later demand keeps that record's path and timing (ADR 0227)`() {
        listener.onMediaItemTransition(at(0), MediaItem.fromUri("https://cdn.example/1.m3u8"), Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        player.noteMediaDemand(demandedAtMs = 0L, kind = MediaKind.EPISODE)
        listener.onPlaybackStateChanged(at(100), Player.STATE_READY)
        listener.onMediaItemTransition(at(1_000, pass = 1, window = 1, current = 1), MediaItem.fromUri("https://cdn.example/2.m3u8"), Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        player.noteMediaDemand(demandedAtMs = 400L, resolvedAtMs = 500L, kind = MediaKind.EPISODE)
        listener.onPlaybackStateChanged(at(1_000), Player.STATE_BUFFERING)
        listener.onPlaybackStateChanged(at(1_200), Player.STATE_READY)
        listener.onPlaybackStateChanged(at(1_500), Player.STATE_IDLE)

        val events = log.snapshot().map { it.event }
        assertEquals(listOf(MediaKind.EPISODE to null, MediaKind.EPISODE to MediaStartPath.QUEUED), events.map { it.kind to it.path })
        assertEquals(200L, events.last().loadedMs)
        assertNull(events.last().resolveMs)
    }

    @Test
    fun `scoped transfer listeners ignore late outgoing transfers after a player rebinds (ADR 0264)`() {
        val firstTransfers = listener.newTransferListener()
        listener.onMediaItemTransition(at(1_000), MediaItem.fromUri("https://cdn.example/a.mp4"), Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)

        val late = firstTransfers.delivery(Transport(MediaProtocol.HTTP_2, openedConnection = true), spec(), true)
        val secondTransfers = listener.newTransferListener()
        listener.onMediaItemTransition(at(2_000), MediaItem.fromUri("https://cdn.example/b.mp4"), Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        val source = SniffingDataSource(ByteArrayDataSource(byteArrayOf(1, 2)), { false }, secondTransfers::delivery) {}
        val buffer = ByteArray(1)
        now = 2_010L
        source.open(spec(key = "prefetched-key"))
        now = 2_020L
        assertEquals(0, source.read(buffer, 0, 0))
        now = 2_030L
        late()
        now = 2_040L
        assertEquals(1, source.read(buffer, 0, 1))
        now = 2_050L
        assertEquals(1, source.read(buffer, 0, 1))
        source.close()
        listener.onPlaybackStateChanged(at(2_100), Player.STATE_IDLE)

        val second = log.snapshot().last().event
        assertEquals(MediaStartPath.PREFETCH, second.path)
        assertEquals(40L, second.firstByteMs)
        assertNull(second.protocol)
    }

    @Test
    fun `a queued episode keeps the delivery time before handoff separate from the outgoing episode (ADR 0274)`() {
        listener.newTransferListener()
        val deliveredAt = SystemClock.elapsedRealtime()
        listener.onMediaItemTransition(at(deliveredAt), MediaItem.EMPTY, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        val next = listener.queueTransfers()
        next.delivery(Transport(MediaProtocol.HTTP_2, true), spec(), true).invoke()
        listener.onMediaItemTransition(at(deliveredAt + 50, window = 1, current = 1), MediaItem.EMPTY, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        listener.onPlaybackStateChanged(at(deliveredAt + 100), Player.STATE_IDLE)
        assertEquals(listOf(null, -50L), log.snapshot().map { it.event.firstByteMs })
        assertEquals(MediaStartPath.QUEUED, log.snapshot().last().event.path)
    }

    @Test
    fun `a recovered stale error suppresses only its own failure and idle transition without ending the replacement start (ADR 0264)`() {
        listener.onMediaItemTransition(at(1_000), MediaItem.fromUri("https://cdn.example/next.mp4"), Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        player.noteMediaDemand(demandedAtMs = 950L) { MediaDebugRef("bench", "next") }
        val staleError = PlaybackException("stale", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        listener.suppressRecoveredError(staleError)
        listener.onPlayerError(at(1_010), staleError)
        listener.onPlaybackStateChanged(at(1_010), Player.STATE_IDLE)
        listener.onPlaybackStateChanged(at(1_010), Player.STATE_BUFFERING)
        listener.onPlaybackStateChanged(at(1_200), Player.STATE_READY)
        listener.onPlaybackStateChanged(at(1_300), Player.STATE_IDLE)

        val record = log.snapshot().single()
        assertEquals(MediaDebugRef("bench", "next"), record.debug)
        assertNull(record.event.failure)
        assertEquals(250L, record.event.loadedMs)
    }

    @Test
    fun `a follow-up demand without a debug ref keeps the earlier debug ref (ADR 0266)`() {
        listener.onMediaItemTransition(at(1_000), MediaItem.fromUri("https://cdn.example/reused.mp4"), Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        player.noteMediaDemand(debug = { MediaDebugRef("media-bench", "entered-ui") })
        player.noteMediaDemand(demandedAtMs = 980L)
        listener.onRenderedFirstFrame(at(1_070), Any(), 1_070L)
        listener.onPlaybackStateChanged(at(1_100), Player.STATE_IDLE)

        val record = log.snapshot().single()
        assertEquals(MediaDebugRef("media-bench", "entered-ui"), record.debug)
        assertEquals(90L, record.event.firstFrameMs)
    }

    private class Transport(override val mediaProtocol: MediaProtocol?, override val openedConnection: Boolean) : BaseDataSource(true), MediaTransport {
        override fun open(dataSpec: DataSpec) = 0L

        override fun read(buffer: ByteArray, offset: Int, length: Int) = C.RESULT_END_OF_INPUT

        override fun getUri(): Uri? = null

        override fun close() = Unit
    }

    private fun spec(key: String? = null) = DataSpec.Builder().setUri("https://cdn.example/clip.mp4").setKey(key).build()

    private fun at(realtimeMs: Long, pass: Long? = null, window: Int = 0, current: Int = 0): EventTime {
        val period = pass?.let { MediaPeriodId("period$window", it) }
        return EventTime(realtimeMs, ThreeItems, window, period, 0L, ThreeItems, current, period, 0L, 0L)
    }

    private fun load(task: Long, bytes: Long) =
        LoadEventInfo(task, DataSpec(Uri.parse("https://cdn.example/clip.mp4")), Uri.parse("https://cdn.example/clip.mp4"), emptyMap(), 0L, 0L, bytes)

    private fun position() = Player.PositionInfo(null, 0, null, null, 0, 0L, 0L, C.INDEX_UNSET, C.INDEX_UNSET)

    private object ThreeItems : Timeline() {
        override fun getWindowCount() = 3

        override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window = window.set(
            "item$windowIndex", MediaItem.EMPTY, null, C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET,
            false, false, null, 0L, C.TIME_UNSET, windowIndex, windowIndex, 0L,
        )

        override fun getPeriodCount() = 3

        override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period =
            period.set("period$periodIndex", "period$periodIndex", periodIndex, C.TIME_UNSET, 0L)

        override fun getIndexOfPeriod(uid: Any) = (uid as? String)?.removePrefix("period")?.toIntOrNull() ?: C.INDEX_UNSET

        override fun getUidOfPeriod(periodIndex: Int): Any = "period$periodIndex"
    }

    private fun fakePlayer(): Player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { proxy, method, args ->
        when (method.name) {
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args?.firstOrNull()
            "getPlaybackState" -> playerState
            else -> null
        }
    } as Player
}
