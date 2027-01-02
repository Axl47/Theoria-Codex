package com.theoriacodex.app.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.theoriacodex.app.ui.backstack.AppScreen
import com.theoriacodex.app.ui.backstack.BackStackEntry
import com.theoriacodex.data.repository.InMemoryStatisticsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CodexVisitCountTest {
    @get:Rule val compose = createComposeRule()
    private val statistics = InMemoryStatisticsRepository()

    @Test fun `coming back to an open Codex is the same visit, and opening it again is another`() {
        var shown by mutableStateOf<BackStackEntry?>(opened())
        compose.setContent { shown?.let { RecordCodexEntryEffect(it, "main", "art", statistics, codexName = "Art") } }
        val first = compose.runOnIdle { shown }

        compose.runOnIdle { shown = null }
        compose.runOnIdle { shown = first }
        compose.waitForIdle()
        assertEquals(1L, visits())

        compose.runOnIdle { shown = opened() }
        compose.waitForIdle()
        assertEquals(2L, visits())
    }

    private fun opened() = BackStackEntry(AppScreen.CodexDetail("art"), below = null)

    private fun visits() = runBlocking { statistics.observeLifetime("main").first().codexEntryCounts["art"] }
}
