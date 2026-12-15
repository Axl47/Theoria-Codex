package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.theoriacodex.app.related.LocalLibraryLikenessReady
import com.theoriacodex.app.related.LocalRelatedPostsSupport
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.ui.navigation.LocalTrailOpener
import com.theoriacodex.app.ui.navigation.TrailOpener
import com.theoriacodex.app.ui.navigation.TrailOutcome
import com.theoriacodex.app.ui.navigation.TrailRequest
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.domain.adapter.CreatorBrowsing
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerLibrarySimilarTest {
    @get:Rule val compose = createComposeRule()

    private val opened = mutableListOf<TrailRequest>()
    private val shown = post("p", SourceKey.PIXIV)

    private fun showRow(onlineSimilar: Boolean, libraryReady: Boolean) = compose.setContent {
        CompositionLocalProvider(
            LocalTrailOpener provides TrailOpener { request -> opened += request; TrailOutcome.Opened },
            LocalRelatedPostsSupport provides { onlineSimilar },
            LocalLibraryLikenessReady provides libraryReady,
        ) {
            ViewerTrailRow(shown, emptyList(), ViewerTrail.None, CreatorBrowsing.Empty, ViewerTrailForks(), {})
        }
    }

    @Test fun `a source without online Similar shows the Similar chip once the Library can answer (ADR 0245)`() {
        showRow(onlineSimilar = false, libraryReady = true)
        compose.onNodeWithTag("viewer-trail-chip-similar").performClick()
        compose.waitUntilSettled(5_000) { opened.isNotEmpty() }

        assertEquals(listOf<TrailRequest>(TrailRequest.Similar(shown)), opened)
    }

    @Test fun `without online Similar or a ready model there is no Similar chip (ADR 0245)`() {
        showRow(onlineSimilar = false, libraryReady = false)

        compose.onNodeWithTag("viewer-trail-chip-similar").assertDoesNotExist()
    }

    @Test fun `holding the Similar chip offers the Library explicitly (ADR 0245)`() {
        showRow(onlineSimilar = true, libraryReady = true)
        compose.onNodeWithTag("viewer-trail-chip-similar").performTouchInput { longClick() }
        compose.onNodeWithText("Similar in Library").performClick()
        compose.waitUntilSettled(5_000) { opened.isNotEmpty() }

        assertEquals(listOf<TrailRequest>(TrailRequest.LibrarySimilar(shown)), opened)
    }
}
