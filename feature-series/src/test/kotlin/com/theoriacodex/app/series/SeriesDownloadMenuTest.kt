package com.theoriacodex.app.series

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.theoriacodex.data.repository.ChapterDownload
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SeriesDownloadMenuTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `a download menu opened before the listing closes when a season arrives, so Delete never reaches the whole series (ADR 0256)`() {
        var state by mutableStateOf(SeriesPageState(kind = SeriesKind.ANIME, refreshing = false))
        val deleted = mutableListOf<Set<String>?>()
        compose.setContent { SeriesDownloadMenu(state, { _, _ -> }, { deleted += it }, {}) }

        compose.onNodeWithContentDescription(DOWNLOAD).performClick()
        compose.onNodeWithText("Delete downloads").assertExists()
        val episode = "/s/1\n/e/1"
        state = state.copy(
            downloads = mapOf(episode to ChapterDownload.OnDevice, "/s/2\n/e/1" to ChapterDownload.OnDevice),
            seasons = SeriesSeasons(listOf("Season 2", "Season 1"), "Season 1", setOf(episode)),
        )
        compose.waitForIdle()

        compose.onAllNodesWithText("Delete downloads").assertCountEquals(0)
        assertTrue(deleted.isEmpty())
    }

    @Test
    fun `a followed anime can download its new episodes by itself, as a manga does its chapters (ADR 0298)`() {
        val series = Series(SeriesId(SourceKey.parseOrThrow("custom_aniyomi_7"), "/title/1"), "Title")
        var state by mutableStateOf(SeriesPageState(kind = SeriesKind.ANIME, stored = StoredSeries(series, followed = true)))
        val chosen = mutableListOf<Boolean>()
        compose.setContent { SeriesDownloadMenu(state, { _, _ -> }, {}, { chosen += it }) }

        compose.onNodeWithContentDescription(DOWNLOAD).performClick()
        compose.onNodeWithText("Download new episodes").performClick()
        assertEquals(listOf(true), chosen)

        state = state.copy(kind = SeriesKind.MANGA)
        compose.onNodeWithContentDescription(DOWNLOAD).performClick()
        compose.onNodeWithText("Download new chapters").assertExists()
    }
}
