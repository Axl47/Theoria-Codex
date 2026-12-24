package com.theoriacodex.app.journeys

import android.graphics.Color
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.view.allViews
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.FRAME_MS
import com.theoriacodex.app.FrameStepper
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.app.ui.backstack.AppBackStackOwner
import com.theoriacodex.app.ui.backstack.AppScreen
import com.theoriacodex.app.ui.backstack.BACK_STACK_KEY
import com.theoriacodex.app.ui.motion.TheoriaMotion
import com.theoriacodex.app.viewer.BenchMediaServer
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(UnstableApi::class)
class FeedSimultaneousAutoplayJourneyTest : AppJourneyFixture() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val root = File(instrumentation.targetContext.cacheDir, "journey-autoplay").apply {
        mkdirs()
        resolve(Card.GIF.file).writeBytes(literalGif(GIF_SIZE, GIF_SIZE, GIF_FRAMES))
        resolve(Card.ANIMATED_WEBP.file).writeBytes(sevenFrameWebp())
        val clip = instrumentation.context.assets.open("colour-clip.mp4").use { it.readBytes() }
        listOf(Card.FIRST_VIDEO, Card.SECOND_VIDEO).forEach { resolve(it.file).writeBytes(clip) }
    }
    private val server = BenchMediaServer(root, bytesPerSecond = UNTHROTTLED, ttfbMs = 0L, holdUntilReleased = true)

    @After
    fun stopServer() {
        server.close()
        root.deleteRecursively()
    }

    override fun customizePost(index: Int, post: Post): Post {
        val card = Card.entries.getOrNull(index) ?: return post
        val media = ImageRef("${server.baseUrl}/${card.file}", null, card.mime, isAnimated = true)
        return post.copy(preview = solidPoster("autoplay-poster", POSTER), full = media, media = listOf(media))
    }

    @Test
    fun everyAnimatedCardExceptUgoiraOnScreenAdvancesInTheSameWindow() {
        showEveryCardPlaying()
        assertEveryCardAdvances()
    }

    @Test
    fun everyAnimatedCardUnderTheCreatorPageHeaderAdvancesInTheSameWindow_adr_0323() {
        showEveryCardPlaying { openCreatorPage(RECENT_SEARCH) }
        assertEveryCardAdvances()
    }

    @Test
    fun videoCardsPlayOnAfterADecoderError() {
        showEveryCardPlaying()
        val failed = mutableSetOf<ExoPlayer>()
        val players = videoPlayers()
        scenario.onActivity {
            players.forEach { player ->
                player.addListener(object : Player.Listener {
                    override fun onPlayerErrorChanged(error: PlaybackException?) {
                        if (error != null) failed += player
                    }
                })
                player.createMessage { _, _ -> throw injectedDecoderError() }.send()
            }
        }
        assertEquals("video cards with a player", 2, players.size)

        waitFor("both video cards hit the decoder error and play again") {
            var playing = false
            scenario.onActivity { playing = failed.size == players.size && players.all { it.playerError == null && it.isPlaying } }
            playing
        }
        assertEveryCardAdvances()
    }

    @Test
    fun cardsPlayOnWhileAnotherScreenSlidesOverThem_adr_0350() {
        showEveryCardPlaying()
        val players = videoPlayers()
        assertEquals("video cards with a player", 2, players.size)
        val interruptions = mutableListOf<String>()
        fun interruptionsSoFar(): List<String> = buildList { scenario.onActivity { addAll(interruptions) } }
        compose.mainClock.autoAdvance = false
        scenario.onActivity { activity ->
            players.forEachIndexed { index, player -> player.addListener(interruptionListener { interruptions += "video $index $it" }) }
            ViewModelProvider(activity)[BACK_STACK_KEY, AppBackStackOwner::class.java].stack.push(AppScreen.Settings())
        }
        compose.mainClock.advanceTimeBy(TheoriaMotion.SCREEN_MS / 3L)

        val slid = compose.onNodeWithTag(cardTag(0)).fetchSemanticsNode().positionInWindow.x
        assertTrue("the feed is part of the way out: $slid", slid < 0f)
        val drawnBefore = drawnFrames(players)
        waitFor("both video cards draw new frames part of the way out", diagnostics = { "$drawnBefore, then ${drawnFrames(players)}; ${interruptionsSoFar()}" }) {
            drawnFrames(players).zip(drawnBefore).all { (now, before) -> now > before }
        }
        assertEquals("cards back on their poster", emptyList<Card>(), cardsOnTheirPoster())
        compose.mainClock.advanceTimeBy(TheoriaMotion.SCREEN_MS / 2L)

        assertEquals("video cards interrupted during the slide", emptyList<String>(), interruptionsSoFar())
        assertEquals("the players in the video cards", players, videoPlayers())
        waitFor("the feed's videos stop once the slide is over", clockStepMillis = FRAME_MS) { interruptionsSoFar().isNotEmpty() }
    }

    private fun videoPlayers(): List<ExoPlayer> = buildList {
        scenario.onActivity { activity ->
            addAll(activity.window.decorView.allViews.filterIsInstance<PlayerView>().mapNotNull { it.player as? ExoPlayer })
        }
    }

    private fun drawnFrames(players: List<ExoPlayer>): List<Int> = buildList {
        scenario.onActivity { players.forEach { add(it.videoDecoderCounters?.apply { ensureUpdated() }?.renderedOutputBufferCount ?: 0) } }
    }

    private fun interruptionListener(record: (String) -> Unit) = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = record("told to play: $playWhenReady")

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_IDLE) record("stopped")
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (reason != Player.DISCONTINUITY_REASON_AUTO_TRANSITION) record("moved from ${oldPosition.positionMs} to ${newPosition.positionMs}")
        }
    }

    private fun injectedDecoderError() = ExoPlaybackException.createForRenderer(
        IOException("injected"), "injected", 0, null, C.FORMAT_HANDLED, null, false,
        PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
    )

    private fun showEveryCardPlaying(open: () -> Unit = { openRecentSearch(RECENT_SEARCH) }) {
        open()
        waitFor("the animated cards and the still card are on screen") {
            (0..STILL_CARD).all { compose.onNodeWithTag(cardTag(it)).isDisplayed() }
        }
        waitFor("every animated card shows its poster while its media is held", diagnostics = { describe(colours()) }) {
            cardsOnTheirPoster() == Card.entries
        }
        server.release()
        waitFor("every animated card replaces its poster", diagnostics = { "still on their poster: ${cardsOnTheirPoster()}" }) {
            cardsOnTheirPoster().isEmpty()
        }
    }

    private fun assertEveryCardAdvances() {
        val frames = FrameStepper(compose)
        val startedAt = SystemClock.uptimeMillis()
        val window = List(SHOTS) { shot ->
            frames.run(SHOT_GAP_MS + shot * SHOT_GAP_DRIFT_MS)
            colours().let { SystemClock.uptimeMillis() - startedAt to it }
        }

        val motionless = Card.entries.filter { card -> window.map { it.second[card.ordinal] }.distinct().size < 2 }
        val readings = window.joinToString("\n") { (atMs, colours) -> "+$atMs ms ${describe(colours)}" }
        assertNotEquals("no animated card changed between screenshots: the app or the capture stood still\n$readings", Card.entries, motionless)
        assertEquals("cards that stayed still while the others played\n$readings", emptyList<Card>(), motionless)
        val stillCard = window.map { it.second[STILL_CARD] }.distinct()
        assertEquals("the still card's readings\n$readings", listOf(List(SAMPLE_POINTS.size) { Color.CYAN }), stillCard)
    }

    private fun cardsOnTheirPoster(): List<Card> = colours().let { colours ->
        Card.entries.filter { card -> colours[card.ordinal].any { it == POSTER } }
    }

    private fun colours(): List<List<Int>> {
        val bounds = (0..STILL_CARD).map { compose.onNodeWithTag(cardTag(it)).fetchSemanticsNode().boundsInWindow }
        val screen = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        return bounds.map { card ->
            SAMPLE_POINTS.map { (x, y) -> screen.getPixel((card.left + card.width * x).toInt(), (card.top + card.width * y).toInt()) }
        }.also { screen.recycle() }
    }

    private fun describe(colours: List<List<Int>>): String =
        colours.withIndex().joinToString { (index, points) -> "${Card.entries.getOrNull(index) ?: "STILL"}=${points.map(Integer::toHexString)}" }

    private fun cardTag(index: Int): String = searchCardTestTag(posts.getValue(SourceKey.PIXIV)[index].id)

    private enum class Card(val file: String, val mime: String) {
        GIF("card.gif", "image/gif"),
        FIRST_VIDEO("first.mp4", "video/mp4"),
        ANIMATED_WEBP("card.webp", "image/webp"),
        SECOND_VIDEO("second.mp4", "video/mp4"),
    }

    private companion object {
        const val RECENT_SEARCH = "journey:autoplay"
        const val POSTER = Color.MAGENTA
        const val GIF_SIZE = 160
        const val GIF_FRAMES = 20
        const val UNTHROTTLED = 1L shl 40
        const val SHOTS = 8
        const val SHOT_GAP_MS = 300L
        const val SHOT_GAP_DRIFT_MS = 30L
        val STILL_CARD = Card.entries.size
        val SAMPLE_POINTS = listOf(0.3f to 0.5f, 0.5f to 0.4f, 0.5f to 0.6f, 0.7f to 0.5f)
    }
}
