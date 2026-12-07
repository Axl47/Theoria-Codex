package com.theoriacodex.app.codex

import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.data.android.room.RoomCodexLikesRepository
import com.theoriacodex.data.android.room.TheoriaRoomDatabase
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.model.CodexLanguageFilter
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.SmartCodexRule
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.LibraryMatch
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.domain.vision.LikenessSearch
import com.theoriacodex.domain.vision.PictureLikeness
import com.theoriacodex.domain.vision.PictureTags
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

class SmartCodexTimingDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: TheoriaRoomDatabase

    @Before
    fun optIn() {
        assumeTrue("Pass -e $OPT_IN true", InstrumentationRegistry.getArguments().getString(OPT_IN)?.toBooleanStrictOrNull() == true)
        context.deleteDatabase(DATABASE)
        database = TheoriaRoomDatabase.create(context, DATABASE)
    }

    @After
    fun close() {
        if (::database.isInitialized) database.close()
        context.deleteDatabase(DATABASE)
    }

    @Test
    fun smartCodexTilesAtTwentyThousandPosts() = runBlocking {
        val repository = RoomCodexLikesRepository(database)
        val profile = DEFAULT_MAIN_PROFILE_ID
        val likes = ProfileLibraryIds.likes(profile)
        val posts = (0 until POSTS).map(::post)
        var started = SystemClock.elapsedRealtime()
        repository.ensureCodex(likes, "Likes")
        posts.take(LIKED).chunked(BATCH).forEach { repository.addItems(likes, it) }
        val shelves = listOf(repository.createCodex("A"), repository.createCodex("B"))
        posts.drop(LIKED).chunked(BATCH).forEachIndexed { batch, chunk -> repository.addItems(shelves[batch % 2].codexId, chunk) }
        log("seed", SystemClock.elapsedRealtime() - started)
        val scope = ProfileLibraryIds.libraryScope(profile, repository.observeCodices().first().map { it.codexId })
        repeat(2) {
            started = SystemClock.elapsedRealtime()
            val raw = database.codexLikesDao().observeLibrary(profile, scope.codexIds.sorted()).first()
            log("library-sql", SystemClock.elapsedRealtime() - started, raw.sumOf { it.post.getPayloadJson().length.toLong() })
        }
        repeat(2) {
            started = SystemClock.elapsedRealtime()
            val rows = repository.observeLibrary(scope).first()
            log("library-read", SystemClock.elapsedRealtime() - started, rows.size)
        }
        val members = CodexMembers(repository, flowOf(emptyList()), PictureTags.None, SpreadLikeness(posts))
        val stages = listOf(
            "filters-only" to listOf(SmartCodexRule(source = SourceKey.NHENTAI, language = CodexLanguageFilter.ENGLISH), SmartCodexRule()),
            "with-tags" to listOf(SmartCodexRule(tags = listOf("tag 7")), SmartCodexRule(tags = listOf("tag 7", "tag 11"), animatedOnly = true)),
            "with-look-alikes" to posts.slice(1..3).map { SmartCodexRule(lookAlike = it.id) },
        )
        val smart = mutableListOf<String>()
        stages.forEach { (stage, rules) ->
            rules.forEachIndexed { index, rule -> smart += repository.createSmartCodex(profile, "$stage $index", rule).codexId }
            started = SystemClock.elapsedRealtime()
            val first = withTimeout(TIMEOUT_MS) { members.summaries(profile).first { it.size == smart.size } }
            log("first-$stage", SystemClock.elapsedRealtime() - started, smart.map { first[it]?.count })
        }

        started = SystemClock.elapsedRealtime()
        members.posts(smart[2]).also { log("posts", SystemClock.elapsedRealtime() - started, it.size) }

        coroutineScope {
            val latest = MutableStateFlow<Map<String, SmartCodexSummary>>(emptyMap())
            val collector = launch(Dispatchers.Default) { members.summaries(profile).collect { latest.value = it } }
            withTimeout(TIMEOUT_MS) { latest.first { it.size == smart.size } }
            repeat(LIKES) { like ->
                started = SystemClock.elapsedRealtime()
                repository.addItems(likes, listOf(post(POSTS + like)))
                withTimeout(TIMEOUT_MS) { latest.first { it[smart[1]]?.count == POSTS + like + 1 } }
                log("like", SystemClock.elapsedRealtime() - started)
            }
            started = SystemClock.elapsedRealtime()
            repository.addItems(likes, listOf(post(POSTS + LIKES)))
            repository.addItems(likes, listOf(post(POSTS + LIKES + 1)))
            withTimeout(TIMEOUT_MS) { latest.first { it[smart[1]]?.count == POSTS + LIKES + 2 } }
            log("two-quick-likes", SystemClock.elapsedRealtime() - started)
            collector.cancel()
        }
    }

    private fun log(step: String, ms: Long, detail: Any? = null) = Log.i(TAG, "$step ms=$ms ${detail ?: ""}".trim())

    private class SpreadLikeness(private val posts: List<Post>) : PictureLikeness by PictureLikeness.None {
        override val ready = MutableStateFlow(true)

        override suspend fun similar(post: Post, scope: LibraryScope, limit: Int, analyse: Boolean, exclude: Set<PostId>): LikenessSearch =
            LikenessSearch.Found(posts.asSequence().filterIndexed { index, _ -> index % 37 == 0 }.take(limit).map { LibraryMatch(it.id, 0.9f) }.toList())
    }

    private fun post(index: Int): Post {
        val source = SOURCES[index % SOURCES.size]
        val tags = (0 until TAGS_PER_POST).map { offset -> "tag ${(index * 7 + offset * 131) % VOCABULARY}" } +
            listOfNotNull("animated".takeIf { index % 5 == 0 }, "english".takeIf { source == SourceKey.NHENTAI && index % 3 == 0 })
        return Post(
            id = PostId(source, "p$index"),
            preview = ImageRef("https://example.invalid/$index.jpg", null, "image/jpeg", isAnimated = index % 5 == 0),
            full = null,
            pageUrl = null,
            width = 600,
            height = 800,
            canonicalTags = tags,
            rawTags = tags,
            authorName = "artist ${index % 900}",
            createdAtEpochMs = 1_700_000_000_000L + index,
            creatorProfile = CreatorProfile(source, "artist ${index % 900}", profileId = "${index % 900}"),
            taxonomy = tags.map { PostTaxonomyTerm(it, translation = "t $it".takeIf { index % 9 == 0 }) },
        )
    }

    private companion object {
        const val OPT_IN = "smartCodexTiming"
        const val TAG = "SmartCodexTiming"
        const val DATABASE = "smart-codex-timing.db"
        const val POSTS = 20_000
        const val LIKED = 12_000
        const val BATCH = 500
        const val TAGS_PER_POST = 24
        const val VOCABULARY = 4_000
        const val LIKES = 3
        const val TIMEOUT_MS = 120_000L
        val SOURCES = listOf(SourceKey.DANBOORU, SourceKey.GELBOORU, SourceKey.PIXIV, SourceKey.NHENTAI)
    }
}
