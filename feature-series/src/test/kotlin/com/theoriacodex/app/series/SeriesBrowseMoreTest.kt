package com.theoriacodex.app.series

import android.app.Application
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SeriesBrowseMoreTest {
    @get:Rule val compose = createComposeRule()
    private val source = SourceKey.parseOrThrow("custom_mihon_1")
    private val grid = LazyGridState()
    private var asked = 0

    @Test fun `the next page is asked for a few rows before the end of the list`() {
        show(SeriesListing.Loaded(series(60), nextPage = 2))
        assertEquals(0, asked)

        scrollTo(48)

        assertEquals(1, asked)
        assertTrue("The list must not have ended yet", grid.layoutInfo.visibleItemsInfo.last().index < 59)
    }

    @Test fun `a page that failed waits for Retry`() {
        show(SeriesListing.Loaded(series(60), nextPage = 2, moreFailed = true))

        scrollTo(48)

        assertEquals(0, asked)
    }

    private fun show(listing: SeriesListing) = compose.setContent {
        MaterialTheme {
            LazyVerticalGrid(GridCells.Fixed(3), Modifier.size(300.dp, 200.dp), grid) {
                browseListing(SeriesSourceListing(source, "Source", listing), emptySet(), onRetry = {}, onMore = { asked++ }, open = {})
            }
        }
    }

    private fun scrollTo(index: Int) {
        compose.runOnIdle { runBlocking { grid.scrollToItem(index) } }
        compose.waitForIdle()
    }

    private fun series(count: Int) = List(count) { Series(SeriesId(source, "/$it"), "Series $it") }
}
