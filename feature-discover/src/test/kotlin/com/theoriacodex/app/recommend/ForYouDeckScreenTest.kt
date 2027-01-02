package com.theoriacodex.app.recommend

import com.theoriacodex.app.testing.ScreenPostActions
import com.theoriacodex.app.testing.assertHeartAndMenuAgree
import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onChild
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.creator.creatorBrowsingOf
import com.theoriacodex.app.related.LocalRelatedPostsSupport
import com.theoriacodex.app.related.testRelatedShelf
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.app.search.searchMediaTestTag
import com.theoriacodex.app.search.sortModeLabel
import com.theoriacodex.app.testing.FEED_POST_CARD
import com.theoriacodex.app.testing.countCompositions
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.trails.TrailPage
import com.theoriacodex.app.trails.TrailPager
import com.theoriacodex.app.triage.TriageCardSupport
import com.theoriacodex.app.ui.LaunchContent
import com.theoriacodex.app.ui.LocalLaunchContent
import com.theoriacodex.app.ui.TopLevelDestination
import com.theoriacodex.app.ui.components.FeedDurations
import com.theoriacodex.app.ui.components.rememberFeedCardEnvironment
import com.theoriacodex.app.ui.navigation.HiddenTagsOpener
import com.theoriacodex.app.ui.navigation.LocalHiddenTagsOpener
import com.theoriacodex.app.ui.navigation.TrailFork
import com.theoriacodex.app.ui.navigation.TrailRequest
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.RecommendationProfile
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ForYouDeckScreenTest {
    @get:Rule val compose = createComposeRule()

    private val engine = FakeForYouEngine(listOf("fog", "sea"))
    private val trails = FakeTrails()
    private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var settings = AppSettings()
    private var grid by mutableStateOf(false)
    private var sort by mutableStateOf(SortMode.NEWEST)
    private var media by mutableStateOf(ForYouMedia.Any)
    private val screen = ScreenPostActions()
    private var parentPass by mutableIntStateOf(0)

    private val opened = mutableListOf<Pair<String, PostId>>()
    private val played = mutableListOf<Triple<String, PostId, () -> Boolean>>()
    private val savedSearches = mutableStateListOf<Query>()
    private val selectedProfiles = mutableListOf<String>()
    private val selectedSources = mutableListOf<Set<SourceKey>>()
    private var wentToSearch = 0
    private var sourcesOpened = 0
    private var hiddenTagsOpened = 0

    private val launch = LaunchContent()

    @After fun tearDown() = writeScope.cancel()

    private fun environment() = deckEnvironment(settings, grid, creatorBrowsing = creatorBrowsingOf(DECK_SOURCE))

    private fun switchToGrid() {
        compose.onNodeWithTag(FOR_YOU_VIEW_OPTIONS_TAG).performClick()
        compose.onNodeWithTag(FOR_YOU_VIEW_TOGGLE_TAG).assertTextEquals("Switch to grid").performClick()
    }

    private fun render(): ForYouDeckViewModel {
        val owner = ForYouDeckViewModel(engine, deckWiring(writeScope, trails)).also { it.synchronize(environment()) }
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalRelatedPostsSupport provides { true }, LocalHiddenTagsOpener provides HiddenTagsOpener { hiddenTagsOpened++ }, LocalLaunchContent provides launch) {
                    val callbacks = ForYouDeckCallbacks(
                        onSelectProfile = { selectedProfiles += it },
                        onSelectSources = { selectedSources += it },
                        onSelectSort = { sort = it },
                        onAnimatedOnlyChange = { media = if (it) ForYouMedia.Animated else ForYouMedia.Any },
                        onStillsOnlyChange = { media = if (it) ForYouMedia.Stills else ForYouMedia.Any },
                        onResetFilters = {
                            sort = SortMode.NEWEST
                            media = ForYouMedia.Any
                        },
                        onGridChange = { shown ->
                            grid = shown
                            owner.synchronize(environment())
                        },
                        onOpenPost = { level, post, _ -> opened += level.id to post },
                        onPlayPost = { level, post, owns -> played += Triple(level.id, post, owns) },
                        onPickCodex = { _, _ -> },
                        onSaveSearch = { savedSearches += it },
                        onOpenSourceAccounts = { sourcesOpened++ },
                        onGoToSearch = { wentToSearch++ },
                    )
                    screen.Provide {
                        check(parentPass >= 0)
                        val cards = rememberFeedCardEnvironment(null, emptyMap(), FeedDurations.NONE)
                        val config = ForYouScreenConfig(
                            sort, media, grid, creatorBrowsingOf(DECK_SOURCE), FeedDurations.NONE,
                            TriageCardSupport(cards, resolvePostById = { null }, recoverPostMedia = { _, _ -> null }),
                            isSearchSaved = { it in savedSearches },
                        )
                        ForYouDeckScreen(owner, config, testRelatedShelf(), callbacks)
                    }
                }
            }
        }
        return owner
    }

    private fun decide(label: String) {
        val node = compose.onNode(SemanticsMatcher("offers $label") { node ->
            node.config.getOrNull(SemanticsActions.CustomActions).orEmpty().any { it.label == label }
        }).fetchSemanticsNode()
        compose.runOnUiThread { node.config[SemanticsActions.CustomActions].first { it.label == label }.action() }
    }

    private fun card(id: String) = compose.onNodeWithTag(searchCardTestTag(PostId(DECK_SOURCE, id)))

    private fun assertDrawn(expected: Boolean) =
        compose.runOnIdle { assertEquals(if (expected) setOf(TopLevelDestination.ForYou) else emptySet(), launch.drawn) }

    @Config(qualifiers = "w891dp-h411dp-land-mdpi")
    @Test fun `a slow downward drag decides the card on a sideways phone`() {
        render()
        card("fog-0-0").assertExists()
        compose.onNodeWithTag("triage-deck").performTouchInput { swipe(center, center + Offset(0f, 140f), durationMillis = 2_000) }
        compose.waitForIdle()
        card("fog-0-0").assertDoesNotExist()
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w891dp-h411dp-land-mdpi")
    @Test fun `a sideways phone holds everything but the card in a column beside it (ADR 0355)`() {
        engine.tags = listOf(RICH)
        val owner = render()
        val deck = compose.onNodeWithTag("triage-deck").fetchSemanticsNode().boundsInWindow
        assertEquals(411f, deck.height, 1f)
        val picture = compose.onNodeWithTag(searchMediaTestTag(PostId(DECK_SOURCE, "$RICH-0-0")), useUnmergedTree = true).fetchSemanticsNode().boundsInWindow
        assertEquals("the square picture is cropped", picture.height, picture.width, 1f)
        val sources = compose.onNode(hasContentDescription("For You source", substring = true)).fetchSemanticsNode().boundsInWindow
        val pills = compose.onNodeWithTag(FOR_YOU_FORK_ROW_TAG).fetchSemanticsNode().boundsInWindow
        val undo = compose.onNodeWithTag(FOR_YOU_UNDO_TAG).fetchSemanticsNode().boundsInWindow
        listOf(sources, pills, undo).forEach { assertTrue("$it is not beside $deck", it.left >= deck.right) }
        assertTrue("the pills stay on one line: $pills", pills.height > 64f)
        assertTrue(sources.bottom <= pills.top && pills.top < undo.top)

        val first = owner.levels.value.last().deck.state.value.current
        decide("Skip")
        compose.waitForIdle()
        compose.onNodeWithTag(FOR_YOU_UNDO_TAG).assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(first, owner.levels.value.last().deck.state.value.current)
        compose.onNodeWithTag(FOR_YOU_ORIGIN_TAG).assertExists()
    }

    @Config(qualifiers = "w891dp-h411dp-land-mdpi")
    @Test fun `on a sideways phone a pill opens its trail in the column and the grid keeps its bar on top (ADR 0355)`() {
        trails.creator = listOf(testPost(DECK_SOURCE, "t-1"))
        render()
        compose.onNodeWithTag("${FOR_YOU_FORK_TAG_PREFIX}creator").performClick()
        compose.waitForIdle()
        val deck = compose.onNodeWithTag("triage-deck").fetchSemanticsNode().boundsInWindow
        val crumbs = compose.onNodeWithTag(FOR_YOU_CRUMBS_TAG).fetchSemanticsNode().boundsInWindow
        assertTrue("$crumbs is not beside $deck", crumbs.left >= deck.right)
        switchToGrid()
        compose.waitForIdle()
        assertTrue(compose.onNodeWithTag(FOR_YOU_CRUMBS_TAG).fetchSemanticsNode().boundsInWindow.left < 16f)
    }

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun `a large screen keeps the pills under the card (ADR 0355)`() {
        render()
        val deck = compose.onNodeWithTag("triage-deck").fetchSemanticsNode().boundsInWindow
        assertEquals(1_280f, deck.width, 1f)
        assertTrue(deck.contains(compose.onNodeWithTag(FOR_YOU_FORK_ROW_TAG).fetchSemanticsNode().boundsInWindow.center))
    }

    @Test fun `the deck counts as drawn once it deals a card (ADR 0213)`() {
        val plan = CompletableDeferred<Unit>().also { engine.planGate = it }
        render()
        assertDrawn(false)

        compose.runOnIdle { plan.complete(Unit) }
        assertDrawn(true)
    }

    @Test fun `the grid counts as drawn once its first page lands (ADR 0213)`() {
        grid = true
        engine.hold("fog", "sea")
        render()
        assertDrawn(false)

        compose.runOnIdle { listOf("fog", "sea").forEach(engine::release) }
        assertDrawn(true)
    }

    @Test fun `a deck whose sources all fail counts as drawn (ADR 0213)`() {
        engine.failing += engine.tags
        render()
        assertDrawn(true)
    }

    @Test fun `a grid with nothing to show counts as drawn (ADR 0213)`() {
        grid = true
        engine.tags = emptyList()
        render()
        assertDrawn(true)
    }

    @Test fun `the card says which interest dealt it and Undo brings a skipped card back`() {
        val owner = render()
        compose.onNodeWithTag(FOR_YOU_ORIGIN_TAG).assertTextEquals("fog")
        compose.onNodeWithTag(FOR_YOU_UNDO_TAG).assertIsNotEnabled()

        decide("Skip")
        compose.onNodeWithTag(FOR_YOU_ORIGIN_TAG).assertTextEquals("sea")
        compose.onNodeWithTag(FOR_YOU_UNDO_TAG).assertIsEnabled().performClick()
        compose.onNodeWithTag(FOR_YOU_ORIGIN_TAG).assertTextEquals("fog")
        compose.runOnIdle { assertEquals(0, owner.levels.value.single().deck.state.value.index) }
    }

    @Test fun `the source chip applies several chosen sources only when confirmed`() {
        engine.sources = listOf(DECK_SOURCE, SourceKey.PIXIV, SourceKey.IWARA)
        render()
        compose.onNodeWithContentDescription("For You source: Unified").performClick()
        compose.onNodeWithText("Select several").performClick()
        compose.onNodeWithContentDescription("Iwara").performClick()
        compose.runOnIdle { assertEquals(emptyList<Set<SourceKey>>(), selectedSources) }

        compose.onNodeWithText("Use 2 sources").performClick()

        compose.runOnIdle { assertEquals(listOf(setOf(DECK_SOURCE, SourceKey.PIXIV)), selectedSources) }
    }

    @Test fun `bar chips take their own width until they compete for it`() {
        assertEquals(listOf(80, 100), sharedWidths(listOf(80, 100), 200))
        assertEquals(listOf(80, 120), sharedWidths(listOf(80, 150), 200))
        assertEquals(listOf(100, 100), sharedWidths(listOf(160, 150), 200))
    }

    @Test fun `Refresh builds a fresh Mix, and shows on the Mix only`() {
        trails.creator = listOf(testPost(DECK_SOURCE, "t-1"))
        val owner = render()
        val mix = compose.runOnIdle { owner.levels.value.single().id }
        compose.onNodeWithTag(FOR_YOU_VIEW_OPTIONS_TAG).performClick()
        compose.onNodeWithTag(FOR_YOU_REFRESH_TAG).assertTextEquals("Refresh").performClick()
        compose.runOnIdle {
            assertEquals(2, engine.builds)
            assertNotEquals(mix, owner.levels.value.single().id)
        }

        compose.onNodeWithTag("${FOR_YOU_FORK_TAG_PREFIX}creator").performClick()
        compose.onNodeWithTag(FOR_YOU_VIEW_OPTIONS_TAG).performClick()
        compose.onNodeWithTag(FOR_YOU_VIEW_TOGGLE_TAG).assertTextEquals("Switch to grid")
        compose.onNodeWithTag(FOR_YOU_REFRESH_TAG).assertDoesNotExist()
    }

    @Test fun `pulling the Mix's grid down builds a fresh Mix, and a trail's grid does not pull`() {
        trails.creator = List(8) { testPost(DECK_SOURCE, "t-$it") }
        render()
        compose.onNodeWithTag("${FOR_YOU_FORK_TAG_PREFIX}creator").performClick()
        switchToGrid()
        compose.onNodeWithTag(FOR_YOU_GRID_TAG).performTouchInput { swipeDown(startY = top + 10f, endY = bottom - 10f) }
        compose.runOnIdle { assertEquals(1, engine.builds) }

        compose.onNodeWithTag("${FOR_YOU_CRUMB_TAG_PREFIX}0").performClick()
        compose.onNodeWithTag(FOR_YOU_GRID_TAG).performTouchInput { swipeDown(startY = top + 10f, endY = bottom - 10f) }
        compose.runOnIdle { assertEquals(2, engine.builds) }
    }

    @Test fun `a pill focuses in place, keeping the card's node and so its player lease, and Mix resumes on it (ADR 0134)`() {
        trails.tag = listOf(testPost(DECK_SOURCE, "t-1"), testPost(DECK_SOURCE, "t-2"))
        val owner = render()
        val before = card("fog-0-0").fetchSemanticsNode().id
        compose.onNodeWithTag(FOR_YOU_ORIGIN_TAG).assertTextEquals("fog").performClick()

        compose.onNodeWithTag("${FOR_YOU_CRUMB_TAG_PREFIX}0").assertTextEquals("Mix")
        compose.onNodeWithTag("${FOR_YOU_CRUMB_TAG_PREFIX}1").assertTextEquals("fog")
        compose.onNodeWithTag(FOR_YOU_ORIGIN_TAG).assertDoesNotExist()
        assertEquals(before, card("fog-0-0").fetchSemanticsNode().id)
        compose.runOnIdle { assertEquals(listOf("fog-0-0", "t-1", "t-2"), owner.levels.value.last().feed.value.posts.map { it.id.sourcePostId }) }

        compose.onNodeWithTag("${FOR_YOU_CRUMB_TAG_PREFIX}0").performClick()
        compose.onNodeWithTag(FOR_YOU_CRUMBS_TAG).assertDoesNotExist()
        compose.onNodeWithTag(FOR_YOU_ORIGIN_TAG).assertTextEquals("fog")
        assertEquals(before, card("fog-0-0").fetchSemanticsNode().id)
        compose.runOnIdle { assertEquals(1, owner.levels.value.size) }
    }

    @Test fun `a creator's pill opens a trail, and a card decided there is passed over on the way back`() {
        trails.creator = listOf(testPost(DECK_SOURCE, "t-1"))
        render()
        compose.onNodeWithTag("${FOR_YOU_FORK_TAG_PREFIX}creator").assertTextEquals("artist").performClick()
        compose.onNodeWithTag("${FOR_YOU_CRUMB_TAG_PREFIX}1").assertTextEquals("artist")
        compose.onNodeWithTag(FOR_YOU_SAVE_SEARCH_TAG).assertDoesNotExist()
        decide("Skip")
        card("t-1").assertExists()

        compose.onNodeWithTag("${FOR_YOU_CRUMB_TAG_PREFIX}0").performClick()
        card("fog-0-0").assertDoesNotExist()
        compose.onNodeWithTag(FOR_YOU_ORIGIN_TAG).assertTextEquals("sea")
        compose.onNodeWithTag(FOR_YOU_UNDO_TAG).assertIsNotEnabled()
    }

    @Test fun `a card a like asked for leads with its creator's pill instead of a second one (ADR 0134)`() {
        trails.creator = listOf(lanePost("more", 0, 0))
        render()
        compose.onNodeWithTag("${FOR_YOU_FORK_TAG_PREFIX}creator").assertExists()
        decide("Like")
        repeat(3) { decide("Skip") }

        card("more-0-0").assertExists()
        compose.onNodeWithTag(FOR_YOU_ORIGIN_TAG).assertTextEquals("artist")
        compose.onNodeWithTag("${FOR_YOU_FORK_TAG_PREFIX}creator").assertDoesNotExist()
    }

    @Test fun `a card asked for through its creator leads with that creator though the post names another first (ADR 0134)`() {
        trails.creator = listOf(testPost(DECK_SOURCE, "co-1", creatorProfile = CreatorProfile(DECK_SOURCE, "co-author", uploadsQuery = "user:co")))
        render()
        decide("Like")
        repeat(3) { decide("Skip") }

        card("co-1").assertExists()
        compose.onNodeWithTag(FOR_YOU_ORIGIN_TAG).assertTextEquals("artist")
        compose.onNodeWithTag("${FOR_YOU_FORK_TAG_PREFIX}creator").assertTextEquals("co-author")
    }

    @Test fun `a card a like asked for leads with Similar, which focuses on it (ADR 0134)`() {
        trails.similar = listOf(lanePost("like", 0, 0))
        val owner = render()
        decide("Like")
        repeat(3) { decide("Skip") }

        card("like-0-0").assertExists()
        compose.onNodeWithTag(FOR_YOU_ORIGIN_TAG).assertTextEquals("Similar")
        compose.onNodeWithTag("${FOR_YOU_FORK_TAG_PREFIX}similar").assertDoesNotExist()
        compose.onNodeWithTag(FOR_YOU_ORIGIN_TAG).performClick()
        compose.onNodeWithTag("${FOR_YOU_CRUMB_TAG_PREFIX}1").assertTextEquals("Similar")
        compose.onNodeWithTag("${FOR_YOU_FORK_TAG_PREFIX}similar").assertDoesNotExist()
        compose.runOnIdle { assertEquals("like-0-0", owner.levels.value.last().deck.state.value.current?.id?.sourcePostId) }
    }

    @Test fun `the fork row scrolls only when its forks overflow it, so a card that fits still swipes from it`() {
        val similar = TrailFork.Similar
        val long = List(5) { TrailFork.Tag("long_".repeat(100) + it) }
        var forks by mutableStateOf<List<TrailFork>>(listOf(similar))
        compose.setContent {
            MaterialTheme { Box(Modifier.width(320.dp)) { ForYouPillRow(forks.map { ForYouPill(it.key, it.label, it.icon, origin = false) {} }) } }
        }

        compose.onNodeWithTag(FOR_YOU_FORK_ROW_TAG).assert(SemanticsMatcher.keyNotDefined(SemanticsActions.ScrollBy))
        forks = listOf(similar) + long
        compose.onNodeWithTag(FOR_YOU_FORK_ROW_TAG).assert(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy))
            .performScrollToKey(long.last().key)
        compose.onNodeWithTag("$FOR_YOU_FORK_TAG_PREFIX${long.last().key}").assertIsDisplayed()
    }

    @Test fun `a tag trail saves its search, and then shows it saved`() {
        trails.tag = listOf(testPost(DECK_SOURCE, "t-1"))
        val owner = render()
        compose.runOnUiThread {
            val card = checkNotNull(owner.levels.value.single().deck.state.value.current)
            owner.fork(TrailRequest.Tag("sky", DECK_SOURCE, context = null, from = card))
        }
        compose.onNodeWithContentDescription("Save search").assertExists()
        compose.onNodeWithTag(FOR_YOU_SAVE_SEARCH_TAG).performClick()
        compose.runOnIdle { assertEquals(listOf(listOf("sky")), savedSearches.map(Query::includeTags)) }
        compose.onNodeWithContentDescription("Saved").assertExists()
        compose.onNodeWithTag(FOR_YOU_SAVE_SEARCH_TAG).assertIsNotEnabled()
    }

    @Test fun `a grid card's heart and its hold menu like and save through For You's one context and agree (ADR 0341)`() {
        render()
        switchToGrid()
        val post = lanePost("sea", 0, 0).id
        compose.assertHeartAndMenuAgree(post, screen)
        card("sea-0-0").performSemanticsAction(SemanticsActions.OnLongClick)
        compose.onNodeWithText("Save to Codex").performClick()

        compose.runOnIdle { assertEquals(listOf(post) to emptyList<PostId>(), screen.screenSaves to screen.appSaves) }
    }

    @Test fun `a like and the parent pass it brings recompose only the liked grid card (ADR 0216)`() = countCompositions { counter ->
        render()
        switchToGrid()
        card("sea-0-0").assertIsDisplayed()
        counter.reset()
        compose.runOnIdle {
            screen.liked.value = setOf(lanePost("sea", 0, 0).id)
            parentPass++
        }
        compose.waitForIdle()
        assertEquals(1, counter.count(FEED_POST_CARD))
    }

    @Test fun `a lane set to Show less says so on its Filters chip, apart from a cooled one`() {
        val owner = render()
        repeat(6) { decide(if (it % 2 == 1) "Skip" else "Like") }
        compose.runOnIdle { owner.showLess(laneId("fog")) }
        compose.onNodeWithTag(FOR_YOU_FILTERS_TAG).performClick()

        fun chip(label: String) = compose.onNodeWithTag("$FOR_YOU_MIX_LANE_TAG_PREFIX${laneId(label)}")
        chip("fog").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Showing less"))
        chip("sea").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Cooled"))
    }

    @Test fun `Filters lists the Mix's lanes, dims one cooled by skips until Reset, and a tap focuses it in place (ADR 0134)`() {
        trails.tag = listOf(testPost(DECK_SOURCE, "t-1"))
        val owner = render()
        repeat(6) { decide(if (it % 2 == 1) "Skip" else "Like") }
        compose.onNodeWithTag(FOR_YOU_FILTERS_TAG).performClick()
        compose.onNodeWithTag("$FOR_YOU_MIX_LANE_TAG_PREFIX${laneId("fog")}").assertTextEquals("fog")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        compose.onNodeWithTag("$FOR_YOU_MIX_LANE_TAG_PREFIX${laneId("sea")}").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Cooled"))

        compose.onNodeWithText("Reset").performClick()
        compose.onNodeWithTag("$FOR_YOU_MIX_LANE_TAG_PREFIX${laneId("sea")}").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        val current = compose.runOnIdle { checkNotNull(owner.levels.value.single().deck.state.value.current).id }
        val lane = compose.runOnIdle { owner.originOf(current) as DeckOrigin.Lane }
        compose.onNodeWithTag("$FOR_YOU_MIX_LANE_TAG_PREFIX${lane.laneId}").performClick()

        compose.onNodeWithTag("${FOR_YOU_CRUMB_TAG_PREFIX}1").assertTextEquals(lane.label)
        compose.onNodeWithText("Animated only").assertDoesNotExist()
        compose.onNodeWithTag(searchCardTestTag(current)).assertExists()
    }

    @Test fun `Play on a lane opens its trail and plays its first post once, until the trail is left`() {
        trails.tag = listOf(testPost(DECK_SOURCE, "t-1"))
        val owner = render()
        val current = compose.runOnIdle { checkNotNull(owner.levels.value.single().deck.state.value.current).id }
        val lane = compose.runOnIdle { owner.originOf(current) as DeckOrigin.Lane }
        compose.onNodeWithTag(FOR_YOU_FILTERS_TAG).performClick()
        compose.onNodeWithTag("$FOR_YOU_MIX_LANE_TAG_PREFIX${lane.laneId}").performSemanticsAction(SemanticsActions.OnLongClick)
        compose.onNodeWithText("Play").performClick()

        compose.onNodeWithTag("${FOR_YOU_CRUMB_TAG_PREFIX}1").assertTextEquals(lane.label)
        compose.runOnIdle {
            val (level, post, owns) = played.single()
            assertEquals(owner.levels.value.last().id to current, level to post)
            assertTrue(owns())
            assertEquals(null, owner.playRequest.value)
            owner.popTo(0)
            assertFalse(owns())
        }
    }

    @Test fun `a lane Play still loading when the deck leaves the screen never plays, even when another Play comes in meanwhile`() {
        trails.tag = listOf(testPost(DECK_SOURCE, "t-1"))
        val owner = render()
        val gate = CompletableDeferred<Unit>().also { trails.gate = it }
        compose.runOnIdle {
            owner.playLane(laneId("fog"))
            owner.dropPlay()
            owner.playLane(laneId("sea"))
            gate.complete(Unit)
        }
        compose.onNodeWithTag("${FOR_YOU_CRUMB_TAG_PREFIX}1").assertExists()
        compose.runOnIdle {
            assertEquals(null, owner.playRequest.value)
            assertTrue(played.isEmpty())
        }
    }

    @Test fun `the toggle shows the same level as a grid, where a tap opens the Viewer on it`() {
        val owner = render()
        card("fog-0-0").performClick()
        switchToGrid()

        compose.onNodeWithTag(FOR_YOU_GRID_TAG).assertExists()
        compose.onNodeWithTag(FOR_YOU_UNDO_TAG).assertDoesNotExist()
        card("sea-0-0").performClick()
        compose.runOnIdle {
            val level = owner.levels.value.single().id
            assertEquals(listOf(level to lanePost("fog", 0, 0).id, level to lanePost("sea", 0, 0).id), opened)
        }
    }

    @Test fun `a trail's later page that fails offers Retry above the grid's posts`() {
        val first = listOf(testPost(DECK_SOURCE, "t-1"), testPost(DECK_SOURCE, "t-2"))
        var down = true
        var pages = 0
        trails.creator = first
        trails.pager = TrailPager {
            if (++pages > 1) check(!down) { "down" }
            TrailPage(if (pages == 1) first else first + testPost(DECK_SOURCE, "t-3"), canLoadMore = pages == 1)
        }
        val owner = render()
        compose.onNodeWithTag("${FOR_YOU_FORK_TAG_PREFIX}creator").performClick()
        switchToGrid()
        compose.runOnIdle { owner.levels.value.last().loadNextPage() }

        compose.onNodeWithTag(FOR_YOU_GRID_TAG).assertExists()
        card("t-1").assertExists()
        down = false
        compose.onNodeWithText("Retry").performClick()
        card("t-3").assertExists()
        compose.onNodeWithText("Retry").assertDoesNotExist()
    }

    @Test fun `a Mix with nothing to deal says why`() {
        engine.tags = emptyList()
        render()
        compose.onNodeWithText("No recommendations yet").assertExists()
        compose.onNodeWithText("Go to Search").performClick()
        compose.runOnIdle { assertEquals(1, wentToSearch) }
    }

    @Test fun `a Mix with no sources enabled opens source management`() {
        engine.sources = emptyList()
        render()
        compose.onNodeWithText("No sources enabled").assertExists()
        compose.onNodeWithText("Manage sources").performClick()
        compose.runOnIdle { assertEquals(1, sourcesOpened) }
    }

    @Test fun `a trail keeps its grid place under a deeper trail, which starts at the top`() {
        trails.creator = (1..60).map { testPost(DECK_SOURCE, "t-$it") }
        trails.tag = (1..60).map { testPost(DECK_SOURCE, "g-$it") }
        val owner = render()
        compose.onNodeWithTag("${FOR_YOU_FORK_TAG_PREFIX}creator").performClick()
        switchToGrid()
        compose.onNodeWithTag(FOR_YOU_GRID_TAG).onChild().performScrollToNode(hasTestTag(searchCardTestTag(PostId(DECK_SOURCE, "t-50"))))
        card("t-1").assertIsNotDisplayed()

        compose.runOnIdle { owner.fork(TrailRequest.Tag("sky", DECK_SOURCE, null, testPost(DECK_SOURCE, "t-50"))) }
        card("g-1").assertIsDisplayed()

        compose.runOnIdle { owner.popTo(1) }
        card("t-50").assertIsDisplayed()
        card("t-1").assertIsNotDisplayed()
    }

    @Test fun `a Mix that could not load offers Retry, which deals it`() {
        engine.failLanes = true
        render()
        engine.failLanes = false
        compose.onNodeWithText("Retry").performClick()
        compose.onNodeWithTag(FOR_YOU_ORIGIN_TAG).assertTextEquals("fog")
    }

    @Test fun `the profile chip shows only with several profiles and selects another`() {
        val main = RecommendationProfile("main", "Main")
        settings = AppSettings().copy(recommendationProfiles = listOf(main), activeProfileId = "main")
        val owner = render()
        compose.onNodeWithText("Main").assertDoesNotExist()

        settings = settings.copy(recommendationProfiles = listOf(main, RecommendationProfile("alt", "Night")))
        compose.runOnIdle { owner.synchronize(environment()) }
        compose.onNodeWithText("Main").performClick()
        compose.onNodeWithText("Night").performClick()
        compose.runOnIdle { assertEquals(listOf("alt"), selectedProfiles) }
    }

    @Test fun `the Filters button shows when a filter is on, and Reset restores the sort and the media choice`() {
        render()
        compose.onNodeWithTag(FOR_YOU_FILTERS_ACTIVE_TAG, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag(FOR_YOU_FILTERS_TAG).performClick()
        compose.onNodeWithText("Animated only").performClick()
        compose.onNodeWithText(sortModeLabel(SortMode.POPULAR)).performClick()
        compose.runOnIdle { assertEquals(SortMode.POPULAR to ForYouMedia.Animated, sort to media) }
        compose.onNodeWithTag(FOR_YOU_FILTERS_ACTIVE_TAG, useUnmergedTree = true).assertExists()

        compose.onNodeWithText("Stills only").performClick()
        compose.runOnIdle { assertEquals(ForYouMedia.Stills, media) }
        compose.onNodeWithText("Stills only").assertIsSelected()
        compose.onNodeWithText("Animated only").assertIsNotSelected()

        compose.onNodeWithText("Reset").performClick()
        compose.runOnIdle { assertEquals(SortMode.NEWEST to ForYouMedia.Any, sort to media) }
        compose.onNodeWithTag(FOR_YOU_FILTERS_ACTIVE_TAG, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun `Hidden is a row that leaves the sheet for what the profile hides`() {
        render()
        compose.onNodeWithTag(FOR_YOU_FILTERS_TAG).performClick()
        compose.onNode(hasText("Hidden") and hasClickAction() and SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected)).performClick()
        compose.runOnIdle { assertEquals(1, hiddenTagsOpened) }
        compose.onNodeWithText("Animated only").assertDoesNotExist()
    }

    @Test fun `Hidden lists what it can unhide and says so when nothing is hidden`() {
        var entries by mutableStateOf(listOf(HiddenEntry("sea", "Gelbooru", { true }, { true })))
        compose.setContent { MaterialTheme { HiddenTagsSheet(entries, onUnhide = { entries -= it }, onDismiss = {}) } }

        compose.onNodeWithContentDescription("Unhide sea").performClick()
        compose.onNodeWithText("Nothing hidden").assertExists()
    }

    @Test fun `a mood is typed in Filters, kept when nothing matches, dealt, then dropped from its chip`() {
        val seed = CodexLaneSeed(settings.activeProfileId, "mood", "rain", listOf(CodexLaneTag(DECK_SOURCE, "rain")))
        engine.mood = { sentence, _ -> if (sentence == "rain") MoodLookup.Found(seed) else MoodLookup.NoTags }
        val owner = render()
        compose.onNodeWithTag(FOR_YOU_FILTERS_TAG).performClick()
        compose.onNodeWithText("Mood").performClick()
        compose.onNodeWithText("Animated only").assertDoesNotExist()

        compose.onNodeWithTag(FOR_YOU_MOOD_FIELD_TAG).performTextInput("melancholy")
        compose.onNodeWithTag(FOR_YOU_MOOD_FIELD_TAG).performImeAction()
        compose.onNodeWithText("No matching tags", substring = true).assertExists()
        compose.onNodeWithTag(FOR_YOU_MOOD_FIELD_TAG).performTextReplacement("rain")
        compose.onNodeWithText("No matching tags", substring = true).assertDoesNotExist()
        compose.onNodeWithTag(FOR_YOU_MOOD_FIELD_TAG).performImeAction()
        compose.onNodeWithTag(FOR_YOU_MOOD_FIELD_TAG).assertDoesNotExist()
        compose.runOnIdle { assertEquals("rain", owner.state.value.mood.sentence) }

        compose.onNodeWithTag(FOR_YOU_FILTERS_TAG).performClick()
        compose.onNodeWithContentDescription("Remove mood").performClick()
        compose.runOnIdle { assertEquals(null, owner.state.value.mood.sentence) }
        compose.onNodeWithText("Mood").assertExists()
    }
}
