package com.theoriacodex.app.journeys

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.theoriacodex.app.codex.profileScopedCodexId
import com.theoriacodex.app.fixtures.HeavyHistory
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.app.recommend.FOR_YOU_END_TAG
import com.theoriacodex.app.recommend.FOR_YOU_FILTERS_TAG
import com.theoriacodex.app.recommend.FOR_YOU_MIX_LANE_TAG_PREFIX
import com.theoriacodex.app.recommend.FOR_YOU_MOOD_FIELD_TAG
import com.theoriacodex.app.recommend.FOR_YOU_MOOD_TAG
import com.theoriacodex.app.recommend.FOR_YOU_ORIGIN_TAG
import com.theoriacodex.app.recommend.FOR_YOU_UNDO_TAG
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.app.ui.routes.activeRecommendationProfile
import com.theoriacodex.app.waitForValue
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HeavyLibraryJourneyTest : AppJourneyFixture() {
    private lateinit var history: HeavyHistory

    private val dealt = mutableListOf<PostId>()

    override fun fixturePosts(media: ImageRef) = mapOf(HeavyHistory.SOURCE to HeavyHistory(media).also { history = it }.catalog)

    @Before
    fun seedHistory() = io {
        val profile = container.settings.observeSettings().first().activeRecommendationProfile()
        history.likes.forEach { post -> container.workflows.likesCodexSync.toggle(profile, post, post.canonicalTags) }
        history.codices.forEach { (name, posts) ->
            val codex = container.content.ensureCodex(codexId(name), name)
            container.content.addItems(codex.codexId, posts)
        }
        history.watched.forEach { tags -> container.data.statisticsRepository.recordWatchedPost(profile.profileId, HeavyHistory.SOURCE, tags.toSet()) }
    }

    @Test
    fun theMixLeadsWithWhatTheProfileSeeksAndAHiddenTagTakesItsLaneUntilUndo() {
        launch()
        tab("For You")
        waitFor("the first card says why it was dealt", timeoutMillis = 20_000) { origin() != null }
        val lanes = setOf(setOf("frieren", "fern"), setOf("hatsune miku"), setOf("kitagawa marin"))
        assertMixLanes(lanes)

        repeat(MAX_DEALS) { if (origin() != "hatsune miku") decide("Skip") }
        assertEquals("miku", history.groupOf(currentPost()))
        val hiddenCard = currentPost()
        hideMiku()
        waitFor("hiding hatsune miku deals another card") { history.groupOf(currentPost()) != "miku" }
        assertMixLanes(lanes - setOf(setOf("hatsune miku")))
        activate(compose.onNodeWithTag(FOR_YOU_UNDO_TAG))
        compose.waitForValue("undo forgets the hidden tag", emptySet()) { hiddenTags() }
        compose.waitForValue("undo brings the hidden card back", hiddenCard) { currentPostOrNull() }
        assertMixLanes(lanes)

        hideMiku()
        repeat(MAX_DEALS) {
            if (deckEnded()) return
            assertNotEquals("miku", history.groupOf(currentPost()))
            decide("Skip")
        }
        throw AssertionError("The deck did not end after $MAX_DEALS cards: ${dealt.map(history::groupOf)}")
    }

    @Test
    fun hidingACardsCreatorTakesTheirCardsUntilHiddenTagsUnhidesThem() {
        launch()
        tab("For You")
        waitFor("the first card says why it was dealt", timeoutMillis = 20_000) { origin() != null }
        repeat(MAX_DEALS) { if (origin() != "hatsune miku") decide("Skip") }
        val hiddenCard = currentPost()
        assertEquals("miku", history.groupOf(hiddenCard))

        perform("Hide Miku artist")
        compose.waitForValue("the creator is hidden", listOf("Miku artist")) { hiddenCreators() }
        waitFor("hiding the creator deals another creator's card") { history.groupOf(currentPost()) != "miku" }
        activate(compose.onNodeWithTag(FOR_YOU_UNDO_TAG))
        compose.waitForValue("undo forgets the hidden creator", emptyList()) { hiddenCreators() }
        compose.waitForValue("undo brings the hidden card back", hiddenCard) { currentPostOrNull() }

        perform("Hide Miku artist")
        compose.waitForValue("the creator is hidden again", listOf("Miku artist")) { hiddenCreators() }
        activate(compose.onNodeWithTag(FOR_YOU_FILTERS_TAG))
        waitFor("Filters offers Hidden") { showsText("Hidden") }
        activate(compose.onNode(hasText("Hidden") and hasClickAction()))
        waitFor("Hidden lists the creator") { showsText("Miku artist") && showsText("Creator · Gelbooru") }
        activate(compose.onNode(hasContentDescription("Unhide Miku artist") and hasClickAction()))
        compose.waitForValue("the creator is unhidden", emptyList()) { hiddenCreators() }
        waitFor("the list offers Undo") { showsText("Unhid Miku artist") }
    }

    @Test
    fun aMoodTypedInFiltersDealsUnderItsWordsUntilItIsRemoved() {
        launch()
        container.registry.wordCounts = mapOf("sketch" to 40, "smile" to 2_000)
        tab("For You")
        waitFor("the first card says why it was dealt", timeoutMillis = 20_000) { origin() != null }
        activate(compose.onNodeWithTag(FOR_YOU_FILTERS_TAG))
        activate(compose.onNodeWithTag(FOR_YOU_MOOD_TAG))
        val field = compose.onNodeWithTag(FOR_YOU_MOOD_FIELD_TAG)
        waitFor("Filters becomes one field") { field.isDisplayed() && !showsText("Animated only") }
        field.performTextInput("melancholy")
        field.performImeAction()
        waitFor("nothing matched") { showsText("No matching tags") }

        val mood = "a smile in a sketch"
        field.performTextReplacement(mood)
        field.performImeAction()
        waitFor("the first card carries the mood", timeoutMillis = 15_000) { origin() == mood }
        assertEquals("frieren", history.groupOf(currentPost()))

        compose.onNodeWithTag(FOR_YOU_ORIGIN_TAG).performSemanticsAction(SemanticsActions.OnLongClick)
        activate(compose.onNode(hasText("Edit mood")))
        waitFor("the words it searched can be left out") { showsText("sketch") && showsText("smile") }
        pressSystemBack()
        pressSystemBack()
        activate(compose.onNodeWithTag(FOR_YOU_FILTERS_TAG))
        activate(compose.onNode(hasContentDescription("Remove mood")))
        waitFor("the mood is gone") { showsText("Mood") && origin() != mood }
    }

    @Test
    fun aViewerPostsTrailChipsAndSaveSuggestionComeFromTheHistory() {
        val post = history.freshFrieren
        val index = posts.getValue(HeavyHistory.SOURCE).indexOf(post)
        openSearchPost(index, "heavy:sketch", HeavyHistory.SOURCE, listOf(HeavyHistory.FRESH_TAG))
        compose.waitForValue("the trail leads with the tags this library likes", listOf("frieren", "fern"), timeoutMillis = 15_000) { trailTags() }

        val save = compose.onNodeWithTag("viewer-dock-save")
        waitFor("Save suggests the Frieren Codex") { save.isDisplayed() && save.description() == "Save to ${HeavyHistory.FRIEREN_CODEX}" }
        activate(save)
        waitFor("the post is in the Frieren Codex") { post.id in codexPosts(HeavyHistory.FRIEREN_CODEX) }
    }

    @Test
    fun likesAtScaleCountOnceBesideTheirCodicesAndUnlikingKeepsTheCodexCopy() {
        launch()
        openPostStats()
        waitFor("watched posts count once") { statIsDisplayed("Watched", history.watched.size) }

        back("Stats") { showsText("Your stats") }
        back("Settings") { libraryTabShows() }
        library(LibrarySection.Saved)
        activate(likesShelf(history.likes.size))
        val unliked = history.likes.last()
        assertTrue(unliked.id in codexPosts(HeavyHistory.FRIEREN_CODEX))
        activate(compose.onNodeWithTag(searchCardTestTag(unliked.id)))
        activate(compose.onNode(hasContentDescription("Unlike post") and hasClickAction()))
        waitFor("the post is unliked") { unliked.id !in likedIds() }
        assertEquals(history.likes.size - 1, likedIds().size)
        assertTrue(unliked.id in codexPosts(HeavyHistory.FRIEREN_CODEX))

        back("the Viewer") { !viewerShows() && showsText("Likes") && !libraryTabShows() }
        back("Likes") { libraryTabShows() }
        library(LibrarySection.Saved)
        waitFor("the Likes shelf counts one post fewer") { likesShelf(history.likes.size - 1).isDisplayed() }
        openPostStats()
    }

    private fun openPostStats() {
        openSettings()
        activate(compose.onNode(hasText("Your stats") and hasClickAction()))
        activate(compose.onNode(hasText("Posts") and hasClickAction()))
        waitFor("saved posts count each post once across Likes and Codices") {
            statIsDisplayed("Saved", history.savedPosts)
        }
    }

    private fun statIsDisplayed(label: String, count: Int) =
        compose.onNode(hasText(count.toString()) and hasAnySibling(hasText(label))).isDisplayed()

    @Test
    fun twoQuickBacksFromTheViewerLandTwoScreensBack() {
        launch()
        library(LibrarySection.Saved)
        activate(likesShelf(history.likes.size))
        val unliked = history.likes.last()
        activate(compose.onNodeWithTag(searchCardTestTag(unliked.id)))
        waitFor("the Viewer opens") { viewerShows() }
        activate(compose.onNode(hasContentDescription("Unlike post") and hasClickAction()))
        waitFor("the post is unliked") { unliked.id !in likedIds() }

        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.mainClock.advanceTimeByFrame()
        back("Likes, during the Viewer's return") { !viewerShows() && libraryTabShows() }
    }

    private fun back(from: String, arrived: () -> Boolean) {
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor("Back from $from arrives", diagnostics = {
            val shows = listOfNotNull("Viewer".takeIf { viewerShows() }, "Library tab".takeIf { libraryTabShows() })
            "Showing: ${shows.ifEmpty { listOf("neither Viewer nor Library tab") }}"
        }, condition = arrived)
    }

    private fun viewerShows() = compose.onAllNodesWithTag("viewer-dock-save", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun libraryTabShows() = compose.onAllNodes(hasContentDescription("Library")).fetchSemanticsNodes().isNotEmpty()

    private fun hideMiku() {
        perform("Hide hatsune miku")
        compose.waitForValue("hatsune miku is hidden", setOf("hatsune_miku")) { hiddenTags() }
    }

    private fun assertMixLanes(expected: Set<Set<String>>) {
        activate(compose.onNodeWithTag(FOR_YOU_FILTERS_TAG))
        compose.waitForValue("the Mix shows its lanes", expected, timeoutMillis = 15_000) { mixLanes() }
        pressSystemBack()
        compose.waitForValue("the Mix lanes close", emptySet()) { mixLanes() }
    }

    private fun mixLanes(): Set<Set<String>> = compose.onAllNodes(SemanticsMatcher("a Mix lane") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(FOR_YOU_MIX_LANE_TAG_PREFIX) == true
    }).fetchSemanticsNodes().mapTo(mutableSetOf()) { it.text().split(" + ").toSet() }

    private fun origin(): String? = compose.onAllNodesWithTag(FOR_YOU_ORIGIN_TAG).fetchSemanticsNodes().singleOrNull()?.text()

    private fun deckEnded() = compose.onAllNodesWithTag(FOR_YOU_END_TAG).fetchSemanticsNodes().isNotEmpty()

    private fun offering(label: String) = SemanticsMatcher("offers $label") { node ->
        node.config.getOrNull(SemanticsActions.CustomActions).orEmpty().any { it.label == label }
    }

    private fun perform(label: String) {
        waitFor("the card offers $label") { compose.onAllNodes(offering(label)).fetchSemanticsNodes().isNotEmpty() }
        val action = compose.onNode(offering(label)).fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == label }
        compose.runOnUiThread { action.action() }
    }

    private fun decide(label: String) {
        val before = currentPost()
        dealt += before
        perform(label)
        waitFor("$label deals the next card or ends the deck") { currentPostOrNull().let { it != null && it != before } || deckEnded() }
    }

    private fun currentPost(): PostId {
        waitFor("the deck shows a card", diagnostics = { "End shown: ${deckEnded()}; dealt ${dealt.map(history::groupOf)}" }) { currentPostOrNull() != null }
        return checkNotNull(currentPostOrNull())
    }

    private fun currentPostOrNull(): PostId? {
        val card = SemanticsMatcher("a deck card") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("search_card_") == true
        }
        val tag = compose.onAllNodes(card and hasAnyAncestor(hasTestTag("triage-deck"))).fetchSemanticsNodes()
            .singleOrNull()?.config?.get(SemanticsProperties.TestTag) ?: return null
        return history.catalog.first { searchCardTestTag(it.id) == tag }.id
    }

    private fun trailTags(): List<String> = compose.onAllNodes(SemanticsMatcher("a tag chip") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(TRAIL_TAG_PREFIX) == true
    }).fetchSemanticsNodes().map { it.config[SemanticsProperties.TestTag].removePrefix(TRAIL_TAG_PREFIX) }

    private fun likesShelf(count: Int) = compose.onNode(hasText("Likes") and hasText(count.toString()) and hasClickAction())

    private fun showsText(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun hiddenTags(): Set<String> = io {
        val settings = container.data.settingsRepository.observeSettings().first()
        settings.forYouBlacklistByProfile[settings.activeProfileId].orEmpty().flatMapTo(mutableSetOf()) { it.tags }
    }

    private fun hiddenCreators(): List<String> = io {
        val settings = container.data.settingsRepository.observeSettings().first()
        settings.hiddenCreatorsByProfile[settings.activeProfileId].orEmpty().map { it.displayName }
    }

    private fun likedIds(): Set<PostId> = io { container.data.likesRepository.observeLikedPostIds("profile-main").first() }

    private fun codexPosts(name: String): List<PostId> = io {
        container.content.observeCodexItems(codexId(name)).first().map { it.postId }
    }

    private fun codexId(name: String) = profileScopedCodexId("profile-main", name.lowercase().replace(' ', '-'))

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.description(): String? =
        fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()

    private fun SemanticsNode.text(): String = config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()

    private companion object {
        const val TRAIL_TAG_PREFIX = "viewer-trail-chip-tag:"
        const val MAX_DEALS = 20
    }
}
