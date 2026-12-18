package com.theoriacodex.app.series

import android.view.accessibility.AccessibilityEvent
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.waitFor
import com.theoriacodex.domain.series.ExtensionSetting
import com.theoriacodex.domain.series.ExtensionSourceSettings
import com.theoriacodex.domain.series.InstalledExtension
import com.theoriacodex.domain.series.SeriesExtensions
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Rule
import org.junit.Test

class ExtensionSettingWriteDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val automation = InstrumentationRegistry.getInstrumentation().uiAutomation

    @After
    fun stopListening() = automation.setOnAccessibilityEventListener(null)

    @Test
    fun turningOnAnExtensionTheDiskRefusesSaysSoAndLeavesItOff_adr_0319() {
        val announced = CopyOnWriteArrayList<String>()
        automation.setOnAccessibilityEventListener { event ->
            if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) announced += event.text.joinToString()
        }
        val viewModel = ExtensionsViewModel(DiskFull, NoRepos)
        compose.setContent { MaterialTheme { ExtensionsScreen(viewModel, onBack = {}) } }
        compose.waitFor("the extension is listed") { compose.onAllNodesWithContentDescription(NAME).fetchSemanticsNodes().isNotEmpty() }

        compose.onNodeWithContentDescription(NAME).performClick()
        compose.onNodeWithText("Turn on").performClick()

        compose.waitFor("the failed write is announced", diagnostics = { "Announced: $announced" }) { announced.any { "Change not saved" in it } }
        compose.onNodeWithContentDescription(NAME).assertIsOff()
    }
}

private const val NAME = "Fixture extension"

private object DiskFull : SeriesExtensions {
    private val listed = listOf(InstalledExtension(id = "/fixture.apk", name = NAME, versionName = "1.0", signer = "key", on = false))
    override val revision = MutableStateFlow(0)
    override suspend fun installed() = listed
    override suspend fun setOn(id: String, signer: String, on: Boolean): List<InstalledExtension> = throw IOException("No space left on device")
    override suspend fun setLanguage(id: String, language: String, on: Boolean) = listed
    override suspend fun settings(id: String) = emptyList<ExtensionSourceSettings>()
    override suspend fun change(id: String, sourceId: String, setting: ExtensionSetting) = emptyList<ExtensionSourceSettings>()
}
