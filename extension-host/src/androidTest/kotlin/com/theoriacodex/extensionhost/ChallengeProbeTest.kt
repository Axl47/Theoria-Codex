package com.theoriacodex.extensionhost

import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.series.SeriesSource
import com.theoriacodex.sources.http.BrowserAddressDns
import com.theoriacodex.sources.http.BrowserCookieJar
import com.theoriacodex.sources.http.BrowserCookieStore
import com.theoriacodex.sources.http.ChallengeBrowser
import com.theoriacodex.sources.http.ChallengeBrowsers
import com.theoriacodex.sources.http.ChallengePass
import com.theoriacodex.sources.http.isCloudflareChallenge
import com.theoriacodex.sources.http.siteRoot
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChallengeProbeTest {
    private val harness = Harness(TAG)
    private val asked = CopyOnWriteArrayList<Asked>()
    private val direct = OkHttpClient.Builder().dns(BrowserAddressDns()).cookieJar(BrowserCookieJar(WebViewCookies) { true }).build()

    private class Asked(val request: Request, val challenged: Boolean)

    @Test
    fun aChallengedSourceShowsWhetherClearingItsRootIsEnough() = runBlocking {
        val id = harness.argument("challengeProbe").orEmpty()
        assumeTrue("Opt-in probe: runs only with -e challengeProbe <source id>", id.isNotEmpty())
        val recording = OkHttpClient.Builder().addNetworkInterceptor { chain ->
            chain.proceed(chain.request()).also { asked += Asked(chain.request(), it.isCloudflareChallenge()) }
        }.build()
        val source = harness.installedSource(id) { recording }
        harness.report("source", "${source.name} [${source.language}]")
        runCatchingPreservingCancellation { browse(source.series) }
            .onFailure { harness.report("browsing", "stopped by ${it.javaClass.simpleName}") }
        val deep = checkNotNull(deepAddress()) { "The source asked for no page below a site's root" }
        withContext(Dispatchers.IO) { answerFor(deep) }
    }

    private suspend fun browse(source: SeriesSource) {
        val series = source.popular(1).series.first()
        source.media(source.entries(source.details(series), stored = emptyList()).entries.last())
    }

    private fun deepAddress(): Request? {
        val deep = asked.filter { it.request.method == "GET" && it.request.url.encodedPath != "/" }
        return (deep.firstOrNull(Asked::challenged) ?: deep.firstOrNull())?.request?.newBuilder()?.removeHeader("Cookie")?.build()
    }

    private fun answerFor(deep: Request) {
        harness.report("host", deep.url.host)
        harness.report("1. deep address challenged", challenged(deep))
        harness.report("2. site root challenged", challenged(deep.siteRoot()))
        harness.report("3. deep address passes once the browser clears the root", passesAfterClearing(deep, Request::siteRoot))
        harness.report("4. deep address passes once the browser clears it", passesAfterClearing(deep) { it })
    }

    private fun challenged(request: Request): String {
        forgetCookies()
        return direct.newCall(request).execute().use { answer(yes = it.isCloudflareChallenge(), it) }
    }

    private fun passesAfterClearing(deep: Request, page: (Request) -> Request): String {
        forgetCookies()
        val browser = HiddenBrowser()
        val pass = ChallengePass(ChallengeBrowsers(WebViewCookies, browser), heldOff = { false }, page = page)
        return direct.newBuilder().addInterceptor(pass).build().newCall(deep).execute().use { response ->
            if (browser.opened) answer(yes = !response.isCloudflareChallenge(), response) else "not asked, nothing was challenged"
        }
    }

    private fun answer(yes: Boolean, response: Response) = "${if (yes) "yes" else "no"}, HTTP ${response.code}"

    private fun forgetCookies() {
        val forgotten = CountDownLatch(1)
        onMain { CookieManager.getInstance().removeAllCookies { forgotten.countDown() } }
        check(forgotten.await(COOKIE_WAIT_SECONDS, TimeUnit.SECONDS)) { "The browser kept its cookies" }
    }

    private object WebViewCookies : BrowserCookieStore {
        override fun cookieHeader(url: String): String? = CookieManager.getInstance().getCookie(url)

        override fun setCookie(url: String, setCookie: String) = CookieManager.getInstance().setCookie(url, setCookie)

        override fun flush() = Unit

        override fun expire(url: String, name: String?) = Unit
    }

    private class HiddenBrowser : ChallengeBrowser {
        var opened = false
            private set

        override fun mayWait() = true

        override fun pass(request: Request, passed: () -> Boolean, cancelled: () -> Boolean): Boolean {
            opened = true
            val view = onMain { open(request) }
            try {
                repeat(PASS_POLLS) { if (passed()) return true else Thread.sleep(POLL_MS) }
                return passed()
            } finally {
                onMain { view.destroy() }
            }
        }

        private fun open(request: Request) = WebView(InstrumentationRegistry.getInstrumentation().targetContext).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            request.header("User-Agent")?.let { settings.userAgentString = it }
            webViewClient = WebViewClient()
            loadUrl(request.url.toString(), SENT_BY_BROWSERS.mapNotNull { name -> request.header(name)?.let { name to it } }.toMap())
        }
    }

    private companion object {
        const val TAG = "ChallengeProbe"
        const val COOKIE_WAIT_SECONDS = 5L
        const val POLL_MS = 250L
        const val PASS_POLLS = 40
        val SENT_BY_BROWSERS = listOf("Accept-Language", "Referer")

        fun <T> onMain(block: () -> T): T {
            var result: Result<T>? = null
            InstrumentationRegistry.getInstrumentation().runOnMainSync { result = runCatching(block) }
            return checkNotNull(result).getOrThrow()
        }
    }
}
