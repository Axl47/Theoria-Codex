package com.theoriacodex.app.recommend

import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.InMemoryCodexRepository
import com.theoriacodex.data.repository.InMemoryLikesRepository
import com.theoriacodex.data.repository.LikedPost
import com.theoriacodex.data.repository.LikesRepository
import com.theoriacodex.data.repository.InMemorySavedSearchRepository
import com.theoriacodex.data.repository.InMemorySettingsRepository
import com.theoriacodex.data.repository.InMemoryStatisticsRepository
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.data.repository.repositoryTestPost
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.CodexItem
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlin.math.pow
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedTagAffinityTest {
    @Test
    fun `a profile's inputs wait out a switch that has not reached them (ADR 0085)`() = runTest {
        val byProfile = MutableSharedFlow<Pair<String, TagAffinityInputs>>(replay = 1)
        val affinity = SharedTagAffinity(byProfile, backgroundScope)
        byProfile.emit("before" to TagAffinityInputs(likes = 1))

        val asked = async { affinity.forProfile("after") }
        runCurrent()
        assertFalse(asked.isCompleted)
        byProfile.emit("after" to TagAffinityInputs(likes = 2))
        assertEquals(2, asked.await().likes)
    }

    @Test
    fun `inputs follow the active profile and read only its own Codices (ADR 0085)`() = runTest {
        val settings = InMemorySettingsRepository()
        val main = settings.observeSettings().first().activeProfileId
        val other = settings.addRecommendationProfile("Other").profileId
        settings.setActiveProfile(main)
        val codex = InMemoryCodexRepository()
        codex.ensureCodex(ProfileLibraryIds.codex(main, "a"), "Main")
        codex.addItems(ProfileLibraryIds.codex(main, "a"), listOf(tagged("m", "moth")))
        codex.ensureCodex(ProfileLibraryIds.codex(other, "b"), "Other")
        codex.addItems(ProfileLibraryIds.codex(other, "b"), listOf(tagged("l", "lamp")))
        settings.addFavoriteTag(main, SourceKey.GELBOORU, listOf("fox"))
        settings.addFavoriteTag(other, SourceKey.GELBOORU, listOf("owl"))
        val likes = likesOf(
            main to listOf(tagged("lm", "newt")),
            other to listOf(tagged("lo", "crow")),
        )
        val affinity = share(settings, codex, likes)

        val mainInterest = affinity.forProfile(main).interest.keys
        settings.setActiveProfile(other)
        val otherInterest = affinity.forProfile(other).interest.keys

        assertTrue(mainInterest.toString(), "moth" in mainInterest && "fox" in mainInterest && "newt" in mainInterest && "lamp" !in mainInterest && "owl" !in mainInterest && "crow" !in mainInterest)
        assertTrue(otherInterest.toString(), "lamp" in otherInterest && "owl" in otherInterest && "crow" in otherInterest && "moth" !in otherInterest && "fox" !in otherInterest && "newt" !in otherInterest)
    }

    @Test
    fun `watched and searched tags follow the active profile at once and never leak across profiles (ADR 0215)`() = runTest {
        val settings = InMemorySettingsRepository()
        val main = settings.observeSettings().first().activeProfileId
        val other = settings.addRecommendationProfile("Other").profileId
        settings.setActiveProfile(main)
        val statistics = InMemoryStatisticsRepository()
        statistics.recordWatchedPost(main, SourceKey.GELBOORU, setOf("moth"))
        statistics.recordWatchedPost(other, SourceKey.GELBOORU, setOf("lamp"))
        repeat(2) {
            statistics.recordSearch(main, setOf(SourceKey.GELBOORU), setOf(SearchTerm("wolf")))
            statistics.recordSearch(other, setOf(SourceKey.GELBOORU), setOf(SearchTerm("owl")))
        }
        val affinity = share(settings, InMemoryCodexRepository(), statistics = statistics)

        val mainInputs = async { affinity.forProfile(main) }
        runCurrent()
        assertTrue(mainInputs.isCompleted)
        settings.setActiveProfile(other)
        val otherInputs = async { affinity.forProfile(other) }
        runCurrent()
        assertTrue(otherInputs.isCompleted)

        listOf(mainInputs.await() to ("moth" to "wolf"), otherInputs.await() to ("lamp" to "owl")).forEach { (inputs, expected) ->
            assertEquals(setOf(expected.first), inputs.watchedByTag[SourceKey.GELBOORU]?.keys)
            assertEquals(1L, inputs.watchedBySource[SourceKey.GELBOORU])
            assertEquals(setOf(expected.second), inputs.explicit)
        }
    }

    @Test
    fun `another profile's saved search never reaches a new profile's interests (ADR 0297)`() = runTest {
        val settings = InMemorySettingsRepository()
        val main = settings.observeSettings().first().activeProfileId
        val other = settings.addRecommendationProfile("Other").profileId
        settings.setActiveProfile(main)
        val statistics = InMemoryStatisticsRepository()
        statistics.recordSearch(main, setOf(SourceKey.GELBOORU), setOf(SearchTerm("river")))
        val rivers = Query(QueryMode.Source(SourceKey.GELBOORU), listOf("river"), emptyList(), SortMode.NEWEST, null, null)
        val saved = InMemorySavedSearchRepository(listOf(SavedSearchEntry("s", "Rivers", RecentSearchEntry(rivers, "h", 0L), 0L)))
        val affinity = share(settings, InMemoryCodexRepository(), statistics = statistics, savedSearches = saved)

        assertEquals(setOf("river"), affinity.forProfile(main).explicit)
        settings.setActiveProfile(other)
        assertEquals(emptySet<String>(), affinity.forProfile(other).explicit)
    }

    @Test
    fun `a read still running for the previous profile never reaches the latest inputs after a switch (ADR 0085)`() = runTest {
        val settings = InMemorySettingsRepository()
        val main = settings.observeSettings().first().activeProfileId
        val other = settings.addRecommendationProfile("Other").profileId
        settings.setActiveProfile(main)
        val inner = InMemoryCodexRepository()
        inner.ensureCodex(ProfileLibraryIds.codex(main, "a"), "Main")
        inner.addItems(ProfileLibraryIds.codex(main, "a"), listOf(tagged("m", "moth")))
        inner.ensureCodex(ProfileLibraryIds.codex(other, "b"), "Other")
        inner.addItems(ProfileLibraryIds.codex(other, "b"), listOf(tagged("l", "lamp")))
        val slowForMain = object : CodexRepository by inner {
            override fun observeLibraryPosts(codexIds: Set<String>) = flow {
                if (codexIds.any { ProfileLibraryIds.belongsTo(it, main) }) delay(5_000)
                emitAll(inner.observeLibraryPosts(codexIds))
            }
            override fun observeLibrarySaveDates(codexIds: Set<String>) = flow {
                if (codexIds.any { ProfileLibraryIds.belongsTo(it, main) }) delay(5_000)
                emitAll(inner.observeLibrarySaveDates(codexIds))
            }
        }
        val affinity = share(settings, slowForMain)
        backgroundScope.launch { affinity.latest.collect {} }
        runCurrent()

        settings.setActiveProfile(other)
        runCurrent()
        assertTrue("lamp" in withTimeout(1_000) { affinity.forProfile(other) }.interest)
        advanceTimeBy(6_000)

        val latest = affinity.latest.value.interest.keys
        assertTrue(latest.toString(), "lamp" in latest && "moth" !in latest)
    }

    @Test
    fun `a failing library read gives empty inputs at once and retries after a pause that doubles up to its cap (ADR 0085)`() = runTest {
        val failures = 8
        val settings = InMemorySettingsRepository()
        val main = settings.observeSettings().first().activeProfileId
        val inner = InMemoryCodexRepository()
        inner.ensureCodex(ProfileLibraryIds.codex(main, "a"), "Main")
        inner.addItems(ProfileLibraryIds.codex(main, "a"), listOf(tagged("m", "moth")))
        val attempts = mutableListOf<Long>()
        val failing = object : CodexRepository by inner {
            override fun observeCodices() = flow {
                attempts += testScheduler.currentTime
                if (attempts.size <= failures) throw IOException("library unavailable")
                emitAll(inner.observeCodices())
            }
        }
        val affinity = share(settings, failing)

        val first = async { affinity.forProfile(main) }
        runCurrent()
        assertTrue(first.isCompleted)
        assertEquals(TagAffinityInputs.Empty, first.await())
        advanceTimeBy(191_001)

        assertEquals(listOf(0L, 1_000L, 3_000L, 7_000L, 15_000L, 31_000L, 63_000L, 127_000L, 191_000L), attempts)
        assertTrue("moth" in affinity.forProfile(main).interest)
    }

    @Test
    fun `searches keep the day they were made, so a repeated search lapses once it is old`() = runTest {
        val settings = InMemorySettingsRepository()
        val main = settings.observeSettings().first().activeProfileId
        val searchedAt = Instant.parse("2026-06-01T12:00:00Z")
        val statistics = InMemoryStatisticsRepository(clock = Clock.fixed(searchedAt, ZoneOffset.UTC))
        repeat(2) { statistics.recordSearch(main, setOf(SourceKey.GELBOORU), setOf(SearchTerm("wolf"))) }
        fun explicitAfter(days: Long) = async {
            share(settings, InMemoryCodexRepository(), statistics = statistics, now = searchedAt.plus(days, ChronoUnit.DAYS).toEpochMilli())
                .forProfile(main).explicit
        }

        val fresh = explicitAfter(1)
        val stale = explicitAfter(200)
        runCurrent()

        assertEquals(setOf("wolf"), fresh.await())
        assertEquals(emptySet<String>(), stale.await())
    }

    @Test
    fun `Codex posts weigh by their latest save, and a liked post saved later weighs by that save`() = runTest {
        val settings = InMemorySettingsRepository()
        val main = settings.observeSettings().first().activeProfileId
        val now = Instant.parse("2026-06-01T12:00:00Z").toEpochMilli()
        val old = now - 200 * DAY_MS
        val codexId = ProfileLibraryIds.codex(main, "a")
        val otherCodex = ProfileLibraryIds.codex(main, "b")
        val moth = tagged("m", "moth")
        val lamp = tagged("l", "lamp")
        val newt = tagged("n", "newt")
        val codex = InMemoryCodexRepository()
        codex.ensureCodex(codexId, "A")
        codex.ensureCodex(otherCodex, "B")
        codex.restoreItems(
            listOf(CodexItem(codexId, moth.id, old), CodexItem(codexId, lamp.id, old), CodexItem(otherCodex, lamp.id, now), CodexItem(codexId, newt.id, now)),
            listOf(moth, lamp, newt),
        )
        val likes = object : LikesRepository {
            private val liked = listOf(LikedPost(main, newt.id, old, newt.rawTags))
            override fun observeLikes(profileId: String) = flowOf(liked)
            override fun observeLikedPostIds(profileId: String) = flowOf(liked.mapTo(mutableSetOf(), LikedPost::postId))
        }

        val interest = share(settings, codex, likes, now = now).forProfile(main).keptInterest

        assertEquals(0.5.pow(200.0 / HALF_LIFE_DAYS), interest.getValue("moth"), 1e-9)
        assertEquals(1.0, interest.getValue("lamp"), 1e-9)
        assertEquals(1.0, interest.getValue("newt"), 1e-9)
    }

    @Test
    fun `a post saved while its save date is still on the way never counts as new (ADR 0085)`() = runTest {
        val settings = InMemorySettingsRepository()
        val main = settings.observeSettings().first().activeProfileId
        val now = Instant.parse("2026-06-01T12:00:00Z").toEpochMilli()
        val old = now - 200 * DAY_MS
        val codexId = ProfileLibraryIds.codex(main, "a")
        val moth = tagged("m", "moth")
        val lamp = tagged("l", "lamp")
        val inner = InMemoryCodexRepository()
        inner.ensureCodex(codexId, "A")
        inner.restoreItems(listOf(CodexItem(codexId, moth.id, old)), listOf(moth))
        val slowDates = object : CodexRepository by inner {
            override fun observeLibrarySaveDates(codexIds: Set<String>) = flow {
                var first = true
                inner.observeLibrarySaveDates(codexIds).collect {
                    if (!first) delay(5_000)
                    first = false
                    emit(it)
                }
            }
        }
        val affinity = share(settings, slowDates, now = now)
        val seen = mutableListOf<Map<String, Double>>()
        backgroundScope.launch { affinity.latest.collect { seen += it.keptInterest } }
        runCurrent()

        inner.restoreItems(listOf(CodexItem(codexId, lamp.id, old)), listOf(lamp))
        advanceTimeBy(6_000)

        assertTrue(seen.toString(), seen.none { "lamp" in it && it.getValue("lamp") > 0.5 })
        assertEquals(0.5.pow(200.0 / HALF_LIFE_DAYS), seen.last().getValue("lamp"), 1e-9)
    }

    @Test
    fun `a Library post whose save date never arrives is left out and the rest still count (ADR 0085)`() = runTest {
        val settings = InMemorySettingsRepository()
        val main = settings.observeSettings().first().activeProfileId
        val codexId = ProfileLibraryIds.codex(main, "a")
        val lamp = tagged("l", "lamp")
        val inner = InMemoryCodexRepository()
        inner.ensureCodex(codexId, "A")
        inner.addItems(codexId, listOf(tagged("m", "moth"), lamp))
        val undatedLamp = object : CodexRepository by inner {
            override fun observeLibrarySaveDates(codexIds: Set<String>) = inner.observeLibrarySaveDates(codexIds).map { it - lamp.id }
        }

        val inputs = withTimeout(1_000) { share(settings, undatedLamp).forProfile(main) }

        assertEquals(setOf("moth"), inputs.keptInterest.keys)
        assertEquals(mapOf(lamp.id.source to 1), inputs.keptBySource)
    }

    @Test
    fun `watching a post does not re-weight the kept posts (ADR 0085)`() = runTest {
        val settings = InMemorySettingsRepository()
        val main = settings.observeSettings().first().activeProfileId
        val codexId = ProfileLibraryIds.codex(main, "a")
        val codex = InMemoryCodexRepository()
        codex.ensureCodex(codexId, "A")
        codex.addItems(codexId, listOf(tagged("m", "moth")))
        val statistics = InMemoryStatisticsRepository()
        val affinity = share(settings, codex, statistics = statistics)
        backgroundScope.launch { affinity.latest.collect {} }
        runCurrent()
        val before = affinity.latest.value

        statistics.recordWatchedPost(main, SourceKey.GELBOORU, setOf("moth"))
        advanceTimeBy(6_000)
        val after = affinity.latest.value

        assertEquals(setOf("moth"), before.keptInterest.keys)
        assertEquals(mapOf(SourceKey.GELBOORU to 1L), after.watchedBySource)
        assertSame(before.keptInterest, after.keptInterest)
    }

    private fun tagged(id: String, tag: String) =
        repositoryTestPost(id).copy(rawTags = listOf(tag), canonicalTags = listOf(tag), taxonomy = emptyList())

    private fun likesOf(vararg byProfile: Pair<String, List<Post>>) = object : LikesRepository {
        private val liked = byProfile.associate { (profile, posts) -> profile to posts.map { LikedPost(profile, it.id, 0L, it.rawTags) } }
        override fun observeLikes(profileId: String) = flowOf(liked[profileId].orEmpty())
        override fun observeLikedPostIds(profileId: String) = flowOf(liked[profileId].orEmpty().mapTo(mutableSetOf(), LikedPost::postId))
    }

    private fun TestScope.share(
        settings: InMemorySettingsRepository,
        codex: CodexRepository,
        likes: LikesRepository = InMemoryLikesRepository(),
        statistics: InMemoryStatisticsRepository = InMemoryStatisticsRepository(),
        now: Long = System.currentTimeMillis(),
        savedSearches: InMemorySavedSearchRepository = InMemorySavedSearchRepository(),
    ) = shareTagAffinityInputs(
        backgroundScope, settings, likes, codex, savedSearches, statistics,
        computationDispatcher = StandardTestDispatcher(testScheduler),
        clock = { now },
    )
}

private const val DAY_MS = 86_400_000L
