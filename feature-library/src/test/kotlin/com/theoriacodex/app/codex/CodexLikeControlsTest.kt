package com.theoriacodex.app.codex

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.theoriacodex.app.codex.LiveCodexRefreshTest.FakeOwner
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.app.testing.ScreenPostActions
import com.theoriacodex.app.testing.assertHeartAndMenuAgree
import com.theoriacodex.app.testing.cardHeart
import com.theoriacodex.app.testing.menuLikeReads
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CodexLikeControlsTest {
    @get:Rule val compose = createComposeRule()

    private val media = ImageRef(null, "/missing/post.jpg", "image/jpeg")
    private val post = testPost(sourcePostId = "virtual").copy(preview = media, full = media, media = listOf(media))
    private val screen = ScreenPostActions()
    private val addedElsewhere = mutableListOf<List<Post>>()

    private fun show(live: Boolean) = compose.setContent {
        MaterialTheme {
            screen.Provide {
                CodexDetailScreen(
                    codexId = "searches",
                    codexName = "Searches", posts = listOf(post), sortMode = CodexSortMode.NEWEST_SAVED,
                    availableSources = emptySet(),
                    onOpenViewer = { _, _, _ -> }, onAddPostsToAnotherCodex = { addedElsewhere += it }, onRemovePosts = {},
                    onSavePostToDevice = {}, onBack = {},
                    liveOwner = if (live) FakeOwner() else null,
                )
            }
        }
    }

    @Test fun `a live Codex's heart and its hold menu like through one context and agree (ADR 0341)`() {
        show(live = true)
        compose.assertHeartAndMenuAgree(post.id, screen)
    }

    @Test fun `a Codex without hearts keeps Like in the hold menu and saves to another Codex (ADR 0341)`() {
        show(live = false)
        compose.onNode(cardHeart, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag(searchCardTestTag(post.id)).performSemanticsAction(SemanticsActions.OnLongClick)
        compose.onNode(menuLikeReads(liked = false)).performClick()
        compose.onNodeWithTag(searchCardTestTag(post.id)).performSemanticsAction(SemanticsActions.OnLongClick)
        compose.onNode(menuLikeReads(liked = true)).assertExists()
        compose.onNodeWithContentDescription("Add to another Codex").performClick()
        compose.runOnIdle {
            assertEquals(listOf(post.id), screen.screenLikes)
            assertEquals(listOf(listOf(post)), addedElsewhere)
            assertEquals(emptyList<PostId>(), screen.screenSaves + screen.appSaves + screen.appLikes)
        }
    }
}
