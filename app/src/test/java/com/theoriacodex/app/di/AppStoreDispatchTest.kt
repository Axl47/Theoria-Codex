package com.theoriacodex.app.di

import android.app.Application
import com.theoriacodex.app.customsites.SiteCookieBridge
import com.theoriacodex.app.network.AndroidBrowserCookieStore
import com.theoriacodex.app.network.AppHttpClients
import com.theoriacodex.data.storage.DATASTORE_CLOSE_TIMEOUT
import com.theoriacodex.sources.http.HostOutageTracker
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AppStoreDispatchTest {
    @Test
    fun `the app's store scope runs on IO, so the stores opened on it write on IO (ADR 0032)`() = runBlocking(Dispatchers.IO) {
        val context = RuntimeEnvironment.getApplication()
        val cookies = SiteCookieBridge(AndroidBrowserCookieStore)
        val container = DefaultTheoriaAppContainer(
            context, cookies, AppHttpClients(cookies.cookieJar), HostOutageTracker(), MutableStateFlow(false),
        )
        try {
            assertSame(Dispatchers.IO, container.applicationScope.coroutineContext[ContinuationInterceptor])
            withTimeout(30_000) { container.awaitDurableStores() }
        } finally {
            withTimeout(DATASTORE_CLOSE_TIMEOUT) { container.applicationScope.coroutineContext.job.cancelAndJoin() }
        }
    }
}
