package com.theoriacodex.sources.http

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HostRateLimitHoldTest {
    private val now = AtomicLong(START)
    private val tracker = HostOutageTracker(clock = now::get, outageMs = FLOOR)

    private fun holdAfter(retryAfter: String?): Long? {
        val fresh = HostOutageTracker(clock = now::get, outageMs = FLOOR)
        fresh.recordResponse("https://site.test/", 429, retryAfter?.let { mapOf("Retry-After" to listOf(it)) } ?: emptyMap())
        return fresh.rateLimits()["site.test"]?.minus(now.get())
    }

    private fun httpDate(epochMs: Long) = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(epochMs).atOffset(ZoneOffset.UTC))

    @Test fun `Retry-After is read as seconds or a date, never shorter than the floor or longer than an hour (ADR 0315)`() {
        assertEquals(FLOOR, holdAfter(null))
        assertEquals(FLOOR, holdAfter("soon"))
        assertEquals(FLOOR, holdAfter("-30"))
        assertEquals(FLOOR, holdAfter("5"))
        assertEquals(1_800_000L, holdAfter("1800"))
        assertEquals(HOUR, holdAfter("86400"))
        assertEquals(HOUR, holdAfter("99999999999999999999999"))
        assertEquals(1_800_000L, holdAfter(httpDate(now.get() + 1_800_000L)))
        assertEquals(HOUR, holdAfter(httpDate(now.get() + 5 * HOUR)))
        assertEquals(FLOOR, holdAfter(httpDate(now.get() - HOUR)))
        assertEquals(1_800_000L, holdAfter("+1800"))
        assertEquals(1_800_000L, holdAfter(" 1800 "))
    }

    @Test fun `restored holds keep their expiry, merge with live ones by the later, and drop what is expired, too far ahead or not a host (ADR 0315)`() {
        tracker.recordResponse("https://live.test/", 429, mapOf("Retry-After" to listOf("1800")))
        tracker.recordChallenge("https://challenged.test/", RefusedRequest("https://challenged.test/", "agent"))
        tracker.restoreRateLimits(
            mapOf(
                "live.test" to now.get() + 600_000L,
                "kept.test" to now.get() + 120_000L,
                "challenged.test" to now.get() + 120_000L,
                "expired.test" to now.get(),
                "ahead.test" to now.get() + 10 * HOUR,
                "Upper.test" to now.get() + 120_000L,
                "x.test/path" to now.get() + 120_000L,
            ),
        )

        assertEquals(
            mapOf(
                "live.test" to now.get() + 1_800_000L,
                "kept.test" to now.get() + 120_000L,
                "challenged.test" to now.get() + 120_000L,
                "ahead.test" to now.get() + HOUR,
            ),
            tracker.rateLimits(),
        )
        assertTrue(tracker.isRateLimited("https://img.kept.test/1.jpg"))
        now.addAndGet(120_000L)
        assertEquals(setOf("live.test", "ahead.test"), tracker.rateLimits().keys)
    }

    @Test fun `random records, restores, clears and passes leave every host the latest hold any of them asked for (ADR 0315)`() {
        val random = Random(SEED)
        val model = HashMap<String, Long>()
        repeat(2_000) { step ->
            val host = HOSTS.random(random)
            when (random.nextInt(7)) {
                0, 1 -> {
                    val seconds = listOf(null, 0L, 30L, 300L, 1_800L, 7_200L).random(random)
                    tracker.recordResponse("https://$host/x", 429, seconds?.let { mapOf("Retry-After" to listOf("$it")) } ?: emptyMap())
                    model.merge(host, now.get() + maxOf(FLOOR, minOf(HOUR, (seconds ?: 0L) * 1_000L)), ::maxOf)
                }
                2 -> {
                    val until = now.get() + random.nextLong(-HOUR, 3 * HOUR)
                    tracker.restoreRateLimits(mapOf(host to until))
                    if (until > now.get()) model.merge(host, minOf(until, now.get() + HOUR), ::maxOf)
                }
                3 -> tracker.record("https://$host/", HostOutageKind.MAINTENANCE)
                4 -> tracker.recordChallenge("https://$host/", RefusedRequest("https://$host/", "agent"))
                5 -> if (random.nextBoolean()) tracker.clear(host) else tracker.pass(host)
                else -> now.addAndGet(listOf(1L, FLOOR - 1, FLOOR, random.nextLong(HOUR)).random(random))
            }
            model.values.removeAll { it <= now.get() }
            assertEquals("seed $SEED step $step", model, tracker.rateLimits())
        }
    }

    @Test fun `concurrent records and restores on real threads keep the latest hold for every host (ADR 0315)`() {
        val random = Random(SEED)
        repeat(200) { round ->
            val expected = HashMap(tracker.rateLimits())
            val plans = List(WORKERS) { List(8) { HOSTS.random(random) to random.nextLong(1, 2 * HOUR) } }
            val barrier = CyclicBarrier(WORKERS)
            plans.mapIndexed { worker, plan ->
                thread {
                    barrier.await()
                    plan.forEach { (host, ms) ->
                        when (worker % 4) {
                            0 -> tracker.recordResponse("https://$host/", 429, mapOf("Retry-After" to listOf("${ms / 1_000L}")))
                            1 -> tracker.restoreRateLimits(mapOf(host to now.get() + ms))
                            2 -> tracker.clear(host)
                            else -> tracker.recordChallenge("https://$host/", RefusedRequest("https://$host/", "agent"))
                        }
                    }
                }
            }.forEach(Thread::join)
            plans.forEachIndexed { worker, plan ->
                plan.forEach { (host, ms) ->
                    when (worker % 4) {
                        0 -> expected.merge(host, now.get() + maxOf(FLOOR, minOf(HOUR, ms / 1_000L * 1_000L)), ::maxOf)
                        1 -> expected.merge(host, now.get() + minOf(ms, HOUR), ::maxOf)
                    }
                }
            }
            assertEquals("seed $SEED round $round", expected, tracker.rateLimits())
            now.addAndGet(random.nextLong(HOUR))
        }
    }

    @Test fun `a hold restored after a restart keeps the next request from reaching the host (ADR 0315)`() = runBlocking {
        val hits = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                hits.incrementAndGet()
                exchange.responseHeaders.add("Retry-After", "900")
                exchange.sendResponseHeaders(429, -1)
                exchange.close()
            }
            start()
        }
        val url = "http://127.0.0.1:${server.address.port}/api"
        try {
            val before = HostOutageTracker(clock = now::get)
            runCatching { DefaultSourceHttpClient(maxRetries = 2, retryBaseDelayMs = 1L, outages = before).get(url) }
            val stored = before.rateLimits()
            now.addAndGet(60_000L)

            val after = HostOutageTracker(clock = now::get)
            after.restoreRateLimits(stored)
            val refused = runCatching { DefaultSourceHttpClient(maxRetries = 2, retryBaseDelayMs = 1L, outages = after).get(url) }.exceptionOrNull()

            assertEquals(HostOutageKind.RATE_LIMITED, (refused as HostUnavailableException).kind)
            assertEquals(1, hits.get())
            assertEquals(mapOf("127.0.0.1" to START + 900_000L), after.rateLimits())
        } finally {
            server.stop(0)
        }
    }

    @Test fun `two requests limited at the same moment both fail once and the longer Retry-After holds (ADR 0315)`() = runBlocking {
        val hits = AtomicInteger()
        val bothArrived = CountDownLatch(2)
        val pool = Executors.newFixedThreadPool(2)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = pool
            createContext("/") { exchange ->
                hits.incrementAndGet()
                bothArrived.countDown()
                bothArrived.await(5, TimeUnit.SECONDS)
                if (exchange.requestURI.path == "/long") exchange.responseHeaders.add("Retry-After", "2400")
                exchange.sendResponseHeaders(429, -1)
                exchange.close()
            }
            start()
        }
        val base = "http://127.0.0.1:${server.address.port}"
        val client = DefaultSourceHttpClient(maxRetries = 2, retryBaseDelayMs = 1L, outages = tracker)
        try {
            val failures = listOf("/short", "/long").map { path ->
                async(Dispatchers.IO) { runCatching { client.get(base + path) }.exceptionOrNull() }
            }.awaitAll()

            assertTrue(failures.all { (it as? HostUnavailableException)?.kind == HostOutageKind.RATE_LIMITED })
            assertEquals(2, hits.get())
            assertEquals(mapOf("127.0.0.1" to START + 2_400_000L), tracker.rateLimits())
            assertTrue(runCatching { client.get("$base/again") }.exceptionOrNull() is HostUnavailableException)
            assertEquals(2, hits.get())
        } finally {
            server.stop(0)
            pool.shutdownNow()
        }
    }

    private companion object {
        const val START = 1_700_000_000_000L
        const val FLOOR = 600_000L
        const val HOUR = 3_600_000L
        const val SEED = 533
        const val WORKERS = 4
        val HOSTS = listOf("example.org", "api.example.org", "other.example.org", "badexample.org", "example.net")
    }
}
