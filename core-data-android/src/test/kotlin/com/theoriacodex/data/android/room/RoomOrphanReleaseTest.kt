package com.theoriacodex.data.android.room

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.data.repository.CodexCleaningRequest
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.RecentPostSection
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomOrphanReleaseTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val profile = "profile-main"
    private val likesCodex = ProfileLibraryIds.likes(profile)
    private lateinit var database: TheoriaRoomDatabase
    private lateinit var repository: RoomCodexLikesRepository
    private lateinit var recents: RoomRecentsRepository
    private lateinit var signatures: RoomVisualSignatureRepository
    private var now = 100L

    @Before fun setup() {
        context.deleteDatabase(NAME)
        launchApp()
    }

    @After fun close() = database.close()

    private fun launchApp() {
        database = Room.databaseBuilder(context, TheoriaRoomDatabase::class.java, NAME).allowMainThreadQueries().build()
        repository = RoomCodexLikesRepository(database, clock = { now++ })
        recents = RoomRecentsRepository(database, clock = { now++ })
        signatures = RoomVisualSignatureRepository(database)
    }

    private fun relaunchApp() {
        database.close()
        launchApp()
    }

    @Test fun `an undoable removal keeps the post and its analysis until the next launch (ADR 0016)`() = runTest {
        val removals: List<suspend () -> suspend () -> Unit> = listOf(
            {
                repository.addItems("kept", listOf(post("p")))
                sign(post("p"))
                val items = repository.observeCodexItems("kept").first()
                repository.removeItems("kept", setOf(post("p").id))
                suspend { repository.restoreItems(items, listOf(post("p"))) }
            },
            {
                like(post("p"))
                sign(post("p"))
                val cleared = requireNotNull(repository.clearLikesAndLikedMemberships(profile, likesCodex).undo)
                suspend { repository.restoreClearedLikes(cleared) }
            },
            {
                repository.addItems("kept", listOf(post("p")))
                repository.addItems("other", listOf(post("p")))
                sign(post("p"))
                val cleaned = repository.cleanCodex(CodexCleaningRequest(profile, "kept", setOf("other")))
                repository.deleteCodexForUndo("other")
                suspend { repository.restoreCleanedCodex(cleaned) }
            },
            {
                record(post("p"))
                sign(post("p"))
                val entry = recents.observeWatchedPosts().first().single()
                recents.removeWatchedPost(post("p").id, entry.section)
                suspend { recents.restoreEntries(watchedPosts = listOf(entry)) }
            },
            {
                record(post("p"))
                sign(post("p"))
                val entries = recents.observeWatchedPosts().first()
                recents.clearWatchedPosts(entries.single().section)
                suspend { recents.restoreEntries(watchedPosts = entries) }
            },
            {
                record(post("p"))
                sign(post("p"))
                val entries = recents.observeWatchedPosts().first()
                recents.clearAll()
                suspend { recents.restoreEntries(watchedPosts = entries) }
            },
        )
        removals.forEachIndexed { index, remove ->
            listOf(true, false).forEach { undone ->
                database.clearAllTables()
                relaunchApp()
                repository.ensureCodex("kept", "Kept")
                repository.ensureCodex("other", "Other")
                val undo = remove()

                repository.releaseOrphanedPosts()

                assertTrue("removal $index", signed(post("p").id))
                if (undone) undo()
                relaunchApp()
                repository.releaseOrphanedPosts()
                assertEquals("removal $index undone=$undone", undone, signed(post("p").id))
                assertEquals("removal $index undone=$undone", undone, repository.getPost(post("p").id) != null)
            }
        }
    }

    @Test fun `the sweep drops only posts nothing likes, files or keeps in History (ADR 0016)`() = runTest {
        repository.ensureCodex("kept", "Kept")
        val liked = post("liked")
        val filed = post("filed")
        val watched = post("watched")
        val removed = post("removed")
        like(liked)
        repository.addItems("kept", listOf(filed, removed))
        record(watched)
        database.openHelper.writableDatabase.execSQL("DELETE FROM codex_items WHERE source_post_id = 'liked'")
        repository.removeItems("kept", setOf(removed.id))
        relaunchApp()
        assertNotNull(repository.getPost(removed.id))

        repository.releaseOrphanedPosts()

        listOf(liked, filed, watched).forEach { assertNotNull(it.title, repository.getPost(it.id)) }
        assertNull(repository.getPost(removed.id))
    }

    @Test fun `a source with only removed posts no longer counts as holding library data (ADR 0016)`() = runTest {
        repository.ensureCodex("kept", "Kept")
        repository.addItems("kept", listOf(post("p")))

        repository.removeItems("kept", setOf(post("p").id))

        assertFalse(repository.hasLibraryData(SourceKey.PIXIV))
    }

    @Test fun `a sweep running beside saves of removed posts never drops one (ADR 0016)`() = runTest {
        repository.ensureCodex("kept", "Kept")
        val saved = List(60) { post("saved-$it") }
        repository.addItems("kept", saved)
        repository.removeItems("kept", saved.map { it.id }.toSet())
        relaunchApp()
        coroutineScope {
            saved.forEach { post ->
                launch(Dispatchers.IO) { repository.addItems("kept", listOf(post)) }
                launch(Dispatchers.IO) { repository.releaseOrphanedPosts() }
            }
        }
        assertEquals(saved.map { it.id }.toSet(), filed())
        saved.forEach { assertNotNull(repository.getPost(it.id)) }
    }

    @Test fun `removals, Undo, sweeps and relaunches in any order never cost a saved post its analysis (ADR 0016)`() = runTest {
        repeat(60) { seed ->
            val random = Random(seed)
            database.clearAllTables()
            relaunchApp()
            repository.ensureCodex("kept", "Kept")
            repository.ensureCodex("other", "Other")
            var undo: (suspend () -> Unit)? = null
            repeat(30) {
                val post = post("p${random.nextInt(3)}")
                when (random.nextInt(11)) {
                    0 -> repository.addItems(if (random.nextBoolean()) "kept" else "other", listOf(post)).also { sign(post) }
                    1 -> like(post).also { sign(post) }
                    2 -> record(post).also { sign(post) }
                    3 -> {
                        val items = repository.observeCodexItems("kept").first()
                        repository.removeItems("kept", setOf(post.id))
                        undo = { repository.restoreItems(items.filter { it.postId == post.id }, listOf(post)) }
                    }
                    4 -> repository.clearLikesAndLikedMemberships(profile, likesCodex).undo?.let { cleared ->
                        undo = { repository.restoreClearedLikes(cleared) }
                    }
                    5 -> {
                        val cleaned = repository.cleanCodex(CodexCleaningRequest(profile, "kept", setOf("other")))
                        undo = { repository.restoreCleanedCodex(cleaned) }
                    }
                    6 -> recents.observeWatchedPosts().first().firstOrNull { it.post.id == post.id }?.let { entry ->
                        recents.removeWatchedPost(post.id, entry.section)
                        undo = { recents.restoreEntries(watchedPosts = listOf(entry)) }
                    }
                    7, 8 -> undo?.invoke().also { undo = null }
                    9 -> repository.releaseOrphanedPosts()
                    else -> {
                        relaunchApp()
                        repository.releaseOrphanedPosts()
                        undo = null
                        assertTrue("seed $seed", database.codexLikesDao().unreferencedPosts().isEmpty())
                    }
                }
                referenced().forEach { id -> assertTrue("seed $seed ${id.sourcePostId}", signed(id)) }
            }
        }
    }

    private suspend fun like(post: Post) {
        if (post.id !in repository.observeLikedPostIds(profile).first()) {
            repository.toggleLikeAndSyncSystemCodex(profile, likesCodex, "Likes", post, emptyList())
        }
    }

    private suspend fun record(post: Post) =
        recents.recordWatchedPost(post, ViewerStreamSource.SEARCH, "hash", RecentPostSection.entries.first(), 1)

    private suspend fun sign(post: Post) = signatures.putHashes(mapOf(post.id to 1L))

    private suspend fun signed(id: PostId): Boolean = id in signatures.observePictureHashes().first()

    private suspend fun referenced(): Set<PostId> =
        filed() + repository.observeLikedPostIds(profile).first() + recents.observeWatchedPosts().first().map { it.post.id }

    private suspend fun filed(): Set<PostId> = repository.codexItems(setOf("kept", "other", likesCodex)).map { it.postId }.toSet()

    private fun post(id: String) = Post(
        id = PostId(SourceKey.PIXIV, id), preview = ImageRef("https://example.com/$id.jpg", null, "image/jpeg"),
        full = null, pageUrl = "https://example.com/$id", width = 100, height = 100,
        canonicalTags = listOf("tag"), rawTags = listOf("tag"), authorName = null, createdAtEpochMs = 1, title = id,
    )

    private companion object {
        const val NAME = "orphan-release.db"
    }
}
