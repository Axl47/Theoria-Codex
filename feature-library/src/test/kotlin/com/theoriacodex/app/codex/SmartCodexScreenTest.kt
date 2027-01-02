package com.theoriacodex.app.codex

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.ui.undo.LocalUndoSlot
import com.theoriacodex.app.ui.undo.UndoSlot
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.domain.model.CodexLanguageFilter
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SmartCodexRule
import com.theoriacodex.domain.model.SmartRuleEdit
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.apply
import com.theoriacodex.domain.vision.LibraryMatch
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.domain.vision.LikenessSearch
import com.theoriacodex.domain.vision.PictureLikeness
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SmartCodexScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val post = testPost(sourcePostId = "anchor").let { base ->
        val media = ImageRef(null, "/missing/anchor.jpg", "image/jpeg")
        base.copy(preview = media, full = media, media = listOf(media))
    }

    private val analysed = PredictedTagIndex(byPost = mapOf(post.id to listOf(PredictedTag("fox", 0.9f, PredictedTag.Kind.GENERAL))))

    private fun render(
        smart: CodexSmartMode? = null,
        entries: SmartCodexEntries? = null,
        posts: List<Post> = listOf(post),
        filters: FeedFabRestoreState = FeedFabRestoreState(),
        predicted: PredictedTagIndex = PredictedTagIndex.Empty,
    ) {
        compose.setContent {
            var view by mutableStateOf(filters)
            MaterialTheme {
                CodexDetailScreen(
                    codexId = "codex",
                    codexName = "Codex", posts = posts, sortMode = CodexSortMode.NEWEST_SAVED,
                    availableSources = emptySet(),
                    onOpenViewer = { _, _, _ -> }, onAddPostsToAnotherCodex = {}, onRemovePosts = {}, onSavePostToDevice = {},
                    onBack = {},
                    fabRestoreState = view,
                    onFabRestoreStateChange = { view = it },
                    predictedTags = MutableStateFlow(predicted),
                    smart = smart,
                    smartEntries = entries,
                )
            }
        }
    }

    private fun renderEditable(initial: SmartCodexRule): () -> SmartCodexRule {
        var rule by mutableStateOf(initial)
        var view by mutableStateOf(FeedFabRestoreState(durationMinBucket = 2))
        val undo = UndoSlot(CoroutineScope(Dispatchers.Main))
        compose.setContent {
            val onEdit = { edit: SmartRuleEdit -> rule = rule.apply(edit) }
            CompositionLocalProvider(LocalUndoSlot provides undo) {
                MaterialTheme {
                    CodexDetailScreen(
                        codexId = "codex",
                        codexName = "Codex", posts = listOf(post), sortMode = CodexSortMode.NEWEST_SAVED,
                        availableSources = setOf(SourceKey.PIXIV),
                        onOpenViewer = { _, _, _ -> }, onAddPostsToAnotherCodex = {}, onRemovePosts = {}, onSavePostToDevice = {},
                        onBack = {},
                        fabRestoreState = view.withSmartRule(rule),
                        onFabRestoreStateChange = { updated ->
                            updated.smartFilterEdits(rule).forEach(onEdit)
                            view = updated.smartViewState()
                        },
                        smart = CodexSmartMode(rule, listOf(post), onEdit),
                    )
                }
            }
        }
        return { compose.runOnIdle { rule.also { assertEquals(2, view.durationMinBucket) } } }
    }

    @Test fun `Undo after Clear tags puts back exactly the rule's tags and keeps an edit made since (ADR 0257)`() {
        val stored = renderEditable(SmartCodexRule(tags = listOf("fox", "rain")))
        compose.onNodeWithContentDescription("Clear tags").performClick()
        compose.onNodeWithText("Cleared tags").assertExists()
        assertEquals(SmartCodexRule(), stored())

        openFilters()
        compose.onNodeWithText("Animated only").performClick()
        compose.onAllNodesWithText("Undo")[0].performClick()

        assertEquals(SmartCodexRule(tags = listOf("fox", "rain"), animatedOnly = true), stored())
    }

    @Test fun `Undo after Reset puts back the rule's filters but not over a filter chosen since (ADR 0257)`() {
        val before = SmartCodexRule(
            tags = listOf("fox"), animatedOnly = true, source = SourceKey.DANBOORU, language = CodexLanguageFilter.ENGLISH, fullColorOnly = true,
        )
        val stored = renderEditable(before)
        openFilters()
        compose.onNodeWithText("Reset").performClick()
        compose.onAllNodesWithText("Cleared filters")[0].assertExists()
        compose.onNode(hasContentDescription("Pixiv") and isSelectable()).performScrollTo().performClick()
        compose.onNode(hasText("Undo") and hasAnyAncestor(hasTestTag("codex-filter-scroll"))).performScrollTo().performClick()

        assertEquals(before.copy(source = SourceKey.PIXIV), stored())
    }

    @Test fun `Undo after the Look-alikes chip puts its picture back and keeps an edit made since (ADR 0257)`() {
        val stored = renderEditable(SmartCodexRule(tags = listOf("fox"), lookAlike = post.id))
        compose.onNodeWithText("Look-alikes").performClick()
        compose.onNodeWithText("Removed look-alikes").assertExists()
        assertEquals(SmartCodexRule(tags = listOf("fox")), stored())

        openFilters()
        compose.onNodeWithText("Animated only").performClick()
        compose.onAllNodesWithText("Undo")[0].performClick()

        assertEquals(SmartCodexRule(tags = listOf("fox"), animatedOnly = true, lookAlike = post.id), stored())
    }

    @Test fun `a filter the Library no longer offers can be undone after one tap removes it (ADR 0257)`() {
        val before = SmartCodexRule(source = SourceKey.DANBOORU, language = CodexLanguageFilter.ENGLISH, fullColorOnly = true)
        val stored = renderEditable(before)
        openFilters()
        listOf(
            (hasContentDescription("Pixiv") and isSelectable()) to before.copy(source = SourceKey.PIXIV),
            hasText("Any") to before.copy(language = CodexLanguageFilter.ANY),
            (hasText("Full color") and hasAnyAncestor(hasTestTag("codex-filter-scroll"))) to before.copy(fullColorOnly = false),
        ).forEach { (control, removed) ->
            compose.onNode(control).performScrollTo().performClick()
            assertEquals(removed, stored())
            compose.onNode(hasText("Undo") and hasAnyAncestor(hasTestTag("codex-filter-scroll"))).performScrollTo().performClick()
            assertEquals(before, stored())
        }
    }

    @Test fun `a tag the Library no longer holds can be undone in the tag sheet after one tap removes it (ADR 0257)`() {
        val stored = renderEditable(SmartCodexRule(tags = listOf("gone")))
        toggleInTagSheet("gone", count = 0)
        assertEquals(SmartCodexRule(), stored())

        compose.onAllNodesWithText("Undo")[1].performClick()
        assertEquals(SmartCodexRule(tags = listOf("gone")), stored())
    }

    @Test fun `a condition that stays on offer has no Undo (ADR 0257)`() {
        val stored = renderEditable(SmartCodexRule(tags = listOf("landscape"), animatedOnly = true, source = SourceKey.PIXIV, language = CodexLanguageFilter.ENGLISH))
        toggleInTagSheet("landscape", count = 1)
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        openFilters()
        compose.onNodeWithText("Animated only").performClick()
        compose.onNode(hasText("All") and isSelectable()).performScrollTo().performClick()
        compose.onNodeWithText("Japanese").performScrollTo().performClick()

        assertEquals(SmartCodexRule(language = CodexLanguageFilter.JAPANESE), stored())
        compose.onAllNodesWithText("Undo").assertCountEquals(0)
    }

    private fun openFilters() =
        compose.onNodeWithContentDescription("Filter and sort", substring = true, useUnmergedTree = true).performClick()

    private fun toggleInTagSheet(tag: String, count: Int) {
        val row = hasText(tag) and hasText("$count")
        compose.onNodeWithText(tag).performClick()
        compose.waitUntilSettled(5_000) { compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(row).performClick()
    }

    private fun openPostSheet() {
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick))[0]
            .performSemanticsAction(SemanticsActions.OnLongClick)
    }

    @Test fun `a Smart Codex offers no Remove and its look-alike anchor is a chip that drops it (ADR 0257)`() {
        val edits = mutableListOf<SmartRuleEdit>()
        render(smart = CodexSmartMode(SmartCodexRule(lookAlike = post.id), listOf(post)) { edits += it })

        compose.onNodeWithContentDescription("Select posts").performClick()
        compose.onNodeWithContentDescription("Not selected").performClick()
        compose.onNodeWithText("Remove").assertDoesNotExist()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }

        compose.onNodeWithText("Look-alikes").performClick()
        compose.runOnIdle { assertEquals(listOf(SmartRuleEdit.SetLookAlike(null)), edits) }
    }

    @Test fun `a Smart Codex whose anchor left the Library still offers the chip that drops it (ADR 0257)`() {
        val edits = mutableListOf<SmartRuleEdit>()
        render(smart = CodexSmartMode(SmartCodexRule(lookAlike = post.id), listOf(post)) { edits += it }, posts = emptyList())

        compose.onNodeWithText("Look-alikes").performClick()
        compose.runOnIdle { assertEquals(listOf(SmartRuleEdit.SetLookAlike(null)), edits) }
    }

    @Test fun `Save is hidden while no filter is active`() {
        render(entries = SmartCodexEntries(offerSave = true, lookAlikesReady = false) { _, _ -> })
        compose.onNodeWithText("Smart Codex").assertDoesNotExist()
    }

    @Test fun `Save under an active filter names the new Smart Codex after it`() {
        val created = mutableListOf<Pair<SmartCodexRule, String>>()
        render(
            entries = SmartCodexEntries(offerSave = true, lookAlikesReady = false) { rule, name -> created += rule to name },
            filters = FeedFabRestoreState(animatedOnly = true),
        )
        compose.onNodeWithText("Smart Codex").performClick()
        compose.onNodeWithText("New Smart Codex").assertExists()
        compose.onAllNodesWithText("Save").let { it[it.fetchSemanticsNodes().size - 1] }.performClick()

        compose.runOnIdle { assertEquals(listOf(SmartCodexRule(animatedOnly = true) to "Animated"), created) }
    }

    @Test fun `the post sheet offers a look-alike Smart Codex for an analysed picture once matching is ready`() {
        val created = mutableListOf<Pair<SmartCodexRule, String>>()
        render(entries = SmartCodexEntries(offerSave = false, lookAlikesReady = true) { rule, name -> created += rule to name }, predicted = analysed)

        openPostSheet()
        compose.onNodeWithText("Smart Codex of look-alikes").performClick()
        compose.onAllNodesWithText("Save").let { it[it.fetchSemanticsNodes().size - 1] }.performClick()
        compose.runOnIdle { assertEquals(listOf(SmartCodexRule(lookAlike = post.id) to "Look-alikes"), created) }
    }

    @Test fun `an open Smart Codex recomputes its look-alikes when picture signatures change with tags unchanged (ADR 0278)`() {
        val other = testPost(sourcePostId = "other")
        var matches = emptyList<PostId>()
        val likeness = object : PictureLikeness by PictureLikeness.None {
            override val ready = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override suspend fun similar(post: Post, scope: LibraryScope, limit: Int, analyse: Boolean, exclude: Set<PostId>) =
                LikenessSearch.Found(matches.map { LibraryMatch(it, 0.9f) })
        }
        var members: List<Post>? = null
        compose.setContent {
            members = rememberSmartCodexMembers(
                listOf(post, other), SmartCodexRule(lookAlike = post.id), MutableStateFlow(analysed), likeness, LibraryScope("main", emptySet()),
            ).members
        }
        compose.runOnIdle { assertEquals(listOf(post.id), members?.map(Post::id)) }

        matches = listOf(other.id)
        likeness.revision.value++
        compose.runOnIdle { assertEquals(listOf(post.id, other.id), members?.map(Post::id)) }
    }

    @Test fun `an open Smart Codex says whether picture matching failed or is not ready (ADR 0257)`() {
        val likeness = object : PictureLikeness by PictureLikeness.None {
            override val ready = MutableStateFlow(true)
        }
        val predicted = MutableStateFlow(PredictedTagIndex.Empty)
        var message: String? = null
        compose.setContent {
            message = rememberSmartCodexMembers(
                listOf(post), SmartCodexRule(lookAlike = post.id), predicted, likeness, LibraryScope("main", emptySet()),
            ).message
        }
        compose.runOnIdle { assertEquals("Picture matching isn't ready yet", message) }

        predicted.value = analysed
        compose.runOnIdle { assertEquals("Picture matching failed", message) }
    }

    @Test fun `the post sheet hides the look-alike entry until matching is ready`() {
        render(entries = SmartCodexEntries(offerSave = false, lookAlikesReady = false) { _, _ -> }, predicted = analysed)
        openPostSheet()
        compose.onNodeWithText("Smart Codex of look-alikes").assertDoesNotExist()
    }
}
