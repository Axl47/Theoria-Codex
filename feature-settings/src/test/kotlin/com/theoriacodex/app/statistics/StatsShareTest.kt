package com.theoriacodex.app.statistics

import com.theoriacodex.data.repository.CodexPostStatistics
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

private const val YEAR = 2026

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

    @Test
    fun `a year file keeps its year and recap through a round trip`() {
        val recap = StatsShareRecap(peakMonth = 3, topTags = listOf("cats", "dogs"), topCreator = "Cat Artist", topSource = "GELBOORU")
        val file = buildStatsShareForProfiles(listOf(main), setOf("main"), year = 2026, recap = recap)

        assertEquals(2026, file.year)
        assertEquals(file, parseStatsShare(encodeStatsShare(file)))
        assertFalse("recap" in encodeStatsShare(buildStatsShareForProfiles(listOf(main), setOf("main"))))
    }

    @Test
    fun `invalid years, months and custom site sources are dropped on import`() {
        val parsed = parseStatsShare(
            """{"format":"theoria-codex-stats","version":1,"year":1999,"recap":{"peakMonth":13,
            "topTags":["  ok\u0007 ","","OK","${"x".repeat(200)}",${(1..12).joinToString(",") { "\"t$it\"" }}],
            "topCreator":"${"c".repeat(300)}","topSource":"custom_booru_example_com"}}""",
        )!!

        assertNull(parsed.year)
        val recap = parsed.recap!!
        assertNull(recap.peakMonth)
        assertNull(recap.topSource)
        assertEquals(listOf("ok", "x".repeat(80)) + (1..8).map { "t$it" }, recap.topTags)
        assertEquals(120, recap.topCreator!!.length)
        assertNull(
            parseStatsShare("""{"format":"theoria-codex-stats","version":1,"recap":{"peakMonth":0,"topTags":[" "],"topSource":"NOPE"}}""")!!.recap,
        )
    }

    @Test
    fun `an excluded Codex, post or profile never reaches the recap (ADR 0242)`() {
        val everything = buildStatsShareRecap(YEAR, recapInputs, setOf("main", "alt"), zoneId = ZoneOffset.UTC)!!
        assertEquals(7, everything.peakMonth)
        assertEquals("Hidden Artist", everything.topCreator)
        assertEquals("PIXIV", everything.topSource)
        assertTrue(everything.topTags.orEmpty().any { "secret" in it })

        val withoutPrivate = buildStatsShareRecap(
            YEAR, recapInputs, setOf("main", "alt"), excludedCodexKeys = setOf(profileCodexShareKey("main", "private")), zoneId = ZoneOffset.UTC,
        )!!
        assertEquals(StatsShareRecap(3, listOf("cats", "dogs"), "Cat Artist", "GELBOORU"), withoutPrivate.copy(topTags = withoutPrivate.topTags?.sorted()))
        val encoded = encodeStatsShare(StatsShareFile(recap = withoutPrivate))
        assertFalse("ecret" in encoded || "Hidden" in encoded || "PIXIV" in encoded)

        val withoutAPost = buildStatsShareRecap(
            YEAR, recapInputs, setOf("main"), setOf(profileCodexShareKey("main", "private")), setOf(statisticsPostKey(animals[0].id)),
            ZoneOffset.UTC,
        )!!
        assertEquals(3, withoutAPost.peakMonth)
        assertFalse("cats" in withoutAPost.topTags.orEmpty())

        assertNull(buildStatsShareRecap(YEAR, recapInputs, setOf("alt"), zoneId = ZoneOffset.UTC))
        assertNull(buildStatsShareRecap(YEAR, recapInputs, emptySet(), zoneId = ZoneOffset.UTC))
    }

    @Test
    fun `a custom site that tops the saves is left out instead of named (ADR 0242)`() {
        val custom = SourceKey.parse("custom_booru_example_com")!!
        val posts = (1..5).map { testPost(custom, "c$it", canonicalTags = emptyList()) }
        val inputs = mapOf("main" to StatsShareRecapInputs(posts.map { CodexItem("c", it.id, savedAt(5)) }, posts.associateBy(Post::id)))

        val recap = buildStatsShareRecap(YEAR, inputs, setOf("main"), zoneId = ZoneOffset.UTC)!!

        assertEquals(5, recap.peakMonth)
        assertNull(recap.topSource)
    }

    @Test
    fun `a year file never carries a Custom Site post key, even without a recap (ADR 0242)`() {
        val customKey = "custom_review-example_invalid:42"
        val codex = summary(
            "mixed", "Mixed",
            mapOf(customKey to CodexPostStatistics("Custom", opens = 50L, videoMs = 700L), "GELBOORU:1" to CodexPostStatistics("Kept", opens = 2L, videoMs = 300L)),
            watchingMs = 1_000L,
        )
        val profile = ProfileStatistics("main", "Main", listOf(codex), ProfileOverallStatistics())

        val yearFile = buildStatsShareForProfiles(listOf(profile), setOf("main"), year = YEAR, recap = null)
        val shared = yearFile.codices.orEmpty().single()!!

        assertFalse("review-example" in encodeStatsShare(yearFile))
        assertEquals(listOf("GELBOORU:1"), shared.posts.orEmpty().map { it?.key })
        assertEquals(300L, shared.watchingMs)
        assertEquals(2L, shared.postOpens)
    }

    @Test
    fun `saves left out of the selection never change the exported top tags (ADR 0242)`() {
        val dogs = (1..40).map { testPost(SourceKey.GELBOORU, "d$it", canonicalTags = listOf("dogs", "extra_dogs")) }
        val main = recapInputs.getValue("main")
        val flooded = mapOf(
            "main" to main.copy(
                codexItems = main.codexItems + dogs.map { CodexItem("flood", it.id, savedAt(9)) },
                postsById = main.postsById + dogs.associateBy(Post::id),
            ),
        )
        val withoutFlood = mapOf("main" to main)
        val leftOut = setOf(profileCodexShareKey("main", "private"))

        val excluded = buildStatsShareRecap(YEAR, flooded, setOf("main"), leftOut + profileCodexShareKey("main", "flood"), zoneId = ZoneOffset.UTC)!!
        val absent = buildStatsShareRecap(YEAR, withoutFlood, setOf("main"), leftOut, zoneId = ZoneOffset.UTC)!!

        assertEquals(absent.topTags, excluded.topTags)
        assertTrue(excluded.topTags.orEmpty().size <= 3)
    }

    @Test
    fun `a save-only post is listed in its Codex and unticking it drops its creator and tags (ADR 0242)`() {
        val main = recapInputs.getValue("main")
        val listed = recapSavedPostLabels("private", main).keys

        assertEquals(secrets.map { statisticsPostKey(it.id) }.toSet(), listed)
        val recap = buildStatsShareRecap(YEAR, recapInputs, setOf("main"), excludedPostKeys = listed, zoneId = ZoneOffset.UTC)!!
        assertEquals("Cat Artist", recap.topCreator)
        assertFalse(recap.topTags.orEmpty().any { "secret" in it })
    }

    @Test
    fun `comparison finds the recap tags both sides share`() {
        val yours = StatsShareFile(recap = StatsShareRecap(peakMonth = 3, topTags = listOf("Blue Sky", "cats")))
        val theirs = StatsShareFile(year = 2026, recap = StatsShareRecap(peakMonth = 6, topTags = listOf("blue_sky", "dogs"), topSource = "PIXIV"))

        val recap = compareStats(yours, theirs).recap!!

        assertEquals(listOf("Blue Sky"), recap.sharedTags)
        assertEquals(3 to 6, recap.yourPeakMonth to recap.theirPeakMonth)
        assertEquals(SourceKey.PIXIV, recap.theirTopSource)
        assertNull(compareStats(StatsShareFile(), StatsShareFile()).recap)
    }

    private val animals = (1..6).map { index ->
        val tag = if (index <= 3) "cats" else "dogs"
        testPost(SourceKey.GELBOORU, "a$index", canonicalTags = listOf(tag), creatorProfiles = listOf(CreatorProfile(SourceKey.GELBOORU, "Cat Artist")))
    }

    private val secrets = (1..8).map { index ->
        val tag = if (index <= 4) "secret_tag" else "other_secret"
        testPost(SourceKey.PIXIV, "s$index", canonicalTags = listOf(tag), creatorProfiles = listOf(CreatorProfile(SourceKey.PIXIV, "Hidden Artist")))
    }

    private val recapInputs = mapOf(
        "main" to StatsShareRecapInputs(
            animals.mapIndexed { index, post -> CodexItem("animals", post.id, savedAt(3, index)) } +
                secrets.mapIndexed { index, post -> CodexItem("private", post.id, savedAt(7, index)) },
            (animals + secrets).associateBy(Post::id),
        ),
        "alt" to StatsShareRecapInputs(),
    )

    private fun savedAt(month: Int, minute: Int = 0) =
        LocalDate.of(YEAR, month, 10).atTime(12, minute).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun postId(id: String) = PostId(SourceKey.PIXIV, id)

    private fun summary(id: String, name: String, posts: Map<String, CodexPostStatistics>, watchingMs: Long = 10_000L, entries: Long = 1L) =
        CodexStatisticsSummary(id, name, entries, 0L, watchingMs, posts.values.sumOf { it.opens }, emptyList(), emptyList(), emptyList(), posts)
}
