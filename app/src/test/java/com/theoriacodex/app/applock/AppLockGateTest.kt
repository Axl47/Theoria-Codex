package com.theoriacodex.app.applock

import android.app.Application
import android.app.KeyguardManager
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.AndroidClipboard
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.testing.SteppedDispatcher
import com.theoriacodex.app.ui.components.ExpandedBottomSheet
import com.theoriacodex.app.ui.components.NameEntryDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AppLockGateTest {
    @get:Rule val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val io = SteppedDispatcher()

    @Test fun `with the lock on, nothing shows until the choice is read, and then the lock comes first`() {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        val lock = showGate(storedEnabled = true)

        compose.onNodeWithText(PROTECTED).assertDoesNotExist()
        compose.onNodeWithText("Unlock").assertDoesNotExist()
        assertTrue(lock.locked)

        io.drain()
        compose.onNodeWithText("Unlock").assertExists()
        compose.onNodeWithText(PROTECTED).assertDoesNotExist()
    }

    @Test fun `with the lock off, the content shows only once the choice is read`() {
        val lock = showGate(storedEnabled = false)

        compose.onNodeWithText(PROTECTED).assertDoesNotExist()
        assertTrue(lock.locked)

        io.drain()
        compose.onNodeWithText(PROTECTED).assertExists()
    }

    @Test fun `switching the lock off and then on stores on, even if the first write would be slower`() {
        val lock = AppLockViewModel(app, io)
        io.drain()
        shadowOf(Looper.getMainLooper()).idle()

        lock.update(false)
        lock.update(true)
        io.drainNewestFirst()
        shadowOf(Looper.getMainLooper()).idle()

        val next = AppLockViewModel(app, io)
        io.drain()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(true, next.enabled)
    }

    @Test fun `text copied from a text field is marked sensitive while the lock is on, through a clipboard Compose can unwrap (ADR 0187)`() =
        copiesFollowTheLock { BasicTextField(rememberTextFieldState(PROTECTED)) }

    @Test fun `text copied in a dialog is marked sensitive while the lock is on (ADR 0187)`() =
        copiesFollowTheLock { NameEntryDialog("Name", PROTECTED, onDismiss = {}, onSave = {}) }

    @Test fun `text copied in a bottom sheet is marked sensitive while the lock is on (ADR 0187)`() =
        copiesFollowTheLock { ExpandedBottomSheet(onDismiss = {}) { BasicTextField(rememberTextFieldState(PROTECTED)) } }

    private fun copiesFollowTheLock(host: @Composable () -> Unit) {
        app.getSharedPreferences("app_lock", Context.MODE_PRIVATE).edit(commit = true) { putBoolean("enabled", false) }
        val lock = AppLockViewModel(app, io)
        var provided: Clipboard? = null
        compose.setContent {
            AppLockGate(lock) {
                provided = LocalClipboard.current
                host()
            }
        }
        io.drain()
        compose.waitForIdle()
        assertTrue(provided is AndroidClipboard)
        val clipboard = app.getSystemService(ClipboardManager::class.java)
        fun copiedSensitive(): Boolean {
            clipboard.clearPrimaryClip()
            val field = compose.onNode(hasSetTextAction())
            field.performTextInputSelection(TextRange(0, PROTECTED.length))
            field.performSemanticsAction(SemanticsActions.CopyText)
            compose.waitForIdle()
            assertEquals(PROTECTED, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            return clipboard.primaryClipDescription?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true
        }

        assertFalse(copiedSensitive())
        compose.runOnIdle { lock.update(true) }
        assertTrue(copiedSensitive())
    }

    private fun showGate(storedEnabled: Boolean): AppLockViewModel {
        app.getSharedPreferences("app_lock", Context.MODE_PRIVATE).edit(commit = true) { putBoolean("enabled", storedEnabled) }
        val lock = AppLockViewModel(app, io)
        compose.setContent { AppLockGate(lock) { BasicText(PROTECTED) } }
        return lock
    }

    private companion object {
        const val PROTECTED = "Protected content"
    }
}
