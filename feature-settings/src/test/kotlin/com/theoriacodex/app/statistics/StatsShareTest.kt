package com.theoriacodex.app.statistics

import com.theoriacodex.data.repository.CodexPostStatistics
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatsShareTest {
    private val posts = (1..7).associate { "GELBOORU:$it" to CodexPostStatistics("Post $it", opens = 10L - it, videoMs = 100L * it) }
    private val landscapes = summary("a", "Landscapes", posts)
    private val portraits = summary("b", "Portraits", mapOf("PIXIV:1" to CodexPostStatistics("Shared", opens = 3L, imageMs = 50L)))

    @Test
    fun `leaving out a post removes its activity and the next post takes its place`() {
        val codex = shareCodex(landscapes, setOf("GELBOORU:1"))

        assertEquals(posts.values.sumOf { it.opens } - 9L, codex.postOpens)
        assertEquals(10_000L - 100L, codex.watchingMs)
        val keys = codex.posts.orEmpty().map { it?.key }
        assertEquals(false, "GELBOORU:1" in keys)
        assertEquals(true, "GELBOORU:6" in keys)
    }

    @Test
    fun `a left out Codex and an empty Codex never reach the file`() {
        val empty = summary("c", "Empty", emptyMap(), watchingMs = 0L, entries = 0L)
        val file = buildStatsShare(listOf(landscapes, portraits, empty), StatsShareSelection(excludedCodexIds = setOf("a")), " Sam ")

        assertEquals("Sam", file.name)
        assertEquals(listOf("Portraits"), file.codices.orEmpty().map { it?.name })
    }

    @Test
    fun `a file survives the round trip and rejects anything else`() {
        val overall = StatisticsSummary(totalForegroundMs = 43_200_000L, readingMs = 60_000L, animeMs = 90_000L, searchCount = 12L)
            .shareOverall()
        val file = buildStatsShare(listOf(portraits), overall = overall)

        assertEquals(file, parseStatsShare(encodeStatsShare(file)))
        assertEquals(null, parseStatsShare(encodeStatsShare(buildStatsShare(listOf(portraits))))?.overall)
        assertNull(parseStatsShare("""{"format":"something-else","version":1}"""))
        assertNull(parseStatsShare("""{"format":"theoria-codex-stats","version":99}"""))
        assertNull(parseStatsShare("not json"))
        assertNull(parseStatsShare("{}"))
        assertNull(parseStatsShare("""{"format":"theoria-codex-stats"}"""))
        assertNull(parseStatsShare("""{"version":1}"""))
    }

    @Test
    fun `hostile values are bounded and unusable posts dropped`() {
        val parsed = parseStatsShare(
            """{"format":"theoria-codex-stats","version":1,"codices":[null,{"name":""},
            {"name":"Ok","watchingMs":-5,"entries":9000000000000000000,"posts":[
              {"key":"NOT_A_SOURCE:1","label":"x"},{"key":"GELBOORU:2","label":"Fine","opens":-1}]}],
            "overall":{"timeInAppMs":-1,"animeMs":9000000000000000000,"searches":9000000000000000000}}""",
        )
        val codex = parsed?.codices.orEmpty().filterNotNull().single()

        assertEquals(0L, codex.watchingMs)
        assertEquals(1_000_000_000_000_000L, codex.entries)
        assertEquals(listOf("GELBOORU:2"), codex.posts.orEmpty().map { it?.key })
        assertEquals(0L, codex.posts.orEmpty().single()?.opens)
        assertEquals(
            StatsShareOverall(timeInAppMs = 0L, animeMs = 1_000_000_000_000_000L, searches = 1_000_000_000_000_000L),
            parsed?.overall,
        )
    }

    @Test
    fun `one post repeated across a hostile file cannot overflow the comparison`() {
        val post = StatsSharePost(key = "GELBOORU:1", label = "Repeated", opens = 1_000_000_000_000_000L, videoMs = 1_000_000_000_000_000L)
        val codex = StatsShareCodex(name = "Repeated", posts = List(64) { post })
        val theirs = StatsShareFile(codices = List(500) { codex })

        val compared = compareStats(StatsShareFile(), theirs).theirTopPosts.single()

        assertEquals(1_000_000_000_000_000L, compared.theirOpens)
        assertEquals(1_000_000_000_000_000L, compared.theirViewingMs)
    }

    @Test
    fun `comparison pairs Codices by name and finds posts in common`() {
        val theirs = StatsShareFile(name = "Sam", codices = listOf(
            StatsShareCodex(name = "portraits", watchingMs = 9L, postOpens = 2L, posts = listOf(StatsSharePost("PIXIV:1", "Theirs", opens = 2L))),
            StatsShareCodex(name = "Only theirs", watchingMs = 1L),
        ))

        val comparison = compareStats(buildStatsShare(listOf(portraits)), theirs)

        assertEquals(setOf("Portraits", "Only theirs"), comparison.codices.map { it.name }.toSet())
        assertEquals(9L, comparison.codices.first { it.name == "Portraits" }.theirWatchingMs)
        assertEquals(listOf("PIXIV:1"), comparison.postsInCommon.map { it.key })
        assertEquals(3L to 2L, comparison.postsInCommon.single().let { it.yourOpens to it.theirOpens })
        assertEquals(2L, comparison.theirs.postOpens)
    }

    private val main = ProfileStatistics(
        "main", "Main", listOf(summary("system:saved", "Saved", mapOf("PIXIV:1" to CodexPostStatistics("Main Post", opens = 1L)))),
        ProfileOverallStatistics(watchedPostCount = 2L, savedPostIds = setOf(postId("p1"), postId("p2"))),
    )
    private val alt = ProfileStatistics(
        "alt", "Alt", listOf(summary("system:saved", "Saved", mapOf("PIXIV:99" to CodexPostStatistics("Private Alt Post", opens = 1L)))),
        ProfileOverallStatistics(watchedPostCount = 100L, savedPostIds = setOf(postId("p2"), postId("p3"))),
    )

    @Test
    fun `an unchecked profile leaks neither its overall counts nor its Codices`() {
        val file = buildStatsShareForProfiles(listOf(main, alt), setOf("main"))
        val encoded = encodeStatsShare(file)

        assertEquals(2L, file.overall?.postsWatched)
        assertEquals(2L, file.overall?.postsSaved)
        assertEquals(listOf("Main Post"), file.codices.orEmpty().flatMap { it?.posts.orEmpty() }.map { it?.label })
        assertFalse("Private Alt Post" in encoded)
        assertFalse("PIXIV:99" in encoded)
    }

    @Test
    fun `included profiles add their counts and count a post saved in both once`() {
        val file = buildStatsShareForProfiles(listOf(main, alt), setOf("main", "alt"))

        assertEquals(102L, file.overall?.postsWatched)
        assertEquals(3L, file.overall?.postsSaved)
        assertEquals(listOf("Saved", "Saved"), file.codices.orEmpty().map { it?.name })
    }

    @Test
    fun `unchecking one profile's Saved Codex keeps the other profile's`() {
        val file = buildStatsShareForProfiles(
            listOf(main, alt), setOf("main", "alt"), excludedCodexKeys = setOf(profileCodexShareKey("main", "system:saved")),
        )

        assertEquals(listOf("Private Alt Post"), file.codices.orEmpty().flatMap { it?.posts.orEmpty() }.map { it?.label })
    }

    @Test
    fun `no included profile shares nothing`() {
        val file = buildStatsShareForProfiles(listOf(main, alt), emptySet())

        assertNull(file.overall)
        assertTrue(file.codices.orEmpty().isEmpty())
    }

    private fun postId(id: String) = PostId(SourceKey.PIXIV, id)

    private fun summary(id: String, name: String, posts: Map<String, CodexPostStatistics>, watchingMs: Long = 10_000L, entries: Long = 1L) =
        CodexStatisticsSummary(id, name, entries, 0L, watchingMs, posts.values.sumOf { it.opens }, emptyList(), emptyList(), emptyList(), posts)
}
