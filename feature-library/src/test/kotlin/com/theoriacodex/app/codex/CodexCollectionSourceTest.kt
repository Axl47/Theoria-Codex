package com.theoriacodex.app.codex

import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.FileBackedCacheRepository
import com.theoriacodex.data.repository.InMemoryCacheRepository
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.InMemoryCodexRepository
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.vision.LibraryCopy
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.domain.vision.LikenessSearch
import com.theoriacodex.domain.vision.PictureLikeness
import kotlinx.coroutines.flow.MutableStateFlow
import com.theoriacodex.app.search.state.emptySearchQuery
import com.theoriacodex.domain.model.SmartCodexRule
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CodexCollectionSourceTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun `saved posts are read again after a failed read, instead of staying empty (ADR 0296)`() = runTest {
        val stored = InMemoryCodexRepository()
        val held = testPost(sourcePostId = "held")
        stored.ensureCodex("cats", "Cats")
        stored.addItem("cats", held)
        var failures = 1
        val repository = object : CodexRepository by stored {
            override fun observeLibraryPosts(codexIds: Set<String>): Flow<List<Post>> = flow {
                check(failures-- <= 0) { "disk" }
                emitAll(stored.observeLibraryPosts(codexIds))
            }
        }
        val source = CodexCollectionSource(repository, folder.root, InMemoryCacheRepository(), StandardTestDispatcher(testScheduler))
        assertEquals(listOf(held.id), source.observeSavedLibrary(setOf("cats")).first { it["cats"].orEmpty().isNotEmpty() }.getValue("cats").map(Post::id))
    }

    @Test fun `cleaning matches are the target's posts each comparison also holds`() = runTest {
        val repository = InMemoryCodexRepository()
        listOf("target", "a", "b").forEach { repository.ensureCodex(it, it) }
        val shared = testPost(sourcePostId = "shared")
        repository.addItem("target", shared)
        repository.addItem("target", testPost(sourcePostId = "only-target"))
        repository.addItem("a", shared)
        repository.addItem("b", testPost(sourcePostId = "only-b"))
        val source = CodexCollectionSource(repository, folder.root, InMemoryCacheRepository(), StandardTestDispatcher(testScheduler))
        val matches = source.observeCleaningMatches("target", listOf("a", "b")).first()
        assertEquals(mapOf("a" to setOf(shared.id), "b" to emptySet()), matches)
    }

    @Test fun `copy candidates come per comparison from one ask, and a failure leaves no look-alikes while the sheet keeps listening (ADR 0245)`() = runTest {
        val repository = InMemoryCodexRepository()
        listOf("target", "a", "b").forEach { repository.ensureCodex(it, it) }
        val asked = mutableListOf<Triple<String, String, Set<String>>>()
        var fails = false
        val likeness = object : PictureLikeness {
            override val ready = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override suspend fun similar(post: Post, scope: LibraryScope, limit: Int, analyse: Boolean, exclude: Set<PostId>) = LikenessSearch.Failed
            override suspend fun copies(hash: Long?, embedding: ByteArray?, embeddingModelId: String?) = emptyList<LibraryCopy>()
            override suspend fun codexLikeness(embedding: ByteArray, modelId: String, codexIds: Set<String>, perCodex: Int) = emptyMap<String, List<Float>>()
            override suspend fun copyCandidates(profileId: String, targetCodexId: String, comparisonCodexIds: Set<String>): Map<String, Set<PostId>> {
                asked += Triple(profileId, targetCodexId, comparisonCodexIds)
                if (fails) error("vision")
                return comparisonCodexIds.associateWith { if (it == "a") setOf(PostId(SourceKey.PIXIV, "look-alike")) else emptySet() }
            }
            override suspend fun saveLikeness(posts: List<Post>, analyse: Boolean, codexIds: Set<String>) = emptyMap<String, List<Float>>()
        }
        val dispatcher = StandardTestDispatcher(testScheduler)

        assertEquals(
            mapOf("a" to setOf(PostId(SourceKey.PIXIV, "look-alike")), "b" to emptySet()),
            observeCodexCleaningCopies(repository, likeness, "target", listOf("a", "b"), dispatcher).first(),
        )
        assertEquals(listOf(Triple("profile-main", "target", setOf("a", "b"))), asked)
        fails = true
        val seen = mutableListOf<Map<String, Set<PostId>>>()
        backgroundScope.launch { observeCodexCleaningCopies(repository, likeness, "target", listOf("a", "b"), dispatcher).collect { seen += it } }
        runCurrent()
        assertEquals(listOf(emptyMap<String, Set<PostId>>()), seen)
        fails = false
        repository.addItem("a", testPost(sourcePostId = "later"))
        runCurrent()
        assertEquals(setOf(PostId(SourceKey.PIXIV, "look-alike")), seen.last()["a"])
    }

    @Test fun `the cleaning sheet asks for look-alikes again when picture signatures change (ADR 0278)`() = runTest {
        val repository = InMemoryCodexRepository()
        listOf("target", "a").forEach { repository.ensureCodex(it, it) }
        var found = emptySet<PostId>()
        val likeness = object : PictureLikeness by PictureLikeness.None {
            override val ready = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override suspend fun copyCandidates(profileId: String, targetCodexId: String, comparisonCodexIds: Set<String>) =
                comparisonCodexIds.associateWith { found }
        }
        val seen = mutableListOf<Map<String, Set<PostId>>>()
        backgroundScope.launch {
            observeCodexCleaningCopies(repository, likeness, "target", listOf("a"), StandardTestDispatcher(testScheduler)).collect { seen += it }
        }
        runCurrent()
        assertEquals(mapOf("a" to emptySet<PostId>()), seen.last())

        found = setOf(PostId(SourceKey.PIXIV, "rehashed"))
        likeness.revision.value++
        runCurrent()
        assertEquals(mapOf("a" to found), seen.last())
    }

    @Test fun `the cleaning Review deck shows the exact same posts first, then look-alikes, and nothing else (ADR 0245)`() {
        val posts = listOf("look-alike", "exact", "unrelated", "exact-and-look-alike").map { testPost(sourcePostId = it) }
        val comparison = listOf(posts[1], posts[3]).map { CodexItem("a", it.id, 0L) }

        val deck = codexCleaningReviewPosts(posts, listOf(comparison), copies = setOf(posts[0].id, posts[3].id))

        assertEquals(listOf("exact", "exact-and-look-alike", "look-alike"), deck.map { it.id.sourcePostId })
    }

    @Test fun `save membership matches full identities and updates with the entire selection`() = runTest {
        val repository = InMemoryCodexRepository()
        repository.ensureCodex("target", "Target")
        repository.ensureCodex("other", "Other")
        val first = testPost(sourcePostId = "one")
        val second = testPost(sourcePostId = "two")
        repository.addItems("target", listOf(first))
        repository.addItems("other", listOf(first.copy(id = first.id.copy(source = SourceKey.GELBOORU))))
        val source = CodexCollectionSource(repository, folder.root, InMemoryCacheRepository(), StandardTestDispatcher(testScheduler))
        val ids = setOf("target", "other")
        assertEquals(setOf("target"), source.observeContainingCodexIds(ids, listOf(first)).first())
        val updates = Channel<Set<String>>(Channel.UNLIMITED)
        backgroundScope.launch {
            source.observeContainingCodexIds(ids, listOf(first, second)).collect { updates.send(it) }
        }
        assertEquals(emptySet<String>(), updates.receive())
        repository.addItems("target", listOf(second))
        assertEquals(setOf("target"), updates.receive())
        repository.removeItems("target", setOf(first.id))
        assertEquals(emptySet<String>(), updates.receive())
        assertEquals(emptySet<String>(), source.observeContainingCodexIds(ids, emptyList()).first())
        assertEquals(emptySet<String>(), source.observeContainingCodexIds(emptySet(), listOf(first)).first())
    }

    @Test fun `save relevance reads all collection members rather than bounded covers`() = runTest {
        val repository = InMemoryCodexRepository()
        repository.ensureCodex("target", "Target")
        val posts = (1..12).map { testPost(sourcePostId = "$it").copy(canonicalTags = listOf("cat")) }
        repository.addItems("target", posts + testPost(sourcePostId = "unmatched").copy(canonicalTags = listOf("dog")))
        val source = CodexCollectionSource(repository, folder.root, InMemoryCacheRepository())
        val tagScore = source.observeSaveRelevance(setOf("target"), listOf(posts.first())).first().getValue("target")
        assertEquals(12.0 / (13 + 3), tagScore, 0.000001)
        val query = emptySearchQuery().withIncludeTermsAsRequired(listOf(com.theoriacodex.domain.model.SearchTerm("cat")))
        val score = source.observeSaveRelevance(setOf("target"), listOf(posts.first()), query).first().getValue("target")
        assertEquals(0.95 * 12 / 13, score, 0.000001)
        assertEquals(emptyMap<String, Double>(), source.observeSaveRelevance(emptySet(), posts).first())
        assertEquals(emptyMap<String, Double>(), source.observeSaveRelevance(setOf("target"), emptyList()).first())
    }

    @Test fun `every profile's Codices keep their posts, with only the other profiles' read outside the snapshot (ADR 0296)`() = runTest {
        val stored = InMemoryCodexRepository()
        val outside = mutableSetOf<String>()
        val repository = object : CodexRepository by stored {
            override fun observeLibraryPosts(codexIds: Set<String>): Flow<List<Post>> = stored.observeLibraryPosts(codexIds.onEach(outside::add))
        }
        val theirs = ProfileLibraryIds.codex("other", "theirs")
        val ids = setOf("mine", "empty", theirs).onEach { repository.ensureCodex(it, it) }
        repository.addItems("mine", listOf(testPost(sourcePostId = "one"), testPost(sourcePostId = "shared")))
        repository.addItems(theirs, listOf(testPost(sourcePostId = "shared"), testPost(sourcePostId = "two")))
        val source = CodexCollectionSource(repository, folder.root, InMemoryCacheRepository())
        val expected = mapOf("mine" to setOf("one", "shared"), "empty" to emptySet(), theirs to setOf("shared", "two"))

        listOf(DEFAULT_MAIN_PROFILE_ID to setOf(theirs), "other" to setOf("mine", "empty")).forEach { (profileId, others) ->
            outside.clear()
            val saved = source.observeSavedLibrary(flowOf(profileId), ids).first()
            assertEquals(expected, saved.mapValues { (_, posts) -> posts.map { it.id.sourcePostId }.toSet() })
            assertEquals(others, outside)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `Library observes named cover refreshes without a collection or cache-size change`() = runTest {
        val cache = FileBackedCacheRepository(folder.root)
        val repository = InMemoryCodexRepository()
        val source = CodexCollectionSource(repository, folder.root, cache, StandardTestDispatcher(testScheduler))
        val snapshots = Channel<CodexCollectionPresentation>(Channel.UNLIMITED)
        backgroundScope.launch { source.observe(emptySet()).collect { snapshots.send(it) } }
        assertEquals(emptyList<CodexCoverCandidate>(), snapshots.receive().coverCandidates[FOLLOWED_CODEX_ID])
        val first = testPost(sourcePostId = "first").let { it.copy(preview = it.preview.copy(localPath = null)) }
        cache.cacheNamedThumbnail(FOLLOWED_CODEX_ID, first)
        val firstCover = snapshots.receive().coverCandidates.getValue(FOLLOWED_CODEX_ID).single() as CodexCoverCandidate.RemoteImage
        assertEquals(first.preview.url, firstCover.url)
        val second = first.copy(preview = first.preview.copy(url = "https://example.com/second.jpg"))
        cache.cacheNamedThumbnail(FOLLOWED_CODEX_ID, second)
        val secondCover = snapshots.receive().coverCandidates.getValue(FOLLOWED_CODEX_ID).single() as CodexCoverCandidate.RemoteImage
        assertEquals(second.preview.url, secondCover.url)
        assertEquals(firstCover.cacheRevision + 1, secondCover.cacheRevision)
        assertEquals(0, cache.observeSnapshot().first().thumbnailCount)
    }

    @Test
    fun `overview never subscribes to full posts and only selected action sheet hydrates tags`() = runTest {
        val stored = InMemoryCodexRepository()
        stored.ensureCodex("active", "Active")
        stored.ensureCodex("other", "Other")
        stored.addItems("active", (1..20).map { testPost(sourcePostId = "$it") })
        val subscribed = mutableListOf<String>()
        val repository = object : CodexRepository by stored {
            override fun observeCodexPosts(codexId: String, sort: CodexSortMode): Flow<List<Post>> {
                subscribed += codexId
                return stored.observeCodexPosts(codexId, sort)
            }
        }
        val source = CodexCollectionSource(repository, folder.root, InMemoryCacheRepository())

        val overview = source.observe(setOf("active")).first()
        assertEquals(mapOf("active" to 20), overview.itemCounts)
        assertEquals(emptyList<String>(), subscribed)
        source.observeActionOptions("active", setOf(SourceKey.PIXIV)).first()
        assertEquals(listOf("active"), subscribed)
    }

    @Test
    fun `a Smart Codex has no stored count, so its tile waits for its members instead of showing 0 (ADR 0257)`() = runTest {
        val repository = InMemoryCodexRepository()
        repository.ensureCodex("hand", "Hand")
        val smartId = repository.createSmartCodex(DEFAULT_MAIN_PROFILE_ID, "Smart", SmartCodexRule()).codexId
        val source = CodexCollectionSource(repository, folder.root, InMemoryCacheRepository())

        assertEquals(mapOf("hand" to 0), source.observe(setOf("hand", smartId)).first().itemCounts)
    }
}
