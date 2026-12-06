package com.theoriacodex.app.viewer

import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.app.viewer.state.ViewerMediaState
import com.theoriacodex.app.viewer.state.ViewerPageState
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.ImageRef
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
internal class ViewerTurnOfferTest(private val row: Row) {
    internal data class Row(val kind: ViewerMediaKind, val resolved: Int, val decodedMotion: Boolean, val reading: Boolean) {
        val offered get() = (reading || resolved >= 2) && kind == ViewerMediaKind.IMAGE && !decodedMotion
        override fun toString() = "$kind resolved=$resolved decoded=$decodedMotion reading=$reading"
    }

    @Test fun `a page offers tap and TalkBack turns only when it has several pages and its media stands still (ADR 0254)`() {
        val image = ImageRef("https://example.test/1.jpg", null, "image/jpeg")
        val post = testPost(full = image, media = listOf(image)).copy(mediaCount = 5)
        val page = ViewerPageState(post, List(row.resolved) { ViewerMediaState(ViewerMediaKey(post.id, it), image, ViewerMediaKind.IMAGE, null) })
        val series = ViewerSeries.Reading(GalleryReadingMode.LEFT_TO_RIGHT).takeIf { row.reading }
        val session = ViewerImageSession().apply { if (row.decodedMotion) decodedMotion += image }
        val offered = viewerTurnOffered(viewerTapTurnable(page, series), viewerPlaysMotion(post, 0, row.kind, image, session))
        assertEquals(row.offered, offered)
    }

    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun rows(): List<Row> = buildList {
            for (kind in listOf(ViewerMediaKind.IMAGE, ViewerMediaKind.ANIMATED_WEBP, ViewerMediaKind.VIDEO))
                for (resolved in 0..3)
                    for (decoded in listOf(false, true))
                        for (reading in listOf(false, true)) add(Row(kind, resolved, decoded, reading))
        }
    }
}
