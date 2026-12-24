package com.theoriacodex.app.ui.host

import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w400dp-h800dp-mdpi")
class NavigationHostRestoreTest {
    @get:Rule val compose = createEmptyComposeRule()

    private lateinit var screens: HostScreens

    @Test fun `recreating the Activity keeps every ViewModel, and finishing it releases each once`() {
        var activity = start(null)
        val (home, settings) = openAndScroll()
        val before = screens.models.toMap()
        activity = activity.recreate()
        val old = screens
        show(activity.get())
        assertEquals(settings, screens.host.currentId)
        assertSame(before[settings], screens.models[settings])
        assertEquals(25, screens.lists.getValue(settings).firstVisibleItemIndex)
        assertEquals(emptyList<String>(), old.cleared + screens.cleared)
        step { screens.host.back() }
        assertSame(before[home], screens.models[home])
        assertEquals(40, screens.lists.getValue(home).firstVisibleItemIndex)
        activity.get().finish()
        activity.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(settings, home).sorted(), (old.cleared + screens.cleared).sorted())
    }

    @Test fun `a replaced screen keeps its saved values through process death`() = replacedThenRestored { screens.host.open(Kind.SETTINGS, it) }

    @Test fun `a replaced Viewer keeps its saved values through process death`() =
        replacedThenRestored { screens.openViewer(if (it) "b" else "a", singleTop = it) }

    private fun replacedThenRestored(open: (singleTop: Boolean) -> Unit) {
        val first = start(null)
        step { open(false) }
        step { open(true) }
        assertEquals(2, screens.host.depth)
        val id = screens.host.currentId
        step { screens.models.getValue(id).saved["note"] = "kept" }
        show(restart(first))
        assertEquals(id, screens.host.currentId)
        assertEquals("kept", screens.models.getValue(id).saved.get<String>("note"))
    }

    private fun restart(first: ActivityController<ComponentActivity>): ComponentActivity {
        val state = Bundle()
        first.pause().stop().saveInstanceState(state)
        val revived = Parcel.obtain().run {
            writeBundle(state)
            setDataPosition(0)
            readBundle(javaClass.classLoader)!!
        }
        return Robolectric.buildActivity(ComponentActivity::class.java).create(revived).start().restoreInstanceState(revived).resume().visible().get()
    }

    @Test fun `after process death the list, scroll positions and saved values come back`() {
        val first = start(null)
        val (home, settings) = openAndScroll()
        val before = screens.models.toMap()
        show(restart(first))
        assertEquals(settings, screens.host.currentId)
        assertEquals(2, screens.host.depth)
        assertNotSame(before[settings], screens.models[settings])
        assertEquals("kept $settings", screens.models.getValue(settings).saved.get<String>("note"))
        assertEquals(25, screens.lists.getValue(settings).firstVisibleItemIndex)
        step { screens.host.back() }
        assertEquals(home, screens.host.currentId)
        assertEquals("kept $home", screens.models.getValue(home).saved.get<String>("note"))
        assertEquals(40, screens.lists.getValue(home).firstVisibleItemIndex)
    }

    private fun openAndScroll(): Pair<String, String> {
        val home = screens.host.currentId
        scroll(home, 40)
        step { screens.host.open(Kind.SETTINGS) }
        val settings = screens.host.currentId
        scroll(settings, 25)
        screens.models.forEach { (id, model) -> model.saved["note"] = "kept $id" }
        return home to settings
    }

    private fun scroll(id: String, index: Int) {
        step { screens.lists.getValue(id).requestScrollToItem(index) }
        assertEquals(index, screens.lists.getValue(id).firstVisibleItemIndex)
    }

    private fun start(state: Bundle?): ActivityController<ComponentActivity> =
        Robolectric.buildActivity(ComponentActivity::class.java).create(state).start().resume().visible().also { show(it.get()) }

    private fun show(activity: ComponentActivity) {
        screens = HostScreens(NavigationTestHost())
        activity.setContent { screens.Show() }
        compose.waitForIdle()
    }

    private fun step(action: () -> Unit) {
        compose.runOnUiThread(action)
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }
}
