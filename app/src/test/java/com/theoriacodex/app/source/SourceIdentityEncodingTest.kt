package com.theoriacodex.app.source

import android.app.Application
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.theoriacodex.domain.model.SourceKey
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SourceIdentityEncodingTest {
    @get:Rule val compose = createComposeRule()

    private val custom = requireNotNull(SourceKey.parse("custom_safebooru_org"))

    @Test
    fun `a selected source survives saved instance state`() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            var selected by rememberSaveable(stateSaver = NullableSourceKeySaver) { mutableStateOf<SourceKey?>(null) }
            Button(onClick = { selected = custom }) { Text("Select") }
            Text("Selected: ${selected?.id}")
        }
        compose.onNodeWithText("Select").performClick()

        restoration.emulateSavedInstanceStateRestore()

        compose.onNodeWithText("Selected: custom_safebooru_org").assertIsDisplayed()
    }
}
