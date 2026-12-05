package com.theoriacodex.app.viewer

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerScrubPreviewTest {
    @Test fun `frames follow the media's shape`() {
        listOf(16f / 9f, 9f / 16f).forEach { ratio ->
            val frame = viewerScrubFrameSize(ratio)
            assertEquals(ratio, frame.width.value / frame.height.value, 0.01f)
        }
    }

    @Test fun `extreme and unknown shapes stay visible`() {
        val wide = viewerScrubFrameSize(10f)
        val tall = viewerScrubFrameSize(0.1f)
        assertTrue(wide.height > wide.width / 10f)
        assertTrue(tall.width > tall.height / 10f)
        assertEquals(viewerScrubFrameSize(16f / 9f).width, wide.width)
        assertEquals(viewerScrubFrameSize(9f / 16f).height, tall.height)
        assertEquals(viewerScrubFrameSize(16f / 9f), viewerScrubFrameSize(null))
    }

    @Test fun `a drag's first target is extracted at once, later ones once the finger rests`() = runTest {
        val targets = MutableStateFlow(1_000L)
        val extracted = mutableListOf<Long>()
        val published = mutableListOf<Long>()
        val drag = launch { followScrubTargets(targets, { it.also(extracted::add) }) { target, _ -> published += target } }

        runCurrent()
        assertEquals(listOf(1_000L), published)
        targets.value = 2_000L
        advanceTimeBy(SCRUB_FRAME_SETTLE_MS / 2)
        targets.value = 3_000L
        advanceTimeBy(SCRUB_FRAME_SETTLE_MS)
        assertEquals(listOf(1_000L), extracted)
        advanceTimeBy(SCRUB_FRAME_SETTLE_MS)
        assertEquals(listOf(1_000L, 3_000L), extracted)
        assertEquals(listOf(1_000L, 3_000L), published)
        drag.cancel()
    }
}
