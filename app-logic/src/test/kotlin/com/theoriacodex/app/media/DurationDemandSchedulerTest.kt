package com.theoriacodex.app.media

import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DurationDemandSchedulerTest {
    @Test
    fun `priority order is deterministic and FIFO within a priority`() {
        val scheduler = DurationDemandScheduler()
        scheduler.submit(demand("background", "3", DurationDemandPriority.BACKGROUND_IDLE))
        scheduler.submit(demand("near-first", "2", DurationDemandPriority.NEAR_VIEWPORT))
        scheduler.submit(demand("visible", "4", DurationDemandPriority.VISIBLE))
        scheduler.submit(demand("near-second", "1", DurationDemandPriority.NEAR_VIEWPORT))
        scheduler.submit(demand("filter", "5", DurationDemandPriority.ACTIVE_FILTER))

        val gate = DurationExecutionGate(lifecycleStarted = true, scrollIdle = true)
        assertEquals("5", scheduler.takeNext(gate)?.key?.postId?.sourcePostId)
        assertEquals("4", scheduler.takeNext(gate)?.key?.postId?.sourcePostId)
        assertEquals("2", scheduler.takeNext(gate)?.key?.postId?.sourcePostId)
        assertEquals("1", scheduler.takeNext(gate)?.key?.postId?.sourcePostId)
        assertEquals("3", scheduler.takeNext(gate)?.key?.postId?.sourcePostId)
        assertNull(scheduler.takeNext(gate))
    }

    @Test
    fun `same fingerprint deduplicates consumers and promotes priority`() {
        val scheduler = DurationDemandScheduler()
        val key = key("shared")
        scheduler.submit(demand("search", key, DurationDemandPriority.BACKGROUND_IDLE))
        scheduler.submit(demand("creator", key, DurationDemandPriority.VISIBLE))
        scheduler.submit(demand("search", key, DurationDemandPriority.ACTIVE_FILTER))

        val work = requireNotNull(
            scheduler.takeNext(DurationExecutionGate(lifecycleStarted = true, scrollIdle = true)),
        )
        assertEquals(DurationDemandPriority.ACTIVE_FILTER, work.priority)
        assertEquals(setOf("creator", "search"), work.demands.mapTo(linkedSetOf(), DurationDemand::identity))
        assertTrue(scheduler.isEmpty())
    }

    @Test
    fun `releasing one consumer preserves shared work and releasing last removes it`() {
        val scheduler = DurationDemandScheduler()
        val shared = key("shared")
        scheduler.submit(demand("search", shared, DurationDemandPriority.VISIBLE))
        scheduler.submit(demand("creator", shared, DurationDemandPriority.NEAR_VIEWPORT))

        scheduler.removeIdentities(setOf("search"))
        assertTrue(scheduler.contains(shared))

        scheduler.removeIdentities(setOf("creator"))
        assertFalse(scheduler.contains(shared))
    }

    @Test
    fun `releasing several consumers at once reports every key that lost one and keeps the rest`() {
        val scheduler = DurationDemandScheduler()
        val shared = key("shared")
        val owned = key("owned")
        val other = key("other")
        scheduler.submit(demand("search", shared, DurationDemandPriority.VISIBLE))
        scheduler.submit(demand("creator", shared, DurationDemandPriority.NEAR_VIEWPORT))
        scheduler.submit(demand("search", owned, DurationDemandPriority.VISIBLE))
        scheduler.submit(demand("viewer", other, DurationDemandPriority.VISIBLE))

        assertEquals(setOf(shared, owned), scheduler.removeIdentities(setOf("search", "creator")))
        assertFalse(scheduler.contains(shared))
        assertFalse(scheduler.contains(owned))
        assertTrue(scheduler.contains(other))
    }

    @Test
    fun `a stronger demand moves a key up and releasing it returns the key to its place (ADR 0068)`() {
        val scheduler = DurationDemandScheduler()
        val idle = DurationExecutionGate(lifecycleStarted = true, scrollIdle = true)
        scheduler.submit(demand("search", "shared", DurationDemandPriority.BACKGROUND_IDLE))
        scheduler.submit(demand("search", "later", DurationDemandPriority.BACKGROUND_IDLE))
        scheduler.submit(demand("search", "visible", DurationDemandPriority.VISIBLE))
        scheduler.submit(demand("filter", "shared", DurationDemandPriority.ACTIVE_FILTER))

        assertEquals(setOf(key("shared")), scheduler.removeIdentities(setOf("filter")))

        val order = generateSequence { scheduler.takeNext(idle)?.key?.postId?.sourcePostId }.toList()
        assertEquals(listOf("visible", "shared", "later"), order)
        assertTrue(scheduler.isEmpty())
    }

    @Test
    fun `a saturated source is passed over for the next one in its lane (ADR 0068)`() {
        val scheduler = DurationDemandScheduler()
        val other = MediaDurationKey(PostId(SourceKey.PIXIV, "other"), "fingerprint-other")
        scheduler.submit(demand("search", "first", DurationDemandPriority.VISIBLE))
        scheduler.submit(demand("search", other, DurationDemandPriority.VISIBLE))

        val next = scheduler.takeNext(DurationExecutionGate(lifecycleStarted = true, scrollIdle = true)) { it == SourceKey.HITOMI }

        assertEquals(other, next?.key)
        assertTrue(scheduler.contains(key("first")))
    }

    @Test
    fun `requeued work keeps its place ahead of later demand`() {
        val scheduler = DurationDemandScheduler()
        val idle = DurationExecutionGate(lifecycleStarted = true, scrollIdle = true)
        val first = demand("filter", "first", DurationDemandPriority.ACTIVE_FILTER)
        scheduler.submit(first)
        scheduler.submit(demand("filter", "second", DurationDemandPriority.ACTIVE_FILTER))
        val taken = requireNotNull(scheduler.takeNext(idle))

        scheduler.submit(first, taken.sequence)

        assertEquals(key("first"), scheduler.takeNext(idle)?.key)
    }

    @Test
    fun `active scrolling pauses everything except an active filter (ADR 0068)`() {
        val scheduler = DurationDemandScheduler()
        scheduler.submit(demand("background", "background", DurationDemandPriority.BACKGROUND_IDLE))
        assertNull(
            scheduler.takeNext(DurationExecutionGate(lifecycleStarted = false, scrollIdle = true)),
        )
        assertNull(
            scheduler.takeNext(DurationExecutionGate(lifecycleStarted = true, scrollIdle = false)),
        )
        scheduler.submit(demand("visible", "visible", DurationDemandPriority.VISIBLE))
        assertNull(
            scheduler.takeNext(DurationExecutionGate(lifecycleStarted = true, scrollIdle = false)),
        )
        scheduler.submit(demand("filter", "filter", DurationDemandPriority.ACTIVE_FILTER))
        assertNull(
            scheduler.takeNext(DurationExecutionGate(lifecycleStarted = false, scrollIdle = false)),
        )
        assertEquals(
            key("filter"),
            scheduler.takeNext(
                DurationExecutionGate(lifecycleStarted = true, scrollIdle = false),
            )?.key,
        )
        assertTrue(scheduler.contains(key("visible")))
        assertTrue(scheduler.contains(key("background")))
    }

    private fun demand(
        identity: String,
        sourcePostId: String,
        priority: DurationDemandPriority,
    ): DurationDemand = demand(identity, key(sourcePostId), priority)

    private fun demand(
        identity: String,
        key: MediaDurationKey,
        priority: DurationDemandPriority,
    ): DurationDemand {
        return DurationDemand(
            identity = identity,
            key = key,
            priority = priority,
        )
    }

    private fun key(sourcePostId: String): MediaDurationKey {
        return MediaDurationKey(
            postId = PostId(SourceKey.HITOMI, sourcePostId),
            mediaFingerprint = "fingerprint-$sourcePostId",
        )
    }
}
