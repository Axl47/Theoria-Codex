package com.theoriacodex.app.viewer

import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.app.viewer.state.ViewerMediaState
import com.theoriacodex.app.viewer.state.ViewerPageState
import com.theoriacodex.app.viewer.state.ViewerResolutionState
import com.theoriacodex.app.viewer.state.ViewerResolutionStatus
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.ImageRef
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
internal class ViewerTurnOfferTest(private val row: Row) {
    internal data class Row(
        val kind: ViewerMediaKind,
        val declared: Int?,
        val resolved: Int,
        val resolving: Boolean,
        val decodedMotion: Boolean,
        val reading: Boolean,
    ) {
        val turnable get() = reading || resolved >= 2 || (resolving && declared != null && declared >= 2 && declared > resolved)
        val still get() = kind == ViewerMediaKind.IMAGE && !decodedMotion
        override fun toString() = "$kind declared=$declared resolved=$resolved resolving=$resolving decoded=$decodedMotion reading=$reading"
    }

    @Test fun `a page offers tap and TalkBack turns only when it has several pages and its media stands still (ADR 0254)`() {
        val image = ImageRef("https://example.test/1.jpg", null, "image/jpeg")
        val post = testPost(full = image, media = listOf(image))
        val page = ViewerPageState(
            post.copy(mediaCount = row.declared, galleryLengthUnknown = row.declared == null),
            List(row.resolved) { ViewerMediaState(ViewerMediaKey(post.id, it), image, ViewerMediaKind.IMAGE, null) },
            resolution = ViewerResolutionState(if (row.resolving) ViewerResolutionStatus.RESOLVING else ViewerResolutionStatus.RESOLVED),
        )
        val series = ViewerSeries.Reading(GalleryReadingMode.LEFT_TO_RIGHT).takeIf { row.reading }
        val session = ViewerImageSession().apply { if (row.decodedMotion) decodedMotion += image }
        val offered = viewerTurnOffered(viewerTapTurnable(page, series), viewerPlaysMotion(post, 0, row.kind, image, session))
        assertEquals(row.turnable && row.still, offered)
    }

    @Test fun `a decoded animation counts as motion for a media its kind calls still (ADR 0254)`() {
        val image = ImageRef("https://example.test/1.jpg", null, "image/jpeg")
        val session = ViewerImageSession()
        assertEquals(false, session.moves(ViewerMediaKind.IMAGE, image))
        session.decodedMotion += image
        assertEquals(true, session.moves(ViewerMediaKind.IMAGE, image))
    }

    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun rows(): List<Row> = buildList {
            for (kind in listOf(ViewerMediaKind.IMAGE, ViewerMediaKind.ANIMATED_WEBP, ViewerMediaKind.VIDEO))
                for (declared in listOf(null, 1, 3))
                    for (resolved in listOf(0, 1, 2))
                        for (resolving in listOf(true, false))
                            for (decoded in listOf(false, true))
                                for (reading in listOf(false, true)) add(Row(kind, declared, resolved, resolving, decoded, reading))
        }
    }
}
