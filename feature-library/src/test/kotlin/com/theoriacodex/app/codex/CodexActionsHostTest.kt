package com.theoriacodex.app.codex

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.theoriacodex.domain.model.Codex
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CodexActionsHostTest {
    @get:Rule val compose = createComposeRule()
    private var dismissals = 0

    @Test fun `the host stays for a sheet its menu opens and closes with it`() {
        show("a")
        compose.onNodeWithText("Rename").performClick()
        compose.onNodeWithText("Rename Codex").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, dismissals) }

        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(1, dismissals) }
    }

    @Test fun `the host closes at once for a Codex that is gone`() {
        show("gone")
        compose.runOnIdle { assertEquals(1, dismissals) }
    }

    private fun show(codexId: String) = compose.setContent { MaterialTheme {
        CodexActionsHost(codexId, testCodexLibrary(listOf(Codex("a", "Alpha", 1))), testCodexActions(), onDismissed = { dismissals++ })
    } }
}
