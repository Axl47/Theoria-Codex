package com.theoriacodex.app.update

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UpdateTransportTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun `bounded downloads publish under the release's own file and truncation or overflow leave it alone (ADR 0204)`() = runBlocking {
        val manager = manager { StubConnection(ByteArrayInputStream("good".toByteArray()), 4) }
        val published = manager.apk(UpdateKey(1, 11))
        manager.newStagingFile().let { staged ->
            manager.stage(remote(4), staged) {}.getOrThrow()
            assertFalse(published.exists())
            manager.publish(staged, UpdateKey(1, 11))
        }
        assertEquals("update-1-11.apk", published.name)
        for ((body, expected) in listOf("short" to 6L, "too large" to null)) {
            val failing = manager { StubConnection(body.byteInputStream()) }
            val staged = failing.newStagingFile()
            assertTrue(failing.stage(remote(expected), staged) {}.isFailure)
            assertEquals("good", published.readText())
            assertEquals(listOf(staged.name, published.name).sorted(), temporary.root.updateFiles())
            staged.delete()
        }
    }

    @Test fun `the overall download deadline fails the transfer and leaves every other file`() = runBlocking {
        val stalled = object : InputStream() {
            override fun read(): Int { Thread.sleep(5_000); return -1 }
        }
        val manager = manager(timeoutMs = 50) { StubConnection(stalled) }
        temporary.root.updateFile("update-1-11.apk").writeText("previous")
        val result = withTimeout(1_000) { manager.stage(remote(null), manager.newStagingFile()) {} }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("timed out") == true)
        assertEquals("previous", manager.apk(UpdateKey(1, 11)).readText())
    }

    @Test fun `cancelled late reads cannot publish over a retry or keep their staging file (ADR 0204)`() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val oldFinished = CountDownLatch(1)
        val oldStream = object : InputStream() {
            private var readOnce = false
            override fun read(): Int = error("bulk read expected")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (readOnce) return -1
                started.countDown()
                while (true) {
                    try { release.await(); break } catch (_: InterruptedException) { }
                }
                readOnce = true
                "old".toByteArray().copyInto(buffer, offset)
                return 3
            }
            override fun close() { oldFinished.countDown() }
        }
        val attempts = AtomicInteger()
        val manager = manager {
            if (attempts.getAndIncrement() == 0) StubConnection(oldStream) else StubConnection("new".byteInputStream())
        }
        val abandoned = manager.newStagingFile()
        val old = async { manager.stage(remote(null), abandoned) {} }
        try {
            kotlinx.coroutines.yield()
            assertTrue(started.await(3, TimeUnit.SECONDS))
            withTimeout(1_000) { old.cancelAndJoin() }
            val retry = manager.newStagingFile()
            manager.stage(remote(null), retry) {}.getOrThrow()
            manager.publish(retry, UpdateKey(1, 11))
        } finally { release.countDown() }
        assertTrue(oldFinished.await(3, TimeUnit.SECONDS))
        withTimeout(1_000) {
            while (abandoned.exists()) kotlinx.coroutines.delay(10)
        }
        assertEquals("new", manager.apk(UpdateKey(1, 11)).readText())
        assertEquals(listOf("update-1-11.apk"), temporary.root.updateFiles())
    }

    @Test fun `an update file needs a positive release and version (ADR 0204)`() {
        val manager = manager { StubConnection("unused".byteInputStream()) }
        for (key in listOf(UpdateKey(0, 11), UpdateKey(-1, 11), UpdateKey(1, 0), UpdateKey(1, -3))) {
            assertThrows(IllegalArgumentException::class.java) { manager.apk(key) }
        }
    }

    private fun manager(timeoutMs: Long = 300_000L, connection: () -> HttpURLConnection) = ApkDownloadManager(
        context = FilesContext(temporary.root),
        legacyFileName = LEGACY_APK,
        transport = HttpApkTransport({ connection() }, maximumBytes = 8),
        timeoutMs = timeoutMs,
    )

    private fun remote(size: Long?) = RemoteUpdate(1, "v0.1.1", 11, "abcdef0", "https://example.test/app.apk", size)

    private class StubConnection(private val stream: InputStream, private val length: Long = -1) : HttpURLConnection(URL("https://example.test")) {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getResponseCode() = 200
        override fun getContentLengthLong() = length
        override fun getInputStream(): InputStream = stream
    }
}
