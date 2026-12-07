package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerMediaError
import com.theoriacodex.domain.model.ImageRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = ViewerChannelLeakTest.PlayerApplication::class)
class ViewerChannelLeakTest {
    @get:Rule val compose = createComposeRule()

    class PlayerApplication : Application(), VideoPlaybackInfrastructureOwner {
        override val videoPlaybackInfrastructure by lazy { VideoPlaybackInfrastructure(this) }
    }

    private val pool get() = ApplicationProvider.getApplicationContext<PlayerApplication>().videoPlaybackInfrastructure.viewerVideoPlayerPool
    private val owner = testViewerOwner()
    private val shown = mutableStateOf(true)

    @Test fun `a Channel ends with the players it started with across advances, failures, swipes and Back (ADR 0259)`() {
        val start = pool.activePlayerCount()
        val posts = listOf(video("a"), video("b"), post("still"), video("c"), video("d"))
        owner.replaceSession(session("channel", posts))
        compose.setContent {
            val uiState by owner.state.collectAsState()
            MaterialTheme { if (shown.value) ViewerScreen(uiState = uiState, host = ViewerScreenHost(onAction = owner::onAction)) }
        }
        compose.runOnIdle { owner.onAction(ViewerAction.SetSlideshow(true)) }
        awaitPlayers("the first video binds a player") { it > start }

        compose.runOnIdle { failCurrent() }
        awaitPost("b")
        awaitPlayers("a failed post's player returns after the Channel moves on") { it <= start + 1 }

        compose.runOnIdle { failCurrent() }
        awaitPost("still")
        awaitPlayers("a still holds no player") { it == start }

        compose.runOnIdle { owner.onAction(ViewerAction.SelectPage(3)) }
        awaitPost("c")
        awaitPlayers("a swiped-to video binds one player") { it in (start + 1)..(start + 2) }

        compose.runOnIdle { owner.onAction(ViewerAction.PrepareDismiss) }
        compose.runOnIdle { shown.value = false }
        compose.runOnIdle { owner.clearSession() }
        awaitPlayers("Back returns every player") { it == start }
        assertEquals(start, pool.activePlayerCount())
    }

    private fun failCurrent() {
        val state = owner.state.value
        val media = requireNotNull(state.currentMedia)
        owner.onAction(ViewerAction.MediaFailed(requireNotNull(state.session), ViewerMediaError.Fatal(media.key, "gone"), media.loadGeneration))
    }

    private fun awaitPost(id: String) {
        compose.waitUntilSettled(5_000, "on $id") { owner.state.value.currentPage?.post?.id?.sourcePostId == id }
        assertTrue(owner.state.value.controls.slideshow)
    }

    private fun awaitPlayers(description: String, condition: (Int) -> Boolean) {
        compose.waitUntilSettled(5_000, "$description (active ${pool.activePlayerCount()})") { condition(pool.activePlayerCount()) }
    }

    private fun video(id: String) = post(id, media = listOf(ImageRef(url = "file:///missing/$id.mp4", localPath = null, mime = "video/mp4")))
}
