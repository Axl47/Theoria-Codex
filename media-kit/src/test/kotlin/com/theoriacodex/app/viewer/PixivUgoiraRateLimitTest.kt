package com.theoriacodex.app.viewer

import android.app.Application
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.theoriacodex.app.media.spool.ScriptedMediaHost
import com.theoriacodex.sources.http.HostOutageTracker
import com.theoriacodex.sources.http.RateLimit
import com.theoriacodex.sources.http.RateLimitInterceptor
import com.theoriacodex.sources.http.heldHost
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PixivUgoiraRateLimitTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val outages = HostOutageTracker()
    private val threads = Executors.newCachedThreadPool()
    @Volatile private var answer: (HttpExchange) -> Int = { 429 }
    private val pixiv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = threads
        createContext("/") { exchange ->
            exchange.sendResponseHeaders(answer(exchange), -1)
            exchange.close()
        }
        start()
    }

    @After
    fun stop() {
        pixiv.stop(0)
        threads.shutdownNow()
    }

    private fun client() = PixivUgoiraClient(
        FixedCredentialsProvider, UnusedHttpClient, archiveDirectory = temporaryFolder.newFolder(), outages = outages,
        downloadClient = OkHttpClient.Builder()
            .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().url("http://127.0.0.1:${pixiv.address.port}/").build()) }
            .addInterceptor(RateLimitInterceptor(outages).beforeConnecting).addNetworkInterceptor(RateLimitInterceptor(outages)).build(),
    )

    @Test
    fun `a limit that cards meet stops their frame lists until it ends and leaves the source free, while the tagger's holds the source (ADR 0112)`() = runIo {
        val answers = AtomicInteger()
        answer = { exchange ->
            exchange.responseHeaders.add("Retry-After", "1")
            if (answers.incrementAndGet() == 1) 429 else 503
        }
        val client = client()
        val held = client.observeLoad("card", UgoiraSizeBucket.CARD).first()
        val other = client.load("scrolled to", UgoiraSizeBucket.CARD)

        assertEquals(List(2) { "127.0.0.1" }, listOf(held, other).map { it.exceptionOrNull()?.heldHost })
        assertEquals(1, answers.get())
        assertEquals(emptyMap<String, RateLimit>(), outages.rateLimits())

        assertEquals(listOf("127.0.0.1", null), client.observeLoad("card", UgoiraSizeBucket.CARD).toList().map { it.exceptionOrNull()?.heldHost })

        answers.set(0)
        client.sampleFrames("tagged", 1, 64, NetworkBudget(1_024L))
        assertEquals(setOf("127.0.0.1"), outages.rateLimits().keys)
    }

    @Test
    fun `the tagger's own 429 holds the source even while a card is asking for the same frame list (ADR 0301)`() = runIo {
        val asked = CountDownLatch(1)
        val bothAsked = CountDownLatch(2)
        answer = {
            asked.countDown()
            bothAsked.countDown()
            bothAsked.await(5, TimeUnit.SECONDS)
            429
        }
        val client = client()
        val card = async(Dispatchers.IO) { client.observeLoad("both", UgoiraSizeBucket.CARD).first() }
        assertTrue(asked.await(5, TimeUnit.SECONDS))
        client.sampleFrames("both", 1, 64, NetworkBudget(1_024L))

        assertTrue(card.await().isFailure)
        assertEquals(setOf("127.0.0.1"), outages.rateLimits().keys)
    }

    @Test
    fun `a 429 for an archive holds its host when a warm-up meets it, not when a card on screen does (ADR 0301)`() = runIo {
        for (onScreen in listOf(true, false)) {
            val host = ScriptedMediaHost(ByteArray(0)).apply { status = 429 }
            val client = temporaryFolder.fixtureClient(host = host)
            if (onScreen) client.load("limited", UgoiraSizeBucket.CARD) else client.warmArchive("limited")
            assertTrue(host.requests.isNotEmpty())
            assertEquals("on screen: $onScreen", !onScreen, host.outages.rateLimits().isNotEmpty())
        }
    }
}
