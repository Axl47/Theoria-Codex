package com.theoriacodex.app.settings

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.hasScrollAction
import com.theoriacodex.app.statistics.CodexPostStatistic
import com.theoriacodex.app.statistics.CodexStatisticsSummary
import com.theoriacodex.app.statistics.ProfileStatistics
import com.theoriacodex.app.statistics.StatisticsSummary
import com.theoriacodex.app.statistics.StatsShareCodex
import com.theoriacodex.app.statistics.StatsShareFile
import com.theoriacodex.app.statistics.StatsShareOverall
import com.theoriacodex.app.statistics.StatsSharePost
import com.theoriacodex.app.statistics.StatsShareRecap
import com.theoriacodex.app.statistics.WrappedRecap
import com.theoriacodex.app.statistics.WrappedSlide
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import com.theoriacodex.app.statistics.StatsShareRecapInputs
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.testing.waitUntilSettled
import kotlinx.coroutines.CompletableDeferred
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onAllNodesWithText
import com.theoriacodex.domain.model.CodexItem
import java.time.LocalDate
import com.theoriacodex.data.repository.CodexPostStatistics
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class StatsScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `new history explains trends and uncategorized time shows as Other`() {
        show(StatisticsSummary(totalForegroundMs = 120_000L, browsingMs = 60_000L))
        compose.onNodeWithText("Other").assertExists()
        compose.onNodeWithText("Your trends start today. Activity appears here day by day.").assertExists()
    }

    @Test
    fun `a Codex opens its top posts and returns to the overview`() {
        val post = CodexPostStatistic("PIXIV:1", "Evening harbor", 60L, 12)
        show(StatisticsSummary(codices = listOf(
            CodexStatisticsSummary("c", "Favorites", 3L, 1_000L, 2_000L, 60L, listOf(post), emptyList(), emptyList()),
        )))
        compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Favorites"))
        compose.onNodeWithText("Favorites").performClick()
        compose.onNodeWithText("Evening harbor").assertExists()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Settings / Stats").assertExists()
    }

    @Test
    fun `a post can be inspected without changing what is shared and unchecked separately`() {
        val shared = mutableListOf<StatsShareFile>()
        val opened = mutableListOf<PostId>()
        val posts = mapOf("GELBOORU:1" to CodexPostStatistics("First", opens = 5L), "GELBOORU:2" to CodexPostStatistics("Second", opens = 3L))
        val codices = listOf(codex("a", "Landscapes", 3_600_000L, posts), codex("b", "Portraits", 60_000L))
        compose.setContent {
            MaterialTheme {
                StatsSharePreview(listOf(ProfileStatistics("p", "Main", codices)), "p", StatsActions(share = { shared += it }), { opened += it }, onBack = {})
            }
        }
        compose.onNodeWithText("Landscapes").performScrollTo().performClick()

        compose.onNodeWithText("First").performClick()
        compose.waitUntilSettled(5_000) { opened.isNotEmpty() }
        assertEquals(listOf(PostId(SourceKey.GELBOORU, "1")), opened)

        compose.onNodeWithContentDescription("Include First").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("Include Portraits").performScrollTo().performClick()
        compose.onNodeWithText("Share file").performScrollTo().performClick()
        compose.waitUntilSettled(5_000) { shared.isNotEmpty() }

        val codex = shared.single().codices.orEmpty().single()
        assertEquals("Landscapes", codex?.name)
        assertEquals(listOf("GELBOORU:2"), codex?.posts.orEmpty().map { it?.key })
    }

    @Test
    fun `another profile joins the file only when included, and Download saves the same selection`() {
        val downloaded = mutableListOf<StatsShareFile>()
        val profiles = listOf(
            ProfileStatistics("main", "Main", listOf(codex("a", "Landscapes", 1_000L), codex("system:saved", "Saved", 500L))),
            ProfileStatistics("alt", "Alt", listOf(codex("b", "Private", 2_000L), codex("system:saved", "Saved", 500L))),
        )
        compose.setContent {
            MaterialTheme { StatsSharePreview(profiles, "main", StatsActions(download = { downloaded += it }), {}, onBack = {}) }
        }
        compose.onNodeWithText("Alt").performClick()
        compose.onNodeWithContentDescription("Include profile Alt").performScrollTo().assertIsOff()
        compose.onNodeWithText("Download").performScrollTo().performClick()
        compose.waitUntilSettled(5_000) { downloaded.size == 1 }
        assertEquals(setOf("Landscapes", "Saved"), downloaded.last().codices.orEmpty().map { it?.name }.toSet())
        assertEquals(StatsShareOverall(), downloaded.last().overall)

        compose.onNodeWithContentDescription("Include profile Alt").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Download").performScrollTo().performClick()
        compose.waitUntilSettled(5_000) { downloaded.size == 2 }
        assertEquals(listOf("Landscapes", "Private", "Saved", "Saved"), downloaded.last().codices.orEmpty().map { it?.name }.sortedBy { it })

        compose.onNodeWithContentDescription("Include overall stats").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Download").performScrollTo().performClick()
        compose.waitUntilSettled(5_000) { downloaded.size == 3 }
        assertEquals(null, downloaded.last().overall)
    }

    @Test
    fun `a compared post opens and looks up its thumbnail only when its site is set up here`() {
        val opened = mutableListOf<PostId>()
        val looked = mutableListOf<PostId>()
        val theirs = StatsShareFile(name = "Sam", codices = listOf(StatsShareCodex(name = "Favorites", posts = listOf(
            StatsSharePost(key = "GELBOORU:7", label = "Ready post", opens = 4L),
            StatsSharePost(key = "PIXIV:9", label = "Missing site post", opens = 2L),
        ))))
        compose.setContent {
            MaterialTheme { StatsComparisonScreen(
                emptyList(), StatsShareOverall(), theirs, setOf(SourceKey.GELBOORU), { looked += it; null }, { opened += it }, onBack = {},
            ) }
        }
        compose.onNodeWithText("You vs Sam", substring = true).assertExists()
        compose.onNodeWithText("Sam didn't share overall stats.").assertExists()
        compose.onNodeWithText("Theirs").performScrollTo().performClick()

        compose.onNodeWithText("Missing site post").performScrollTo().performClick()
        compose.onNodeWithText("This site isn't set up here").assertExists()
        compose.onNodeWithText("Ready post").performScrollTo().performClick()
        compose.waitUntilSettled(5_000) { opened.isNotEmpty() }

        assertEquals(listOf(PostId(SourceKey.GELBOORU, "7")), opened)
        assertEquals(listOf(PostId(SourceKey.GELBOORU, "7")), looked)
    }

    @Test
    fun `december shows the recap card on top and june moves it to a quiet row below Codices (ADR 0242)`() {
        var today by mutableStateOf(LocalDate.of(2026, 12, 5))
        val opened = mutableListOf<Int>()
        val wrapped = StatsWrappedEntry(
            WrappedStatsEntryState(listOf(2026, 2025), WrappedYearPreview(2026, emptyList(), "2h 00m in app · 12 saved")),
            loadRecap = { opened += it; null },
        )
        compose.setContent { MaterialTheme { StatsScreen(StatisticsSummary(), {}, {}, wrapped, today = today) } }

        compose.onNodeWithText("2h 00m in app · 12 saved").assertExists()
        compose.onNodeWithText("Your 2026 in Theoria").performClick()
        compose.waitUntilSettled(5_000) { opened.isNotEmpty() }
        today = LocalDate.of(2026, 6, 1)
        compose.onNodeWithText("Your 2026 in Theoria").assertDoesNotExist()
        compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Yearly recaps"))
        compose.onNodeWithText("2025").performClick()
        compose.waitUntilSettled(5_000) { opened.size == 2 }

        assertEquals(listOf(2026, 2025), opened)
    }

    @Test
    fun `a recap opens over Stats, offers sharing its year and Back returns to Stats`() {
        val actions = mutableListOf<SettingsAction>()
        val summary = WrappedSlide.Summary(2026, "Main", emptyList(), 1, 0, 0L, 0L, 0, 0, null, emptyList(), null, null)
        val wrapped = StatsWrappedEntry(
            WrappedStatsEntryState(listOf(2026), profileId = "p"), loadRecap = { WrappedRecap("p", "Main", it, listOf(summary)) },
        )
        var open by mutableStateOf<OpenWrappedRecap?>(null)
        var dispatcher: OnBackPressedDispatcher? = null
        compose.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            MaterialTheme {
                StatsScreen(StatisticsSummary(profileId = "p"), {}, {}, wrapped, openWrapped = open, today = LocalDate.of(2026, 12, 5), onAction = {
                    actions += it
                    if (it is SettingsAction.SetOpenWrapped) open = it.recap?.let(::OpenWrappedRecap)
                })
            }
        }

        compose.onNodeWithText("Your 2026 in Theoria").performClick()
        compose.onNodeWithText("Compare 2026").performScrollTo().performClick()
        compose.onNodeWithText("Share your 2026 file").performClick()
        assertEquals(
            SettingsAction.OpenPage(SettingsPage.STATS_SHARE, statsShareYear = 2026, fromWrapped = true),
            actions.filterIsInstance<SettingsAction.OpenPage>().single(),
        )

        compose.runOnIdle { checkNotNull(dispatcher).onBackPressed() }
        compose.onNodeWithText("Your 2026 in Theoria").assertExists()
    }

    @Test
    fun `december keeps earlier years in the quiet row below the featured card (ADR 0242)`() {
        val opened = mutableListOf<Int>()
        val wrapped = StatsWrappedEntry(WrappedStatsEntryState(listOf(2026, 2025)), loadRecap = { opened += it; null })
        compose.setContent { MaterialTheme { StatsScreen(StatisticsSummary(), {}, {}, wrapped, today = LocalDate.of(2026, 12, 5)) } }

        compose.onNodeWithText("Your 2026 in Theoria").assertExists()
        compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Yearly recaps"))
        compose.onNodeWithText("2026").assertDoesNotExist()
        compose.onNodeWithText("2025").performClick()
        compose.waitUntilSettled(5_000) { opened.isNotEmpty() }

        assertEquals(listOf(2025), opened)
    }

    @Test
    fun `another profile's recap entry and open deck never show`() {
        val summary = WrappedSlide.Summary(2026, "Alt", emptyList(), 1, 0, 0L, 0L, 0, 0, null, emptyList(), null, null)
        val stale = OpenWrappedRecap(WrappedRecap("alt", "Alt", 2026, listOf(summary)))
        val wrapped = StatsWrappedEntry(WrappedStatsEntryState(listOf(2026), profileId = "alt"))
        compose.setContent {
            MaterialTheme { StatsScreen(StatisticsSummary(profileId = "main"), {}, {}, wrapped, openWrapped = stale, today = LocalDate.of(2026, 12, 5)) }
        }

        compose.onAllNodesWithText("Searches").onFirst().assertExists()
        compose.onNodeWithText("Your 2026 in Theoria").assertDoesNotExist()
        compose.onNodeWithText("Compare 2026").assertDoesNotExist()
    }

    @Test
    fun `january features last year only when it has a recap (ADR 0242)`() {
        var years by mutableStateOf(listOf(2026, 2025))
        compose.setContent {
            MaterialTheme { StatsScreen(StatisticsSummary(), {}, {}, StatsWrappedEntry(WrappedStatsEntryState(years)), today = LocalDate.of(2027, 1, 8)) }
        }
        compose.onNodeWithText("Your 2026 in Theoria").assertExists()

        years = listOf(2025)
        compose.onNodeWithText("Your 2026 in Theoria").assertDoesNotExist()
        compose.onNodeWithText("Your 2025 in Theoria").assertDoesNotExist()
        compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Yearly recaps"))
    }

    @Test
    fun `jump chips land on their section with the recap card above them`() {
        val codices = (1..20).map { codex("c$it", "Codex $it", 1_000L) }
        compose.setContent {
            MaterialTheme {
                StatsScreen(
                    StatisticsSummary(codices = codices), {}, {}, StatsWrappedEntry(WrappedStatsEntryState(listOf(2026))),
                    today = LocalDate.of(2026, 12, 5),
                )
            }
        }
        compose.onNodeWithText("Your 2026 in Theoria").assertExists()

        compose.onAllNodesWithText("Searches").onFirst().performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Saved from For You").assertIsNotDisplayed()
        compose.onNodeWithText("Top tags").assertExists()
    }

    @Test
    fun `a year file compares against your recap and says when you have no stats that year`() {
        val theirs = StatsShareFile(
            name = "Sam", year = 2026, codices = emptyList(),
            recap = StatsShareRecap(peakMonth = 6, topTags = listOf("blue_sky"), topCreator = "Ann", topSource = "PIXIV"),
        )
        compose.setContent {
            MaterialTheme {
                StatsComparisonScreen(
                    emptyList(), StatsShareOverall(), theirs, emptySet(), { null }, {}, onBack = {},
                    yourRecap = StatsShareRecap(peakMonth = 3, topTags = listOf("Blue Sky")),
                    hasYourYear = false,
                )
            }
        }

        compose.onNodeWithText("2026: You vs Sam", substring = true).assertExists()
        compose.onNodeWithText("You have no stats recorded for 2026 yet.").assertExists()
        compose.onNodeWithText("Blue Sky").assertExists()
        compose.onNodeWithText("You March · Sam June").assertExists()
        compose.onNodeWithText("You — · Sam Pixiv").assertExists()
    }

    @Test
    fun `a year share can leave out its recap highlights`() {
        val shared = mutableListOf<StatsShareFile>()
        val profiles = listOf(ProfileStatistics("p", "Main", listOf(codex("a", "Landscapes", 60_000L))))
        val recap = StatsShareRecapInputs(
            (1..3).map { CodexItem("a", PostId(SourceKey.GELBOORU, "$it"), LocalDate.of(2026, 4, 2).toEpochDay() * 86_400_000L) },
        )
        compose.setContent {
            MaterialTheme { StatsSharePreview(profiles, "p", StatsActions(share = { shared += it }), {}, {}, 2026, mapOf("p" to recap)) }
        }
        compose.onNodeWithText("Share 2026 stats", substring = true).assertExists()
        compose.onNodeWithText("April · Gelbooru").assertExists()

        compose.onNodeWithContentDescription("Include recap highlights").performScrollTo().performClick()
        compose.onNodeWithText("Share file").performScrollTo().performClick()
        compose.waitUntilSettled(5_000) { shared.isNotEmpty() }

        assertEquals(2026, shared.single().year)
        assertEquals(null, shared.single().recap)
    }

    @Test
    fun `unchecking every save in a save-only Codex leaves it reopenable`() {
        val post = testPost(SourceKey.GELBOORU, "1", title = "Harbor")
        val saveOnly = CodexStatisticsSummary("s", "Saved only", 0L, 0L, 0L, 0L, emptyList(), emptyList(), emptyList())
        val profiles = listOf(ProfileStatistics("p", "Main", listOf(saveOnly)))
        val recap = StatsShareRecapInputs(
            codexItems = listOf(CodexItem("s", post.id, LocalDate.of(2026, 4, 2).toEpochDay() * 86_400_000L)),
            postsById = mapOf(post.id to post),
        )
        compose.setContent {
            MaterialTheme { StatsSharePreview(profiles, "p", StatsActions(), {}, {}, 2026, mapOf("p" to recap)) }
        }
        compose.onNodeWithText("Saved only").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Include Harbor").performClick()
        compose.onNodeWithContentDescription("Back").performClick()

        compose.onNodeWithText("Saved only").performScrollTo().assertExists()
        compose.onNodeWithText("0 saved").assertExists()
        compose.onNodeWithText("Saved only").performClick()
        compose.onNodeWithContentDescription("Include Harbor").assertIsOff()
    }

    @Test
    fun `switching profiles drops stale comparison content and dismisses the compare dialog`() {
        val theirs = StatsShareFile(name = "Sam", year = 2026, codices = emptyList())
        val mainBundle = YearShareBundle(
            year = 2026,
            profiles = listOf(ProfileStatistics("main", "Main", listOf(codex("a", "Main Codex", 60_000L)))),
            recapInputs = emptyMap(),
        )
        val pendingAlt = CompletableDeferred<YearShareBundle?>()
        var activeProfileId by mutableStateOf("main")
        var calls = 0
        compose.setContent {
            MaterialTheme {
                YearStatsComparisonPage(
                    theirs, 2026,
                    loadYearShare = { if (calls++ == 0) mainBundle else pendingAlt.await() },
                    activeProfileId = activeProfileId,
                    availableSources = emptySet(),
                    previewPost = { null },
                    onOpenPost = {},
                    onBack = {},
                )
            }
        }
        compose.waitUntilSettled(5_000) {
            compose.onAllNodesWithText("Main Codex").fetchSemanticsNodes().isNotEmpty()
        }

        activeProfileId = "alt"
        compose.onNodeWithText("Main Codex").assertDoesNotExist()
        pendingAlt.complete(null)
    }

    @Test
    fun `switching profiles closes the compare year dialog after the deck closes`() {
        val summary = WrappedSlide.Summary(2026, "Main", emptyList(), 1, 0, 0L, 0L, 0, 0, null, emptyList(), null, null)
        var profileId by mutableStateOf("main")
        var open by mutableStateOf<OpenWrappedRecap?>(OpenWrappedRecap(WrappedRecap("main", "Main", 2026, listOf(summary))))
        compose.setContent {
            MaterialTheme {
                StatsScreen(StatisticsSummary(profileId = profileId), {}, {}, openWrapped = open, today = LocalDate.of(2026, 12, 5))
            }
        }
        compose.onNodeWithText("Compare 2026").performScrollTo().performClick()
        compose.onNodeWithText("Share your 2026 file").assertExists()

        profileId = "alt"
        open = null
        compose.onNodeWithText("Share your 2026 file").assertDoesNotExist()

        profileId = "main"
        open = OpenWrappedRecap(WrappedRecap("main", "Main", 2026, listOf(summary)))
        compose.onNodeWithText("Share your 2026 file").assertDoesNotExist()
    }

    @Test
    fun `switching profiles while the share preview is open switches the exported selection to the new profile`() {
        val shared = mutableListOf<StatsShareFile>()
        val profiles = listOf(
            ProfileStatistics("main", "Main", listOf(codex("a", "Main Codex", 60_000L))),
            ProfileStatistics("alt", "Alt", listOf(codex("b", "Alt Codex", 60_000L))),
        )
        var activeProfileId by mutableStateOf("main")
        compose.setContent {
            MaterialTheme { StatsSharePreview(profiles, activeProfileId, StatsActions(share = { shared += it }), {}, {}, 2026) }
        }
        compose.onNodeWithText("Main Codex").performScrollTo().assertExists()

        activeProfileId = "alt"
        compose.onNodeWithText("Alt Codex").performScrollTo().assertExists()
        compose.onNodeWithText("Share file").performScrollTo().performClick()
        compose.waitUntilSettled(5_000) { shared.isNotEmpty() }

        assertEquals(listOf("Alt Codex"), shared.single().codices.orEmpty().map { it?.name })
    }

    private fun codex(id: String, name: String, watchingMs: Long, posts: Map<String, CodexPostStatistics> = emptyMap()) =
        CodexStatisticsSummary(id, name, 1L, 0L, watchingMs, 0L, emptyList(), emptyList(), emptyList(), posts)

    private fun show(statistics: StatisticsSummary) {
        compose.setContent { MaterialTheme { StatsScreen(statistics, onOpenPost = {}, onBack = {}) } }
    }
}
