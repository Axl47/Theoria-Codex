package com.theoriacodex.app.journeys

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SamePictureJourneyTest : AppJourneyFixture() {
    private val picture by lazy { patternImage("same-picture") }
    private val cover by lazy { patternImage("gallery-cover") }
    private var launched = false

    override fun customizePost(index: Int, post: Post): Post = when (index) {
        0 -> post.copy(preview = picture, full = picture)
        1 -> if (post.id.source == SourceKey.GELBOORU) post.copy(preview = cover, full = cover, mediaCount = 24) else post
        else -> post
    }

    @Test
    fun aGalleryLikedFromAListingKeepsItsCoverForImageLookUps() {
        val gallery = PostId(SourceKey.GELBOORU, "journey-1")
        search("journey:gallery", QueryMode.Source(SourceKey.GELBOORU))
        waitFor("the gallery is shown", timeoutMillis = 15_000) { shows(gallery) }

        activate(compose.onNode(hasContentDescription("Like post") and hasAnyAncestor(hasTestTag(searchCardTestTag(gallery))), useUnmergedTree = true))

        waitFor("the liked gallery's cover hash is stored") {
            io { gallery in container.data.visualSignatures.observePictureHashes().first() }
        }
    }

    @Test
    fun aPictureOnTwoSitesIsOneCardAndItsLikedCopyHidesTheOtherAfterARestart() {
        val copies = listOf(SourceKey.PIXIV, SourceKey.GELBOORU).map { PostId(it, "journey-0") }
        search("journey:both", QueryMode.Unified)
        waitFor("a copy of the picture is shown", timeoutMillis = 15_000) { copies.any(::shows) }
        waitFor("Pixiv journey-1 copy is shown", timeoutMillis = 5_000) { shows(PostId(SourceKey.PIXIV, "journey-1")) }
        compose.waitForIdle()
        assertEquals("Both copies of one picture are cards", 1, copies.count(::shows))
        val liked = copies.single(::shows)
        val other = copies.single { it != liked }

        activate(compose.onNode(hasContentDescription("Like post") and hasAnyAncestor(hasTestTag(searchCardTestTag(liked))), useUnmergedTree = true))
        waitFor("liked copy is saved in likes") { io { liked in container.data.likesRepository.observeLikedPostIds("profile-main").first() } }
        assertTrue(io { liked in container.data.visualSignatures.observePictureHashes().first() })

        coldGraphRelaunch()
        search("journey:other", QueryMode.Source(other.source))
        waitFor("search result for ${other.source} shows the other copy", timeoutMillis = 15_000) { shows(other) }
        activate(compose.onNodeWithContentDescription("Filter and sort"))
        activate(compose.onNodeWithText("Hide saved"))
        pressSystemBack()
        waitFor("other copy is hidden after Hide saved") { !shows(other) }
        waitFor("${other.source} journey-1 copy is shown", timeoutMillis = 5_000) { shows(PostId(other.source, "journey-1")) }
    }

    private fun search(label: String, mode: QueryMode) {
        io { container.data.recentsRepository.recordSearch(Query(mode, listOf("multi"), emptyList(), SortMode.POPULAR, null), label) }
        if (!launched) launch().also { launched = true }
        library(LibrarySection.History)
        openRecentsSection("Searches")
        activate(compose.onNodeWithTag("Recent search:$label"))
    }

    private fun shows(id: PostId) = compose.onAllNodesWithTag(searchCardTestTag(id)).fetchSemanticsNodes().isNotEmpty()
}
