package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal class OfflineMediaStorePartialsTest : FileBackedRepositoryTestFixture() {
    @Test
    fun `a kept partial reuses finished files, hands back unfinished bytes and asks only for the rest, and the copy holds nothing else (ADR 0298)`() = runTest {
        val directory = tempDir("reuse")
        val post = episode("1", files = 3)
        open(directory).cut(post, at = 2)
        val asked = mutableListOf<String>()
        val reused = mutableListOf<Int>()

        val store = open(directory)
        val saved = store.save(post, post.media, OWNER, partial = partial { reused += it }) { ref, file ->
            asked += "${ref.url} after ${file.takeIf(File::isFile)?.readText()}"
            file.writeText("second run")
            ref.mime
        }

        assertEquals(listOf(2), reused)
        assertEquals(listOf("2.ts after half"), asked)
        val copy = File(checkNotNull(saved.media.first().localPath)).parentFile
        assertEquals(mapOf("0.ts" to "first run", "1.ts" to "first run", "2.ts" to "second run"), copy.listFiles().orEmpty().associate { it.name to it.readText() })
        assertEquals(emptyList<File>(), partials(directory))
        assertEquals(emptyMap<String, Map<PostId, Long>>(), store.load().partials)
    }

    @Test
    fun `a file the save does not reuse, or whose type is only known once fetched and so is handed back, is asked for again and its leftovers are not kept (ADR 0298)`() = runTest {
        val directory = tempDir("untyped")
        val typed = episode("1", files = 3).media
        val post = episode("1", files = 2).copy(media = listOf(ImageRef(url = "sub", localPath = null, mime = null)) + typed, mediaCount = 4)
        open(directory).cut(post, at = 3, untyped = "text/vtt")
        val staged = partials(directory).single()
        File(staged, "3.part.scratch").writeText("scratch")
        assertEquals(setOf("0.vtt", "1.ts", "2.ts", "3.part", "3.part.scratch", "partial.json"), staged.list().orEmpty().toSet())
        val asked = mutableListOf<String?>()

        val fresh = PartialSave("mirror", keep = { true }, reuses = { it.url != "0.ts" })
        val saved = open(directory).save(post, post.media, OWNER, partial = fresh) { ref, file ->
            asked += ref.url
            if (ref.url == "sub") assertEquals("first run", file.readText())
            file.writeText("second run")
            ref.mime ?: "application/x-subrip"
        }

        assertEquals(listOf("sub", "0.ts", "2.ts"), asked)
        assertEquals(setOf("0.srt", "1.ts", "2.ts", "3.ts"), File(checkNotNull(saved.media.first().localPath)).parentFile.list().orEmpty().toSet())
    }

    @Test
    fun `a changed tail drops the files from its start on and keeps the ones before, and an unchanged one keeps them all (ADR 0298)`() = runTest {
        val directory = tempDir("tail")
        val post = episode("1", files = 4)
        suspend fun asked(tail: PartialTail): List<String?> {
            val asked = mutableListOf<String?>()
            runCatching {
                open(directory).save(post, post.media, OWNER, partial = PartialSave("mirror", keep = { true }, tail = tail)) { ref, file ->
                    asked += ref.url.takeUnless { file.exists() } ?: "${ref.url} continued"
                    file.writeText("bytes")
                    if (ref.url == "3.ts") throw TransitFailed(IOException("Lost"))
                    ref.mime
                }
            }
            return asked
        }

        assertEquals(listOf("0.ts", "1.ts", "2.ts", "3.ts"), asked(PartialTail(2, "dub")))
        assertEquals(listOf("3.ts continued"), asked(PartialTail(2, "dub")))
        assertEquals(listOf("2.ts", "3.ts"), asked(PartialTail(2, "other dub")))
        assertEquals(listOf("1.ts", "2.ts", "3.ts"), asked(PartialTail(1, "other dub")))
        open(directory).save(post, post.media, OWNER, partial = partial()) { ref, file -> file.writeText("bytes"); ref.mime }
        assertEquals(setOf("0.ts", "1.ts", "2.ts", "3.ts"), open(directory).find(post.id)?.media?.first()?.localPath?.let { File(it).parentFile.list()?.toSet() })
    }

    @Test
    fun `cancelling keeps a partial when the caller does, and a failure it does not keep leaves no folder (ADR 0298)`() = runTest {
        val directory = tempDir("keep")
        val post = episode("1", files = 2)
        val store = open(directory)
        val started = CompletableDeferred<Unit>()
        val saving = async {
            store.save(post, post.media, OWNER, partial = partial()) { _, _ ->
                started.complete(Unit)
                awaitCancellation()
            }
        }
        started.await()
        saving.cancelAndJoin()
        assertEquals(1, partials(directory).size)

        assertTrue(runCatching { store.save(post, post.media, OWNER, partial = PartialSave("mirror", keep = { false })) { _, _ -> throw IOException("Broken") } }.isFailure)

        assertEquals(emptyList<File>(), partials(directory))
        assertEquals(0L, store.load().bytes)
    }

    @Test
    fun `a partial whose owner was removed while it ran is not kept (ADR 0298)`() = runTest {
        for (clearAll in listOf(false, true)) {
            val directory = tempDir("removed-$clearAll")
            val post = episode("1", files = 2)
            val store = open(directory)
            runCatching {
                store.save(post, post.media, OWNER, partial = partial()) { _, file ->
                    file.writeText("half")
                    if (clearAll) store.clear() else store.removeOwner(OWNER)
                    throw TransitFailed(IOException("Lost"))
                }
            }

            assertEquals(emptyList<File>(), partials(directory))
        }
    }

    @Test
    fun `each identity has its own partial, and a post keeps only its latest few (ADR 0298)`() = runTest {
        val directory = tempDir("identities")
        val post = episode("1", files = 2)
        val store = open(directory)
        val reused = mutableListOf<Int>()
        repeat(5) { mirror ->
            store.cut(post, at = 1, identity = "mirror $mirror") { reused += it }
            partials(directory).forEach { folder -> folder.setLastModified(folder.lastModified() - 10_000L) }
        }
        assertEquals(List(5) { 0 }, reused)
        assertEquals(3, partials(directory).size)

        reused.clear()
        store.cut(post, at = 1, identity = "mirror 4") { reused += it }
        store.cut(post, at = 1, identity = "mirror 0") { reused += it }

        assertEquals(listOf(1, 0), reused)
    }

    @Test
    fun `discarding a post, keeping only queued posts and clearing each delete the partials they cover (ADR 0298)`() = runTest {
        val directory = tempDir("ownership")
        val store = open(directory)
        val posts = listOf("1", "2", "3").map { episode(it, files = 2) }
        posts.forEach { store.cut(it, at = 1) }
        fun left() = store.snapshot.value!!.partials[OWNER].orEmpty().keys
        store.load()
        assertEquals(posts.map { it.id }.toSet(), left())

        store.discardPartials(posts[0].id)
        assertEquals(setOf(posts[1].id, posts[2].id), left())

        open(directory).keepPartials(setOf(posts[2].id))
        assertEquals(1, partials(directory).size)
        store.refresh()
        assertEquals(setOf(posts[2].id), left())

        store.clear()
        assertEquals(emptySet<PostId>(), left())
        assertEquals(emptyList<File>(), partials(directory))
    }

    @Test
    fun `a partial counts in the bytes after a restart but never as a copy on the device (ADR 0298)`() = runTest {
        val directory = tempDir("snapshot")
        val post = episode("1", files = 2)
        val running = open(directory).apply { load() }
        running.cut(post, at = 1)
        val onDisk = partials(directory).single().listFiles().orEmpty().sumOf(File::length)

        for (store in listOf(running, open(directory))) {
            val snapshot = store.load()
            assertEquals(OfflineMediaSnapshot(bytes = onDisk, partials = mapOf(OWNER to mapOf(post.id to onDisk))), snapshot)
            assertNull(store.find(post.id))
        }
    }

    @Test
    fun `a partial without a readable record, or under another post's name, is swept at the next load (ADR 0298)`() = runTest {
        val directory = tempDir("sweep")
        val store = open(directory)
        val posts = listOf("1", "2", "3").map { episode(it, files = 2) }
        posts.forEach { store.cut(it, at = 1) }
        val (bare, garbled, moved) = partials(directory)
        File(bare, "partial.json").delete()
        File(garbled, "partial.json").writeText("{")
        assertTrue(moved.renameTo(File(directory, moved.name.dropLast(1) + "x")))

        assertEquals(OfflineMediaSnapshot(), open(directory).load())
        assertFalse(directory.listFiles().orEmpty().any())
    }

    @Test
    fun `a resumed episode's new file and its folder are on disk before the copy is promoted (ADR 0022, 0298)`() = runTest {
        val directory = tempDir("synced-resume")
        val post = episode("1", files = 3)
        open(directory).cut(post, at = 2)
        val operations = RecordingFileOperations()

        OfflineMediaStore(directory, StandardTestDispatcher(testScheduler), OfflineManifest.serializer(), operations)
            .save(post, post.media, OWNER, partial = partial()) { ref, file -> file.writeText("second run"); ref.mime }

        assertEquals(listOf("sync 2.part", "sync folder .partial"), operations.beforeManifest().filter { it.startsWith("sync") })
    }

    private fun TestScope.open(directory: File) = OfflineMediaStore(directory, StandardTestDispatcher(testScheduler))

    private suspend fun OfflineMediaStore.cut(
        post: Post,
        at: Int,
        identity: String = "mirror",
        untyped: String? = null,
        onReused: suspend (Int) -> Unit = {},
    ) {
        val failure = runCatching {
            save(post, post.media, OWNER, partial = PartialSave(identity, keep = { it is TransitFailed }, onReused = onReused)) { ref, file ->
                if (post.media.indexOf(ref) == at) {
                    file.writeText("half")
                    throw TransitFailed(IOException("Lost"))
                }
                file.writeText("first run")
                ref.mime ?: untyped
            }
        }.exceptionOrNull()
        assertTrue(failure.toString(), failure is TransitFailed)
    }

    private fun partial(onReused: suspend (Int) -> Unit = {}) = PartialSave("mirror", keep = { true }, onReused = onReused)

    private fun partials(directory: File) = directory.listFiles().orEmpty().filter { it.name.startsWith(".partial-") }

    private fun episode(id: String, files: Int): Post {
        val media = List(files) { ImageRef(url = "$it.ts", localPath = null, mime = "video/mp2t") }
        return samplePost(id, null).copy(media = media, full = media.first(), mediaCount = files)
    }

    private companion object {
        const val OWNER = "series:custom_aniyomi_7\n/anime"
    }
}
