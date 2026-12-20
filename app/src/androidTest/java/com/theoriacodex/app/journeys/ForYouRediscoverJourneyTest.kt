package com.theoriacodex.app.journeys

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import com.theoriacodex.app.recommend.FOR_YOU_FILTERS_TAG
import com.theoriacodex.app.recommend.FOR_YOU_MIX_LANE_TAG_PREFIX
import com.theoriacodex.data.android.room.LikedPostEntity
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertTrue
import org.junit.Test

class ForYouRediscoverJourneyTest : AppJourneyFixture() {
    private val recent = listOf("amber", "birch", "cedar", "dune", "ember", "flint")

    override fun customizePost(index: Int, post: Post): Post =
        if (post.id.source == SourceKey.GELBOORU && index >= 40) {
            post.copy(canonicalTags = post.canonicalTags + (recent + "moth")[index % 7])
        } else {
            post
        }

    @Test
    fun aTagLikedLongAgoGetsItsOwnLaneInTheMix() {
        seedHistory()
        launch()
        tab("For You")
        waitFor("the Mix filter is offered", timeoutMillis = 20_000) { compose.onAllNodesWithTag(FOR_YOU_FILTERS_TAG).fetchSemanticsNodes().isNotEmpty() }
        activate(compose.onNodeWithTag(FOR_YOU_FILTERS_TAG))
        waitFor("the Mix includes a lane for the tag liked long ago", timeoutMillis = 15_000) { "moth" in mixLanes() }
        assertTrue("faded tag sits beside ordinary lanes: ${mixLanes()}", mixLanes().any { it in recent })
    }

    private fun seedHistory() = io {
        val now = System.currentTimeMillis()
        val yearAgo = now - 365L * 24 * 60 * 60 * 1000
        val dao = container.database.codexLikesDao()
        repeat(24) { index ->
            val tag = if (index < 18) recent[index % recent.size] else "moth"
            dao.insertLike(LikedPostEntity(DEFAULT_MAIN_PROFILE_ID, SourceKey.GELBOORU.id, "liked-$index", if (index < 18) now else yearAgo, "[\"$tag\"]"))
        }
        repeat(24) { container.data.statisticsRepository.recordWatchedPost(DEFAULT_MAIN_PROFILE_ID, SourceKey.GELBOORU, setOf("watched")) }
    }

    private fun mixLanes(): Set<String> = compose.onAllNodes(SemanticsMatcher("a Mix lane") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(FOR_YOU_MIX_LANE_TAG_PREFIX) == true
    }).fetchSemanticsNodes().mapTo(mutableSetOf()) { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()
    }
}
