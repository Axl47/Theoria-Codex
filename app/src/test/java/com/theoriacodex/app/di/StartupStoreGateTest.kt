package com.theoriacodex.app.di

import android.app.Application
import com.theoriacodex.app.customsites.SiteCookieBridge
import com.theoriacodex.app.network.AndroidBrowserCookieStore
import com.theoriacodex.app.network.AppHttpClients
import com.theoriacodex.data.repository.DATASTORE_STATISTICS_FILE_NAME
import com.theoriacodex.sources.http.HostOutageTracker
import java.io.File
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class StartupStoreGateTest {
    @Test
    fun `the app is ready while the usage statistics are still loading (ADR 0186)`(): Unit = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val file = File(context.filesDir, "theoria_codex/$DATASTORE_STATISTICS_FILE_NAME")
        file.parentFile!!.mkdirs()
        check(ProcessBuilder("mkfifo", file.path).start().waitFor() == 0)
        val container = container(context)
        val release = { thread(isDaemon = true) { file.writeText("{}") } }

        try {
            withContext(Dispatchers.IO) { withTimeout(READY_TIMEOUT_MS) { container.awaitDurableStores() } }
        } finally {
            release()
        }

        assertEquals(emptyList<Int>(), withTimeout(READY_TIMEOUT_MS) {
            container.data.statisticsRepository.observeAvailableYears("main").first()
        })
    }

    @Test
    fun `statistics written by a newer build leave their readers waiting, not failing (ADR 0186)`(): Unit = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val file = File(context.filesDir, "theoria_codex/$DATASTORE_STATISTICS_FILE_NAME")
        file.parentFile!!.mkdirs()
        file.writeText("""{"schemaVersion":999}""")
        val container = container(context)

        withContext(Dispatchers.IO) { withTimeout(READY_TIMEOUT_MS) { container.awaitDurableStores() } }

        assertNull(withTimeoutOrNull(QUIET_MS) { container.data.statisticsRepository.observeLifetime("main").first() })
    }
}

private const val QUIET_MS = 2_000L

private fun container(context: Application): DefaultTheoriaAppContainer {
    val cookies = SiteCookieBridge(AndroidBrowserCookieStore)
    return DefaultTheoriaAppContainer(
        context, cookies, AppHttpClients(cookies.cookieJar), HostOutageTracker(), MutableStateFlow(false),
    )
}

private const val READY_TIMEOUT_MS = 30_000L
