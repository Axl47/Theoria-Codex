package com.theoriacodex.app.codex

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpRect
import com.theoriacodex.app.ui.components.TheoriaTextEntryDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class TextEntryDialogTest {
    @get:Rule val compose = createComposeRule()

    private val pressed = mutableListOf<String>()

    @Test @Config(qualifiers = "w891dp-h411dp-land-mdpi")
    fun `a sideways phone keeps the buttons beside the title, above the field`() {
        show()
        listOf("Cancel", "Create").forEach { button ->
            assertTrue("$button is beside the title", bounds(button).left >= bounds("Create Codex").right)
            assertTrue("$button is above the field", bounds(button).bottom <= bounds("Field").top)
            compose.onNodeWithText(button).performClick()
        }
        compose.runOnIdle { assertEquals(listOf("Cancel", "Create"), pressed) }
    }

    @Test @Config(qualifiers = "w411dp-h891dp-mdpi")
    fun `an upright phone keeps the buttons under the field`() {
        show()
        assertTrue(bounds("Create").top >= bounds("Field").bottom)
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun `a large screen keeps the buttons under the field`() {
        show()
        assertTrue(bounds("Create").top >= bounds("Field").bottom)
    }

    private fun show() = compose.setContent {
        MaterialTheme {
            TheoriaTextEntryDialog(
                onDismissRequest = {},
                title = { Text("Create Codex") },
                text = { Text("Field") },
                dismissButton = { TextButton(onClick = { pressed += "Cancel" }) { Text("Cancel") } },
                confirmButton = { TextButton(onClick = { pressed += "Create" }) { Text("Create") } },
            )
        }
    }

    private fun bounds(text: String): DpRect = compose.onNodeWithText(text).getUnclippedBoundsInRoot()
}
