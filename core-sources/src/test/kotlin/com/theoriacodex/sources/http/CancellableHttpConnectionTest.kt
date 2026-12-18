package com.theoriacodex.sources.http

import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test

class CancellableHttpConnectionTest {
    @Test
    fun `cancelling the caller returns at once and disconnects a stalled read (ADR 0051)`() = runBlocking {
        val reading = CompletableDeferred<Unit>()
        val allowDisconnect = CountDownLatch(1)
        val disconnected = CompletableFuture<Boolean>()
        val readFinished = CompletableDeferred<Boolean>()
        val connection = object : HttpURLConnection(URI("http://127.0.0.1").toURL()) {
            override fun connect() = Unit
            override fun usingProxy() = false
            override fun disconnect() {
                disconnected.complete(allowDisconnect.await(5, TimeUnit.SECONDS))
            }
        }
        val call = launch {
            executeCancellableHttpConnection(connection) {
                reading.complete(Unit)
                readFinished.complete(disconnected.completeOnTimeout(false, 10, TimeUnit.SECONDS).join())
            }
        }
        try {
            withTimeout(5_000L) { reading.await() }
            withTimeout(1_000L) { call.cancelAndJoin() }
            assertTrue(call.isCancelled)
            allowDisconnect.countDown()
            assertTrue("disconnect blocked the caller", withTimeout(2_000L) { readFinished.await() })
        } finally {
            allowDisconnect.countDown()
            disconnected.complete(false)
        }
    }
}
