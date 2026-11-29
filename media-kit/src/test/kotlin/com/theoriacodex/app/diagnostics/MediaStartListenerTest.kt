@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.diagnostics

import android.app.Application
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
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
    private val listener = MediaStartListener(player, MediaSurface.VIEWER) { surface, demandedAtMs ->
        MediaStart(MediaKind.VIDEO, surface, clock = { 0L }, log = log, trace = RecordingTrace(), demandedAtMs = demandedAtMs)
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
