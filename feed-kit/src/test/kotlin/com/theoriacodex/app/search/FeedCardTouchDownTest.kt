package com.theoriacodex.app.search

import android.app.Application
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.model.Post
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FeedCardTouchDownTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `a card in a scrolling feed is pressed while the finger is still down, and its click still opens it (ADR 0229)`() {
        val post = testPost(sourcePostId = "card")
        val pressed = mutableListOf<Post>()
        var opened = 0
        compose.setContent {
            CompositionLocalProvider(LocalFeedCardPress provides { pressed += it }) {
                LazyColumn {
                    item {
                        Box(Modifier.fillMaxWidth().height(200.dp).testTag("card").then(rememberFeedCardTouchDown(post)).clickable { opened++ })
                    }
                }
            }
        }

        compose.onNodeWithTag("card").performTouchInput { down(center) }
        compose.waitForIdle()
        assertEquals(listOf(post), pressed)
        assertEquals(0, opened)

        compose.onNodeWithTag("card").performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(1, opened)
    }
}
