@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkInfo
import android.os.Looper
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.lang.ref.WeakReference
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Address
import okhttp3.Connection
import okhttp3.Dns
import okhttp3.Handshake
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Route
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkInfo

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FeedOpenVideoPrefetchTest {
    private val application = RuntimeEnvironment.getApplication()
    private val multiChunkClip = ByteArray(VIDEO_CACHE_CHUNK_BYTES.toInt() + 512 * 1024) { ((it * 31) xor (it ushr 8)).toByte() }
    private val servers = mutableListOf<StreamFixtureServer>()
    private val infrastructure = VideoPlaybackInfrastructure(application, OkHttpClient())

    @Before
    fun unmetered() {
        setMetered(false)
    }

    @After
    fun tearDown() {
        infrastructure.cancelFirstScreenPrefetch()
        infrastructure.feedPreviewPlayerPool.stopForViewer()
        servers.forEach(StreamFixtureServer::close)
        servers.clear()
    }

    @Test
    fun `a first grid without videos retires startup requests even before a feed owns them (ADR 0269)`() {
        val gate = CountDownLatch(1)
        val server = server(mapOf("/a.mp4" to FixtureRoute.Gated(multiChunkClip, gate)))
        val clip = VideoPlaybackRequest("${server.base}/a.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        try {
            infrastructure.prefetchFirstScreen(listOf(clip))
            until { "/a.mp4" in server.paths() }
            infrastructure.prefetchVisibleFeedVideos(Any(), emptyList())
            infrastructure.prefetchFirstScreen(listOf(clip))
            assertEquals(0, infrastructure.activeEarlySpeculativeCount())
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun `switching feeds cancels stale unadopted heads, preserves shared heads across owner disposal, and ignores late startup prefetch (ADR 0271)`() {
        val gateA = CountDownLatch(1)
        val gateB = CountDownLatch(1)
        val gateC = CountDownLatch(1)
        val server = server(
            mapOf(
                "/a.mp4" to FixtureRoute.Gated(multiChunkClip, gateA),
                "/b.mp4" to FixtureRoute.Gated(multiChunkClip, gateB),
                "/c.mp4" to FixtureRoute.Gated(multiChunkClip, gateC),
                "/late.mp4" to FixtureRoute.Body(multiChunkClip),
            ),
        )
        val clipA = VideoPlaybackRequest("${server.base}/a.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        val clipB = VideoPlaybackRequest("${server.base}/b.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        val clipC = VideoPlaybackRequest("${server.base}/c.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        val late = VideoPlaybackRequest("${server.base}/late.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        val feed1 = Any()
        val feed2 = Any()
        val unattached = Any()
        try {
            infrastructure.prefetchFirstScreen(listOf(clipA))
            until { "/a.mp4" in server.paths() }
            infrastructure.stopVisibleFeedVideoPrefetch(unattached)
            assertEquals(1, infrastructure.activeEarlySpeculativeCount())

            infrastructure.prefetchVisibleFeedVideos(feed1, listOf(clipA, clipB))
            until { "/b.mp4" in server.paths() }
            infrastructure.stopStartupFeedPrefetch()
            assertEquals(2, infrastructure.activeEarlySpeculativeCount())

            infrastructure.prefetchVisibleFeedVideos(feed2, listOf(clipB, clipC))
            until { "/c.mp4" in server.paths() }
            gateA.countDown()

            infrastructure.stopVisibleFeedVideoPrefetch(feed1)
            assertEquals(2, infrastructure.activeEarlySpeculativeCount())

            gateB.countDown()
            gateC.countDown()
            until { cached(clipB) >= FIRST_SCREEN_HEAD_BYTES && cached(clipC) >= FIRST_SCREEN_HEAD_BYTES }
            assertEquals(0L, cached(clipA))

            infrastructure.prefetchFirstScreen(listOf(late))
            Thread.sleep(150L)
            assertTrue("/late.mp4" !in server.paths())

            infrastructure.stopVisibleFeedVideoPrefetch(feed2)
            until { infrastructure.activeEarlySpeculativeCount() == 0 }
        } finally {
            gateA.countDown()
            gateB.countDown()
            gateC.countDown()
        }
    }

    @Test
    fun `cancelled unstarted heads clean up inFlight without stranding adopters and malformed URLs or headers do not crash (ADR 0271)`() {
        val server = server(mapOf("/good.mp4" to FixtureRoute.Body(multiChunkClip)))
        val good = VideoPlaybackRequest("${server.base}/good.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        val badUrl = VideoPlaybackRequest("https://bad host/broken.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        val badHeader = VideoPlaybackRequest("${server.base}/bad-header.mp4", mapOf("X-Bad" to "a\r\nb"), mime = "video/mp4")
        val queued = ArrayDeque<Runnable>()
        val pausedDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                queued.addLast(block)
            }
        }
        val scope = CoroutineScope(SupervisorJob() + pausedDispatcher)
        val cache = SimpleCache(
            File(application.cacheDir, "early-heads-${System.nanoTime()}").apply { mkdirs() },
            NoOpCacheEvictor(),
            StandaloneDatabaseProvider(application),
        )
        val heads = EarlyVideoHeads(
            client = videoHttpClient(OkHttpClient()),
            cache = cache,
            scope = scope,
            allowSpeculative = { true },
            meteredChanges = emptyFlow(),
            onPrefetched = {},
            onHeadCached = { _, _ -> },
            warm = {},
        )
        val feed1 = Any()
        val feed2 = Any()
        try {
            heads.startForFeed(feed1, listOf(good))
            assertEquals(1, heads.activeSpeculativeCount())
            heads.stopForFeed(feed1)
            assertEquals(0, heads.activeSpeculativeCount())
            while (queued.isNotEmpty()) queued.removeFirst().run()
            assertEquals(0, heads.activeSpeculativeCount())

            heads.startForFeed(feed2, listOf(good))
            val adopted = heads.tryAdopt(videoCacheKey(good.location, good.headers))
            assertTrue("Expected head to be adoptable after prior unstarted cancel cleaned up inFlight", adopted != null)
            adopted!!.job?.cancel()
            while (queued.isNotEmpty()) queued.removeFirst().run()
            assertFalse("Cancelled unstarted adopted head must wake awaitHeaders instead of hanging", adopted.awaitHeaders())
            assertEquals(0, heads.activeSpeculativeCount())

            val liveOwner = Any()
            infrastructure.prefetchVisibleFeedVideos(liveOwner, listOf(badUrl, badHeader, good))
            until { cached(good) >= FIRST_SCREEN_HEAD_BYTES }
            assertTrue("/good.mp4" in server.paths())
            infrastructure.stopVisibleFeedVideoPrefetch(liveOwner)
        } finally {
            scope.cancel()
            cache.release()
        }
    }

    @Test
    fun `visible feed prefetch skips a clip already locked by a live cache writer (ADR 0271)`() {
        val gate = CountDownLatch(1)
        val server = server(mapOf("/locked.mp4" to FixtureRoute.Gated(multiChunkClip, gate)))
        val clip = VideoPlaybackRequest("${server.base}/locked.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        val liveSource = infrastructure.playbackDataSourceFactory(clip, boundedLocks = true).createDataSource()
        val owner = Any()
        val opener = thread {
            runCatching {
                liveSource.open(
                    DataSpec.Builder()
                        .setUri(clip.location)
                        .setKey(videoCacheKey(clip.location, clip.headers))
                        .setLength(FIRST_SCREEN_HEAD_BYTES)
                        .build(),
                )
            }
        }
        try {
            until { server.requests.size == 1 }
            infrastructure.prefetchVisibleFeedVideos(owner, listOf(clip))
            Thread.sleep(150L)
            assertEquals(1, server.requests.size)
        } finally {
            gate.countDown()
            opener.join(5_000L)
            liveSource.close()
            infrastructure.stopVisibleFeedVideoPrefetch(owner)
        }
    }

    @Test
    fun `visible feed prefetch waits briefly for an in-flight connection to the same host to return and reuses it, while adoption bypasses the wait (ADR 0271)`() {
        val prefixSent = CountDownLatch(1)
        val tailGate = CountDownLatch(1)
        val adoptPrefixSent = CountDownLatch(1)
        val adoptTailGate = CountDownLatch(1)
        val smallClip = ByteArray(128 * 1024) { ((it * 13) xor (it ushr 4)).toByte() }
        val server = server(
            mapOf(
                "/first.mp4" to FixtureRoute.GatedTail(smallClip, prefixBytes = 16 * 1024, prefixSent = prefixSent, tailGate = tailGate),
                "/second.mp4" to FixtureRoute.Body(smallClip),
                "/busy.mp4" to FixtureRoute.GatedTail(smallClip, prefixBytes = 16 * 1024, prefixSent = adoptPrefixSent, tailGate = adoptTailGate),
                "/adopted.mp4" to FixtureRoute.Body(smallClip),
            ),
        )
        val first = VideoPlaybackRequest("${server.base}/first.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        val second = VideoPlaybackRequest("${server.base}/second.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        val busy = VideoPlaybackRequest("${server.base}/busy.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        val adopted = VideoPlaybackRequest("${server.base}/adopted.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        val hostTracker = VideoHostConnections(defaultWaitMs = 2_000L)
        val client = videoHttpClient(OkHttpClient(), hostTracker.listener)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val cache = SimpleCache(
            File(application.cacheDir, "early-heads-${System.nanoTime()}").apply { mkdirs() },
            NoOpCacheEvictor(),
            StandaloneDatabaseProvider(application),
        )
        val heads = EarlyVideoHeads(
            client = client,
            cache = cache,
            scope = scope,
            allowSpeculative = { true },
            meteredChanges = emptyFlow(),
            onPrefetched = {},
            onHeadCached = { _, _ -> },
            warm = {},
            awaitReusableSlot = { location, signal -> hostTracker.awaitReusableSlot(location, signal) },
        )
        val firstDone = CountDownLatch(1)
        val firstThread = thread {
            try {
                client.newCall(
                    Request.Builder()
                        .url(first.location)
                        .header("X-Fixture-Token", STREAM_FIXTURE_HEADERS.getValue("X-Fixture-Token"))
                        .header("Range", "bytes=0-${smallClip.size - 1}")
                        .build(),
                ).execute().use { response -> response.body.bytes() }
            } finally {
                firstDone.countDown()
            }
        }
        var busyThread: Thread? = null
        val owner = Any()
        try {
            assertTrue(prefixSent.await(3, TimeUnit.SECONDS))
            assertEquals(1, server.connections.get())
            heads.startForFeed(owner, listOf(second), maxBytes = smallClip.size.toLong())
            Thread.sleep(40L)
            assertEquals(1, server.requests.size)
            tailGate.countDown()
            assertTrue(firstDone.await(3, TimeUnit.SECONDS))
            until { cache.getCachedLength(videoCacheKey(second.location, second.headers), 0L, smallClip.size.toLong()) >= smallClip.size.toLong() }
            assertEquals(1, server.connections.get())

            busyThread = thread {
                runCatching {
                    client.newCall(
                        Request.Builder()
                            .url(busy.location)
                            .header("X-Fixture-Token", STREAM_FIXTURE_HEADERS.getValue("X-Fixture-Token"))
                            .header("Range", "bytes=0-${smallClip.size - 1}")
                            .build(),
                    ).execute().use { response -> response.body.bytes() }
                }
            }
            assertTrue(adoptPrefixSent.await(3, TimeUnit.SECONDS))
            val started = System.nanoTime()
            heads.startForFeed(owner, listOf(adopted), maxBytes = smallClip.size.toLong())
            Thread.sleep(40L)
            assertTrue("/adopted.mp4" !in server.paths())
            val adoptedHead = heads.tryAdopt(videoCacheKey(adopted.location, adopted.headers))
            assertTrue("Expected waiting head to be adoptable", adoptedHead != null)
            assertTrue(adoptedHead!!.awaitHeaders())
            val bypassElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue("Adopting a waiting head must bypass the remaining slot wait, took ${bypassElapsedMs}ms", bypassElapsedMs < 1_000L)
            adoptedHead.closeByAdopter()
            heads.stopForFeed(owner)
        } finally {
            tailGate.countDown()
            adoptTailGate.countDown()
            firstThread.join(3_000L)
            busyThread?.join(3_000L)
            scope.cancel()
            cache.release()
        }
    }

    @Test
    fun `VideoHostConnections wakes excess waiters on closed sockets, ignores overlapping delayed releases, and never blocks sibling early head calls (ADR 0271)`() {
        val earlyPrefixSent = CountDownLatch(1)
        val earlyTailGate = CountDownLatch(1)
        val closePrefixSent = CountDownLatch(1)
        val closeTailGate = CountDownLatch(1)
        val smallClip = ByteArray(128 * 1024) { ((it * 29) xor (it ushr 3)).toByte() }
        val server = server(
            mapOf(
                "/early.mp4" to FixtureRoute.GatedTail(smallClip, prefixBytes = 16 * 1024, prefixSent = earlyPrefixSent, tailGate = earlyTailGate),
                "/aborted.mp4" to FixtureRoute.GatedTail(smallClip, prefixBytes = 16 * 1024, prefixSent = closePrefixSent, tailGate = closeTailGate),
            ),
        )
        val hostTracker = VideoHostConnections(defaultWaitMs = 2_000L)
        val client = videoHttpClient(OkHttpClient(), hostTracker.listener)
        val earlyCall = client.newCall(
            Request.Builder()
                .url("${server.base}/early.mp4")
                .header("X-Fixture-Token", STREAM_FIXTURE_HEADERS.getValue("X-Fixture-Token"))
                .header("Range", "bytes=0-${smallClip.size - 1}")
                .tag(EarlyHeadCallTag::class.java, EarlyHeadCallTag)
                .build(),
        )
        val earlyThread = thread {
            runCatching { earlyCall.execute().use { it.body.bytes() } }
        }
        val abortedCall = client.newCall(
            Request.Builder()
                .url("${server.base}/aborted.mp4")
                .header("X-Fixture-Token", STREAM_FIXTURE_HEADERS.getValue("X-Fixture-Token"))
                .header("Range", "bytes=0-${smallClip.size - 1}")
                .build(),
        )
        var abortedThread: Thread? = null
        try {
            assertTrue(earlyPrefixSent.await(3, TimeUnit.SECONDS))
            val siblingWaitMs = TimeUnit.NANOSECONDS.toMillis(
                System.nanoTime().let { started ->
                    runBlocking { hostTracker.awaitReusableSlot("${server.base}/sibling.mp4") }
                    System.nanoTime() - started
                },
            )
            assertTrue("Sibling early head should not wait on another early head call, waited ${siblingWaitMs}ms", siblingWaitMs < 200L)

            abortedThread = thread {
                runCatching { abortedCall.execute().use { it.body.bytes() } }
            }
            assertTrue(closePrefixSent.await(3, TimeUnit.SECONDS))
            val waiterReady = CountDownLatch(1)
            val waiterDone = CountDownLatch(1)
            var waiterElapsedMs = -1L
            val waiterThread = thread {
                val started = System.nanoTime()
                waiterReady.countDown()
                runBlocking { hostTracker.awaitReusableSlot("${server.base}/next.mp4") }
                waiterElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                waiterDone.countDown()
            }
            assertTrue(waiterReady.await(3, TimeUnit.SECONDS))
            Thread.sleep(40L)
            assertEquals(1L, waiterDone.count)
            abortedCall.cancel()
            assertTrue(waiterDone.await(3, TimeUnit.SECONDS))
            waiterThread.join(3_000L)
            assertTrue("Closing the active socket should wake the waiter before timeout, waited ${waiterElapsedMs}ms", waiterElapsedMs < 1_000L)

            lateinit var tracked: WeakReference<Connection>
            val overlapTracker = VideoHostConnections(defaultWaitMs = 2_000L) { socket ->
                WeakReference(socket).also { tracked = it }
            }
            val syntheticUrl = "https://cdn.example/clip.mp4"
            val callA = client.newCall(Request.Builder().url(syntheticUrl).build())
            val callB = client.newCall(Request.Builder().url(syntheticUrl).build())
            val openSocket = Socket()
            val connection = object : Connection {
                private val route = Route(
                    Address(
                        uriHost = "cdn.example",
                        uriPort = 443,
                        dns = Dns.SYSTEM,
                        socketFactory = javax.net.SocketFactory.getDefault(),
                        sslSocketFactory = null,
                        hostnameVerifier = null,
                        certificatePinner = null,
                        proxyAuthenticator = okhttp3.Authenticator.NONE,
                        proxy = null,
                        protocols = listOf(Protocol.HTTP_1_1),
                        connectionSpecs = emptyList(),
                        proxySelector = java.net.ProxySelector.getDefault(),
                    ),
                    java.net.Proxy.NO_PROXY,
                    java.net.InetSocketAddress.createUnresolved("cdn.example", 443),
                )

                override fun route(): Route = route
                override fun socket(): Socket = openSocket
                override fun handshake(): Handshake? = null
                override fun protocol(): Protocol = Protocol.HTTP_1_1
            }
            overlapTracker.listener.connectionAcquired(callA, connection)
            overlapTracker.listener.connectionAcquired(callB, connection)
            overlapTracker.listener.connectionReleased(callA, connection)
            val overlapWaitMs = TimeUnit.NANOSECONDS.toMillis(
                System.nanoTime().let { started ->
                    runBlocking { overlapTracker.awaitReusableSlot(syntheticUrl, maxWaitMs = 80L) }
                    System.nanoTime() - started
                },
            )
            assertTrue("Re-acquired connection must not be treated as idle after delayed earlier release, waited ${overlapWaitMs}ms", overlapWaitMs >= 50L)
            overlapTracker.listener.connectionReleased(callB, connection)
            overlapTracker.listener.connectionAcquired(callA, connection)
            tracked.clear()
            runBlocking { withTimeout(1_000L) { overlapTracker.awaitReusableSlot(syntheticUrl) } }
        } finally {
            earlyTailGate.countDown()
            closeTailGate.countDown()
            earlyCall.cancel()
            abortedCall.cancel()
            earlyThread.join(3_000L)
            abortedThread?.join(3_000L)
        }
    }

    private fun server(routes: Map<String, FixtureRoute>, acceptDelayMs: Long = 0L): StreamFixtureServer =
        StreamFixtureServer(routes, keepAlive = true, acceptDelayMs = acceptDelayMs).also(servers::add)

    private fun setMetered(metered: Boolean) {
        val type = if (metered) ConnectivityManager.TYPE_MOBILE else ConnectivityManager.TYPE_WIFI
        val info = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, type, 0, true, NetworkInfo.State.CONNECTED)
        shadowOf(application.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(info)
    }

    private fun cached(request: VideoPlaybackRequest): Long = runBlocking { infrastructure.cachedBytes(request.location, request.headers) }

    private fun until(timeoutMs: Long = 8_000L, condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (System.nanoTime() >= deadline) throw AssertionError("Condition was not met within ${timeoutMs}ms")
            Thread.sleep(15L)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }
}
