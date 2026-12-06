package com.theoriacodex.app.viewer

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.theoriacodex.domain.model.GalleryReadingMode
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
internal class ViewerTapZonesTest(private val row: Row) {
    internal data class Row(
        val name: String,
        val x: Float,
        val y: Float = 400f,
        val size: IntSize = PORTRAIT,
        val travel: Float = 0f,
        val chromeVisible: Boolean = false,
        val insetLeft: Float = 0f,
        val insetRight: Float = 0f,
        val reservedBottom: Float = 0f,
        val zoomed: Boolean = false,
        val turnable: Boolean = true,
        val vertical: Boolean = false,
        val leftToRight: ViewerTapAction,
        val rightToLeft: ViewerTapAction,
    ) {
        override fun toString() = name
    }

    @Test fun `a tap lands on the action its row of the gesture table names, in both reading directions (ADR 0254)`() {
        assertEquals("left to right", row.leftToRight, action(row, GalleryReadingMode.LEFT_TO_RIGHT))
        assertEquals("right to left", row.rightToLeft, action(row, GalleryReadingMode.RIGHT_TO_LEFT))
    }

    private fun action(row: Row, mode: GalleryReadingMode) = viewerTapAction(
        press = ViewerTapPress(Offset(row.x, row.y), row.travel, row.chromeVisible, row.insetLeft, row.insetRight),
        size = row.size, touchSlop = SLOP, reservedBottom = row.reservedBottom, zoomed = row.zoomed, turnable = row.turnable,
        mode = if (row.vertical) GalleryReadingMode.VERTICAL else mode,
    )

    companion object {
        private val PORTRAIT = IntSize(400, 800)
        private val LANDSCAPE = IntSize(800, 400)
        private const val SLOP = 8f
        private val toggle = ViewerTapAction.ToggleChrome
        private val previous = ViewerTapAction.Previous
        private val next = ViewerTapAction.Next

        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun rows() = listOf(
            Row("left edge", 40f, leftToRight = previous, rightToLeft = next),
            Row("right edge", 360f, leftToRight = next, rightToLeft = previous),
            Row("centre", 200f, leftToRight = toggle, rightToLeft = toggle),
            Row("landscape left edge", 100f, size = LANDSCAPE, leftToRight = previous, rightToLeft = next),
            Row("landscape right edge", 700f, size = LANDSCAPE, leftToRight = next, rightToLeft = previous),
            Row("landscape centre where portrait would turn", 200f, size = LANDSCAPE, leftToRight = toggle, rightToLeft = toggle),
            Row("chrome shown, left edge", 40f, chromeVisible = true, leftToRight = toggle, rightToLeft = toggle),
            Row("chrome shown, right edge", 360f, chromeVisible = true, leftToRight = toggle, rightToLeft = toggle),
            Row("zoomed, right edge", 360f, zoomed = true, leftToRight = toggle, rightToLeft = toggle),
            Row("video or animated page, right edge", 360f, turnable = false, leftToRight = toggle, rightToLeft = toggle),
            Row("vertical mode, right edge", 360f, vertical = true, leftToRight = toggle, rightToLeft = toggle),
            Row("diagonal flick at the edge", 360f, travel = 30f, leftToRight = toggle, rightToLeft = toggle),
            Row("travel just under slop", 360f, travel = 7.9f, leftToRight = next, rightToLeft = previous),
            Row("second finger down", 360f, travel = Float.POSITIVE_INFINITY, leftToRight = toggle, rightToLeft = toggle),
            Row("inside the left back-gesture inset", 20f, insetLeft = 30f, leftToRight = toggle, rightToLeft = toggle),
            Row("inside the right back-gesture inset", 380f, insetRight = 30f, leftToRight = toggle, rightToLeft = toggle),
            Row("just outside the back-gesture inset", 40f, insetLeft = 30f, leftToRight = previous, rightToLeft = next),
            Row("reserved bottom area", 360f, y = 780f, reservedBottom = 100f, leftToRight = toggle, rightToLeft = toggle),
        )
    }
}

class ViewerConfirmedTapTest {
    private val size = IntSize(400, 800)
    private val press = ViewerTapPress(Offset(360f, 400f), 0f, chromeVisible = false, backInsetLeft = 0f, backInsetRight = 0f)

    private fun confirm(press: ViewerTapPress?, at: Offset = Offset(360f, 400f), chromeNow: Boolean = false) =
        viewerConfirmedTap(press, at, size, 8f, zoomed = false, turnable = true, mode = GalleryReadingMode.LEFT_TO_RIGHT, chromeVisibleNow = chromeNow)

    @Test fun `a press that is not the confirmed tap only toggles the chrome (ADR 0254)`() {
        assertEquals(ViewerTapAction.Next, confirm(press))
        assertEquals(ViewerTapAction.ToggleChrome, confirm(press, at = Offset(40f, 400f)))
        assertEquals(ViewerTapAction.ToggleChrome, confirm(null))
    }

    @Test fun `a press that began with the chrome shown never shows it again (ADR 0254)`() {
        val shown = press.copy(chromeVisible = true)
        assertEquals(ViewerTapAction.ToggleChrome, confirm(shown, chromeNow = true))
        assertEquals(null, confirm(shown, chromeNow = false))
    }

    @Test fun `a feed gallery gets tap zones only with two or more declared or resolved pages, a series always (ADR 0254)`() {
        val image = com.theoriacodex.domain.model.ImageRef("https://example.test/1.jpg", null, "image/jpeg")
        val post = com.theoriacodex.app.testing.testPost(full = image, media = listOf(image))
        fun page(media: Int, declared: Int?) = com.theoriacodex.app.viewer.state.ViewerPageState(
            post.copy(mediaCount = declared, galleryLengthUnknown = declared == null), List(media) { com.theoriacodex.app.viewer.state.ViewerMediaState(
                com.theoriacodex.app.viewer.state.ViewerMediaKey(post.id, it), image, com.theoriacodex.app.viewer.state.ViewerMediaKind.IMAGE, null,
            ) },
        )
        val reading = ViewerSeries.Reading(GalleryReadingMode.LEFT_TO_RIGHT)
        org.junit.Assert.assertFalse(viewerTapTurnable(page(1, null), null))
        org.junit.Assert.assertFalse(viewerTapTurnable(page(1, 1), null))
        org.junit.Assert.assertTrue(viewerTapTurnable(page(1, 3), null))
        org.junit.Assert.assertTrue(viewerTapTurnable(page(2, null), null))
        org.junit.Assert.assertTrue(viewerTapTurnable(page(1, null), reading))
    }
}
