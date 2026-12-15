package com.theoriacodex.app.vision

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.codex.CodexDetailScreen
import com.theoriacodex.app.codex.LibrarySearchHeader
import com.theoriacodex.app.codex.PhraseSearch
import com.theoriacodex.app.codex.rememberRankedPosts
import com.theoriacodex.app.viewer.BenchMediaServer
import com.theoriacodex.app.waitFor
import com.theoriacodex.data.android.room.RoomCodexLikesRepository
import com.theoriacodex.data.android.room.RoomDescriptionVectorRepository
import com.theoriacodex.data.android.room.TheoriaRoomDatabase
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.domain.vision.PhraseRank
import com.theoriacodex.domain.vision.PredictedTagIndex
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DescriptionSearchDeviceTest {
    @get:Rule val compose = createComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val served = File(context.cacheDir, "description-fixture-models").apply { deleteRecursively(); mkdirs() }
    private val installed = File(context.noBackupFilesDir, "description-device-test").apply { deleteRecursively() }
    private val database = TheoriaRoomDatabase.create(context, DATABASE.also(context::deleteDatabase))
    private val colours = mapOf("red" to Color.RED, "green" to Color.GREEN, "blue" to Color.BLUE)
    private val posts = colours.keys.map(::fixturePost)
    private val library = LibraryScope("description-device-test", setOf(CODEX))

    @After
    fun tearDown() {
        scope.cancel()
        database.close()
        context.deleteDatabase(DATABASE)
        served.deleteRecursively()
        installed.deleteRecursively()
    }

    @Test
    fun aDownloadedModelIndexesStillsAndRanksAPhraseOfflineInLibrarySearch_adr_0261() = runBlocking<Unit> {
        RoomCodexLikesRepository(database).apply {
            ensureCodex(CODEX, "Fixtures")
            addItems(CODEX, posts)
        }
        val vectors = RoomDescriptionVectorRepository(database)
        val ranked = BenchMediaServer(served, LOOPBACK_BYTES_PER_SECOND, ttfbMs = 0L).use { server ->
            val spec = VisualModelSpec("description-fixture@1", "description model", "${server.baseUrl}/", servedFiles())
            lateinit var index: DescriptionIndex
            val store = VisualModelStore(spec, installed, OkHttpClient(), scope) { index.forget() }
            index = DescriptionIndex(store, vectors, Stills(), scope)
            store.download()
            assertEquals(ModelState.Ready, withTimeout(TIMEOUT_MS) { store.states.first { it == ModelState.Ready || it is ModelState.Failed } })
            assertFalse(StillDrain(hot = { false }).drain(index))
            val search = LibraryDescriptionSearch(store, vectors, { PredictedTagIndex.Empty }, scope)
            val online = listOf("red", "blue").map { search.rank("$it fabric", library) }
            server.close()
            val offline = listOf("red", "blue").map { search.rank("$it fabric", library) }
            assertEquals(online, offline)
            offline
        }

        assertEquals(listOf("red", "blue"), ranked.map { top(it as PhraseRank.Ranked) })
        assertEquals(0, (ranked.first() as PhraseRank.Ranked).notSearched)
        val phrase = PhraseSearch(true, "red fabric", ranked.first(), {}, {})
        compose.setContent {
            MaterialTheme {
                val feedPosts = rememberRankedPosts(posts, phrase, "description-device-test")
                CodexDetailScreen(
                    codexId = "library:description-device-test",
                    codexName = "Library",
                    posts = posts,
                    sortMode = CodexSortMode.NEWEST_SAVED,
                    availableSources = emptySet(),
                    onOpenViewer = { _, _, _ -> },
                    onAddPostsToAnotherCodex = {},
                    onRemovePosts = {},
                    onSavePostToDevice = {},
                    onBack = {},
                    customHeader = { feed, _ -> LibrarySearchHeader(feed, posts.size, feedPosts != null, 0) {} },
                    usageSorts = false,
                    phraseSearch = phrase,
                    feedPosts = feedPosts,
                )
            }
        }
        compose.waitFor("the phrase keeps one of the three posts", TIMEOUT_MS) { compose.onAllNodesWithText("1 of 3 posts").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Remove description search: red fabric").assertExists()
    }

    private fun top(ranked: PhraseRank.Ranked): String = ranked.scores.maxBy { it.value }.key.sourcePostId

    private fun servedFiles(): List<ModelFile> {
        val assets = instrumentation.context.assets
        val files = listOf(VisualModelSpec.CLIP_MERGES, VisualModelSpec.CLIP_IMAGE, VisualModelSpec.CLIP_TEXT)
        files.forEach { file ->
            File(served, file.name).outputStream().use { out -> assets.open("description/${file.name}").use { it.copyTo(out) } }
        }
        return files.map { file ->
            val bytes = File(served, file.name).readBytes()
            ModelFile(file.name, bytes.size.toLong(), MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
        }
    }

    private inner class Stills : PictureSource {
        override fun hasStill(post: Post): Boolean = true
        override suspend fun still(post: Post): Bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply {
            eraseColor(colours.getValue(post.id.sourcePostId))
        }
        override fun plays(post: Post): Boolean = false
        override suspend fun frames(post: Post): PostFrames = PostFrames.Unreadable
    }

    private fun fixturePost(id: String): Post {
        val image = ImageRef("https://fixtures.test/$id.png", null, "image/png")
        return Post(
            id = PostId(SourceKey.DANBOORU, id), preview = image, full = image, media = listOf(image), pageUrl = "https://fixtures.test/$id",
            width = 64, height = 48, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
        )
    }

    private companion object {
        const val DATABASE = "description-device-test.db"
        const val CODEX = "description-device-test"
        const val TIMEOUT_MS = 30_000L
        const val LOOPBACK_BYTES_PER_SECOND = 512L * 1024 * 1024
    }
}
