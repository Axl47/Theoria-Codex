package com.theoriacodex.app.ui.routes

import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.theoriacodex.data.repository.InMemorySettingsRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ActiveProfileCoordinationEffectTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `a profile rename leaves the Likes Codex to the rename itself (ADR 0324)`() {
        val settings = InMemorySettingsRepository()
        val changes = mutableListOf<String>()
        composeRule.setContent { ActiveProfileCoordinationEffect(settings) { changes += it.profileId } }
        composeRule.waitForIdle()

        runBlocking { settings.renameRecommendationProfile("profile-main", "Me") }
        composeRule.waitForIdle()
        runBlocking { settings.setActiveProfile("profile-alt") }
        composeRule.waitForIdle()

        assertEquals(listOf("profile-main", "profile-alt"), changes)
    }
}
