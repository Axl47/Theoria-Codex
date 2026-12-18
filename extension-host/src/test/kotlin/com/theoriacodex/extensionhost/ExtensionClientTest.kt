package com.theoriacodex.extensionhost

import com.theoriacodex.sources.http.ChallengeBrowsers
import com.theoriacodex.sources.http.HostOutageTracker
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class ExtensionClientTest {
    private val v4 = InetAddress.getByAddress("site.test", byteArrayOf(192.toByte(), 0, 2, 1))
    private val v6 = InetAddress.getByAddress("site.test", ByteArray(16) { if (it == 15) 1 else 0x20 })
    private val passing = Interceptor { chain -> chain.proceed(chain.request()) }
    private val base = OkHttpClient.Builder()
        .addInterceptor(passing)
        .addNetworkInterceptor(passing)
        .eventListener(object : EventListener() {})
        .dns { listOf(v4, v6) }
        .connectTimeout(1, TimeUnit.SECONDS)
        .readTimeout(1, TimeUnit.SECONDS)
        .callTimeout(1, TimeUnit.SECONDS)
        .build()
    private val client = ExtensionHost.extensionClient({ base }, NoCookies, ChallengeBrowsers(NoCookies, NoBrowser), HostOutageTracker())

    @Test
    fun `extension requests use the base's connection pool, traffic counting, connection events and address lookup (ADR 0057)`() {
        assertSame(base.connectionPool, client.connectionPool)
        assertSame(base.eventListenerFactory, client.eventListenerFactory)
        assertSame(passing, client.networkInterceptors.first())
        assertEquals("Every host is reached where the WebView reaches it", listOf(v4), client.dns.lookup("site.test"))
    }

    @Test
    fun `extension requests keep their own queue, timeouts and Mihon's interceptors with the rate-limit refusal, whatever the base has (ADR 0057)`() {
        assertNotSame("A hung extension must not hold the app's request slots", base.dispatcher, client.dispatcher)
        assertEquals(listOf("UncaughtExceptionInterceptor", "BeforeConnecting", "UserAgentInterceptor", "CloudflareInterceptor"), client.interceptors.map { it.javaClass.simpleName })
        assertEquals(listOf(30_000, 30_000, 120_000), listOf(client.connectTimeoutMillis, client.readTimeoutMillis, client.callTimeoutMillis))
    }
}
