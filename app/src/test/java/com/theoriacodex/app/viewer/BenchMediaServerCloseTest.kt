package com.theoriacodex.app.viewer

import java.io.IOException
import java.net.Socket
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BenchMediaServerCloseTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `connections arriving while the server closes never throw on its threads`() {
        val uncaught = CopyOnWriteArrayList<Throwable>()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, error -> uncaught += error }
        try {
            repeat(ROUNDS) {
                val server = BenchMediaServer(folder.root, bytesPerSecond = UNCAPPED, ttfbMs = 0L)
                val connected = CountDownLatch(1)
                val client = thread { connectUntilRefused(URI(server.baseUrl).port, connected) }
                assertTrue(connected.await(WAIT_SECONDS, TimeUnit.SECONDS))
                server.close()
                client.join()
            }
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous)
        }
        assertEquals(emptyList<Throwable>(), uncaught.toList())
    }

    private fun connectUntilRefused(port: Int, connected: CountDownLatch) {
        while (true) {
            try {
                Socket(LOOPBACK, port).close()
            } catch (_: IOException) {
                return
            }
            connected.countDown()
        }
    }

    private companion object {
        const val ROUNDS = 300
        const val UNCAPPED = 1_000_000_000L
        const val WAIT_SECONDS = 5L
        const val LOOPBACK = "127.0.0.1"
    }
}
