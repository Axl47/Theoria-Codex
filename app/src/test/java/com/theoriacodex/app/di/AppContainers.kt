package com.theoriacodex.app.di

import com.theoriacodex.app.customsites.SiteCookieBridge
import com.theoriacodex.app.network.AndroidBrowserCookieStore
import com.theoriacodex.app.network.AppHttpClients
import com.theoriacodex.data.storage.DATASTORE_CLOSE_TIMEOUT
import com.theoriacodex.sources.http.HostOutageTracker
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.robolectric.RuntimeEnvironment

internal suspend fun withAppContainer(block: suspend (DefaultTheoriaAppContainer) -> Unit) {
    val cookies = SiteCookieBridge(AndroidBrowserCookieStore)
    val container = DefaultTheoriaAppContainer(
        RuntimeEnvironment.getApplication(), cookies, AppHttpClients(cookies.cookieJar), HostOutageTracker(), MutableStateFlow(false),
    )
    try {
        block(container)
    } finally {
        withContext(NonCancellable) { withTimeout(DATASTORE_CLOSE_TIMEOUT) { container.stopNewestFirst() } }
    }
}

private suspend fun DefaultTheoriaAppContainer.stopNewestFirst() {
    val job = applicationScope.coroutineContext.job
    job.children.toList().asReversed().forEach { it.cancelAndJoin() }
    job.cancelAndJoin()
}
