package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.AtomicFileOperations
import com.theoriacodex.data.storage.DefaultAtomicFileOperations
import com.theoriacodex.domain.model.Post
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.KSerializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal class OfflineCatalogIndexTest : FileBackedRepositoryTestFixture() {
    @Test
    fun `a restarted store loads its catalog from the index without decoding a manifest (ADR 0314)`() = runTest {
        val directory = tempDir("indexed")
        val posts = (1..20).map(::gallery)
        val writer = OfflineMediaStore(directory)
        posts.forEach { writer.save(it, it.media, "series:a") { ref, file -> file.writeText(ref.url!!); null } }
        writer.retain(posts.first().id, "codex:b")

        val reads = AtomicInteger()
        val restarted = OfflineMediaStore(directory, Dispatchers.IO, counting(reads))
        val loaded = restarted.load()

        assertEquals(0, reads.get())
        assertEquals(writer.snapshot.value, loaded)
        assertEquals(scan(directory), loaded)
    }

    @Test
    fun `a missing, unreadable, unknown, outdated, duplicated or half-written index is rebuilt from the folders (ADR 0314)`() = runTest {
        val damages = mapOf<String, (File) -> Unit>(
            "missing" to { it.delete() },
            "unreadable" to { it.writeText("{not json") },
            "unknown version" to { it.writeText(it.readText().replace("\"version\":1", "\"version\":99")) },
            "older manifest rules" to { it.writeText(it.readText().replace("\"manifestVersion\":3", "\"manifestVersion\":2")) },
            "older post schema" to { it.writeText(it.readText().replace(Regex("\"postSchema\":\\d+"), "\"postSchema\":0")) },
            "another folder" to { it.writeText(it.readText().replaceFirst("\"folder\":\"", "\"folder\":\"/moved")) },
            "a folder listed twice" to { index -> index.editCopies { it + it.first() } },
            "half written" to { it.writeText(it.readText().take(it.length().toInt() / 2)) },
        )
        for ((name, damage) in damages) {
            val directory = tempDir(name.replace(' ', '-'))
            val posts = (1..3).map(::gallery)
            val writer = OfflineMediaStore(directory)
            posts.forEach { writer.save(it, it.media, "codex:a") { ref, file -> file.writeText(ref.url!!); null } }
            damage(File(directory, OFFLINE_CATALOG_INDEX))
            File(directory, "$OFFLINE_CATALOG_INDEX.pending").writeText("left by a killed write")

            val reads = AtomicInteger()
            val loaded = OfflineMediaStore(directory, Dispatchers.IO, counting(reads)).load()

            assertEquals(name, writer.snapshot.value, loaded)
            assertEquals(name, posts.size, reads.get())
            assertFalse(name, File(directory, "$OFFLINE_CATALOG_INDEX.pending").exists())
            val reloaded = AtomicInteger()
            assertEquals(name, loaded, OfflineMediaStore(directory, Dispatchers.IO, counting(reloaded)).load())
            assertEquals(name, 0, reloaded.get())
        }
    }

    @Test
    fun `the disk wins over the index for an edited, deleted or unindexed copy, and the index repairs itself (ADR 0314)`() = runTest {
        val directory = tempDir("disagrees")
        val (edited, deleted, gone, added, kept) = (1..5).map(::gallery)
        val writer = OfflineMediaStore(directory)
        listOf(edited, deleted, gone, kept).forEach { writer.save(it, it.media, "codex:a") { ref, file -> file.writeText(ref.url!!); null } }
        val index = File(directory, OFFLINE_CATALOG_INDEX).readBytes()
        writer.retain(edited.id, "codex:b")
        writer.save(added, added.media, "codex:a") { ref, file -> file.writeText(ref.url!!); null }
        writer.removeOwner("codex:a", gone.id)
        File(writer.find(deleted.id)!!.media.first().localPath!!).parentFile.parentFile.resolve("manifest.json").delete()
        File(directory, OFFLINE_CATALOG_INDEX).writeBytes(index)

        val reads = AtomicInteger()
        val loaded = OfflineMediaStore(directory, Dispatchers.IO, counting(reads)).load()

        assertEquals(scan(directory), loaded)
        assertEquals(mapOf("codex:a" to setOf(edited.id, added.id, kept.id), "codex:b" to setOf(edited.id)), loaded.postsByOwner)
        assertEquals(2, reads.get())
        val reloaded = AtomicInteger()
        assertEquals(loaded, OfflineMediaStore(directory, Dispatchers.IO, counting(reloaded)).load())
        assertEquals(0, reloaded.get())
    }

    @Test
    fun `an index entry naming a page outside its folder or the wrong number of lead pages is read from its manifest (ADR 0314)`() = runTest {
        val directory = tempDir("bad-entries")
        val posts = (1..3).map(::gallery)
        val writer = OfflineMediaStore(directory)
        posts.forEach { writer.save(it, it.media, "codex:a") { ref, file -> file.writeText(ref.url!!); null } }
        File(directory, OFFLINE_CATALOG_INDEX).editCopies { (escaping, short, kept) ->
            val lead = escaping.getValue("lead").jsonArray
            val outside = JsonObject(lead.first().jsonObject + ("path" to JsonPrimitive("../escaped.png")))
            listOf(
                JsonObject(escaping + ("lead" to JsonArray(listOf(outside) + lead.drop(1)))),
                JsonObject(short + ("lead" to JsonArray(short.getValue("lead").jsonArray.dropLast(1)))),
                kept,
            )
        }

        val reads = AtomicInteger()
        val loaded = OfflineMediaStore(directory, Dispatchers.IO, counting(reads)).load()

        assertEquals(scan(directory), loaded)
        assertEquals(2, reads.get())
        val reloaded = AtomicInteger()
        assertEquals(loaded, OfflineMediaStore(directory, Dispatchers.IO, counting(reloaded)).load())
        assertEquals(0, reloaded.get())
    }

    @Test
    fun `an empty catalog leaves no index, whether its copies vanished, its index broke or it was cleared before loading (ADR 0314)`() = runTest {
        val endings = mapOf<String, suspend (File) -> OfflineMediaSnapshot>(
            "vanished" to { directory ->
                directory.listFiles().orEmpty().filter(File::isDirectory).forEach(File::deleteRecursively)
                OfflineMediaStore(directory).load()
            },
            "broken" to { directory ->
                directory.listFiles().orEmpty().filter(File::isDirectory).forEach(File::deleteRecursively)
                File(directory, OFFLINE_CATALOG_INDEX).writeText("{not json")
                OfflineMediaStore(directory).load()
            },
            "cleared" to { directory -> OfflineMediaStore(directory).run { clear(); snapshot.value!! } },
        )
        for ((name, ending) in endings) {
            val directory = tempDir("empty-$name")
            val writer = OfflineMediaStore(directory)
            (1..2).map(::gallery).forEach { writer.save(it, it.media, "codex:a") { ref, file -> file.writeText(ref.url!!); null } }

            assertEquals(name, 0, ending(directory).postCount)
            assertFalse(name, File(directory, OFFLINE_CATALOG_INDEX).exists())
        }
    }

    @Test
    fun `a copy found broken when it is opened or retained leaves the index (ADR 0314)`() = runTest {
        for (opening in listOf(true, false)) {
            val directory = tempDir("broken-$opening")
            val (broken, kept) = (1..2).map(::gallery)
            val writer = OfflineMediaStore(directory)
            val saved = writer.save(broken, broken.media, "codex:a") { ref, file -> file.writeText(ref.url!!); null }
            writer.save(kept, kept.media, "codex:a") { ref, file -> file.writeText(ref.url!!); null }
            File(saved.media.last().localPath!!).writeText("short")

            val store = OfflineMediaStore(directory).apply { load() }
            if (opening) assertNull(store.find(broken.id)) else assertNull(store.retain(broken.id, "codex:b"))

            assertEquals(setOf(kept.id), OfflineMediaStore(directory).load().availablePostIds)
        }
    }

    @Test
    fun `each change writes the index once, even the first after a restart or a batch, and a lookup, a miss or a stopped save writes nothing (ADR 0314)`() = runTest {
        val directory = tempDir("writes")
        val disk = Disk(directory, tempDir("writes-crash"))
        val store = OfflineMediaStore(directory, Dispatchers.IO, OfflineManifest.serializer(), disk)
        val posts = (1..3).map(::gallery)
        suspend fun writes(action: suspend () -> Unit): Int {
            val index = File(directory, OFFLINE_CATALOG_INDEX)
            val existed = index.exists()
            val before = disk.indexWrites
            action()
            return disk.indexWrites - before + if (existed && !index.exists()) 1 else 0
        }

        assertEquals(0, writes { store.load() })
        posts.forEach { post -> assertEquals(1, writes { store.save(post, post.media, "codex:a") { ref, file -> file.writeText(ref.url!!); null } }) }
        assertEquals(1, writes { store.retain(posts[0].id, "codex:b") })
        assertEquals(0, writes { store.retain(posts[0].id, "codex:b") })
        assertEquals(0, writes { store.find(posts[1].id) })
        assertEquals(0, writes { store.find(gallery(9).id) })
        assertEquals(0, writes { runCatching { store.save(gallery(8), gallery(8).media, "codex:a") { _, _ -> error("stopped") } } })
        assertEquals(1, writes { store.removeOwner("codex:a", posts[2].id) })
        assertEquals(1, writes { store.removeOwner("codex:a") })
        assertEquals(1, writes { store.clear() })
        assertEquals(0, writes { store.clear() })
        assertFalse(File(directory, OFFLINE_CATALOG_INDEX).exists())

        posts.forEach { post -> store.save(post, post.media, "series:c") { ref, file -> file.writeText(ref.url!!); null } }
        assertEquals(1, writes { store.removeOwner("series:c", posts.take(2).mapTo(HashSet(), Post::id)) })
        File(directory, OFFLINE_CATALOG_INDEX).delete()
        val restarted = OfflineMediaStore(directory, Dispatchers.IO, OfflineManifest.serializer(), disk)
        assertEquals(1, writes { restarted.save(posts[0], posts[0].media, "codex:a") { ref, file -> file.writeText(ref.url!!); null } })
    }

    @Test
    fun `a failed index write removes the index, so a change it missed is read again even when the manifest keeps its size and time (ADR 0314)`() = runTest {
        val directory = tempDir("failed-write")
        val disk = Disk(directory, tempDir("failed-write-crash"))
        val store = OfflineMediaStore(directory, Dispatchers.IO, OfflineManifest.serializer(), disk)
        val post = gallery(1)
        val saved = store.save(post, post.media, "codex:a") { ref, file -> file.writeText(ref.url!!); null }
        val manifest = File(saved.media.first().localPath!!).parentFile.parentFile.resolve("manifest.json")
        val stamp = ManifestStamp.of(manifest)!!

        disk.failingIndexWrites = 2
        store.retain(post.id, "codex:b")
        store.removeOwner("codex:a", post.id)
        assertTrue(manifest.setLastModified(stamp.modifiedMs))
        assertEquals(stamp, ManifestStamp.of(manifest))

        assertFalse(File(directory, OFFLINE_CATALOG_INDEX).exists())
        assertEquals(mapOf("codex:b" to setOf(post.id)), OfflineMediaStore(directory).load().postsByOwner)
    }

    @Test
    fun `adds, removals, kills, failed index writes and restarts in any order always load what a scan of the folder finds (ADR 0314)`() = runTest {
        repeat(SEEDS) { seed ->
            val random = Random(seed)
            val directory = tempDir("random-$seed")
            val disk = Disk(directory, tempDir("crash-$seed"))
            val posts = (1..6).map(::gallery)
            val owners = listOf("codex:a", "codex:b", "series:c")
            var store = OfflineMediaStore(directory, Dispatchers.IO, OfflineManifest.serializer(), disk)
            store.load()
            repeat(STEPS) { step ->
                val trace = "seed $seed step $step"
                val post = posts.random(random)
                val owner = owners.random(random)
                if (random.nextInt(5) == 0) disk.killIn = 1 + random.nextInt(8)
                if (random.nextInt(10) == 0) disk.failingIndexWrites = 1 + random.nextInt(4)
                val before = store.snapshot.value
                val existed = File(directory, OFFLINE_CATALOG_INDEX).exists()
                val writes = disk.indexWrites
                val outcome = runCatching {
                    when (random.nextInt(9)) {
                        0, 1 -> store.save(post, post.media, owner) { ref, file -> disk.step(); file.writeText("${ref.url} $step"); null }
                        2 -> store.retain(post.id, owner)
                        3 -> store.removeOwner(owner, post.id)
                        4 -> store.removeOwner(owner)
                        5 -> store.find(post.id)
                        6 -> runCatching {
                            store.save(post, post.media, owner, partial = PartialSave("run-${random.nextInt(2)}", keep = { it is IOException })) { _, file ->
                                disk.step()
                                file.writeText("partial $step")
                                throw IOException("The connection dropped")
                            }
                        }.exceptionOrNull()?.let { if (it !is IOException) throw it }
                        7 -> if (random.nextBoolean()) store.discardPartials(post.id) else store.refresh()
                        else -> if (random.nextInt(4) == 0) store.clear() else Unit
                    }
                }
                val killed = disk.recoverCrash()
                val indexFailed = disk.failingIndexWrites > 0
                if (indexFailed) disk.failingIndexWrites--
                if (killed || random.nextInt(8) == 0) {
                    disk.failingIndexWrites = 0
                    store = OfflineMediaStore(directory, Dispatchers.IO, OfflineManifest.serializer(), disk)
                    val loaded = store.load()
                    assertEquals(trace, scan(directory), loaded)
                    assertIndexLists(trace, directory, loaded, mayBeAbsent = false)
                    val reads = AtomicInteger()
                    assertEquals(trace, loaded, OfflineMediaStore(directory, Dispatchers.IO, counting(reads)).load())
                    assertEquals(trace, 0, reads.get())
                } else {
                    outcome.getOrThrow()
                    assertEquals(trace, scan(directory), store.snapshot.value)
                    assertIndexLists(trace, directory, store.snapshot.value!!, mayBeAbsent = true)
                    val removed = existed && !File(directory, OFFLINE_CATALOG_INDEX).exists()
                    val written = disk.indexWrites - writes + if (removed) 1 else 0
                    assertTrue(trace, written <= 1)
                    val alreadyAbsent = !existed && store.snapshot.value!!.postCount == 0
                    if (store.snapshot.value?.copies() != before?.copies() && !indexFailed) assertEquals(trace, if (alreadyAbsent) 0 else 1, written)
                }
            }
        }
    }

    private suspend fun scan(directory: File): OfflineMediaSnapshot {
        val index = File(directory, OFFLINE_CATALOG_INDEX)
        val kept = index.takeIf(File::isFile)?.readBytes()
        val scanned = OfflineMediaStore(directory).also { it.refresh() }.snapshot.value!!
        if (kept != null) index.writeBytes(kept) else index.delete()
        return scanned
    }

    private fun assertIndexLists(trace: String, directory: File, snapshot: OfflineMediaSnapshot, mayBeAbsent: Boolean) {
        val indexed = OfflineCatalogIndex(directory, DefaultAtomicFileOperations, MANIFEST_VERSION).read()
        if (indexed == null && mayBeAbsent) return
        assertEquals(
            trace,
            snapshot.availablePostIds.mapTo(HashSet()) { "${it.source.id}:${it.sourcePostId}" },
            indexed?.values?.mapTo(HashSet()) { "${it.source}:${it.post}" }.orEmpty(),
        )
    }

    private fun File.editCopies(edit: (List<JsonObject>) -> List<JsonElement>) {
        val record = Json.parseToJsonElement(readText()).jsonObject
        writeText(JsonObject(record + ("copies" to JsonArray(edit(record.getValue("copies").jsonArray.map { it.jsonObject })))).toString())
    }

    private fun OfflineMediaSnapshot.copies() = copy(partials = emptyMap(), bytes = bytes - partials.values.sumOf { it.values.sum() })

    private fun counting(reads: AtomicInteger) = object : KSerializer<OfflineManifest> by OfflineManifest.serializer() {
        override fun deserialize(decoder: Decoder): OfflineManifest {
            reads.incrementAndGet()
            return OfflineManifest.serializer().deserialize(decoder)
        }
    }

    private fun gallery(number: Int): Post {
        val post = samplePost("post-$number", null)
        val first = requireNotNull(post.full)
        return post.copy(media = listOf(first, first.copy(url = "https://example.test/$number/page2.png")), mediaCount = 2)
    }

    private class Killed : Error("The process was killed")

    private class Disk(private val directory: File, private val image: File) : AtomicFileOperations {
        var killIn = -1
        var failingIndexWrites = 0
        var indexWrites = 0
        private var crashed = false

        fun step() {
            if (killIn <= 0 || --killIn > 0) return
            image.deleteRecursively()
            copyTree(directory, image)
            crashed = true
            throw Killed()
        }

        fun recoverCrash(): Boolean {
            killIn = -1
            if (!crashed) return false
            crashed = false
            directory.listFiles().orEmpty().forEach(File::deleteRecursively)
            copyTree(image, directory)
            return true
        }

        private fun copyTree(from: File, to: File) {
            val root = from.toPath()
            Files.walk(root).use { paths ->
                paths.forEach { path ->
                    val target = to.toPath().resolve(root.relativize(path).toString())
                    if (Files.isDirectory(path)) Files.createDirectories(target)
                    else Files.copy(path, target, StandardCopyOption.COPY_ATTRIBUTES, StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }

        override fun createTempFile(target: File) = DefaultAtomicFileOperations.createTempFile(target)
        override fun replace(tempFile: File, target: File) = DefaultAtomicFileOperations.replace(tempFile, target)
        override fun writeAndSync(file: File, bytes: ByteArray) {
            step()
            super.writeAndSync(file, bytes)
        }
        override fun moveAtomically(tempFile: File, target: File) {
            step()
            if (target.name == OFFLINE_CATALOG_INDEX && failingIndexWrites > 0) throw IOException("No space left on device")
            DefaultAtomicFileOperations.moveAtomically(tempFile, target)
            if (target.name == OFFLINE_CATALOG_INDEX) indexWrites++
        }
        override fun syncDirectory(directory: File) {
            step()
            super.syncDirectory(directory)
        }
    }

    private companion object {
        const val SEEDS = 60
        const val STEPS = 60
        const val MANIFEST_VERSION = 3
    }
}
