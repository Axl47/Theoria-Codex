package com.theoriacodex.app.series

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.theoriacodex.app.ui.LaunchContent
import com.theoriacodex.app.ui.LocalLaunchContent
import com.theoriacodex.app.ui.TopLevelDestination
import com.theoriacodex.data.repository.FollowedSeries
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.domain.series.SeriesSource
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w411dp-h914dp-xxhdpi")
class SeriesLaunchContentTest {
    @get:Rule val compose = createComposeRule()

    private var shown by mutableStateOf<Pair<SeriesTabViewModel?, LaunchContent>>(null to LaunchContent())

    private fun render() = compose.setContent {
        val (viewModel, launch) = shown
        key(launch) {
            CompositionLocalProvider(LocalLaunchContent provides launch) {
                MaterialTheme {
                    if (viewModel != null) SeriesTabScreen(viewModel, onOpenSeries = {}, onOpenExtensions = {}, onOpenSettings = {})
                }
            }
        }
    }

    private fun assertDrawn(case: String, viewModel: SeriesTabViewModel, expected: Boolean) {
        val launch = LaunchContent()
        compose.runOnIdle { shown = viewModel to launch }
        compose.runOnIdle { assertEquals(case, if (expected) setOf(TopLevelDestination.Series) else emptySet(), launch.drawn) }
    }

    private fun viewModel(
        view: SeriesView,
        repository: SeriesRepository = StubSeriesRepository(),
        sources: suspend () -> List<SeriesSource>,
    ) = SeriesTabViewModel(repository, sources) { _, _ -> NOTHING_CHECKED }.also { it.chooseView(view) }

    @Test
    fun `browsing and searching count as drawn only once a listing answers (ADR 0213)`() {
        val source = Answering()
        val popular = source.hold("popular")
        val sourcesLoaded = CompletableDeferred<Unit>()
        val viewModel = viewModel(SeriesView.BROWSE) {
            sourcesLoaded.await()
            listOf(source)
        }
        render()
        assertDrawn("sources loading", viewModel, false)

        compose.runOnIdle { sourcesLoaded.complete(Unit) }
        assertDrawn("listing loading", viewModel, false)

        compose.runOnIdle { popular.complete(Unit) }
        assertDrawn("listing", viewModel, true)

        val found = source.hold("fog")
        compose.runOnIdle { viewModel.search("fog") }
        assertDrawn("search waiting", viewModel, false)

        compose.runOnIdle { found.complete(Unit) }
        assertDrawn("search results", viewModel, true)

        val dedicated = source.hold("sea")
        compose.runOnIdle { viewModel.openDedicatedSearch(source.key) }
        compose.runOnIdle { viewModel.searchDedicated("sea") }
        assertDrawn("one source waiting", viewModel, false)

        compose.runOnIdle { dedicated.complete(Unit) }
        assertDrawn("one source results", viewModel, true)
    }

    @Test
    fun `a failed or empty Series view counts as drawn, and unread follows do not (ADR 0213)`() {
        val failing = Answering().apply { failure = IOException("down") }
        val unread = object : SeriesRepository by StubSeriesRepository() {
            override fun observeFollowed() = emptyFlow<List<FollowedSeries>>()
        }
        val cases = listOf(
            Triple("failed listing", viewModel(SeriesView.BROWSE) { listOf(failing) }, true),
            Triple("no extensions", viewModel(SeriesView.BROWSE) { emptyList() }, true),
            Triple("nothing followed", viewModel(SeriesView.FOLLOWING) { emptyList() }, true),
            Triple("follows unread", viewModel(SeriesView.FOLLOWING, unread) { emptyList() }, false),
        )
        render()

        for ((case, viewModel, drawn) in cases) assertDrawn(case, viewModel, drawn)
    }
}
