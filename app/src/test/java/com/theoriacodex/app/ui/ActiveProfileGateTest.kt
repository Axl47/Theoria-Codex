package com.theoriacodex.app.ui

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.RecommendationProfile
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ActiveProfileGateTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `Library search waits for stored settings, stays for its own profile and leaves when another becomes active (ADR 0243)`() {
        val profiles = listOf(RecommendationProfile("main", "Main"), RecommendationProfile("second", "Second"))
        val settings = MutableSharedFlow<AppSettings>(replay = 1)
        var leaves = 0
        compose.setContent { ActiveProfileGate(settings, "second", onLeave = { leaves++ }) { Text("Library") } }

        compose.onNodeWithText("Library").assertDoesNotExist()
        settings.tryEmit(AppSettings(recommendationProfiles = profiles, activeProfileId = "second"))
        compose.onNodeWithText("Library").assertExists()
        compose.runOnIdle { assertEquals(0, leaves) }

        settings.tryEmit(AppSettings(recommendationProfiles = profiles, activeProfileId = "main"))
        compose.onNodeWithText("Library").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, leaves) }
    }
}
