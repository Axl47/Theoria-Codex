package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.theoriacodex.app.ui.navigation.LocalTrailOpener
import com.theoriacodex.app.ui.navigation.TrailOpener
import com.theoriacodex.app.ui.navigation.TrailOutcome
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerTrailSearchActionsTest {
    @get:Rule val compose = createComposeRule()

    private val query = Query(QueryMode.Source(SourceKey.DANBOORU), listOf("aurora"), emptyList(), SortMode.NEWEST, null, null)
    private val root = ViewerCrumb("landscape")
    private val tagged = ViewerCrumb("aurora", "tag:DANBOORU:aurora", CrumbTag("aurora", SourceKey.DANBOORU))
    private val saved = mutableListOf<Query>()
    private val opened = mutableListOf<Query>()
    private var savedNow by mutableStateOf(false)
    private var interactions = 0

    private fun show(crumbs: List<ViewerCrumb>, levelQuery: Query? = query) = compose.setContent {
        CompositionLocalProvider(
            LocalTrailOpener provides TrailOpener { TrailOutcome.Opened },
            LocalTrailSearchActions provides TrailSearchActions({ saved += it; savedNow = true }, { opened += it }, { savedNow }),
        ) {
            ViewerTrailRow(post("p", SourceKey.DANBOORU), emptyList(), ViewerTrail(crumbs, levelQuery, {}), emptySet(), ViewerTrailForks(), { interactions++ })
        }
    }

    @Test
    fun `a one-crumb tag trail shows both buttons and each tap reaches its action (ADR 0248)`() {
        show(listOf(tagged))
        compose.onNodeWithContentDescription("Save search").performClick()
        compose.onNodeWithContentDescription("Open in Search").performClick()

        assertEquals(listOf(query), saved)
        assertEquals(listOf(query), opened)
    }

    @Test
    fun `each button tap resets the Viewer chrome timer like the fork chips (ADR 0248)`() {
        show(listOf(tagged))
        compose.onNodeWithContentDescription("Save search").performClick()
        compose.onNodeWithContentDescription("Open in Search").performClick()

        assertEquals(2, interactions)
    }

    @Test
    fun `a deeper trail shows both buttons too`() {
        show(listOf(root, tagged))
        compose.onNodeWithTag("viewer-trail-save-search").assertExists()
        compose.onNodeWithTag("viewer-trail-open-search").assertExists()
    }

    @Test
    fun `saving flips the bookmark to a disabled Saved`() {
        show(listOf(tagged))
        compose.onNodeWithContentDescription("Save search").assertIsEnabled().performClick()

        compose.onNodeWithContentDescription("Saved").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Save search").assertDoesNotExist()
    }

    @Test
    fun `a trail level without a tag crumb shows neither button`() {
        show(listOf(root))
        compose.onNodeWithTag("viewer-trail-save-search").assertDoesNotExist()
        compose.onNodeWithTag("viewer-trail-open-search").assertDoesNotExist()
    }

    @Test
    fun `a tagged level without a query shows neither button`() {
        show(listOf(root, tagged), levelQuery = null)
        compose.onNodeWithTag("viewer-trail-save-search").assertDoesNotExist()
        compose.onNodeWithTag("viewer-trail-open-search").assertDoesNotExist()
    }
}
