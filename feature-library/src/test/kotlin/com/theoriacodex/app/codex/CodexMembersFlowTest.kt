package com.theoriacodex.app.codex

import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.InMemoryCodexRepository
import com.theoriacodex.data.repository.LibraryPost
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.model.CodexLanguageFilter
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SmartCodexRule
import com.theoriacodex.domain.model.SmartRuleEdit
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.tags.libraryEvidence
import com.theoriacodex.domain.tags.libraryPictureEvidence
import com.theoriacodex.domain.tags.normalizeMatchToken
import com.theoriacodex.domain.vision.LibraryMatch
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.domain.vision.LikenessSearch
import com.theoriacodex.domain.vision.PictureLikeness
import com.theoriacodex.domain.vision.PictureTags
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagIndex
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CodexMembersFlowTest {
    private val profile = "flow-${System.nanoTime()}"
    private val likes = ProfileLibraryIds.likes(profile)
    private val vocabulary = (0 until 6).map { "tag $it" }
    private val sources = listOf(SourceKey.PIXIV, SourceKey.DANBOORU, SourceKey.NHENTAI)
    private val aliases = MutableStateFlow<List<List<CreatorProfile>>>(emptyList())
    private val predicted = MutableStateFlow(PredictedTagIndex.Empty)
    private val pictures = FakePictureTags(predicted)
    private var looks: Set<Int> = (0 until 40 step 3).toSet()
    private val likeness = object : PictureLikeness by PictureLikeness.None {
        override val ready = MutableStateFlow(true)
        override val revision = MutableStateFlow(0L)
        override suspend fun similar(post: Post, scope: LibraryScope, limit: Int, analyse: Boolean, exclude: Set<PostId>) = search()
    }
    private var search: () -> LikenessSearch = { LikenessSearch.Found(looks.map { LibraryMatch(post(it).id, 0.9f) }) }
    private val rules = listOf(
        SmartCodexRule(tags = listOf(normalizeMatchToken("tag 1"))),
        SmartCodexRule(source = SourceKey.NHENTAI, language = CodexLanguageFilter.ENGLISH),
        SmartCodexRule(tags = listOf("creator:${SourceKey.PIXIV.id}:1")),
        SmartCodexRule(lookAlike = post(0).id),
    )

    @Test fun `tile counts match an independent oracle after every like, removal, rule edit, alias change, picture tag change and picture signature change (ADR 0257, 0278)`() = runTest {
        val random = Random(11)
        val repository = InMemoryCodexRepository()
        repository.ensureCodex(likes, "Likes")
        val shelf = repository.ensureCodex(ProfileLibraryIds.codex(profile, "shelf"), "Shelf").codexId
        repository.addItems(likes, (0 until 20).map(::post))
        repository.addItems(shelf, listOf(post(1)))
        val smart = repository.createAll(rules + SmartCodexRule(lookAlike = post(1).id))
        val latest = collect(repository)
        var next = 100
        repeat(150) { step ->
            when (random.nextInt(7)) {
                0 -> repository.addItems(if (random.nextBoolean()) likes else shelf, listOf(post(next++)))
                1 -> repository.removeItems(likes, setOf(post(random.nextInt(next)).id))
                2 -> repository.editSmartRule(smart.dropLast(1).random(random), randomEdit(random))
                3 -> aliases.value = if (aliases.value.isEmpty()) listOf(listOf(creator(1), creator(2))) else emptyList()
                4 -> predicted.value = pictured((0 until next).filter { random.nextInt(3) == 0 })
                5 -> repository.addItems(shelf, listOf(post(random.nextInt(next))))
                else -> {
                    looks = (0 until next).filterTo(HashSet()) { random.nextInt(3) == 0 }
                    likeness.revision.value++
                }
            }
            advanceTimeBy(6_000)
            advanceUntilIdle()
            val expected = oracle(repository, smart)
            assertEquals("step $step", expected, smart.map { latest.value[it]?.count })
        }
    }

    @Test fun `opening a Smart Codex gives the posts its tile counts, starting with its covers, for every kind of rule (ADR 0257)`() = runTest {
        val repository = InMemoryCodexRepository()
        repository.ensureCodex(likes, "Likes")
        repository.addItems(likes, (0 until 60).map(::post))
        aliases.value = listOf(listOf(creator(1), creator(2)))
        predicted.value = pictured(0 until 60 step 4)
        val smart = repository.createAll(rules)
        val latest = collect(repository)
        advanceTimeBy(6_000)
        advanceUntilIdle()
        val members = CodexMembers(repository, aliases, pictures, likeness, StandardTestDispatcher(testScheduler))
        smart.zip(rules).forEach { (id, rule) ->
            val tile = latest.value.getValue(id)
            val posts = members.posts(id)
            assertEquals("$rule", tile.count, posts.size)
            assertEquals("$rule", tile.coverPosts, posts.take(8))
            assertTrue("$rule", posts.size > 8)
        }
    }

    @Test fun `a Smart Codex read for its saved sort keeps its members and takes that order`() = runTest {
        val repository = InMemoryCodexRepository()
        repository.ensureCodex(likes, "Likes")
        (0 until 12).forEach { index -> repository.addItems(likes, listOf(post(index))) }
        val id = repository.createAll(listOf(SmartCodexRule(source = SourceKey.PIXIV))).single()
        val members = CodexMembers(repository, aliases, pictures, likeness, StandardTestDispatcher(testScheduler))
        val rows = repository.observeLibrary(ProfileLibraryIds.libraryScope(profile, listOf(likes))).first().filter { it.post.id.source == SourceKey.PIXIV }
        assertEquals(4, rows.size)
        assertEquals(libraryPosts(rows, CodexSortMode.OLDEST_SAVED), members.posts(id, CodexSortMode.OLDEST_SAVED))
    }

    @Test fun `a Smart Codex opened before the picture tags were first published still gives all its posts (ADR 0257)`() = runTest {
        val repository = InMemoryCodexRepository()
        repository.ensureCodex(likes, "Likes")
        repository.addItems(likes, (0 until 60).map(::post))
        predicted.value = pictured(0 until 60 step 4)
        val smart = repository.createAll(rules)
        val unpublished = FakePictureTags(MutableStateFlow(PredictedTagIndex.Empty), loaded = predicted)
        val members = CodexMembers(repository, aliases, unpublished, likeness, StandardTestDispatcher(testScheduler))
        assertEquals(oracle(repository, smart), smart.map { members.posts(it).size })
    }

    @Test fun `a look-alike search that fails or throws is a failure, not a picture or a model that is not ready, and the Codex counts 0 (ADR 0257)`() = runTest {
        val repository = InMemoryCodexRepository()
        repository.ensureCodex(likes, "Likes")
        repository.addItems(likes, (0 until 5).map(::post))
        predicted.value = pictured(listOf(0))
        val id = repository.createAll(listOf(SmartCodexRule(lookAlike = post(0).id))).single()
        val members = CodexMembers(repository, aliases, pictures, likeness, StandardTestDispatcher(testScheduler))
        suspend fun lookAlikes(anchor: Int) =
            lookAlikeIds(likeness, post(anchor).id, (0 until 5).map(::post), LibraryScope(profile, setOf(likes)), predicted.value)

        listOf({ LikenessSearch.Failed }, { throw IOException("unreadable signatures") }).forEach { failing ->
            search = failing
            likeness.ready.value = true
            assertEquals(LookAlikes.Failed, lookAlikes(anchor = 0))
            assertEquals(LookAlikes.NotReady, lookAlikes(anchor = 1))
            val latest = collect(repository)
            advanceTimeBy(6_000)
            advanceUntilIdle()
            assertEquals(0, latest.value[id]?.count)
            assertEquals(emptyList<Post>(), members.posts(id))
            likeness.ready.value = false
            assertEquals(LookAlikes.NotReady, lookAlikes(anchor = 0))
        }
    }

    @Test fun `a re-opened grid shows the last-known counts at once and then corrects them (ADR 0257)`() = runTest {
        val repository = InMemoryCodexRepository()
        repository.ensureCodex(likes, "Likes")
        repository.addItems(likes, (0 until 5).map(::post))
        val id = repository.createSmartCodex(profile, "All", SmartCodexRule()).codexId
        val members = CodexMembers(repository, aliases, pictures, likeness, StandardTestDispatcher(testScheduler))
        assertEquals(5, members.summaries(profile).first()[id]?.count)
        repository.addItems(likes, listOf(post(50)))
        assertEquals(listOf(5, 6), members.summaries(profile).take(2).toList().map { it[id]?.count })
    }

    @Test fun `Smart counts read the Codices again after a failed read (ADR 0296)`() = runTest {
        val stored = InMemoryCodexRepository()
        stored.ensureCodex(likes, "Likes")
        stored.addItems(likes, (0 until 3).map(::post))
        val id = stored.createSmartCodex(profile, "All", SmartCodexRule()).codexId
        var failures = 1
        val repository = object : CodexRepository by stored {
            override fun observeCodices(): Flow<List<Codex>> = flow {
                check(failures-- <= 0) { "disk" }
                emitAll(stored.observeCodices())
            }
        }
        val members = CodexMembers(repository, aliases, pictures, likeness, StandardTestDispatcher(testScheduler))
        assertEquals(3, members.summaries(profile).first()[id]?.count)
    }

    @Test fun `nothing reads the Library while no grid collects the tiles (ADR 0257)`() = runTest {
        val collectors = AtomicInteger()
        val reads = AtomicInteger()
        val repository = CountingLibrary(InMemoryCodexRepository(), collectors, reads)
        repository.ensureCodex(likes, "Likes")
        repository.addItems(likes, (0 until 5).map(::post))
        repository.createSmartCodex(profile, "All", SmartCodexRule())
        val members = CodexMembers(repository, aliases, pictures, likeness, StandardTestDispatcher(testScheduler))
        members.summaries(profile).first { it.values.single().count == 5 }
        advanceUntilIdle()
        val before = reads.get()
        repository.addItems(likes, listOf(post(60)))
        advanceUntilIdle()
        assertEquals(0, collectors.get())
        assertEquals(before, reads.get())
        assertNotEquals(0, before)
    }

    private suspend fun CodexRepository.createAll(rules: List<SmartCodexRule>) =
        rules.mapIndexed { index, rule -> createSmartCodex(profile, "Smart $index", rule).codexId }

    private fun pictured(posts: Iterable<Int>) =
        PredictedTagIndex(posts.associate { post(it).id to listOf(PredictedTag("tag 1", 0.9f, PredictedTag.Kind.GENERAL)) })

    private fun TestScope.collect(repository: CodexRepository): MutableStateFlow<Map<String, SmartCodexSummary>> {
        val latest = MutableStateFlow<Map<String, SmartCodexSummary>>(emptyMap())
        val members = CodexMembers(repository, aliases, pictures, likeness, StandardTestDispatcher(testScheduler))
        backgroundScope.launch { members.summaries(profile).collect { latest.value = it } }
        return latest
    }

    private suspend fun oracle(repository: CodexRepository, ids: List<String>): List<Int> {
        val codices = repository.observeCodices().first()
        val scope = ProfileLibraryIds.libraryScope(profile, codices.map { it.codexId })
        val library = repository.observeLibrary(scope).first().map(LibraryPost::post)
        val lookAlikes = looks.mapTo(HashSet()) { post(it).id }
        return ids.map { id ->
            val rule = codices.first { it.codexId == id }.readableSmartRule ?: return@map 0
            val anchored = rule.lookAlike?.let { anchor -> predicted.value[anchor] != null && library.any { it.id == anchor } }
            val tags = rule.tags.map(aliases.value::currentTagKey)
            library.count { post ->
                (anchored == null || (anchored && (post.id in lookAlikes || post.id == rule.lookAlike))) &&
                    filterCodexCollectionPosts(listOf(post), rule.collectionFilters()).isNotEmpty() &&
                    keysOf(post).containsAll(tags)
            }
        }
    }

    private fun keysOf(post: Post): Set<String> =
        (libraryEvidence(post, aliases.value::creatorKey) + predicted.value[post.id]?.let(::libraryPictureEvidence).orEmpty()).mapTo(HashSet()) { it.first }

    private fun randomEdit(random: Random): SmartRuleEdit = when (random.nextInt(5)) {
        0 -> SmartRuleEdit.AddTag(normalizeMatchToken(vocabulary.random(random)))
        1 -> SmartRuleEdit.RemoveTag(normalizeMatchToken(vocabulary.random(random)))
        2 -> SmartRuleEdit.SetAnimatedOnly(random.nextBoolean())
        3 -> SmartRuleEdit.SetSource(sources.random(random).takeIf { random.nextBoolean() })
        else -> SmartRuleEdit.SetLookAlike(null)
    }

    private fun creator(index: Int) = CreatorProfile(SourceKey.PIXIV, "artist $index", profileId = "$index")

    private fun post(index: Int): Post {
        val source = sources[index % sources.size]
        val tags = vocabulary.filterIndexed { tag, _ -> (index + tag) % 3 == 0 } +
            listOfNotNull("english".takeIf { source == SourceKey.NHENTAI && index % 2 == 0 })
        return testPost(
            source = source,
            sourcePostId = "p$index",
            preview = ImageRef("https://example.com/$index.jpg", null, "image/jpeg", isAnimated = index % 4 == 1),
            canonicalTags = tags,
            authorName = null,
        ).copy(creatorProfiles = listOf(CreatorProfile(source, "artist ${index / 3 % 3}", profileId = "${index / 3 % 3}")))
    }

    private class FakePictureTags(
        override val library: StateFlow<PredictedTagIndex>,
        private val loaded: StateFlow<PredictedTagIndex> = library,
    ) : PictureTags by PictureTags.None {
        override suspend fun loadedLibrary() = loaded.value
    }

    private class CountingLibrary(
        private val delegate: CodexRepository,
        private val collectors: AtomicInteger,
        private val reads: AtomicInteger,
    ) : CodexRepository by delegate {
        override fun observeLibrary(scope: LibraryScope): Flow<List<LibraryPost>> =
            delegate.observeLibrary(scope)
                .onStart { collectors.incrementAndGet() }
                .onCompletion { collectors.decrementAndGet() }
                .let { flow -> kotlinx.coroutines.flow.flow { flow.collect { reads.incrementAndGet(); emit(it) } } }
    }
}
