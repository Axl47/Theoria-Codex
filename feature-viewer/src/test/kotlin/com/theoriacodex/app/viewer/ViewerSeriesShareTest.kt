package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerSeriesShareTest {
    @get:Rule val compose = createComposeRule()

    private val shared = mutableListOf<SeriesShareSpot?>()

    @Test fun `live position follows the open episode without anything being saved`() {
        val key = ViewerMediaKey(POST.id, 0)
        val positions = ViewerVideoPositions(ViewerSeries.Watching(startPositionsMs = mapOf(POST.id to 30_000L)))
        assertEquals(30_000L, positions.livePosition(key))
        positions.noteLive(key, 600_000L)
        positions.noteLive(key, 862_000L)
        assertEquals(862_000L, positions.livePosition(key))
        assertEquals(0L, positions.livePosition(ViewerMediaKey(PostId(SourceKey.IWARA, "other"), 0)))
    }

    @Test fun `only a spot past the start is offered`() {
        val reading = ViewerSeries.Reading(GalleryReadingMode.LEFT_TO_RIGHT)
        assertNull(seriesShareSpot(reading, 0, 0L))
        assertEquals(SeriesShareSpot.Page(4), seriesShareSpot(reading, 3, 0L))
        assertNull(seriesShareSpot(ViewerSeries.Watching(), 0, 999L))
        assertEquals(SeriesShareSpot.Position(1_000L), seriesShareSpot(ViewerSeries.Watching(), 0, 1_000L))
    }

    @Test fun `sharing from the start shares the whole entry at once`() {
        show { null }
        compose.onNodeWithContentDescription("Share").performClick()
        assertEquals(listOf<SeriesShareSpot?>(null), shared)
    }

    @Test fun `a later page or a played episode offers the whole entry or that spot`() {
        var spot: SeriesShareSpot? = null
        show { spot }
        listOf(
            Triple(SeriesShareSpot.Page(4), "This chapter", "At page 4"),
            Triple(SeriesShareSpot.Position(862_000L), "This episode", "At 14:22"),
        ).forEach { (offered, whole, at) ->
            spot = offered
            shared.clear()
            pick(whole)
            pick(at)
            assertEquals(listOf(null, offered), shared)
        }
    }

    @Test fun `Look up shows in the chapter and episode sheet only when the picture engine exists`() {
        var looked = 0
        var lookUp by mutableStateOf<(() -> Unit)?>(null)
        compose.setContent { ViewerChapterActions(POST, { null }, null, lookUp, onStartOver = {}) }
        compose.onNodeWithContentDescription("Look up").assertDoesNotExist()
        lookUp = { looked += 1 }
        compose.onNodeWithContentDescription("Look up").performClick()
        assertEquals(1, looked)
    }

    private fun show(spot: () -> SeriesShareSpot?) {
        compose.setContent { ViewerChapterActions(POST, spot, { shared += it }, onStartOver = {}) }
    }

    @Test fun `the timestamp is read when Share is tapped and held while choosing`() {
        val key = ViewerMediaKey(POST.id, 0)
        val watching = ViewerSeries.Watching()
        val positions = ViewerVideoPositions(watching)
        compose.setContent { ViewerChapterActions(POST, { seriesShareSpot(watching, 0, positions.livePosition(key)) }, { shared += it }, onStartOver = {}) }
        positions.noteLive(key, 600_000L)
        positions.noteLive(key, 862_000L)

        compose.onNodeWithContentDescription("Share").performClick()
        positions.noteLive(key, 900_000L)
        compose.onNodeWithText("At 14:22").performClick()

        assertEquals(listOf<SeriesShareSpot?>(SeriesShareSpot.Position(862_000L)), shared)
    }

    private fun pick(label: String) {
        compose.onNodeWithContentDescription("Share").performClick()
        compose.onNodeWithText(label).performClick()
        compose.waitForIdle()
    }

    private companion object {
        val IMAGE = ImageRef(url = null, localPath = null, mime = "image/jpeg")
        val POST = Post(
            id = PostId(SourceKey.IWARA, "chapter"), preview = IMAGE, full = IMAGE, pageUrl = null,
            width = 1000, height = 1000, canonicalTags = emptyList(), rawTags = emptyList(),
            authorName = null, createdAtEpochMs = null,
        )
    }
}
