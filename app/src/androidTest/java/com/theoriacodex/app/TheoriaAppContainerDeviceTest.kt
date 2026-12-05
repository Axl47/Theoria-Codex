package com.theoriacodex.app

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.core.net.toUri
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.appshell.AppShellViewModel
import com.theoriacodex.app.appshell.ViewerSessionRetentionViewModel
import com.theoriacodex.app.search.SearchVisibilityFilters
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

@RunWith(AndroidJUnit4::class)
class TheoriaAppContainerDeviceTest {
    @Test
    fun applicationOwnsOneStableContainerAndFeatureGraphAcrossConfigurationNotification() {
        val application = InstrumentationRegistry.getInstrumentation()
            .targetContext
            .applicationContext as TheoriaApplication

        val first = runBlocking { application.awaitAppContainer() }
        val firstSearch = first.features.search
        val firstRegistry = first.sources.registry

        application.onConfigurationChanged(Configuration(application.resources.configuration))

        val second = runBlocking { application.awaitAppContainer() }

        assertSame(first, second)
        assertSame(first.data, second.data)
        assertSame(first.sources, second.sources)
        assertSame(first.updates, second.updates)
        assertSame(first.features, second.features)
        assertSame(first.workflows, second.workflows)
        assertSame(firstRegistry, second.sources.registry)
        assertSame(firstSearch, second.features.search)
    }

    @Test
    fun activityRecreationRetainsThePendingViewerNavigationPayload() {
        val retainedSession = ViewerSession(
            posts = listOf(
                Post(
                    id = PostId(SourceKey.PIXIV, "retained"),
                    preview = ImageRef(
                        url = "https://example.test/retained.jpg",
                        localPath = null,
                        mime = "image/jpeg",
                    ),
                    full = null,
                    pageUrl = null,
                    width = null,
                    height = null,
                    canonicalTags = emptyList(),
                    rawTags = emptyList(),
                    authorName = null,
                    createdAtEpochMs = null,
                ),
            ),
            context = ViewerLaunchContext(
                queryHash = "search:retained",
                startIndex = 0,
                streamSource = ViewerStreamSource.SEARCH,
                scrollOffsetHint = 0,
            ),
            liveSearchBinding = true,
            searchVisibilityFilters = SearchVisibilityFilters(),
        )

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                ViewModelProvider(activity)[ViewerSessionRetentionViewModel::class.java]
                    .retain(retainedSession)
            }

            scenario.recreate()

            scenario.onActivity { recreatedActivity ->
                val retained = ViewModelProvider(recreatedActivity)[ViewerSessionRetentionViewModel::class.java]
                    .session
                    .value
                assertEquals(retainedSession, retained)
            }
        }
    }

    @Test
    fun anAcceptedLinkReachesTheShellOnceAcrossRecreation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val application = instrumentation.targetContext.applicationContext as Application
        val streamUri = "content://com.theoriacodex.test/stream.json"
        val launchIntent = Intent(application, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            putExtra(Intent.EXTRA_STREAM, streamUri.toUri())
        }
        val accepted = AtomicInteger()
        val watched = mutableSetOf<AppShellViewModel>()
        val watch = CoroutineScope(Dispatchers.Unconfined)
        val callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPostCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (activity !is MainActivity) return
                val shell = ViewModelProvider(activity)[AppShellViewModel::class.java]
                if (!watched.add(shell)) return
                watch.launch {
                    shell.state.map { it.pendingIncomingUri?.value == streamUri }.distinctUntilChanged()
                        .collect { pending -> if (pending) accepted.incrementAndGet() }
                }
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        application.registerActivityLifecycleCallbacks(callbacks)
        try {
            ActivityScenario.launch<MainActivity>(launchIntent).use { scenario ->
                assertTrue("The shell never accepted the link", waitUntil { accepted.get() == 1 && scenario.pendingIsEmpty() })
                scenario.recreate()
                instrumentation.waitForIdleSync()
                assertFalse("The recreated Activity handed the link to the shell again", waitUntil(timeoutMs = 5_000L) { accepted.get() > 1 })
                assertTrue(scenario.pendingIsEmpty())
            }
        } finally {
            application.unregisterActivityLifecycleCallbacks(callbacks)
            watch.cancel()
        }
    }

    private fun ActivityScenario<MainActivity>.pendingIsEmpty(): Boolean {
        var empty = false
        onActivity { activity -> empty = ViewModelProvider(activity)[AppShellViewModel::class.java].state.value.pendingIncomingUri == null }
        return empty
    }

    private fun waitUntil(timeoutMs: Long = 20_000L, condition: () -> Boolean): Boolean {
        val deadline = android.os.SystemClock.uptimeMillis() + timeoutMs
        while (android.os.SystemClock.uptimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(25L)
        }
        return false
    }
}
