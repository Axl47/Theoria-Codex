package com.theoriacodex.app.journeys

import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import com.theoriacodex.app.recommend.FOR_YOU_FILTERS_TAG
import com.theoriacodex.app.recommend.FOR_YOU_MIX_LANE_TAG_PREFIX
import com.theoriacodex.app.recommend.FOR_YOU_ORIGIN_TAG
import com.theoriacodex.data.android.room.LikedPostEntity
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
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
        val lanes = openMix(mothLikedDaysAgo = 365)
        assertTrue("faded tag sits beside ordinary lanes: $lanes", "moth" in lanes && lanes.count { it in recent } == 4)
    }

    @Test
    fun withNothingFadedTheMixHasNoExtraLane() {
        val lanes = openMix(mothLikedDaysAgo = 0)
        assertEquals("ordinary lanes only: $lanes", 4, lanes.size)
    }

    private fun openMix(mothLikedDaysAgo: Long): Set<String> {
        seedHistory(mothLikedDaysAgo)
        launch()
        val started = SystemClock.elapsedRealtime()
        tab("For You")
        waitFor("a card is dealt", timeoutMillis = 20_000) { compose.onAllNodesWithTag(FOR_YOU_ORIGIN_TAG).fetchSemanticsNodes().isNotEmpty() }
        val firstCardMs = SystemClock.elapsedRealtime() - started
        activate(compose.onNodeWithTag(FOR_YOU_FILTERS_TAG))
        waitFor("the Mix lists its lanes", timeoutMillis = 15_000) { mixLanes().size >= 4 }
        val lanes = mixLanes()
        val requests = container.registry.requests.toList()
        Log.i("ForYouRediscover", "moth=${mothLikedDaysAgo}d firstCardMs=$firstCardMs lanes=$lanes requests=${requests.size} $requests")
        return lanes
    }

    private fun seedHistory(mothLikedDaysAgo: Long) = io {
        val now = System.currentTimeMillis()
        val mothAt = now - mothLikedDaysAgo * 24 * 60 * 60 * 1000
        val dao = container.database.codexLikesDao()
        repeat(24) { index ->
            val tag = if (index < 18) recent[index % recent.size] else "moth"
            val likedAt = if (index < 18) now else mothAt
            dao.insertLike(LikedPostEntity(DEFAULT_MAIN_PROFILE_ID, SourceKey.GELBOORU.id, "liked-$index", likedAt, "[\"$tag\"]"))
        }
        repeat(24) { container.data.statisticsRepository.recordWatchedPost(DEFAULT_MAIN_PROFILE_ID, SourceKey.GELBOORU, setOf("watched")) }
    }

    private fun mixLanes(): Set<String> = compose.onAllNodes(SemanticsMatcher("a Mix lane") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(FOR_YOU_MIX_LANE_TAG_PREFIX) == true
    }).fetchSemanticsNodes().mapTo(mutableSetOf()) { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()
    }
}
