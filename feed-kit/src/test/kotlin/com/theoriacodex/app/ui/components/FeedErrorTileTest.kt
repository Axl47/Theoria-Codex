package com.theoriacodex.app.ui.components

import android.app.Application
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher.Companion.expectValue
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FeedErrorTileTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `a feed error is announced politely when it appears`() {
        compose.setContent { FeedErrorTile("Couldn't load posts", onRetry = {}) }

        compose.onNode(expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite) and hasAnyDescendant(hasText("Couldn't load posts")))
            .assertExists()
    }
}
