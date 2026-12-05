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
    fun `the first open deletes every leftover temp file of its store and nothing else (ADR 0032)`() = runBlocking {
        val file = tempFolder.root.resolve("state.json")
        file.writeText("""{"value":"live"}""")
        val leftovers = listOf(sibling("state.json.4821.tmp"), sibling("state.json.-17.tmp"))
        val untouched = listOf(
            sibling("other.json.4821.tmp"),
            sibling("state.json.interrupted.tmp"),
            sibling("state.json.bak.json.12.tmp"),
            sibling("state.json.corrupt-3-abc"),
            tempFolder.root.resolve("state.json.77.tmp").apply { mkdir() },
        )

        assertEquals(Payload("live"), AtomicJsonFileStore().read(file, Payload("fallback"), Payload.serializer()))

        assertTrue(leftovers.none(File::exists))
        assertTrue(untouched.all(File::exists))
        assertEquals("""{"value":"live"}""", file.readText())
        val later = sibling("state.json.9933.tmp")
        AtomicJsonFileStore().read(file, Payload("fallback"), Payload.serializer())
        assertTrue(later.exists())
    }

    @Test
    fun `leftover temp files go even when the store file does not exist (ADR 0032)`() = runBlocking {
        val file = tempFolder.root.resolve("state.json")
        val leftover = sibling("state.json.4821.tmp")

        assertEquals(Payload("fallback"), AtomicJsonFileStore().read(file, Payload("fallback"), Payload.serializer()))
        assertFalse(leftover.exists())
    }

    @Test
    fun `the first write also deletes leftover temp files of a store that is never read (ADR 0032)`() = runBlocking {
        val file = tempFolder.root.resolve("intent.json")
        val leftover = sibling("intent.json.4821.tmp")

        AtomicJsonFileStore().writeIntent(file, Payload("new"), Payload.serializer(), maxBytes = 100)

        assertFalse(leftover.exists())
        assertEquals("""{"value":"new"}""", file.readText())
    }

    @Test
    fun `a write whose temp file another process deletes before its rename writes again (ADR 0032)`() = runBlocking {
        val file = tempFolder.root.resolve("intent.json")
        file.writeText("""{"value":"old"}""")
        val written = CountDownLatch(1)
        val release = CountDownLatch(1)
        val tempFiles = mutableListOf<File>()
        val operations = pausingOperations(tempFiles, written, release)
        val writing = async(Dispatchers.IO) {
            AtomicJsonFileStore(Dispatchers.IO, operations).writeIntent(file, Payload("new"), Payload.serializer(), maxBytes = 100)
        }
        assertTrue(written.await(5, TimeUnit.SECONDS))

        assertTrue(tempFiles.single().delete())
        assertEquals(Payload("old"), AtomicJsonFileStore().read(file, Payload("fallback"), Payload.serializer()))

        release.countDown()
        writing.await()
        assertEquals(2, tempFiles.size)
        assertEquals(Payload("new"), AtomicJsonFileStore().read(file, Payload("fallback"), Payload.serializer()))
    }

    @Test
    fun `a write in flight in this process keeps its temp file through the first read of its store (ADR 0032)`() = runBlocking {
        val file = tempFolder.root.resolve("state.json")
        file.writeText("""{"value":"old"}""")
        val written = CountDownLatch(1)
        val release = CountDownLatch(1)
        val tempFiles = mutableListOf<File>()
        val operations = pausingOperations(tempFiles, written, release)
        val writing = async(Dispatchers.IO) {
            AtomicJsonFileStore(Dispatchers.IO, operations).write(file, Payload("new"), Payload.serializer())
        }
        assertTrue(written.await(5, TimeUnit.SECONDS))

        assertEquals(Payload("old"), AtomicJsonFileStore().read(file, Payload("fallback"), Payload.serializer()))
        assertTrue(tempFiles.single().exists())

        release.countDown()
        writing.await()
        assertEquals(1, tempFiles.size)
        assertEquals(Payload("new"), AtomicJsonFileStore().read(file, Payload("fallback"), Payload.serializer()))
    }

    private fun pausingOperations(tempFiles: MutableList<File>, written: CountDownLatch, release: CountDownLatch) =
        object : AtomicFileOperations {
            override fun createTempFile(target: File): File =
                File.createTempFile("${target.name}.", ".tmp", target.parentFile).also { tempFiles += it }

            override fun writeAndSync(file: File, bytes: ByteArray) {
                super.writeAndSync(file, bytes)
                written.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }

            override fun moveAtomically(tempFile: File, target: File) {
                Files.move(tempFile.toPath(), target.toPath(), REPLACE_EXISTING)
            }

            override fun replace(tempFile: File, target: File) = moveAtomically(tempFile, target)
        }

    private fun sibling(name: String): File = tempFolder.root.resolve(name).apply { writeText("") }

    @Serializable
    private data class Payload(val value: String)
}
