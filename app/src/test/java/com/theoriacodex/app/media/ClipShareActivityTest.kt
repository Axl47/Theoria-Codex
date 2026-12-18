package com.theoriacodex.app.media

import android.app.Application
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.testing.testPost
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ClipShareActivityTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val file = DownloadedPostFile(Uri.parse("content://clips/7"), "video/mp4")

    @Test
    fun `the saved clip's notice opens the app's own share step, never the share sheet itself`() {
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(true)
        val item = PostDownloadItem(7, PostDownloadRequest(testPost()))

        notifyClipSaved(app, item, file, locked = false)

        val posted = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.single()
        val opens = shadowOf(posted.contentIntent).savedIntent
        assertEquals(ClipShareActivity::class.java.name, opens.component?.className)
        assertEquals(file.uri to file.mime, opens.data to opens.type)
    }

    @Test
    fun `with the app lock off the clip is shared at once`() {
        val activity = tap(locked = false, screenLock = true)

        val shared = awaitStartedActivity()
        assertEquals(Intent.ACTION_CHOOSER, shared?.action)
        val send = shared?.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        assertEquals(file.uri, send?.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertTrue(activity.isFinishing)
    }

    @Test
    fun `with the app lock on nothing is shared without the device owner`() {
        tap(locked = true, screenLock = true)

        assertNull(awaitStartedActivity())
    }

    @Test
    fun `without a screen lock the app lock passes, as it does on the app itself`() {
        tap(locked = true, screenLock = false)

        assertEquals(Intent.ACTION_CHOOSER, awaitStartedActivity()?.action)
    }

    private fun tap(locked: Boolean, screenLock: Boolean): ClipShareActivity {
        app.getSharedPreferences("app_lock", Context.MODE_PRIVATE).edit(commit = true) { putBoolean("enabled", locked) }
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(screenLock)
        return Robolectric.buildActivity(ClipShareActivity::class.java, ClipShareActivity.intent(app, file)).setup().get()
    }

    private fun awaitStartedActivity(): Intent? {
        repeat(WAITS) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(STEP_MS))
            shadowOf(app).nextStartedActivity?.let { return it }
            Thread.sleep(STEP_MS)
        }
        return null
    }

    private companion object {
        const val WAITS = 100
        const val STEP_MS = 10L
    }
}
