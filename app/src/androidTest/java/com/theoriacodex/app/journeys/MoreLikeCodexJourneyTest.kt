package com.theoriacodex.app.journeys

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import com.theoriacodex.app.codex.profileScopedCodexId
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.app.recommend.FOR_YOU_ORIGIN_TAG
import com.theoriacodex.data.android.room.LikedPostEntity
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.PictureLikeness
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MoreLikeCodexJourneyTest : AppJourneyFixture() {
    private val asked = AtomicInteger()

    override val pictureLikeness = object : PictureLikeness by PictureLikeness.None {
        override suspend fun saveLikeness(posts: List<Post>, analyse: Boolean, codexIds: Set<String>): Map<String, List<Float>> {
            asked.incrementAndGet()
            delay(60_000)
            return emptyMap()
        }
    }

    override fun customizePost(index: Int, post: Post): Post =
        if (index < FIRST_MOTH) post else post.copy(canonicalTags = listOf("moth"), taxonomy = listOf(PostTaxonomyTerm("moth")))

    @Test
    fun moreLikeThisCodexOpensOnTheCodexWhileItsPicturesAreStillBeingCompared() {
        seedLibrary()
        launch()
        library(LibrarySection.Codices)
        longPress(compose.onNodeWithText("Moths"))
        activate(compose.onNodeWithText("More like this Codex"))

        waitFor("a card is dealt", timeoutMillis = 20_000) { origin() != null }

        assertEquals("Moths", origin())
        assertTrue("the pictures were being compared", asked.get() > 0)
    }

    private fun seedLibrary() = io {
        val moths = posts.getValue(SourceKey.GELBOORU).drop(FIRST_MOTH).take(2)
        val codex = container.content.ensureCodex(profileScopedCodexId(DEFAULT_MAIN_PROFILE_ID, "moths"), "Moths")
        container.content.addItems(codex.codexId, moths)
        val dao = container.database.codexLikesDao()
        repeat(12) { index ->
            val tag = if (index % 2 == 0) "blue" else "green"
            dao.insertLike(LikedPostEntity(DEFAULT_MAIN_PROFILE_ID, SourceKey.GELBOORU.id, "liked-$index", System.currentTimeMillis(), "[\"$tag\"]"))
        }
    }

    private fun origin(): String? = compose.onAllNodesWithTag(FOR_YOU_ORIGIN_TAG).fetchSemanticsNodes().singleOrNull()
        ?.config?.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }

    private companion object {
        const val FIRST_MOTH = 40
    }
}
