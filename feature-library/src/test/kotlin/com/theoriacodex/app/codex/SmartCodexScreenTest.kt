package com.theoriacodex.app.codex

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SmartCodexRule
import com.theoriacodex.domain.model.SmartRuleEdit
import com.theoriacodex.domain.vision.LibraryMatch
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.domain.vision.LikenessSearch
import com.theoriacodex.domain.vision.PictureLikeness
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagIndex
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
        compose.runOnIdle { assertEquals(listOf(SmartRuleEdit.RemoveLookAlike), edits) }
    }

    @Test fun `a Smart Codex whose anchor left the Library still offers the chip that drops it (ADR 0257)`() {
        val edits = mutableListOf<SmartRuleEdit>()
        render(smart = CodexSmartMode(SmartCodexRule(lookAlike = post.id), listOf(post)) { edits += it }, posts = emptyList())

        compose.onNodeWithText("Look-alikes").performClick()
        compose.runOnIdle { assertEquals(listOf(SmartRuleEdit.RemoveLookAlike), edits) }
    }

    @Test fun `Save is hidden while no filter is active`() {
        render(entries = SmartCodexEntries(offerSave = true, lookAlikesReady = false) { _, _ -> })
        compose.onNodeWithText("Save").assertDoesNotExist()
    }

    @Test fun `Save under an active filter names the new Smart Codex after it`() {
        val created = mutableListOf<Pair<SmartCodexRule, String>>()
        render(
            entries = SmartCodexEntries(offerSave = true, lookAlikesReady = false) { rule, name -> created += rule to name },
            filters = FeedFabRestoreState(animatedOnly = true),
        )
        compose.onNodeWithText("Save").performClick()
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
