package com.theoriacodex.app.comments

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.creator.creatorBrowsingOf
import com.theoriacodex.app.tags.PostTagActionSection
import com.theoriacodex.app.tags.PostTagSheetExtras
import com.theoriacodex.app.tags.tagList
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.model.CommentOrder
import com.theoriacodex.domain.model.CommentPage
import com.theoriacodex.domain.model.CommentTarget
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostComment
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.SearchFacet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CommentsSheetTest {
    @get:Rule val compose = createComposeRule()

    private val post: Post = testPost(
        taxonomy = listOf(
            PostTaxonomyTerm("painter", facet = SearchFacet.ARTIST),
            PostTaxonomyTerm("sunset"),
            PostTaxonomyTerm("sea"),
        ),
    )
    private val calls = mutableListOf<String>()
    private val actions = object : PostCommentsActions {
        override fun loadMore(post: Post) { calls += "more" }
        override fun toggleReplies(post: Post, comment: PostComment) { calls += "toggle:${comment.id}" }
        override fun loadMoreReplies(post: Post, comment: PostComment) { calls += "moreReplies:${comment.id}" }
        override fun linkTo(post: Post, target: CommentTarget) = if (linksAvailable) "https://site/${target.parentId.orEmpty()}/${target.id}" else null
        override fun focusShown(post: Post) { calls += "shown" }
    }
    private var linksAvailable = true
    private val openedUrls = mutableListOf<String>()
    private val openedAuthors = mutableListOf<AuthorDestination>()
    private val plainView = CommentsView(false, {}, CommentOrder.OLDEST, {})
    private val shown = mutableStateOf<PostCommentsState?>(null)

    private fun loaded(vararg ids: String, next: String? = null, replies: Map<String, CommentList> = emptyMap(), open: Set<String> = emptySet()) =
        PostCommentsState(
            top = CommentList().withPage(
                CommentPage(ids.map { PostComment(it, "author-$it", null, "text-$it", null, hasReplies = it == "a") }, null, next),
            ),
            replies = replies,
            expandedReplies = open,
        )

    private fun show(
        state: PostCommentsState?,
        collapsed: Boolean = state != null,
        scrollToComments: Boolean = false,
        headerHeight: Int = 40,
        view: CommentsView = plainView,
        scrollToKey: String? = null,
    ) {
        shown.value = state
        compose.setContent {
            MaterialTheme {
                Box(Modifier.size(360.dp, 480.dp)) {
                    PostTagActionSection(
                        post = post,
                        header = { Box(Modifier.size(360.dp, headerHeight.dp)) { Text("Actions") } },
                        onAddIncludeTerm = { true },
                        onAddExcludeTerm = { true },
                        onRemoveIncludeTerm = {},
                        onRemoveExcludeTerm = {},
                        draftQuery = com.theoriacodex.app.search.state.emptySearchQuery(),
                        sheetExtras = PostTagSheetExtras(
                            tagsInitiallyCollapsed = collapsed,
                            scrollToAfterTags = scrollToComments,
                            scrollToKey = scrollToKey,
                            afterTags = { shown.value?.let { commentsSection(post, it, commentCount(null, it), actions, nowEpochMs = 0L, view = view) } },
                        ),
                    )
                }
            }
        }
    }

    @Test
    fun `tags fold to a peek that the header toggles, and the comments follow`() {
        show(loaded("a", "b"))

        compose.onNodeWithText("Comments").assertIsDisplayed()
        compose.onNodeWithText("author-a").assertIsDisplayed()
        compose.onNodeWithText("Artists").assertDoesNotExist()
        compose.onNode(hasText("sunset") and hasClickAction()).assertExists()

        compose.onNode(hasText("Tags") and hasClickAction()).performClick()
        compose.onNodeWithText("Artists").assertIsDisplayed()
        compose.onNode(hasText("Tags") and hasClickAction()).performClick()
        compose.onNodeWithText("Artists").assertDoesNotExist()
    }

    @Test
    fun `a post without comments starts expanded and its collapse state ignores comments that arrive later`() {
        var state by mutableStateOf<PostCommentsState?>(null)
        var collapsed by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                Box(Modifier.size(360.dp, 480.dp)) {
                    PostTagActionSection(
                        post = post,
                        onAddIncludeTerm = { true }, onAddExcludeTerm = { true }, onRemoveIncludeTerm = {}, onRemoveExcludeTerm = {},
                        draftQuery = com.theoriacodex.app.search.state.emptySearchQuery(),
                        sheetExtras = PostTagSheetExtras(
                            tagsInitiallyCollapsed = collapsed,
                            afterTags = { state?.let { commentsSection(post, it, commentCount(null, it), actions, nowEpochMs = 0L, view = CommentsView(false, {}, CommentOrder.OLDEST, {})) } },
                        ),
                    )
                }
            }
        }
        compose.onNodeWithText("Artists").assertIsDisplayed()

        state = loaded("a")
        collapsed = true
        compose.waitForIdle()

        compose.onNodeWithText("Comments").assertExists()
        compose.onNodeWithText("Artists").assertIsDisplayed()
    }

    @Test
    fun `comments fold under their header and the sort button cycles their order`() {
        val dated = PostCommentsState(
            top = CommentList().withPage(
                CommentPage(listOf(PostComment("old", "a-old", null, "t-old", 1L), PostComment("new", "a-new", null, "t-new", 2L)), null, null),
            ),
        )
        var collapsed by mutableStateOf(false)
        var order by mutableStateOf(CommentOrder.OLDEST)
        compose.setContent {
            MaterialTheme {
                Box(Modifier.size(360.dp, 480.dp)) {
                    PostTagActionSection(
                        post = post,
                        onAddIncludeTerm = { true }, onAddExcludeTerm = { true }, onRemoveIncludeTerm = {}, onRemoveExcludeTerm = {},
                        draftQuery = com.theoriacodex.app.search.state.emptySearchQuery(),
                        sheetExtras = PostTagSheetExtras(
                            tagsInitiallyCollapsed = true,
                            afterTags = {
                                val view = CommentsView(collapsed, { collapsed = !collapsed }, order, onOrderSelected = { order = it })
                                commentsSection(post, dated, commentCount(null, dated), actions, 0L, view)
                            },
                        ),
                    )
                }
            }
        }
        val top = { text: String -> compose.onNodeWithText(text).fetchSemanticsNode().positionInRoot.y }
        assertTrue(top("t-old") < top("t-new"))

        compose.onNodeWithText("Oldest").performClick()
        assertEquals(CommentOrder.NEWEST, order)
        assertTrue(top("t-new") < top("t-old"))

        compose.onNode(hasText("Comments") and hasClickAction()).performClick()
        compose.onNodeWithText("t-new").assertDoesNotExist()
        compose.onNodeWithText("Newest").assertDoesNotExist()
    }

    @Test
    fun `opening for comments scrolls past a tall header`() {
        show(loaded("a", "b"), scrollToComments = true, headerHeight = 400)
        compose.onNodeWithText("Comments").assertIsDisplayed()
        compose.onNodeWithText("Actions").assertIsNotDisplayedOrMissing()
    }

    @Test
    fun `opening normally starts at the top`() {
        show(loaded("a", "b"), headerHeight = 400)
        compose.onNodeWithText("Actions").assertIsDisplayed()
        compose.onNodeWithText("Comments").assertDoesNotExist()
    }

    @Test
    fun `each comment shows its author and text, and its reply and more buttons ask the controller`() {
        show(loaded("a", "b", next = "p2"))

        compose.tagList().performScrollToNode(hasText("text-b"))
        compose.onNodeWithText("text-b").assertIsDisplayed()
        compose.onNodeWithText("Replies").performClick()
        compose.tagList().performScrollToNode(hasText("More comments"))
        compose.onNodeWithText("More comments").performClick()

        assertEquals(listOf("toggle:a", "more"), calls)
    }

    @Test
    fun `opened replies sit under their comment with their own more button`() {
        val replies = mapOf("a" to CommentList().withPage(CommentPage(listOf(PostComment("r1", "replier", null, "reply-text", null)), 2, "r2")))
        show(loaded("a", "b", replies = replies, open = setOf("a")))

        compose.onNodeWithText("Hide replies").assertExists()
        compose.tagList().performScrollToNode(hasText("reply-text"))
        compose.onNodeWithText("reply-text").assertIsDisplayed()
        compose.tagList().performScrollToNode(hasText("More"))
        compose.onNode(hasText("More") and hasClickAction()).performClick()

        assertEquals(listOf("moreReplies:a"), calls)
    }

    @Test
    fun `a failed first page offers retry and an empty one draws no section`() {
        show(PostCommentsState(top = CommentList().failed()))
        compose.onNodeWithText("Comments didn't load").assertIsDisplayed()
        compose.onNodeWithText("Retry").performClick()
        assertEquals(listOf("more"), calls)

        compose.runOnIdle { shown.value = loaded() }
        compose.onNodeWithText("Comments didn't load").assertDoesNotExist()
        compose.onNodeWithText("Comments").assertDoesNotExist()
    }

    private fun commentsView() = CommentsView(
        false, {}, CommentOrder.OLDEST, {},
        creatorBrowsing = creatorBrowsingOf(SourceKey.PIXIV),
        onOpenAuthor = { openedAuthors += it },
        onOpenUrl = { openedUrls += it },
    )

    @Test
    fun `holding a comment offers its text and link, and a reply's link names its parent`() {
        val replies = mapOf("a" to CommentList().withPage(CommentPage(listOf(PostComment("r1", "replier", null, "reply-text", null)), 1, null)))
        show(loaded("a", replies = replies, open = setOf("a")), view = commentsView())

        compose.onNodeWithText("text-a").performTouchInput { longClick() }
        compose.onNodeWithText("Copy text").assertIsDisplayed()
        compose.onNodeWithText("Copy link").assertIsDisplayed()
        compose.onNodeWithText("Open in browser").performClick()
        assertEquals(listOf("https://site//a"), openedUrls)
        compose.onNodeWithText("Open in browser").assertDoesNotExist()

        compose.tagList().performScrollToNode(hasText("reply-text"))
        compose.onNodeWithText("reply-text").performTouchInput { longClick() }
        compose.onNodeWithText("Open in browser").performClick()
        assertEquals("https://site/a/r1", openedUrls.last())
    }

    @Test
    fun `a stamp-only comment has no text to copy, and without a page url the sheet has only the text`() {
        val comments = PostCommentsState(
            top = CommentList().withPage(
                CommentPage(
                    listOf(
                        PostComment("a", "author-a", null, "text-a", null),
                        PostComment("s", "stamper", null, " ", null, stampUrl = "https://s/1.png"),
                    ),
                    1, null,
                ),
            ),
        )
        show(comments, view = commentsView())

        compose.onNodeWithText("stamper").performTouchInput { longClick() }
        compose.onNodeWithText("Copy text").assertDoesNotExist()
        compose.onNodeWithText("Copy link").assertIsDisplayed().performClick()

        linksAvailable = false
        compose.onNodeWithText("text-a").performTouchInput { longClick() }
        compose.onNodeWithText("Copy text").assertIsDisplayed()
        compose.onNodeWithText("Copy link").assertDoesNotExist()
        compose.onNodeWithText("Open in browser").assertDoesNotExist()
    }

    @Test
    fun `tapping an author with a profile opens it, and one without is not a button`() {
        val author = CreatorProfile(SourceKey.PIXIV, "author-a", profileId = "1", uploadsQuery = "user:1")
        val state = PostCommentsState(
            top = CommentList().withPage(
                CommentPage(
                    listOf(PostComment("a", "author-a", null, "text-a", null, author = author), PostComment("b", "author-b", null, "text-b", null)),
                    null, null,
                ),
            ),
        )
        show(state, view = commentsView())

        compose.onNode(hasText("author-b") and hasClickAction()).assertDoesNotExist()
        compose.onNode(hasText("author-a") and hasClickAction()).performClick()
        assertEquals(listOf<AuthorDestination>(AuthorDestination.CreatorPage(author)), openedAuthors)
    }

    @Test
    fun `a focused comment far down the list is scrolled to`() {
        val ids = (1..40).map { "c$it" }.toTypedArray()
        show(loaded(*ids), scrollToKey = commentItemKey("c40"))

        compose.onNodeWithText("text-c40").assertIsDisplayed()
    }
}

private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertIsNotDisplayedOrMissing() {
    runCatching { assertIsDisplayed() }.onSuccess { throw AssertionError("expected the node to be scrolled out of view") }
}
