package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.drawable.Animatable
import android.graphics.drawable.ColorDrawable
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.ImageRef
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = Application::class)
internal class ViewerTurnOfferTest(private val row: Row) {
    internal data class Row(val kind: ViewerMediaKind, val decodedMotion: Boolean?, val pages: Int, val reading: Boolean) {
        val offered get() = (reading || pages > 1) && !(decodedMotion ?: (kind != ViewerMediaKind.IMAGE))
        override fun toString() = "$kind decoded=$decodedMotion pages=$pages reading=$reading"
    }

    @Test fun `tap and TalkBack turns are offered on a still page of a chapter or a multi-page gallery (ADR 0254)`() {
        val image = ImageRef("https://example.test/1.jpg", null, "image/jpeg")
        val post = testPost(full = image, media = List(row.pages) { image })
        val series = ViewerSeries.Reading(GalleryReadingMode.LEFT_TO_RIGHT).takeIf { row.reading }
        val session = ViewerImageSession()
        row.decodedMotion?.let { session.recordDecoded(image, if (it) AnimatedDrawable() else ColorDrawable()) }
        val offered = viewerTurnOffered(viewerTapTurnable(series, row.pages), viewerPlaysMotion(post, 0, row.kind, image, session))
        assertEquals(row.offered, offered)
    }

    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun rows(): List<Row> = buildList {
            for (kind in listOf(ViewerMediaKind.IMAGE, ViewerMediaKind.ANIMATED_WEBP, ViewerMediaKind.VIDEO))
                for (decoded in listOf(null, false, true))
                    for (pages in listOf(1, 2))
                        for (reading in listOf(false, true))
                            if (kind != ViewerMediaKind.VIDEO || decoded == null) add(Row(kind, decoded, pages, reading))
        }
    }
}
