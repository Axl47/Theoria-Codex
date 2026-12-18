package com.theoriacodex.app.series

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToKey
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w411dp-h914dp-xxhdpi")
class SeriesPageRestoreTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun aRebuiltPageReturnsToItsScrollPositionOnceItsSeriesLoads() {
        val before = pageHarness(chapterCount = 60)
        val loaded = MutableStateFlow(false)
        val slow = object : SeriesRepository by before.repository {
            override fun observeSeries(id: SeriesId) = combine(loaded.filter { it }, before.repository.observeSeries(id)) { _, stored -> stored }
        }
        val rebuilt = SeriesPageViewModel(SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/series/1"), slow, loadSources = { emptyList() }, ioDispatcher = Dispatchers.Unconfined)
        var page = before.page
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MaterialTheme {
                SeriesPageScreen(page, onBack = {}, onOpenEntry = {}, onOpenExtensions = {}, switchSource = before.switchSource, onOpenSeries = {}, onSwitched = {})
            }
        }
        compose.onNode(hasScrollToKeyAction()).performScrollToKey("/c/30")
        compose.onNodeWithText("Chapter 30").assertIsDisplayed()

        page = rebuilt
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        loaded.value = true
        compose.waitForIdle()

        compose.onNodeWithText("Chapter 30").assertIsDisplayed()
        compose.onNodeWithTag(HERO_COVER_TAG).assertDoesNotExist()
    }
}
