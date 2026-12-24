package com.theoriacodex.app.ui.host

import com.theoriacodex.app.ui.motion.TheoriaMotion
import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.os.Looper
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedDispatcher
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.width
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.applock.APP_LOCK_GRACE_MS
import com.theoriacodex.app.applock.AppLockGate
import com.theoriacodex.app.applock.AppLockViewModel
import com.theoriacodex.app.testing.SteppedDispatcher
import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w400dp-h800dp-mdpi")
class NavigationHostTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val host = NavigationTestHost()
    private val screens = HostScreens(host)
    private val io = SteppedDispatcher()
    private lateinit var lock: AppLockViewModel

    @Test fun `lock keeps every screen, its state and its scroll position (ADR 0350)`() {
        showLocked()
        val home = host.currentId
        scroll(home, 40)
        step { host.open(Kind.SETTINGS) }
        val settings = host.currentId
        scroll(settings, 25)
        val before = screens.models.toMap()
        lock()
        assertEquals(emptySet<String>(), screens.drawn)
        unlock()
        assertEquals(settings, host.currentId)
        assertSame(before[settings], screens.models[settings])
        assertEquals(25, screens.lists.getValue(settings).firstVisibleItemIndex)
        step { host.back() }
        assertEquals(listOf(settings), screens.cleared)
        assertSame(before[home], screens.models[home])
        assertEquals(40, screens.lists.getValue(home).firstVisibleItemIndex)
    }

    @Test fun `going back and locking in one frame still releases the closed screen (ADR 0350)`() {
        showLocked()
        step { host.open(Kind.SETTINGS) }
        val settings = host.currentId
        compose.runOnIdle {
            host.back()
            lockNow()
        }
        compose.waitForIdle()
        unlock()
        assertEquals(listOf(settings), screens.cleared)
        assertEquals(1, host.depth)
    }

    @Test fun `locking during a closing hold ends at the screen underneath`() {
        showLocked()
        step { screens.openViewer("a") }
        val viewer = host.currentId
        compose.mainClock.autoAdvance = false
        pressBack()
        compose.mainClock.advanceTimeBy(200)
        assertEquals(1, host.depth)
        compose.runOnUiThread { lockNow() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        unlock()
        assertEquals(1, host.depth)
        assertTrue(viewer !in screens.drawn)
        step { pressBack() }
        assertEquals(1, host.depth)
    }

    @Test fun `a Viewer closed after an unlock still knows its card`() {
        showLocked()
        step { screens.openViewer("a") }
        lock()
        unlock()
        compose.mainClock.autoAdvance = false
        pressBack()
        compose.mainClock.advanceTimeBy(100)
        assertEquals("a", screens.viewerReturn.request?.postId?.sourcePostId)
        assertEquals("feed", screens.viewerReturn.request?.gridId)
    }

    @Test fun `the closing hold keeps the Viewer drawn, then releases it`() = holds { pressBack() }

    @Test fun `the closing hold is as long after a completed gesture`() = holds {
        gesture(0.2f, 0.6f)
        pressBack()
    }

    private fun holds(close: () -> Unit) {
        show()
        step { screens.openViewer("a") }
        val viewer = host.currentId
        compose.mainClock.autoAdvance = false
        close()
        compose.mainClock.advanceTimeBy(100)
        assertEquals(1, host.depth)
        val clearedDuringHold = mutableListOf<Boolean>()
        var held = 100L
        while (viewer in screens.drawn && held < 3_000) {
            clearedDuringHold += viewer in screens.cleared
            compose.mainClock.advanceTimeByFrame()
            shadowOf(Looper.getMainLooper()).idle()
            held += 16
        }
        assertTrue("The Viewer was held $held ms", held in 650..900)
        assertTrue(clearedDuringHold.none { it })
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(1, screens.cleared.count { it == viewer })
    }

    @Test fun `two quick Backs mean two steps`() {
        show()
        step { host.open(Kind.SETTINGS) }
        step { screens.openViewer("a") }
        assertEquals(3, host.depth)
        compose.mainClock.autoAdvance = false
        pressBack()
        compose.mainClock.advanceTimeByFrame()
        pressBack()
        compose.mainClock.advanceTimeBy(200)
        assertEquals(2, host.depth)
        compose.mainClock.autoAdvance = true
        repeat(3) {
            compose.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(1, host.depth)
    }

    @Test fun `a screen on its way out takes no touches (ADR 0350)`() {
        show()
        step { host.open(Kind.SETTINGS) }
        val settings = host.currentId
        dragUp(settings)
        compose.waitForIdle()
        val left = screens.lists.getValue(settings).firstVisibleItemIndex
        assertTrue(left > 0)
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread(host::back)
        compose.mainClock.advanceTimeBy(100)
        dragUp(settings)
        assertEquals(left, screens.lists.getValue(settings).firstVisibleItemIndex)
        assertTrue(settings in screens.drawn)
    }

    @Test fun `a cancelled gesture pops nothing, on a screen, a Viewer and a Codex`() {
        show()
        listOf(Kind.SETTINGS, Kind.VIEWER, Kind.CODEX).forEach { kind ->
            step { if (kind == Kind.VIEWER) screens.openViewer("a") else host.open(kind) }
            val top = host.currentId
            compose.mainClock.autoAdvance = false
            gesture(0.2f, 0.6f)
            compose.waitForIdle()
            val previewed = screens.drawn.size > 1
            assertEquals("$kind", kind == Kind.SETTINGS, previewed)
            compose.runOnUiThread { compose.activity.onBackPressedDispatcher.dispatchOnBackCancelled() }
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            assertEquals(top, host.currentId)
            assertEquals(setOf(top), screens.drawn)
            step { host.back() }
        }
        assertEquals(1, host.depth)
        assertEquals(3, screens.cleared.size)
    }

    @Test fun `opening another Viewer during the hold keeps the new one`() {
        show()
        step { screens.openViewer("a") }
        val first = host.currentId
        compose.mainClock.autoAdvance = false
        pressBack()
        compose.mainClock.advanceTimeBy(300)
        compose.runOnUiThread { screens.openViewer("b") }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        assertEquals(2, host.depth)
        assertEquals("b", screens.shownPost(host.currentId))
        assertEquals(setOf(host.currentId), screens.drawn)
        assertTrue(first in screens.cleared)
    }

    @Test fun `a screen opened during a gesture stays, whether the gesture is cancelled or completed (ADR 0350)`() {
        show()
        listOf(Kind.SETTINGS, Kind.CODEX, Kind.VIEWER).forEach { from ->
            listOf(true to true, false to true, false to false).forEach { (gestureDrawn, openedDrawn) ->
                openedDuringGesture(from, gestureDrawn, openedDrawn) { dispatchOnBackCancelled() }
                openedDuringGesture(from, gestureDrawn, openedDrawn) { onBackPressed() }
            }
        }
    }

    @Test fun `a second Back before a closed Codex redraws closes the screen under it (ADR 0350)`() {
        show()
        step { host.open(Kind.SEARCH) }
        step { host.open(Kind.CODEX) }
        step { repeat(2) { compose.activity.onBackPressedDispatcher.onBackPressed() } }
        assertEquals(1 to Kind.HOME, host.depth to host.currentKind)
    }

    private fun openedDuringGesture(from: Kind, gestureDrawn: Boolean, openedDrawn: Boolean, end: OnBackPressedDispatcher.() -> Unit) {
        step { if (from == Kind.VIEWER) screens.openViewer("a") else host.open(from) }
        val below = host.currentId
        val timing = "$from, gesture drawn: $gestureDrawn, opened screen drawn: $openedDrawn"
        compose.mainClock.autoAdvance = false
        if (gestureDrawn) {
            gesture(0.2f, 0.5f)
            compose.waitForIdle()
            assertEquals(if (from == Kind.SETTINGS) 2 else 1, screens.drawn.size)
        }
        compose.runOnUiThread {
            if (!gestureDrawn) compose.activity.onBackPressedDispatcher.dispatchOnBackStarted(BackEventCompat(0f, 400f, 0f, BackEventCompat.EDGE_LEFT))
            host.open(Kind.CREATOR)
        }
        if (openedDrawn) {
            Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeBy(50)
        }
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.end() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(timing, 3 to Kind.CREATOR, host.depth to host.currentKind)
        assertEquals(setOf(host.currentId), screens.drawn)
        step { host.back() }
        assertEquals(timing, below, host.currentId)
        step { host.back() }
    }

    @Test fun `a completed gesture closes a screen once and keeps the one underneath`() {
        show()
        val home = host.currentId
        scroll(home, 40)
        step { host.open(Kind.SETTINGS) }
        val settings = host.currentId
        compose.mainClock.autoAdvance = false
        gesture(0.2f, 0.6f)
        pressBack()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(home, host.currentId)
        assertEquals(listOf(settings), screens.cleared)
        assertEquals(setOf(home), screens.drawn)
        assertEquals(40, screens.lists.getValue(home).firstVisibleItemIndex)
    }

    @Test fun `stacked Viewers keep their own post and card`() {
        show()
        val opened = listOf("a", "b", "c").map { post ->
            step { screens.openViewer(post, grid = "grid-$post") }
            host.currentId to post
        }
        assertEquals(3, opened.map { screens.viewers[it.first] }.toSet().size)
        opened.reversed().forEach { (id, post) ->
            assertEquals(id, host.currentId)
            assertEquals(post, screens.shownPost(id))
            compose.mainClock.autoAdvance = false
            pressBack()
            compose.mainClock.advanceTimeBy(100)
            assertEquals("grid-$post", screens.viewerReturn.request?.gridId)
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
        }
        assertEquals(1, host.depth)
        assertEquals(opened.map { it.first }.reversed(), screens.cleared)
    }

    @Test fun `a Viewer replaced in place shows the new post (ADR 0350)`() {
        show()
        step { screens.openViewer("a") }
        val id = host.currentId
        val model = screens.models[id]
        step { screens.openViewer("b", singleTop = true) }
        assertEquals(id, host.currentId)
        assertEquals(2, host.depth)
        assertEquals("b", screens.shownPost(id))
        assertSame(model, screens.models[id])
        assertEquals(null, screens.retention.session.value)
    }

    @Test fun `a screen replaced in place keeps its scroll position`() {
        show()
        step { host.open(Kind.SETTINGS) }
        val id = host.currentId
        scroll(id, 25)
        step { host.open(Kind.SETTINGS, singleTop = true) }
        assertEquals(id, host.currentId)
        assertEquals(25, screens.lists.getValue(id).firstVisibleItemIndex)
    }

    @Test fun `a Viewer replaced again before the first replacement settles, it shows the last post`() {
        show()
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { screens.openViewer("a") }
        compose.mainClock.advanceTimeBy(32)
        compose.runOnUiThread { screens.openViewer("b", singleTop = true) }
        compose.mainClock.advanceTimeBy(32)
        compose.runOnUiThread { screens.openViewer("c", singleTop = true) }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(2, host.depth)
        assertEquals("c", screens.shownPost(host.currentId))
    }

    @Test fun `the Codex grows out of its tile and shrinks back`() {
        show()
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { host.open(Kind.CODEX) }
        val opening = widths("codex")
        compose.runOnUiThread { host.back() }
        val closing = widths("codex")
        assertTrue("$opening", opening.any { it in 120..380 } && opening.last() == 400)
        assertTrue("$closing", closing.any { it in 120..380 })
    }

    @Test fun `a covered Viewer stops at once, and Home wakes only while a gesture previews it (ADR 0350)`() {
        show()
        val home = host.currentId
        listOf(Kind.CREATOR, Kind.VIEWER, Kind.SEARCH).forEach { cover ->
            step { screens.openViewer("a") }
            val stopped = framesUntilStopped(Kind.VIEWER) { if (cover == Kind.VIEWER) screens.openViewer("b") else host.open(cover) }
            assertTrue("Viewer under $cover: $stopped", stopped <= 1)
            step { host.back() }
            step { host.back() }
        }
        step { host.open(Kind.SETTINGS) }
        compose.mainClock.autoAdvance = false
        screens.events.clear()
        gesture(0.2f, 0.6f)
        compose.waitForIdle()
        assertTrue("${screens.events}", "HOME ON_START" in screens.events)
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.dispatchOnBackCancelled() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(setOf(host.currentId), screens.drawn)
        assertFalse(screens.lifecycles.getValue(home).currentState.isAtLeast(Lifecycle.State.STARTED))
    }

    @Test fun `Home plays on until the screen sliding over it has arrived, and stops at once under a Viewer (ADR 0350)`() {
        show()
        listOf(Kind.CREATOR, Kind.CODEX).forEach { cover ->
            val stopped = framesUntilStopped(Kind.HOME) { host.open(cover) }
            assertTrue("Home under $cover: $stopped", stopped >= TheoriaMotion.SCREEN_MS / FRAME_MS)
            step { host.back() }
        }
        val underViewer = framesUntilStopped(Kind.HOME) { screens.openViewer("a") }
        assertTrue("Home under the Viewer: $underViewer", underViewer <= 1)
    }

    @Test fun `Back while a screen slides in closes that screen, whatever it covers (ADR 0350)`() {
        show()
        listOf(Kind.SETTINGS, Kind.CODEX).forEach { under ->
            step { host.open(under) }
            compose.mainClock.autoAdvance = false
            compose.runOnUiThread { host.open(Kind.CREATOR) }
            Snapshot.sendApplyNotifications()
            repeat(TheoriaMotion.SCREEN_MS / FRAME_MS / 2) { compose.mainClock.advanceTimeByFrame() }
            assertEquals("still sliding over $under", 2, screens.drawn.size)
            pressBack()
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            assertEquals("Back during the slide over $under", under, host.currentKind)
            step { host.back() }
        }
    }

    private fun framesUntilStopped(kind: Kind, open: () -> Unit): Int {
        compose.mainClock.autoAdvance = false
        screens.events.clear()
        compose.runOnUiThread(open)
        Snapshot.sendApplyNotifications()
        val frames = mutableListOf<String>()
        repeat(40) { frame ->
            compose.mainClock.advanceTimeByFrame()
            shadowOf(Looper.getMainLooper()).idle()
            if (screens.events.isNotEmpty()) frames += "f$frame ${screens.events}"
            screens.events.clear()
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        return checkNotNull(frames.firstOrNull { "$kind ON_STOP" in it }) { "$frames" }.substringAfter('f').substringBefore(' ').toInt()
    }

    private fun widths(tag: String): List<Int> = (0 until 40).mapNotNull {
        compose.mainClock.advanceTimeByFrame()
        runCatching { compose.onNodeWithTag(tag).getBoundsInRoot().width.value.toInt() }.getOrNull()
    }

    private fun gesture(vararg progress: Float) {
        val dispatcher = compose.activity.onBackPressedDispatcher
        compose.runOnIdle { dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 400f, 0f, BackEventCompat.EDGE_LEFT)) }
        compose.mainClock.advanceTimeBy(32)
        progress.forEach {
            compose.runOnIdle { dispatcher.dispatchOnBackProgressed(BackEventCompat(it * 400f, 400f, it, BackEventCompat.EDGE_LEFT)) }
            compose.mainClock.advanceTimeBy(48)
        }
    }

    private fun dragUp(id: String) = compose.onNodeWithTag("list-$id").performTouchInput {
        down(Offset(10f, height * 0.8f))
        repeat(10) { moveBy(Offset(0f, -height * 0.05f), 4) }
        up()
    }

    private fun pressBack() = compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }

    private fun step(action: () -> Unit) {
        compose.runOnUiThread(action)
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    private fun scroll(id: String, index: Int) {
        step { screens.lists.getValue(id).requestScrollToItem(index) }
        assertEquals(index, screens.lists.getValue(id).firstVisibleItemIndex)
    }

    private fun show() {
        compose.setContent { screens.Show() }
        compose.waitForIdle()
    }

    private fun showLocked() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        app.getSharedPreferences("app_lock", Context.MODE_PRIVATE).edit(commit = true) { putBoolean("enabled", true) }
        lock = AppLockViewModel(app, io)
        compose.setContent { AppLockGate(lock) { screens.Show() } }
        io.drain()
        shadowOf(Looper.getMainLooper()).idle()
        unlock()
    }

    private fun lockNow() {
        lock.session.onPause(0)
        lock.session.onResume(APP_LOCK_GRACE_MS + 1)
    }

    private fun lock() = step { lockNow() }

    private fun unlock() = step { lock.session.unlock() }
}

private const val FRAME_MS = 16
