package com.theoriacodex.app.viewer

import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.ImageRef
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
internal class ViewerTurnOfferTest(private val row: Row) {
    internal data class Row(val kind: ViewerMediaKind, val decodedMotion: Boolean, val reading: Boolean) {
        val offered get() = reading && kind == ViewerMediaKind.IMAGE && !decodedMotion
        override fun toString() = "$kind decoded=$decodedMotion reading=$reading"
    }

    @Test fun `only a still Series chapter page offers tap and TalkBack turns (ADR 0254)`() {
        val image = ImageRef("https://example.test/1.jpg", null, "image/jpeg")
        val post = testPost(full = image, media = listOf(image, image))
        val series = ViewerSeries.Reading(GalleryReadingMode.LEFT_TO_RIGHT).takeIf { row.reading }
        val session = ViewerImageSession().apply { if (row.decodedMotion) decodedMotion += image }
        val offered = viewerTurnOffered(viewerTapTurnable(series), viewerPlaysMotion(post, 0, row.kind, image, session))
        assertEquals(row.offered, offered)
    }

    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun rows(): List<Row> = buildList {
            for (kind in listOf(ViewerMediaKind.IMAGE, ViewerMediaKind.ANIMATED_WEBP, ViewerMediaKind.VIDEO))
                for (decoded in listOf(false, true))
                    for (reading in listOf(false, true)) add(Row(kind, decoded, reading))
        }
    }
}
