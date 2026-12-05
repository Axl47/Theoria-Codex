package com.theoriacodex.app.codex

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagIndex
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CodexTagFilterStateTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `a restored Picture Tag selection matches once predictions arrive and stops when they go (ADR 0243)`() {
        val umbrella = testPost(sourcePostId = "1", canonicalTags = listOf("傘"))
        val posts = listOf(umbrella, testPost(sourcePostId = "2", canonicalTags = listOf("sea")))
        val predicted = MutableStateFlow(PredictedTagIndex.Empty)
        val restoration = StateRestorationTester(compose)
        var filter: CodexTagFilter? = null
        var loaded by mutableStateOf<List<Post>?>(null)
        restoration.setContent { filter = rememberCodexTagFilter("library:main", loaded, predicted, sheetRequested = false) {} }
        compose.runOnIdle { checkNotNull(filter).onSelectedChange(listOf("umbrella")) }
        compose.runOnIdle { assertEquals(false, filter?.ready) }
        loaded = posts
        restoration.emulateSavedInstanceStateRestore()
        fun shown(): List<Post>? = filter?.let { current -> current.index?.filter(posts, current.selected) }

        compose.waitUntilSettled(TIMEOUT_MS) { shown() != null }
        compose.runOnIdle {
            assertEquals(listOf("umbrella"), filter?.selected)
            assertEquals(emptyList<Post>(), shown())
        }
        predicted.value = PredictedTagIndex(mapOf(umbrella.id to listOf(PredictedTag("umbrella", 0.9f, PredictedTag.Kind.GENERAL))))
        compose.waitUntilSettled(TIMEOUT_MS) { shown() == listOf(umbrella) }
        predicted.value = PredictedTagIndex.Empty
        compose.waitUntilSettled(TIMEOUT_MS) { shown() == emptyList<Post>() }
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
    }
}
