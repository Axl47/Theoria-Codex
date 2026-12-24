package com.theoriacodex.app

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.theoriacodex.app.appshell.AppShellViewModel
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

class SavedStateProbe(val handle: SavedStateHandle) : ViewModel()

@RunWith(AndroidJUnit4::class)
class SharedPayloadSavedStateDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val application = instrumentation.targetContext.applicationContext as Application
    private val device = UiDevice.getInstance(instrumentation)
    private val component = "${application.packageName}/${MainActivity::class.java.name}"
    private val picture = "content://com.theoriacodex.test/shared/picture.png"
    private var watched = picture
    private val open = CopyOnWriteArrayList<MainActivity>()
    private val saves = CopyOnWriteArrayList<Boolean>()
    private val callbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            if (activity is MainActivity) open += activity
        }
        override fun onActivityPostSaveInstanceState(activity: Activity, outState: Bundle) {
            if (activity is MainActivity) saves += outState.mentions(watched)
        }
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) {
            open.removeIf { it === activity }
        }
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
    }

    @Before fun setUp() = application.registerActivityLifecycleCallbacks(callbacks)

    @After fun tearDown() {
        instrumentation.runOnMainSync { open.forEach(Activity::finish) }
        await("MainActivity finishes") { open.isEmpty() }
        application.unregisterActivityLifecycleCallbacks(callbacks)
        LatestDelivery.waiting.value?.let(LatestDelivery::take)
    }

    @Test
    fun aPictureSharedToAClosedAppNeverReachesSavedState_adr_0246() {
        share()
        assertEquals(listOf(false), savedAfterLeaving())
    }

    @Test
    fun aPictureSharedToARunningAppNeverReachesSavedState_adr_0246() {
        start()
        awaitShell()
        share()
        assertEquals(listOf(false), savedAfterLeaving())
    }

    @Test
    fun aLinkTheShellAcceptedLeavesNothingForLaterSavedState_adr_0194() {
        watched = "https://example.test/post/7"
        sendText(watched)
        assertEquals(listOf(false), savedAfterLeaving())
    }

    @Test
    fun aRejectedTextShareLeavesNothingForLaterSavedState_adr_0194() {
        watched = "nothing-worth-opening"
        sendText(watched)
        assertEquals(listOf(false), savedAfterLeaving())
    }

    private fun sendText(text: String) {
        start()
        awaitShell()
        start("-a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT $text")
        compose.waitFor("the shell is done with the shared text", timeoutMillis = 30_000L) { shellIsDoneWithSharedText() }
        compose.waitForIdle()
        probe()
    }

    private fun shellIsDoneWithSharedText(): Boolean {
        var done = false
        instrumentation.runOnMainSync {
            val activity = open.single()
            val intent = activity.intent
            done = intent.action == Intent.ACTION_SEND && !intent.hasExtra(Intent.EXTRA_TEXT) && LatestDelivery.waiting.value == null &&
                ViewModelProvider(activity)[AppShellViewModel::class.java].state.value.pendingIncomingUri == null
        }
        return done
    }

    private fun probe() = instrumentation.runOnMainSync { ViewModelProvider(open.single())[SavedStateProbe::class.java] }

    private fun share() {
        start("-a android.intent.action.SEND -t image/png --eu android.intent.extra.STREAM $picture")
        awaitShell()
        compose.waitFor("the shared picture's sheet opens", timeoutMillis = 30_000L) { compose.onAllNodesWithContentDescription("Close sheet").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        probe()
    }

    private fun start(arguments: String = "") {
        val command = "am start -W -n $component $arguments".trimEnd()
        val output = device.executeShellCommand(command)
        assertTrue("$command printed:\n$output", output.lines().any { it.trim() == "Status: ok" })
    }

    private fun awaitShell() {
        compose.waitFor("the app shows its Search tab", timeoutMillis = 30_000L) { compose.onNodeWithContentDescription("Search").isDisplayed() }
        compose.waitForIdle()
    }

    private fun savedAfterLeaving(): List<Boolean> {
        device.pressHome()
        await("MainActivity saves its state") { saves.isNotEmpty() }
        return saves.toList()
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 30_000L
        while (!condition() && SystemClock.uptimeMillis() < deadline) {
            instrumentation.waitForIdleSync()
            SystemClock.sleep(50L)
        }
        assertTrue(what, condition())
    }

    @Suppress("DEPRECATION")
    private fun Any?.mentions(target: String): Boolean = when (this) {
        null -> false
        is Bundle -> keySet().any { key -> key.contains(target) || get(key).mentions(target) }
        is Iterable<*> -> any { it.mentions(target) }
        is Array<*> -> any { it.mentions(target) }
        is Map<*, *> -> entries.any { it.key.mentions(target) || it.value.mentions(target) }
        else -> toString().contains(target)
    }
}
