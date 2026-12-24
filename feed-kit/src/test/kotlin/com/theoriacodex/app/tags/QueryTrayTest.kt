package com.theoriacodex.app.tags

import android.app.Application
import android.content.res.Configuration
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SearchTermGroup
import com.theoriacodex.domain.model.SortMode
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w800dp-h360dp-land")
class QueryTrayTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `in landscape the tray starts folded to its terms beside Search, and unfolds to edit groups`() {
        var searched = false
        val query = Query(QueryMode.Unified, listOf(SearchTermGroup(listOf(SearchTerm("rain"), SearchTerm("neon")))), emptyList(), SortMode.NEWEST, null)
        compose.setContent {
            MaterialTheme {
                QueryTray("Your search", "Tap a tag to start a search.", query, targetGroup = null, onTargetGroup = {}, onSearch = { searched = true })
            }
        }
        compose.onNodeWithText("rain", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Your search").assertDoesNotExist()
        compose.onNodeWithText("+ or").assertDoesNotExist()
        compose.onNodeWithText("Search").performClick()
        compose.runOnIdle { assertTrue(searched) }
        compose.onNodeWithText("rain", substring = true).performClick()
        compose.onNodeWithText("Your search").assertExists()
        compose.onNodeWithText("+ or").assertExists()
    }

    @Test fun `turning the phone sideways folds an open tray, and turning it back leaves it as it was`() {
        val query = Query(QueryMode.Unified, listOf(SearchTermGroup(listOf(SearchTerm("rain")))), emptyList(), SortMode.NEWEST, null)
        val orientation = mutableIntStateOf(Configuration.ORIENTATION_PORTRAIT)
        compose.setContent {
            val turned = Configuration(LocalConfiguration.current).apply { this.orientation = orientation.intValue }
            CompositionLocalProvider(LocalConfiguration provides turned) {
                MaterialTheme { QueryTray("Your search", "Tap a tag to start a search.", query, targetGroup = null, onTargetGroup = {}, onSearch = {}) }
            }
        }
        compose.onNodeWithText("Your search").assertExists()
        compose.runOnIdle { orientation.intValue = Configuration.ORIENTATION_LANDSCAPE }
        compose.onNodeWithText("Your search").assertDoesNotExist()
        compose.runOnIdle { orientation.intValue = Configuration.ORIENTATION_PORTRAIT }
        compose.onNodeWithText("Your search").assertExists()
        compose.onNodeWithText("Your search").performClick()
        compose.runOnIdle { orientation.intValue = Configuration.ORIENTATION_LANDSCAPE }
        compose.runOnIdle { orientation.intValue = Configuration.ORIENTATION_PORTRAIT }
        compose.onNodeWithText("Your search").assertDoesNotExist()
    }
}
