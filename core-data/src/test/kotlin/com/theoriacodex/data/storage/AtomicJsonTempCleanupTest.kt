package com.theoriacodex.data.storage

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AtomicJsonTempCleanupTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `opening a store deletes only leftover temp files older than the live file (ADR 0032)`() = runBlocking {
        val file = tempFolder.root.resolve("state.json")
        file.writeText("""{"value":"live"}""")
        val now = System.currentTimeMillis()
        file.setLastModified(now - 10_000)
        val leftover = sibling("state.json.4821.tmp", now - 20_000)
        val negativeLeftover = sibling("state.json.-17.tmp", now - 20_000)
        val newer = sibling("state.json.9933.tmp", now)
        val untouched = listOf(
            sibling("other.json.4821.tmp", now - 20_000),
            sibling("state.json.interrupted.tmp", now - 20_000),
            sibling("state.json.bak.json.12.tmp", now - 20_000),
            sibling("state.json.corrupt-3-abc", now - 20_000),
        )

        val read = AtomicJsonFileStore().read(file, Payload("fallback"), Payload.serializer())

        assertEquals(Payload("live"), read)
        assertFalse(leftover.exists())
        assertFalse(negativeLeftover.exists())
        assertTrue(newer.exists())
        assertTrue(untouched.all(File::exists))
        assertEquals("""{"value":"live"}""", file.readText())
    }

    @Test
    fun `leftover temp files stay while the store file does not exist (ADR 0032)`() = runBlocking {
        val file = tempFolder.root.resolve("state.json")
        val leftover = sibling("state.json.4821.tmp", System.currentTimeMillis() - 20_000)

        assertEquals(Payload("fallback"), AtomicJsonFileStore().read(file, Payload("fallback"), Payload.serializer()))
        assertTrue(leftover.exists())
    }

    @Test
    fun `an in-flight write survives a concurrent open even when its temp file looks older (ADR 0032)`() = runBlocking {
        val file = tempFolder.root.resolve("intent.json")
        file.writeText("""{"value":"old"}""")
        val written = CountDownLatch(1)
        val release = CountDownLatch(1)
        var inFlight: File? = null
        val operations = object : AtomicFileOperations {
            override fun createTempFile(target: File): File =
                File.createTempFile("${target.name}.", ".tmp", target.parentFile).also { inFlight = it }

            override fun writeAndSync(file: File, bytes: ByteArray) {
                super.writeAndSync(file, bytes)
                file.setLastModified(System.currentTimeMillis() - 60_000)
                written.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }

            override fun moveAtomically(tempFile: File, target: File) {
                Files.move(tempFile.toPath(), target.toPath(), REPLACE_EXISTING)
            }

            override fun replace(tempFile: File, target: File) = moveAtomically(tempFile, target)
        }
        val store = AtomicJsonFileStore(Dispatchers.IO, operations)
        val writing = async(Dispatchers.IO) {
            store.writeIntent(file, Payload("new"), Payload.serializer(), maxBytes = 100)
        }
        assertTrue(written.await(5, TimeUnit.SECONDS))

        assertEquals(Payload("old"), store.read(file, Payload("fallback"), Payload.serializer()))
        assertTrue(requireNotNull(inFlight).exists())

        release.countDown()
        writing.await()
        assertEquals(Payload("new"), store.read(file, Payload("fallback"), Payload.serializer()))
    }

    private fun sibling(name: String, modified: Long): File {
        return tempFolder.root.resolve(name).apply {
            writeText("")
            setLastModified(modified)
        }
    }

    @Serializable
    private data class Payload(val value: String)
}
