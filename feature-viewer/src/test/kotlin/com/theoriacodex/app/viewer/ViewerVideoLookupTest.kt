package com.theoriacodex.app.viewer

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.core.view.children
import androidx.lifecycle.ViewModelProvider
import androidx.media3.ui.PlayerView
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.extensionSourceKey
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = ViewerEpisodeScreenTest.PlayerApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerVideoLookupTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val silentServer = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val answers = Channel<Post?>(Channel.UNLIMITED)
    private val episode = post("episode", SeriesKind.ANIME.extensionSourceKey(1), emptyList())
    private lateinit var owner: ViewerViewModel
    private val spinner get() = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate))

    @Before fun coversAreRed() = installDrawableLoader {
        BitmapDrawable(compose.activity.resources, Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) })
    }

    @After fun hangUp() {
        answers.close()
        silentServer.close()
    }

    @Test fun `an episode is black under a spinner from its lookup until its stream answers (ADR 0181)`() {
        open(episode, ViewerSeries.Watching())
        assertBlackAndSpinning()

        answers.trySend(episode.copy(media = listOf(silentStream())))
        compose.waitUntilSettled(5_000) { compose.onNodeWithTag(viewerVideoTestTag(episode.id)).isDisplayed() }
        assertBlackAndSpinning()
    }

    @Test fun `an episode resumed partway is black under a spinner too (ADR 0181)`() {
        open(episode, ViewerSeries.Watching(startPositionsMs = mapOf(episode.id to 60_000L)))
        assertBlackAndSpinning()

        answers.trySend(episode.copy(media = listOf(silentStream())))
        compose.waitUntilSettled(5_000) { compose.onNodeWithTag(viewerVideoTestTag(episode.id)).isDisplayed() }
        assertBlackAndSpinning()
    }

    @Test fun `a video of unknown shape never shows around the picture it was left on (ADR 0181)`() {
        val white = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }.asImageBitmap()
        val watching = ViewerSeries.Watching(startPositionsMs = mapOf(episode.id to 60_000L))
        open(episode.copy(media = listOf(silentStream()), width = null, height = null), watching) { identity ->
            ViewModelProvider(compose.activity)[ViewerVideoPositionStore::class.java].forSession(identity, watching).run {
                retainAround(listOf(episode.id), currentIndex = 0)
                offerLeavingFrame(ViewerMediaKey(episode.id, mediaIndex = 0)) { deliver -> deliver(ViewerResumeFrame(60_000L, 1_440_000L, white)) }.use { captureLeaving() }
            }
        }
        assertOnlyBlackAround(Color.WHITE)
    }

    @Test fun `a video of unknown shape never shows around its poster (ADR 0181)`() {
        open(testPost(SourceKey.RULE34VIDEO, "video", full = silentStream(), width = null, height = null, isVideo = true), series = null)
        assertOnlyBlackAround(Color.RED)
    }

    @Test fun `an episode that arrives with its file never shows its cover (ADR 0181)`() {
        open(episode.copy(media = listOf(silentStream())), ViewerSeries.Watching())
        assertBlackAndSpinning()
    }

    @Test fun `an episode whose lookup fails says so and stops spinning (ADR 0181)`() {
        open(episode, ViewerSeries.Watching())
        assertBlackAndSpinning()

        answers.close(IOException("The server is down"))

        compose.waitUntilSettled(5_000) { compose.onNodeWithText("Retry").isDisplayed() }
        assertFalse(spinner.isDisplayed())
        assertFalse(centre() == Color.RED)
    }

    @Test fun `a chapter keeps its cover while its pages are looked up (ADR 0181)`() {
        open(post("chapter", SeriesKind.MANGA.extensionSourceKey(1), emptyList()), series = null)

        compose.waitUntilSettled(5_000) { centre() == Color.RED }
        assertFalse(spinner.isDisplayed())
    }

    @Test fun `a video still being looked up spins over its picture (ADR 0181)`() {
        open(testPost(SourceKey.RULE34VIDEO, "video", full = null, isVideo = true), series = null)

        compose.waitUntilSettled(5_000) { centre() == Color.RED }
        assertTrue(spinner.isDisplayed())
    }

    private fun assertBlackAndSpinning() {
        compose.waitForIdle()
        assertTrue("no spinner", spinner.isDisplayed())
        assertEquals("the middle of the screen", Integer.toHexString(Color.BLACK), Integer.toHexString(centre()))
    }

    private fun assertOnlyBlackAround(picture: Int) {
        compose.waitUntilSettled(5_000) { owner.onAction(ViewerAction.SetChromeVisible(false)); centre() == picture }

        compose.runOnUiThread { checkNotNull(compose.activity.window.decorView.playerView()).setBackgroundColor(Color.BLUE) }
        compose.waitForIdle()

        val screen = compose.onRoot().captureToImage().toPixelMap()
        assertEquals(setOf(Color.BLACK), (0 until screen.width).map { screen[it, screen.height * 9 / 10].toArgb() }.toSet())
        assertEquals("the middle of the screen", Integer.toHexString(picture), Integer.toHexString(centre()))
    }

    private fun View.playerView(): PlayerView? =
        this as? PlayerView ?: (this as? ViewGroup)?.children?.firstNotNullOfOrNull { it.playerView() }

    private fun open(post: Post, series: ViewerSeries?, beforeItShows: (ViewerSessionIdentity) -> Unit = {}) {
        owner = testViewerOwner(
            postResolver = object : ViewerPostResolver {
                override fun resolve(session: ViewerSessionIdentity, postId: PostId): Flow<Post?> = answers.receiveAsFlow()
            },
        )
        owner.replaceSession(session("lookup", listOf(post)).copy(series = series))
        beforeItShows(checkNotNull(owner.state.value.session))
        compose.setContent {
            val uiState by owner.state.collectAsState()
            MaterialTheme { ViewerScreen(uiState = uiState, chrome = owner.chrome.collectAsState(), host = ViewerScreenHost(onAction = owner::onAction)) }
        }
    }

    private fun silentStream() = ImageRef(
        url = null, localPath = null, mime = null,
        streams = listOf(MediaStream("http://127.0.0.1:${silentServer.localPort}/episode.mp4", "Server A", mime = "video/mp4")),
    )

    private fun centre(): Int = compose.onRoot().captureToImage().toPixelMap().let { it[it.width / 2, it.height / 2] }.toArgb()
}
