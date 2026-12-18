package com.theoriacodex.app.media

import android.app.Application
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.CancellationSignal
import android.os.Looper
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.testing.testPost
import java.time.Duration
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, shadows = [ClipShareActivityTest.AskedOwner::class])
class ClipShareActivityTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val file = DownloadedPostFile(Uri.parse("content://clips/7"), "video/mp4")

    @Before fun forgetEarlierPrompts() {
        AskedOwner.answer = null
    }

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
        val activity = tap(locked = false)

        assertSharesTheClip(awaitStartedActivity())
        assertTrue(activity.get().isFinishing)
        assertNull(AskedOwner.answer)
    }

    @Test
    fun `with the app lock on the clip is shared only once the device owner is confirmed`() {
        val activity = tap(locked = true)
        val answer = awaitAsked()
        assertNull(shadowOf(app).nextStartedActivity)
        assertEquals(Color.BLACK, (activity.get().window.decorView.background as ColorDrawable).color)

        answer.onAuthenticationSucceeded(confirmed())

        assertSharesTheClip(shadowOf(app).nextStartedActivity)
        assertTrue(activity.get().isFinishing)
    }

    @Test
    fun `a cancelled check shares nothing`() {
        val activity = tap(locked = true)

        awaitAsked().onAuthenticationError(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, "cancelled")

        assertNull(shadowOf(app).nextStartedActivity)
        assertTrue(activity.get().isFinishing)
    }

    @Test
    fun `leaving the check drops the request, even if it is answered afterwards`() {
        val activity = tap(locked = true)
        val answer = awaitAsked()

        activity.pause().stop()
        answer.onAuthenticationSucceeded(confirmed())

        assertNull(shadowOf(app).nextStartedActivity)
        assertTrue(activity.get().isFinishing)
    }

    @Test
    fun `an answer to a prompt that a recreation replaced shares nothing`() {
        val activity = tap(locked = true)
        val replaced = awaitAsked()

        activity.recreate()
        replaced.onAuthenticationSucceeded(confirmed())

        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun `without a screen lock the app lock passes, as it does on the app itself`() {
        tap(locked = true, screenLock = false)

        assertSharesTheClip(awaitStartedActivity())
    }

    private fun assertSharesTheClip(shared: Intent?) {
        assertEquals(Intent.ACTION_CHOOSER, shared?.action)
        assertTrue(checkNotNull(shared).flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        val send = shared?.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        assertEquals(file.uri, send?.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
    }

    private fun confirmed(): BiometricPrompt.AuthenticationResult = ReflectionHelpers.callConstructor(
        BiometricPrompt.AuthenticationResult::class.java,
        ClassParameter.from(BiometricPrompt.CryptoObject::class.java, null),
        ClassParameter.from(Int::class.javaPrimitiveType, BiometricPrompt.AUTHENTICATION_RESULT_TYPE_DEVICE_CREDENTIAL),
    )

    private fun awaitAsked(): BiometricPrompt.AuthenticationCallback {
        repeat(WAITS) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(STEP_MS))
            AskedOwner.answer?.let { return it }
            Thread.sleep(STEP_MS)
        }
        error("The device owner was never asked")
    }

    private fun tap(locked: Boolean, screenLock: Boolean = true): ActivityController<ClipShareActivity> {
        app.getSharedPreferences("app_lock", Context.MODE_PRIVATE).edit(commit = true) { putBoolean("enabled", locked) }
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(screenLock)
        return Robolectric.buildActivity(ClipShareActivity::class.java, ClipShareActivity.intent(app, file)).setup()
    }

    private fun awaitStartedActivity(): Intent? {
        repeat(WAITS) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(STEP_MS))
            shadowOf(app).nextStartedActivity?.let { return it }
            Thread.sleep(STEP_MS)
        }
        return null
    }

    @Implements(BiometricPrompt::class)
    class AskedOwner {
        @Implementation
        @Suppress("UNUSED_PARAMETER")
        fun authenticate(cancel: CancellationSignal, executor: Executor, callback: BiometricPrompt.AuthenticationCallback) {
            answer = callback
        }

        companion object {
            var answer: BiometricPrompt.AuthenticationCallback? = null
        }
    }

    private companion object {
        const val WAITS = 100
        const val STEP_MS = 10L
    }
}
