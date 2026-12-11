@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoPlaybackInfrastructureTest {
    @Test
    fun `cache key is deterministic order independent and credential isolated`() {
        val location = "https://media.example/protected.mp4"
        val first = videoCacheKey(
            location = location,
            headers = linkedMapOf(
                "Referer" to "https://source.example/",
                "Authorization" to "Bearer secret-a",
            ),
        )
        val reordered = videoCacheKey(
            location = location,
            headers = linkedMapOf(
                "Authorization" to "Bearer secret-a",
                "Referer" to "https://source.example/",
            ),
        )
        val differentCredential = videoCacheKey(
            location = location,
            headers = mapOf(
                "Authorization" to "Bearer secret-b",
                "Referer" to "https://source.example/",
            ),
        )

        assertEquals(first, reordered)
        assertNotEquals(first, differentCredential)
        assertFalse(first.contains("secret-a"))
        assertFalse(first.contains(location))
        assertTrue(first.matches(Regex("theoria-video-v1-[0-9a-f]{64}")))
    }

    @Test
    fun `each concurrent preview player receives fresh load-control state`() {
        val first = VideoLoadControlFactory.create(VideoPlaybackProfile.FEED_PREVIEW)
        val second = VideoLoadControlFactory.create(VideoPlaybackProfile.FEED_PREVIEW)

        assertNotSame(first, second)
    }

    @Test
    fun `a Viewer stream starts on half a second until it stalls, then on one second until prepared again`() {
        val control = VideoLoadControlFactory.create(VideoPlaybackProfile.VIEWER).apply { onPrepared(PlayerId.UNSET) }
        val timeline = SinglePeriodTimeline(90_000_000L, true, false, false, null, MediaItem.EMPTY)
        val period = MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0))
        fun startsWith(bufferedMs: Long, rebuffering: Boolean) = control.shouldStartPlayback(
            LoadControl.Parameters(
                PlayerId.UNSET, timeline, period, 0L, bufferedMs * 1_000L, 1f, true, rebuffering, C.TIME_UNSET, C.TIME_UNSET,
            ),
        )

        assertFalse(startsWith(bufferedMs = 400L, rebuffering = false))
        assertTrue(startsWith(bufferedMs = 500L, rebuffering = false))
        assertFalse(startsWith(bufferedMs = 1_900L, rebuffering = true))
        assertTrue(startsWith(bufferedMs = 2_000L, rebuffering = true))
        assertFalse(startsWith(bufferedMs = 900L, rebuffering = false))
        assertTrue(startsWith(bufferedMs = 1_000L, rebuffering = false))
        control.onPrepared(PlayerId.UNSET)
        assertTrue(startsWith(bufferedMs = 500L, rebuffering = false))
    }

    @Test
    fun `visible leases remain concurrent while returned slots are reused by identity`() {
        var nextResource = 0
        var nowMs = 1_000L
        val pool = ReusableVideoSlotPool<PreviewResource, String>(
            maxIdleResources = 2,
            idleTimeoutMs = 30_000L,
            clock = { nowMs },
            createResource = { PreviewResource(nextResource++) },
        )

        val first = pool.acquire("first")
        val second = pool.acquire("second")

        assertNotSame(first.resource, second.resource)
        assertEquals(2, pool.activeResourceCount)
        assertTrue(pool.recycle(first))
        assertFalse(pool.isActive(first))

        val firstAgain = pool.acquire("first")
        assertSame(first.resource, firstAgain.resource)
        assertFalse(firstAgain.requiresBinding)
        assertTrue(pool.isActive(firstAgain))
        assertFalse(pool.isActive(first))
        assertEquals(2, pool.activeResourceCount)
        assertEquals(2, pool.totalResourceCount)
        assertEquals(null, pool.pollExpired())
    }

    @Test
    fun `late return from a forgotten card cannot recycle a newer visible lease`() {
        val pool = ReusableVideoSlotPool<PreviewResource, String>(
            maxIdleResources = 1,
            idleTimeoutMs = 30_000L,
            clock = { 0L },
            createResource = { PreviewResource(0) },
        )
        val oldCard = pool.acquire("old")
        assertTrue(pool.recycle(oldCard, retainBinding = false))
        val visibleCard = pool.acquire("new")

        assertSame(oldCard.resource, visibleCard.resource)
        assertTrue(visibleCard.requiresBinding)
        assertFalse(pool.recycle(oldCard))
        assertTrue(pool.isActive(visibleCard))
        assertEquals(1, pool.activeResourceCount)
        assertEquals(null, pool.pollExpired())
    }

    @Test
    fun `idle retention bound never caps simultaneous visible players`() {
        var nextResource = 0
        val pool = ReusableVideoSlotPool<PreviewResource, String>(
            maxIdleResources = 2,
            idleTimeoutMs = 30_000L,
            clock = { 0L },
            createResource = { PreviewResource(nextResource++) },
        )

        val visible = List(10) { index -> pool.acquire("visible-$index") }

        assertEquals(10, visible.map { lease -> lease.resource }.distinct().size)
        assertEquals(10, pool.activeResourceCount)
        assertEquals(null, pool.nextCleanupDelayMs())
    }

    @Test
    fun `invalidated slots rebind and idle cleanup releases one resource per poll`() {
        var nextResource = 0
        var nowMs = 0L
        val pool = ReusableVideoSlotPool<PreviewResource, String>(
            maxIdleResources = 1,
            idleTimeoutMs = 30_000L,
            clock = { nowMs },
            createResource = { PreviewResource(nextResource++) },
        )
        val first = pool.acquire("first")
        val second = pool.acquire("second")
        val third = pool.acquire("third")

        assertTrue(pool.recycle(first, retainBinding = false))
        assertTrue(pool.recycle(second))
        assertTrue(pool.recycle(third))
        assertEquals(3, pool.idleResourceCount)
        assertEquals(FEED_PREVIEW_EXCESS_RELEASE_DELAY_MS, pool.nextCleanupDelayMs())

        val releasedFirst = pool.pollExpired()
        assertSame(first.resource, releasedFirst)
        assertEquals(2, pool.idleResourceCount)
        val rebound = pool.acquire("first")
        assertTrue(rebound.requiresBinding)
        assertNotSame(first.resource, rebound.resource)

        assertTrue(pool.recycle(rebound))
        nowMs = 30_000L
        assertTrue(pool.pollExpired() != null)
        assertEquals(1, pool.idleResourceCount)
    }

    @Test
    fun `excess idle bindings cool while visible resources remain active`() {
        var nextResource = 0
        var nowMs = 0L
        val pool = ReusableVideoSlotPool<PreviewResource, String>(
            maxIdleResources = 8,
            idleTimeoutMs = 30_000L,
            clock = { nowMs },
            createResource = { PreviewResource(nextResource++) },
        )
        val first = pool.acquire("first")
        val second = pool.acquire("second")
        val third = pool.acquire("third")
        val visible = pool.acquire("visible")

        assertTrue(pool.recycle(first))
        assertTrue(pool.recycle(second))
        assertTrue(pool.recycle(third))
        assertEquals(1, pool.activeResourceCount)
        assertEquals(750L, pool.nextBindingClearDelayMs(2, 750L))
        assertEquals(null, pool.pollIdleBindingToClear(2, 750L))

        nowMs = 750L
        assertSame(first.resource, pool.pollIdleBindingToClear(2, 750L))
        assertEquals(null, pool.nextBindingClearDelayMs(2, 750L))
        val rebound = pool.acquire("first")
        assertSame(first.resource, rebound.resource)
        assertTrue(rebound.requiresBinding)
        assertEquals(2, pool.activeResourceCount)
        assertNotSame(visible.resource, rebound.resource)
    }

    @Test
    fun `a pool that keeps excess players while one plays releases none until it stops (ADR 0119)`() {
        var nextResource = 0
        val pool = ReusableVideoSlotPool<PreviewResource, String>(
            maxIdleResources = 1,
            idleTimeoutMs = 30_000L,
            clock = { 0L },
            createResource = { PreviewResource(nextResource++) },
        )
        val returned = List(2) { index -> pool.acquire("returned-$index") }
        val playing = pool.acquire("playing")
        returned.forEach { lease -> assertTrue(pool.recycle(lease)) }

        assertEquals(listOf(null, null), listOf(pool.nextCleanupDelayMs(), pool.pollExpired()))
        assertTrue(pool.recycle(playing))
        assertSame(returned[0].resource, pool.pollExpired())
    }

    @Test
    fun `idle players past the idle bound are released while other players stay active, and only those (ADR 0119)`() {
        var nextResource = 0
        var nowMs = 0L
        val pool = ReusableVideoSlotPool<PreviewResource, String>(
            maxIdleResources = 2,
            idleTimeoutMs = 30_000L,
            clock = { nowMs },
            releasesExcessWhileActive = true,
            createResource = { PreviewResource(nextResource++) },
        )
        val scrolledPast = List(4) { index -> pool.acquire("scrolled-$index") }
        val visible = List(3) { index -> pool.acquire("visible-$index") }
        scrolledPast.forEach { lease -> assertTrue(pool.recycle(lease)) }

        assertEquals(FEED_PREVIEW_EXCESS_RELEASE_DELAY_MS, pool.nextCleanupDelayMs())
        assertSame(scrolledPast[0].resource, pool.pollExpired())
        assertSame(scrolledPast[1].resource, pool.pollExpired())
        assertEquals(null, pool.pollExpired())
        assertEquals(2, pool.idleResourceCount)
        assertEquals(null, pool.nextCleanupDelayMs())

        nowMs = 30_000L
        assertEquals(null, pool.pollExpired())
        assertTrue(visible.all(pool::isActive))
        assertEquals(3, pool.activeResourceCount)
    }

    @Test
    fun `a pool preferring warm reuse picks the oldest warm slot ahead of cooled ones while still releasing oldest first (ADR 0264)`() {
        var nextResource = 0
        var nowMs = 0L
        val pool = ReusableVideoSlotPool<PreviewResource, String>(
            maxIdleResources = 3,
            idleTimeoutMs = 30_000L,
            clock = { nowMs },
            releasesExcessWhileActive = true,
            preferWarmReuse = true,
            createResource = { PreviewResource(nextResource++) },
        )
        val cooledA = pool.acquire("a")
        val cooledB = pool.acquire("b")
        val warmC = pool.acquire("c")
        val warmD = pool.acquire("d")
        val visible = pool.acquire("visible")
        assertTrue(pool.recycle(cooledA, retainBinding = false))
        assertTrue(pool.recycle(cooledB, retainBinding = false))
        assertTrue(pool.recycle(warmC, retainBinding = true))
        assertTrue(pool.recycle(warmD, retainBinding = true))

        val reusedFirst = pool.acquire("e")
        assertSame(warmC.resource, reusedFirst.resource)
        assertTrue(reusedFirst.requiresBinding)

        val reusedSecond = pool.acquire("f")
        assertSame(warmD.resource, reusedSecond.resource)
        assertTrue(reusedSecond.requiresBinding)

        val reusedCooled = pool.acquire("g")
        assertSame(cooledA.resource, reusedCooled.resource)
        assertTrue(reusedCooled.requiresBinding)

        assertTrue(pool.recycle(reusedFirst, retainBinding = true))
        assertTrue(pool.recycle(reusedSecond, retainBinding = true))
        assertTrue(pool.recycle(reusedCooled, retainBinding = true))
        assertSame(cooledB.resource, pool.pollExpired())
        assertTrue(pool.isActive(visible))
    }

    private data class PreviewResource(val id: Int)
}
