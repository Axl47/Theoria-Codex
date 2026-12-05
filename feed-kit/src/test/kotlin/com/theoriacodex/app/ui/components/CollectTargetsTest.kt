package com.theoriacodex.app.ui.components

import android.app.Application
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.theoriacodex.app.testing.countCompositions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CollectTargetsTest {
    @get:Rule val compose = createComposeRule()

    private val targets = listOf("first", "second").map { CollectTarget(it, it, CollectTargetVisual.Icon(Icons.Outlined.CollectionsBookmark), it) }

    private fun fillOf(key: String): Color = compose.onNodeWithTag("Collect target $key").captureToImage().toPixelMap().let { it[it.width / 2, it.height / 5] }

    @Test fun `the hovered target takes the armed fill`() {
        val pointer = mutableStateOf<Offset?>(null)
        compose.setContent {
            MaterialTheme(lightColorScheme(primaryContainer = Color.Red, surfaceContainerHigh = Color.Blue)) {
                CollectTargets(targets, { pointer.value }, CollectTargetsLayout.EdgeColumn())
            }
        }
        val first = compose.onNodeWithTag("Collect target first").fetchSemanticsNode().boundsInWindow.center
        compose.runOnIdle { pointer.value = first }
        compose.waitForIdle()
        assertEquals(Color.Red, fillOf("first"))
        assertEquals(Color.Blue, fillOf("second"))
    }

    @Test fun `a pointer moving within one target recomposes the targets only when the armed target changes (ADR 0216)`() = countCompositions { counter ->
        val pointer = mutableStateOf<Offset?>(null)
        compose.setContent {
            MaterialTheme { CollectTargets(targets, { pointer.value }, CollectTargetsLayout.EdgeColumn()) }
        }
        val first = compose.onNodeWithTag("Collect target first").fetchSemanticsNode().boundsInWindow.center
        val second = compose.onNodeWithTag("Collect target second").fetchSemanticsNode().boundsInWindow.center
        compose.runOnIdle { pointer.value = first }
        val armed = compose.runOnIdle { counter.count(COLLECT_TARGETS) }
        listOf(1f, 2f, 3f).forEach { step -> compose.runOnIdle { pointer.value = first + Offset(step, step) } }
        compose.runOnIdle { assertEquals(armed, counter.count(COLLECT_TARGETS)) }
        compose.runOnIdle { pointer.value = second }
        compose.runOnIdle { assertTrue(counter.count(COLLECT_TARGETS) > armed) }
    }
}

private const val COLLECT_TARGETS = "com.theoriacodex.app.ui.components.CollectTargets"
