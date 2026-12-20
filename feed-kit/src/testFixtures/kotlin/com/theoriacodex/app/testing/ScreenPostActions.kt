package com.theoriacodex.app.testing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.app.ui.components.LocalPostMenuActions
import com.theoriacodex.app.ui.components.PostMenuActions
import com.theoriacodex.app.ui.components.ProvidePostActions
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import org.junit.Assert.assertEquals

class ScreenPostActions(liked: Set<PostId> = emptySet(), private val onLike: (Post) -> Unit = {}) {
    val liked = mutableStateOf(liked)
    val screenLikes = mutableListOf<PostId>()
    val screenSaves = mutableListOf<PostId>()
    val appLikes = mutableListOf<PostId>()
    val appSaves = mutableListOf<PostId>()

    @Composable
    fun Provide(content: @Composable () -> Unit) {
        val app = remember {
            PostMenuActions(
                likedPostIds = liked,
                toggleLike = { post -> appLikes += post.id },
                saveToCodex = { post -> appSaves += post.id },
            )
        }
        CompositionLocalProvider(LocalPostMenuActions provides app) {
            ProvidePostActions(toggleLike = ::screenLike, saveToCodex = { post -> screenSaves += post.id }, content = content)
        }
    }

    private fun screenLike(post: Post) {
        screenLikes += post.id
        onLike(post)
        liked.value = if (post.id in liked.value) liked.value - post.id else liked.value + post.id
    }
}

val cardHeart: SemanticsMatcher =
    hasContentDescription("Like post") and SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState)

fun cardHeartReads(liked: Boolean): SemanticsMatcher =
    cardHeart and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, if (liked) "Liked" else "Not liked")

fun menuLikeReads(liked: Boolean): SemanticsMatcher = hasText(if (liked) "Liked" else "Like")

fun SemanticsNodeInteractionsProvider.assertHeartAndMenuAgree(post: PostId, screen: ScreenPostActions) {
    fun heart(liked: Boolean) =
        onNode(cardHeartReads(liked) and hasAnyAncestor(hasTestTag(searchCardTestTag(post))), useUnmergedTree = true)
    fun hold() = onNodeWithTag(searchCardTestTag(post)).performSemanticsAction(SemanticsActions.OnLongClick)
    val before = screen.screenLikes.size
    hold()
    onNode(menuLikeReads(liked = false)).performClick()
    heart(liked = true).performClick()
    hold()
    onNode(menuLikeReads(liked = false)).performClick()
    heart(liked = true).assertExists()
    assertEquals(List(3) { post }, screen.screenLikes.drop(before))
    assertEquals(emptyList<PostId>(), screen.appLikes)
}
