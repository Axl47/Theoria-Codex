package com.theoriacodex.app.media

import android.app.Application
import android.content.ClipDescription
import android.content.ClipboardManager
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PostClipboardTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test fun `copied text is marked sensitive only while App Lock is on (ADR 0187)`() {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        fun sensitive(): Boolean {
            copyTextToClipboard(context, "tags", "one, two")
            return clipboard.primaryClipDescription?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true
        }

        assertEquals(false, sensitive())
        appLockPreferences(context).edit { putBoolean(APP_LOCK_ENABLED_KEY, true) }
        assertEquals(true, sensitive())
    }
}
