@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import com.theoriacodex.app.diagnostics.MediaDebugRef
import com.theoriacodex.app.diagnostics.MediaKind
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStartListener
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimingEvent
import com.theoriacodex.app.diagnostics.MediaTimingLog
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerResolutionStatus
import com.theoriacodex.domain.model.SourceKey
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerMediaDemandTest {
    @get:Rule val compose = createComposeRule()
    private var now = 0L
    private val demand = ViewerMediaDemand { now }
    private val log = MediaTimingLog()
    private val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { proxy, method, args ->
        when (method.name) {
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args?.firstOrNull()
            else -> null
        }
    } as Player
    private val listener = MediaStartListener(player, MediaSurface.VIEWER) { surface, demandedAtMs ->
        MediaStart(MediaKind.VIDEO, surface, clock = { now }, log = log, trace = NoMediaTrace, demandedAtMs = demandedAtMs)
    }
    private val remote = VideoPlaybackRequest("https://cdn.test/stream.m3u8", emptyMap(), mime = "application/x-mpegURL")

    @Test fun `a stand-in resolved inside its hold is timed from the page's demand and reports the resolution (ADR 0227, 0229)`() {
        demand.observe(active = true, preloading = false, ViewerResolutionStatus.RESOLVING)
        now = 300L; demand.observe(active = true, preloading = false, ViewerResolutionStatus.RESOLVED)

        val event = bind(MediaKind.VIDEO, firstFrameAtMs = 700L)

        assertEquals(listOf(300L, 700L), listOf(event.resolveMs, event.firstFrameMs))
    }

    @Test fun `a stand-in that outlasts its hold and its replacement both include the wait, and only the replacement reports the resolution (ADR 0227, 0229)`() {
        demand.observe(active = true, preloading = false, ViewerResolutionStatus.RESOLVING)
        now = STAND_IN_CLIP_HOLD_MS
        val clip = bind(MediaKind.VIDEO, firstFrameAtMs = 600L)
        now = 900L; demand.observe(active = true, preloading = false, ViewerResolutionStatus.RESOLVED)
        val full = bind(MediaKind.VIDEO, firstFrameAtMs = 1_300L)
        now = 5_000L
        val retry = bind(MediaKind.VIDEO, firstFrameAtMs = 5_200L)

        assertEquals(listOf(null to 600L, 900L to 1_300L, null to 200L), listOf(clip, full, retry).map { it.resolveMs to it.firstFrameMs })
    }

    @Test fun `a page that binds only once shown is timed from when it was shown, not from its preload, and an episode is recorded as one (ADR 0227)`() {
        demand.observe(active = false, preloading = true, ViewerResolutionStatus.NOT_REQUIRED)
        now = 4_000L; demand.observe(active = true, preloading = false, ViewerResolutionStatus.NOT_REQUIRED)

        val event = bind(MediaKind.EPISODE, firstFrameAtMs = 4_600L)

        assertEquals(MediaKind.EPISODE to 600L, event.kind to event.firstFrameMs)
    }

    @Test fun `the binding that appears when the page resolves claims that resolution and the first composition's demand (ADR 0227)`() {
        val resolution = mutableStateOf(ViewerResolutionStatus.RESOLVING)
        val claims = mutableListOf<ViewerDemandMoment?>()
        compose.setContent {
            val page = rememberViewerMediaDemand(ViewerMediaKey(testPost(SourceKey.RULE34VIDEO, "kvs").id, 0), true, false, resolution.value)
            if (!resolution.value.pending) DisposableEffect(page) {
                claims += page.claim(readsAheadFreely = false)
                onDispose {}
            }
        }

        compose.runOnIdle { resolution.value = ViewerResolutionStatus.RESOLVED }

        compose.runOnIdle { assertEquals(listOf(true to true), claims.map { (it != null) to (it?.resolvedAtMs != null) }) }
    }

    private fun bind(kind: MediaKind, firstFrameAtMs: Long): MediaTimingEvent {
        listener.onMediaItemTransition(at(now), MediaItem.fromUri(remote.location), Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        ViewerVideoTiming(demand, episode = kind == MediaKind.EPISODE) { MediaDebugRef("test") }.noteAcquired(player, remote)
        listener.onRenderedFirstFrame(at(firstFrameAtMs), Any(), 0L)
        listener.onPlaybackStateChanged(at(firstFrameAtMs + 1), Player.STATE_IDLE)
        return log.snapshot().last().event
    }

    private fun at(realtimeMs: Long) = EventTime(realtimeMs, Timeline.EMPTY, 0, null, 0L, Timeline.EMPTY, 0, null, 0L, 0L)
}
