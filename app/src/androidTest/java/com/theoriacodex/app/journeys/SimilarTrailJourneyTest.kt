package com.theoriacodex.app.journeys

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onNodeWithTag
import com.theoriacodex.app.fixtures.FIXTURE_META_TAG
import com.theoriacodex.app.fixtures.providerShapedPosts
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertTrue
import org.junit.Test

class SimilarTrailJourneyTest : AppJourneyFixture() {
    override val providerShapedSources = setOf(SOURCE)

    override fun fixturePosts(media: ImageRef) = mapOf(
        SOURCE to providerShapedPosts(SOURCE, POST_COUNT, media).mapIndexed { index, post ->
            val added = when {
                index == 0 -> listOf(SUBJECT_TAG, FIXTURE_META_TAG)
                index % 3 == 0 -> listOf(SUBJECT_TAG)
                index % 5 in 1..2 -> listOf(FIXTURE_META_TAG)
                else -> emptyList()
            }
            post.copy(canonicalTags = post.canonicalTags + added)
        },
    )

    @Test
    fun similarFollowsTheRareSubjectTagAndNotTheRarerUpkeepTag() {
        openSearchPost(index = 0, recentSearch = "journey:similar", source = SOURCE, tags = listOf("landscape"))
        val seed = posts.getValue(SOURCE).first()
        waitFor("the Viewer shows the seed") { shownPost() == seed.id.sourcePostId }

        activate(compose.onNodeWithTag("viewer-trail-chip-similar"))
        waitFor("the Similar trail opens", timeoutMillis = 15_000) { compose.onNodeWithTag("viewer-trail-path").isDisplayed() }
        waitFor("the trail shows a post on the same subject", timeoutMillis = 15_000) {
            shownPost() != seed.id.sourcePostId && posts.getValue(SOURCE).any { it.id.sourcePostId == shownPost() && SUBJECT_TAG in it.canonicalTags }
        }

        val searches = container.registry.providerShaped.getValue(SOURCE).tagSearches.toList()
        assertTrue("$searches", searches.any { SUBJECT_TAG in it })
        assertTrue("$searches", searches.none { FIXTURE_META_TAG in it })
    }

    private fun shownPost(): String? = compose.onAllNodes(isSelected()).fetchSemanticsNodes().firstNotNullOfOrNull { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()?.takeIf { it.startsWith("Open post ") }?.removePrefix("Open post ")
    }

    private companion object {
        val SOURCE = SourceKey.DANBOORU
        const val POST_COUNT = 60
        const val SUBJECT_TAG = "quiet_harbor"
    }
}
