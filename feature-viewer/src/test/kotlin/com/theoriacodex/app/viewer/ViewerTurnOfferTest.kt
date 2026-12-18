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
    internal data class Row(val kind: ViewerMediaKind, val decodedMotion: Boolean?, val pages: Int, val series: ViewerSeries?) {
        val offered get() = (series is ViewerSeries.Reading || (series == null && pages > 1)) && !(decodedMotion ?: (kind != ViewerMediaKind.IMAGE))
        override fun toString() = "$kind decoded=$decodedMotion pages=$pages series=$series"
    }

    @Test fun `tap and TalkBack turns are offered on a still page of a chapter or a multi-page gallery (ADR 0254)`() {
        val image = ImageRef("https://example.test/1.jpg", null, "image/jpeg")
        val post = testPost(full = image, media = List(row.pages) { image })
        val offered = viewerTurnOffered(viewerTapTurnable(row.series, row.pages), viewerPlaysMotion(post, 0, row.kind, row.decodedMotion))
        assertEquals(row.offered, offered)
    }

    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun rows(): List<Row> = buildList {
            for (kind in listOf(ViewerMediaKind.IMAGE, ViewerMediaKind.ANIMATED_WEBP, ViewerMediaKind.VIDEO))
                for (decoded in listOf(null, false, true))
                    for (pages in listOf(1, 2))
                        for (series in listOf(null, ViewerSeries.Reading(GalleryReadingMode.LEFT_TO_RIGHT), ViewerSeries.Watching()))
                            if (kind != ViewerMediaKind.VIDEO || decoded == null) add(Row(kind, decoded, pages, series))
        }
    }
}
