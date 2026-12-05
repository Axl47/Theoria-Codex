package com.theoriacodex.app.search

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.model.CommentHint
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SearchCardCommentMarkTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `a count reads as that many comments, a bare hint as the icon alone, and none or no hint adds no mark`() {
        val hint = mutableStateOf<CommentHint?>(CommentHint(12))
        compose.setContent {
            MaterialTheme {
                Box(Modifier.size(200.dp)) {
                    SearchCardBadges(
                        testPost().copy(commentHint = hint.value), viewedMediaNumber = null, watchedDescription = null,
                        liked = false, onToggleLike = null, metadataLabel = null, showSourceBadge = false,
                        showPreviewContext = false, durationLabel = null,
                    )
                }
            }
        }
        val anyMark = hasContentDescription("comments", substring = true, ignoreCase = true)

        compose.onNode(hasContentDescription("12 comments")).assertExists()

        hint.value = CommentHint.Some
        compose.onNode(hasContentDescription("Has comments")).assertExists()

        listOf(CommentHint.None, null).forEach { absent ->
            hint.value = absent
            compose.onNode(anyMark).assertDoesNotExist()
        }
    }
}
