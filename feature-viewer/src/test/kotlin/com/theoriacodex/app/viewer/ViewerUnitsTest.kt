package com.theoriacodex.app.viewer

import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.app.viewer.state.ViewerMediaState
import com.theoriacodex.app.viewer.state.ViewerPageState
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PageLayout
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerUnitsTest {
    @Test
    fun `a single layout keeps one page per unit whatever the shapes`() {
        assertEquals(listOf(0, 1, 2), leads(viewerUnits(3, PageLayout.SINGLE) { true }))
    }

    @Test
    fun `spreads pair neighbours, leave a page that cannot pair alone and can keep the cover alone`() {
        val wide = setOf(3)
        assertEquals(listOf(0, 2, 3, 4, 6), leads(viewerUnits(7, PageLayout.SPREAD) { it !in wide }))
        assertEquals(listOf(0, 1, 3, 4, 6), leads(viewerUnits(7, PageLayout.SPREAD_COVER_ALONE) { it !in wide }))
    }

    @Test
    fun `equal partitions are equal and an empty chapter has no page before its first`() {
        assertEquals(viewerUnits(3), viewerUnits(3, PageLayout.SPREAD) { false })
        assertNotEquals(viewerUnits(3), viewerUnits(3, PageLayout.SPREAD) { true })
        assertEquals(0, viewerUnits(0).unitOf(-1))
    }

    @Test
    fun `every page belongs to exactly the unit that leads it, and the end sits past the last unit`() {
        val random = Random(858)
        repeat(500) {
            val count = random.nextInt(0, 12)
            val pairable = List(count) { random.nextInt(3) > 0 }
            val units = viewerUnits(count, PageLayout.entries.random(random)) { pairable[it] }
            val covered = (0 until units.count).flatMap { unit ->
                val pages = units.leadOf(unit) until units.leadOf(unit + 1)
                pages.forEach { assertEquals(unit, units.unitOf(it)) }
                if (pages.count() == 2) assertTrue(pages.all(pairable::get))
                pages.toList()
            }
            assertEquals((0 until count).toList(), covered)
            assertEquals(units.count, units.unitOf(count))
            assertEquals(count, units.leadOf(units.count))
        }
    }

    @Test
    fun `a swipe steps over a whole pair and names the page that leads where it lands`() {
        fun image(page: Int) = ImageRef(url = null, localPath = "/missing/pairs-$page.jpg", mime = "image/jpeg")
        val post = Post(
            id = PostId(SourceKey.NHENTAI, "pairs"), preview = image(0), full = null, pageUrl = null, width = 800,
            height = 1_000, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
        )
        val media = List(4) { ViewerMediaState(ViewerMediaKey(post.id, it), image(it), ViewerMediaKind.IMAGE, null) }
        val pages = listOf(ViewerPageState(post, media))
        val units = viewerUnits(4, PageLayout.SPREAD) { true }
        fun from(media: Int, direction: ViewerHorizontalSwipeDirection) =
            swipeTargetFrom(ViewerHorizontalSwipeTarget(0, media), direction, pages, 1, units, ViewerScreenConfig(), null)

        assertEquals(ViewerHorizontalSwipeTarget(0, 2), from(1, ViewerHorizontalSwipeDirection.Next))
        assertEquals(ViewerHorizontalSwipeTarget(0, 0), from(3, ViewerHorizontalSwipeDirection.Previous))
        assertNull(from(3, ViewerHorizontalSwipeDirection.Next))
    }

    private fun leads(units: ViewerUnits) = (0 until units.count).map(units::leadOf)
}
