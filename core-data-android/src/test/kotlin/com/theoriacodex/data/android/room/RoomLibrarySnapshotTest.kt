package com.theoriacodex.data.android.room

import android.content.Context
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.data.repository.BackupLibrary
import com.theoriacodex.data.repository.CodexCleaningRequest
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.LibraryPost
import com.theoriacodex.data.repository.LibrarySnapshot
import com.theoriacodex.data.repository.LikedPost
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.data.repository.repositoryTestPost
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.LibraryScope
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomLibrarySnapshotTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val decodes = AtomicInteger()
    private var failure: Throwable? = null
    private lateinit var database: TheoriaRoomDatabase
    private lateinit var reads: CountingLibraryDao
    private lateinit var repository: RoomCodexLikesRepository
    private lateinit var snapshots: RoomLibrarySnapshots
    private lateinit var loops: CoroutineScope
    private val oneReadAtATime = Dispatchers.IO.limitedParallelism(1)
    private var now = 1_000L
    private var ids = 0

    @Before fun setUp() = open()

    @After fun tearDown() = runBlocking { close() }

    @Test
    fun `the incremental Library snapshot equals a full read after every random edit (ADR 0296)`() = runBlocking {
        for (seed in SEEDS) {
            close()
            open()
            RandomLibrary(seed).run()
        }
    }

    @Test
    fun `after the first build a like decodes at most one payload and never runs the full Library statement (ADR 0296)`() = runBlocking {
        repository.addItems(codex("saved"), (0 until 20).map { repositoryTestPost("p$it") })
        val watcher = Watcher(mainScope())
        watcher.settle("build")
        assertEquals(1, reads.library.get())
        decodes.set(0)

        repository.toggleLikeAndSyncSystemCodex(MAIN, LIKES, "Likes", repositoryTestPost("liked"), emptyList(), emptySet())
        watcher.settle("like")

        assertEquals(1, reads.library.get())
        assertTrue("a like decoded ${decodes.get()} payloads", decodes.get() <= 1)
        watcher.stop()
    }

    @Test
    fun `posts untouched by an edit are the same objects as before it (ADR 0296)`() = runBlocking {
        val codex = codex("saved")
        repository.addItems(codex, (0 until 5).map { repositoryTestPost("p$it") })
        val watcher = Watcher(mainScope())
        watcher.settle("build")
        val before = watcher.posts()

        repository.updatePost(repositoryTestPost("p0", title = "edited"))
        watcher.settle("edit")

        val after = watcher.posts()
        (1 until 5).forEach { assertSame(before.getValue("p$it"), after.getValue("p$it")) }
        assertNotSame(before.getValue("p0"), after.getValue("p0"))
        assertEquals("edited", after.getValue("p0").title)
        repository.updatePost(repositoryTestPost("p0", title = "edited"))
        repository.addItems(codex("more"), listOf(repositoryTestPost("p1")))
        watcher.settle("second codex")
        assertSame(after.getValue("p1"), watcher.posts().getValue("p1"))
        watcher.stop()
    }

    @Test
    fun `an unlike reaches the snapshot even when the Like had no stored copy (ADR 0296)`() = runBlocking {
        val dao = database.codexLikesDao()
        withContext(oneReadAtATime) { dao.insertLike(LikedPostEntity(MAIN, "PIXIV", "copyless", 5L, "[\"sky\"]")) }
        val watcher = Watcher(mainScope())
        watcher.settle("liked")

        withContext(oneReadAtATime) { dao.deleteLike(MAIN, "PIXIV", "copyless") }

        watcher.settle("unliked")
        watcher.stop()
    }

    @Test
    fun `nothing is read while no one collects, and a re-collection catches up on what changed meanwhile (ADR 0296)`() = runBlocking {
        val codex = codex("saved")
        repository.addItems(codex, (0 until 5).map { repositoryTestPost("p$it") })
        val watcher = Watcher(mainScope())
        watcher.settle("build")
        watcher.stop()
        reads.awaitQuiet()
        val idle = reads.all()

        repository.updatePost(repositoryTestPost("p1", title = "edited"))
        repository.removeItems(codex, setOf(id("p2")))
        repository.toggleLikeAndSyncSystemCodex(MAIN, LIKES, "Likes", repositoryTestPost("liked"), emptyList(), emptySet())
        delay(QUIET_MS)
        assertEquals(idle, reads.all())

        assertEquals(fullRead(mainScope()), snapshots.observe(mainScope()).first())
        assertEquals("the retained snapshot is caught up, not rebuilt", 1, reads.library.get())
    }

    @Test
    fun `post writes the journal could not hold are caught up by one full read (ADR 0296)`() = runBlocking {
        repository.addItems(codex("saved"), (0 until 3).map { repositoryTestPost("p$it") })
        val shared = RoomLibrarySnapshots(database, loops, reads, ::decode, rebuildKeys = Int.MAX_VALUE)
        assertEquals(fullRead(mainScope()), shared.observe(mainScope()).first())
        reads.awaitQuiet()
        val built = reads.library.get()

        repository.updatePost(repositoryTestPost("p0", title = "edited before a restore"))
        repository.addItems(codex("restored"), (0 until PostChangeJournal.JOURNAL_KEYS).map { repositoryTestPost("r$it") })

        val caughtUp = shared.observe(mainScope()).first()
        assertEquals(fullRead(mainScope()), caughtUp)
        assertEquals("edited before a restore", caughtUp.posts.single { it.post.id == id("p0") }.post.title)
        assertEquals(built + 1, reads.library.get())
    }

    @Test
    fun `one idle profile stays in memory until another goes idle or memory is trimmed (ADR 0296)`() = runBlocking {
        repository.addItems(codex("saved"), listOf(repositoryTestPost("mine")))
        val other = ProfileLibraryIds.codex(OTHER, "theirs").also { repository.ensureCodex(it, "Theirs") }
        repository.addItems(other, listOf(repositoryTestPost("theirs")))
        suspend fun read(scope: LibraryScope) = assertEquals(fullRead(scope), snapshots.observe(scope).first())
        suspend fun builds(reads: suspend () -> Unit): Int {
            val before = this@RoomLibrarySnapshotTest.reads.library.get()
            reads()
            return this@RoomLibrarySnapshotTest.reads.library.get() - before
        }

        fun activeHolders(): Int = loops.coroutineContext[Job]?.children?.count { it.isActive } ?: 0

        assertEquals(1, builds { read(mainScope()) })
        assertEquals(1, activeHolders())
        assertEquals(0, builds { read(mainScope()) })
        assertEquals(1, builds { read(otherScope()) })
        assertEquals("evicting the first profile cancels its sharing job", 1, activeHolders())
        assertEquals("the other profile took the idle place", 1, builds { read(mainScope()) })
        assertEquals(1, activeHolders())
        snapshots.releaseIdle()
        assertEquals("trimming cancels the idle sharing job", 0, activeHolders())
        assertEquals("a trim released it", 1, builds { read(mainScope()) })
        val held = Watcher(mainScope())
        held.settle("held")
        snapshots.releaseIdle()
        held.stop()
        assertEquals("releasing a trimmed holder cancels its sharing job", 0, activeHolders())
        assertEquals("a trim while it is read releases it when the reader leaves", 1, builds { read(mainScope()) })
    }

    @Test
    fun `a change committed after a sync began is seen by the next one, and a rolled-back write changes nothing (ADR 0296)`() = runBlocking {
        val codex = codex("saved")
        repository.addItems(codex, (0 until 3).map { repositoryTestPost("p$it") })
        val watcher = Watcher(mainScope())
        watcher.settle("build")

        val library = mainScope()
        val writing = CompletableDeferred<Unit>()
        val commit = CompletableDeferred<Unit>()
        val writer = loops.async {
            database.withTransaction {
                repository.updatePost(repositoryTestPost("p0", title = "open write"))
                writing.complete(Unit)
                commit.await()
            }
        }
        writing.await()
        val overlapping = loops.async { snapshots.observe(library).first() }
        delay(QUIET_MS)
        assertFalse("a sync cannot read the journal while a write is open", overlapping.isCompleted)
        commit.complete(Unit)
        writer.await()
        assertEquals(fullRead(mainScope()), withTimeout(SETTLE_MS) { overlapping.await() })
        watcher.settle("open write")

        val midSync = CompletableDeferred<Unit>()
        reads.onMembership = {
            runBlocking { repository.updatePost(repositoryTestPost("p1", title = "written mid-sync")) }
            midSync.complete(Unit)
        }
        repository.addItems(codex, listOf(repositoryTestPost("p3")))
        withTimeout(SETTLE_MS) { midSync.await() }
        watcher.settle("written between the journal and the row reads")
        assertEquals("written mid-sync", watcher.posts().getValue("p1").title)

        val before = watcher.posts()
        val rolledBack = runCatching {
            database.withTransaction {
                repository.updatePost(repositoryTestPost("p2", title = "never committed"))
                repository.addItems(codex, listOf(repositoryTestPost("p4")))
                error("rolled back")
            }
        }
        assertTrue(rolledBack.isFailure)
        repository.createCodex("wakes the next sync")
        watcher.settle("rolled back")
        watcher.posts().forEach { (id, post) -> assertSame(id, before.getValue(id), post) }
        watcher.stop()
    }

    @Test
    fun `a reader that takes one answer and leaves never strands the next one (ADR 0296)`() = runBlocking {
        val codex = codex("saved")
        repository.addItems(codex, listOf(repositoryTestPost("p")))
        val threads = CoroutineScope(loops.coroutineContext + Dispatchers.IO)
        val shared = RoomLibrarySnapshots(database, threads, reads, ::decode, REBUILD)
        val scope = ProfileLibraryIds.libraryScope(MAIN, listOf(codex))
        repeat(ONE_SHOT_ROUNDS) { round ->
            val answered = withTimeoutOrNull(SETTLE_MS) {
                List(1 + round % 2) { async(Dispatchers.IO) { shared.observe(scope).first() } }.awaitAll()
            }
            if (answered == null) fail("a reader in round $round was never answered")
        }
    }

    @Test
    fun `a restarted loop answers again what it answered before it stopped (ADR 0296)`() = runBlocking {
        repository.addItems(codex("saved"), listOf(repositoryTestPost("p")))
        val holder = LibraryHolder(database, reads, ::decode, REBUILD, MAIN, loops)
        val ticket = holder.request()
        holder.states.first()
        delay(QUIET_MS)

        val again = withTimeoutOrNull(SETTLE_MS) { holder.states.drop(1).first() }

        assertEquals(ticket, again?.generation)
    }

    @Test
    fun `a failed read reaches its reader, and the next reader reads again (ADR 0296)`() = runBlocking {
        repository.addItems(codex("saved"), listOf(repositoryTestPost("p0")))
        failure = IllegalStateException("unreadable")
        val read = loops.async { runCatching { snapshots.observe(mainScope()).first() } }
        assertEquals("unreadable", withTimeout(SETTLE_MS) { read.await() }.exceptionOrNull()?.message)

        failure = null
        assertEquals(fullRead(mainScope()), withTimeout(SETTLE_MS) { snapshots.observe(mainScope()).first() })
    }

    @Test
    fun `a failed change stream answers the requests its run had taken, and later ones read again (ADR 0296)`() = runBlocking {
        repository.addItems(codex("saved"), listOf(repositoryTestPost("p0")))
        val firstRun = CompletableDeferred<Throwable>()
        val started = AtomicInteger()
        val holder = LibraryHolder(database, reads, ::decode, REBUILD, MAIN, loops, flow {
            if (started.getAndIncrement() == 0) throw firstRun.await()
            emitAll(breakableChanges())
        })
        val scope = mainScope()
        val taken = holder.request()
        val failed = loops.async(start = CoroutineStart.UNDISPATCHED) { holder.states.first { it.generation >= taken } }
        withTimeout(SETTLE_MS) { while (started.get() == 0) delay(1) }
        val later = holder.request()
        val fresh = loops.async(start = CoroutineStart.UNDISPATCHED) { holder.states.first { it.generation >= later } }

        firstRun.complete(IllegalStateException("tracker"))

        assertEquals("tracker", withTimeout(SETTLE_MS) { failed.await() }.failure()?.message)
        assertEquals(fullRead(scope), withTimeout(SETTLE_MS) { fresh.await() }.within(scope.codexIds))
        holder.breakWith("with no one collecting")
        assertEquals(fullRead(scope), withTimeout(SETTLE_MS) { holder.read(scope) })
    }

    @Test
    fun `reads, edits, leaving collectors and change-stream failures in random order never strand a reader or replay a failure (ADR 0296)`() = runBlocking<Unit> {
        val saved = codex("saved")
        repository.addItems(saved, listOf(repositoryTestPost("p0")))
        val holder = LibraryHolder(database, reads, ::decode, REBUILD, MAIN, loops, breakableChanges())
        val random = Random(1081)
        var screen: Job? = null
        repeat(FAILURE_ROUNDS) { round ->
            when (random.nextInt(5)) {
                0 -> screen = when (val open = screen) {
                    null -> loops.launch { holder.states.collect {} }
                    else -> open.cancelAndJoin().let { null }
                }
                1 -> repository.addItems(saved, listOf(repositoryTestPost("p$round")))
                2 -> holder.breakWith("break $round")
                else -> {
                    val scope = mainScope()
                    val expected = fullRead(scope)
                    val answers = withTimeoutOrNull(SETTLE_MS) {
                        List(1 + random.nextInt(2)) { async(Dispatchers.IO) { runCatching { holder.read(scope) } } }.awaitAll()
                    } ?: error("a reader in round $round was never answered")
                    answers.forEach { assertEquals("round $round", expected, it.getOrThrow()) }
                }
            }
        }
        screen?.cancelAndJoin()
    }

    private val breaking = MutableStateFlow<Throwable?>(null)

    private suspend fun breakNow(): Nothing = throw breaking.filterNotNull().first()

    private fun breakableChanges(): Flow<Set<String>> =
        merge(LibraryHolder.libraryChanges(database), flow { breakNow() })

    private suspend fun LibraryHolder.read(scope: LibraryScope): LibrarySnapshot {
        val ticket = request()
        return states.first { it.generation >= ticket }.within(scope.codexIds)
    }

    private suspend fun LibraryHolder.breakWith(message: String) {
        val failed = loops.async(start = CoroutineStart.UNDISPATCHED) { states.first { it.failure()?.message == message } }
        breaking.value = IllegalStateException(message)
        request()
        withTimeout(SETTLE_MS) { failed.await() }
        breaking.value = null
    }

    private fun LibraryState.failure() = runCatching { within(emptySet()) }.exceptionOrNull()

    private inner class RandomLibrary(private val seed: Int) {
        private val random = Random(seed)
        private val recents = RoomRecentsRepository(database, watchedLimit = 3, clock = { ++now })
        private val backups = RoomProfileBackupStore(database)
        private val undos = ArrayDeque<suspend () -> Unit>()
        private val other = ProfileLibraryIds.codex(OTHER, "theirs")
        private lateinit var shelf: LibraryScope
        private var everything: Watcher? = null
        private var fixed: Watcher? = null

        suspend fun run() {
            repository.ensureCodex(other, "Theirs")
            shelf = LibraryScope(MAIN, setOf(LIKES, repository.createCodex("First").codexId))
            watch()
            repeat(STEPS) { step ->
                val edit = pick()
                val label = "seed $seed, step $step, ${edit.name}"
                try {
                    edit.run()
                    if (everything?.scope != mainScope()) everything = everything?.also { it.stop() }.let { Watcher(mainScope()) }
                    everything?.settle("whole Library")
                    fixed?.settle("first two Codices")
                } catch (failed: AssertionError) {
                    throw AssertionError("$label: ${failed.message}", failed)
                }
            }
            unwatch()
        }

        private suspend fun watch() {
            unwatch()
            everything = Watcher(mainScope())
            fixed = Watcher(shelf)
        }

        private suspend fun unwatch() {
            listOfNotNull(everything, fixed).forEach { it.stop() }
            everything = null
            fixed = null
        }

        private fun pick(): Edit {
            var roll = random.nextInt(EDITS.sumOf { it.weight })
            return EDITS.first { edit -> roll.also { roll -= edit.weight } < edit.weight }
        }

        private inner class Edit(val weight: Int, val name: String, val run: suspend () -> Unit)

        private val EDITS: List<Edit> = listOf(
            Edit(18, "like or unlike") { repository.toggleLikeAndSyncSystemCodex(MAIN, LIKES, "Likes", post(), emptyList(), emptySet()) },
            Edit(14, "save") { repository.addItems(codex(), List(1 + random.nextInt(3)) { post() }) },
            Edit(10, "remove", ::remove),
            Edit(10, "undo") { undos.removeLastOrNull()?.let { undo -> runCatching { undo() } } },
            Edit(12, "edit a saved post", ::editSaved),
            Edit(4, "edit any post") { repository.updatePost(post()) },
            Edit(8, "watch") { recents.recordWatchedPost(post(), ViewerStreamSource.SEARCH, null) },
            Edit(3, "create a Codex") { repository.createCodex("Codex ${random.nextInt(4)}") },
            Edit(3, "delete a Codex", ::deleteCodex),
            Edit(2, "import past the rebuild threshold") {
                val batch = ids++
                repository.importCodex("import-$batch", "Import", List(REBUILD + 4) { repositoryTestPost("i$batch-$it") })
            },
            Edit(2, "clear likes") {
                repository.clearLikesAndLikedMemberships(MAIN, LIKES).undo?.let { undos += { repository.restoreClearedLikes(it) } }
            },
            Edit(4, "roll back", ::rollBack),
            Edit(3, "clean a Codex", ::clean),
            Edit(3, "restore a backup", ::restoreBackup),
            Edit(3, "save to the other profile") { repository.addItems(other, listOf(post())) },
            Edit(3, "read after a gap") {
                unwatch()
                repeat(3) { EDITS.take(8).random(random).run() }
                watch()
            },
            Edit(2, "switch profile and back") {
                unwatch()
                val theirs = Watcher(otherScope())
                theirs.settle("other profile")
                theirs.stop()
                watch()
            },
        )

        private fun post(): Post {
            val id = "p${random.nextInt(POOL)}"
            val source = if (id.hashCode() % 3 == 0) SourceKey.DANBOORU else SourceKey.PIXIV
            return repositoryTestPost(id, source = source, title = "title ${random.nextInt(4)}")
        }

        private suspend fun codices(): List<String> = mainScope().codexIds.filterNot { it == LIKES }.sorted()

        private suspend fun codex(): String = codices().randomOrNull(random) ?: repository.createCodex("Codex").codexId

        private suspend fun remove() {
            val codex = codex()
            val items = repository.codexItems(setOf(codex)).shuffled(random).take(2)
            val posts = items.mapNotNull { repository.getPost(it.postId) }
            repository.removeItems(codex, items.mapTo(mutableSetOf(), CodexItem::postId))
            undos += { repository.restoreItems(items, posts) }
        }

        private suspend fun editSaved() {
            val saved = fullRead(mainScope()).posts.randomOrNull(random)?.post ?: return
            repository.updatePost(saved.copy(title = "edit ${random.nextInt(4)}"))
        }

        private suspend fun deleteCodex() {
            repository.deleteCodex(codices().randomOrNull(random) ?: return)
        }

        private suspend fun rollBack() {
            val codex = codex()
            val changed = post()
            runCatching {
                database.withTransaction {
                    repository.updatePost(changed)
                    repository.addItems(codex, listOf(post()))
                    repository.toggleLikeAndSyncSystemCodex(MAIN, LIKES, "Likes", post(), emptyList(), emptySet())
                    error("rolled back")
                }
            }
        }

        private suspend fun clean() {
            val (target, comparison) = codices().shuffled(random).takeIf { it.size >= 2 } ?: return
            val cleaned = repository.cleanCodex(CodexCleaningRequest(MAIN, target, setOf(comparison)))
            undos += { repository.restoreCleanedCodex(cleaned) }
        }

        private suspend fun restoreBackup() {
            val codex = "backup-${ids++}"
            val posts = List(3) { post() }.distinctBy(Post::id)
            val at = ++now
            backups.merge(
                BackupLibrary(
                    codices = listOf(Codex(codex, "Backup", at)),
                    items = posts.drop(1).map { CodexItem(codex, it.id, at) },
                    posts = posts,
                    likes = listOf(LikedPost(MAIN, posts.first().id, at, emptyList())),
                )
            )
        }
    }

    private inner class Watcher(val scope: LibraryScope) {
        private val latest = MutableStateFlow<LibrarySnapshot?>(null)
        private val job = loops.launch { snapshots.observe(scope).collect { latest.value = it } }

        fun posts(): Map<String, Post> = checkNotNull(latest.value).posts.associate { it.post.id.sourcePostId to it.post }

        suspend fun stop() = job.cancelAndJoin()

        suspend fun settle(label: String) {
            val expected = fullRead(scope)
            if (withTimeoutOrNull(SETTLE_MS) { latest.first { it == expected } } == null) {
                val shown = latest.value ?: return fail("$label: nothing arrived")
                val posts = expected.posts.toSet() - shown.posts.toSet() to shown.posts.toSet() - expected.posts.toSet()
                val items = (expected.items.entries.toSet() - shown.items.entries).map { it.key }
                fail("$label: missing ${posts.first.map { it.post.id }}, extra ${posts.second.map { it.post.id }}, other Codices for $items")
            }
            assertEquals("$label, read afresh", expected, snapshots.observe(scope).first())
        }
    }

    private suspend fun fullRead(scope: LibraryScope): LibrarySnapshot = withContext(oneReadAtATime) {
        val dao = database.codexLikesDao()
        val ids = scope.codexIds.sorted()
        val posts = dao.library(scope.profileId, ids).map { row ->
            LibraryPost(LocalPostPayloadCodec.decode(row.post), row.firstSavedAtEpochMs, row.lastSavedAtEpochMs)
        }
        val items = dao.itemsForCodices(ids).mapNotNull(CodexItemEntity::toDomainOrNull)
        val likes = dao.likesForProfile(scope.profileId).mapNotNull { it.toLikedPostOrNull() }.associate { it.postId to it.likedAtEpochMs }
        LibrarySnapshot(posts, items.groupBy(CodexItem::postId).mapValues { (_, held) -> held.sortedBy(CodexItem::codexId) }, likes)
    }

    private suspend fun mainScope(): LibraryScope = scope(MAIN)

    private suspend fun otherScope(): LibraryScope = scope(OTHER)

    private suspend fun scope(profileId: String): LibraryScope =
        ProfileLibraryIds.libraryScope(profileId, repository.observeCodices().first().map(Codex::codexId))

    private suspend fun codex(name: String): String = repository.createCodex(name).codexId

    private fun id(value: String) = PostId(SourceKey.PIXIV, value)

    private fun open() {
        context.deleteDatabase(DATABASE)
        database = TheoriaRoomDatabase.create(context, DATABASE)
        reads = CountingLibraryDao(database.codexLikesDao())
        repository = RoomCodexLikesRepository(database, clock = { ++now }, newId = { "codex-${ids++}" })
        loops = CoroutineScope(SupervisorJob() + oneReadAtATime)
        snapshots = RoomLibrarySnapshots(database, loops, reads, ::decode, REBUILD)
    }

    private fun decode(row: PostEntity): Post {
        failure?.let { throw it }
        decodes.incrementAndGet()
        return LocalPostPayloadCodec.decode(row)
    }

    private suspend fun close() {
        loops.coroutineContext[Job]!!.cancelAndJoin()
        database.close()
        context.deleteDatabase(DATABASE)
    }

    private class CountingLibraryDao(private val stored: CodexLikesDao) : CodexLikesDao by stored {
        val library = AtomicInteger()
        private val membership = AtomicInteger()
        private val rows = AtomicInteger()
        var onMembership: (() -> Unit)? = null

        fun all() = Triple(library.get(), membership.get(), rows.get())

        suspend fun awaitQuiet() {
            var seen = all()
            while (true) {
                delay(QUIET_MS)
                if (all() == seen) return
                seen = all()
            }
        }

        override fun library(profileId: String, codexIds: List<String>): List<CodexLikesDao.LibraryRow> =
            stored.library(profileId, codexIds).also { library.incrementAndGet() }

        override fun libraryMembership(profileId: String): List<CodexLikesDao.MembershipRow> {
            onMembership?.also { onMembership = null }?.invoke()
            return stored.libraryMembership(profileId).also { membership.incrementAndGet() }
        }

        override fun postsFor(source: String, sourcePostIds: List<String>): List<PostEntity> =
            stored.postsFor(source, sourcePostIds).also { rows.incrementAndGet() }
    }

    private companion object {
        const val DATABASE = "library-snapshot.db"
        const val MAIN = DEFAULT_MAIN_PROFILE_ID
        const val OTHER = "other"
        val LIKES = ProfileLibraryIds.likes(MAIN)
        val SEEDS = listOf(1, 7, 42, 296, 869)
        const val STEPS = 400
        const val POOL = 60
        const val REBUILD = 12
        const val SETTLE_MS = 5_000L
        const val QUIET_MS = 100L
        const val ONE_SHOT_ROUNDS = 1_000
        const val FAILURE_ROUNDS = 150
    }
}
