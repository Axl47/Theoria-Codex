package com.theoriacodex.app.ui

import com.theoriacodex.app.settings.SettingsPage
import com.theoriacodex.app.statistics.StatsShareFile
import com.theoriacodex.app.ui.backstack.AppBackStack
import com.theoriacodex.app.ui.backstack.AppScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class StatsComparisonsTest {
    private val stack by lazy { AppBackStack() }
    private val comparisons = StatsComparisons()
    private val shown = mutableListOf<String>()
    private var tab = "search"

    @Before fun setMain() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After fun resetMain() = Dispatchers.resetMain()

    @Test fun `a readable file opens Compare over the page that asked, once`() {
        stack.push(AppScreen.Settings(SettingsPage.STATS))
        comparisons.read(place()) { file(2025) }
        open()
        assertEquals(listOf("entered"), shown)
        assertEquals(AppScreen.Settings(SettingsPage.STATS_COMPARE), stack.current.screen)
        assertEquals(file(2025), comparisons.takeChosen())
        assertNull(comparisons.takeChosen())
        assertNull(comparisons.answer.value)
    }

    @Test fun `an unreadable file says so and moves nothing`() {
        comparisons.read(place()) { null }
        open()
        assertEquals(listOf("unreadable"), shown)
        assertEquals(AppScreen.Home, stack.current.screen)
    }

    @Test fun `a file read after leaving the page that asked opens nothing`() {
        stack.push(AppScreen.Settings(SettingsPage.STATS))
        val slow = CompletableDeferred<StatsShareFile?>()
        comparisons.read(place()) { slow.await() }
        stack.pop()
        slow.complete(file(2025))
        open()
        assertEquals(emptyList<String>(), shown)
        assertEquals(AppScreen.Home, stack.current.screen)
        assertNull(comparisons.takeChosen())
    }

    @Test fun `a newer pick replaces one still being read`() {
        val slow = CompletableDeferred<StatsShareFile?>()
        comparisons.read(place()) { slow.await() }
        comparisons.read(place()) { file(2026) }
        slow.complete(file(2025))
        open()
        assertEquals(file(2026), comparisons.takeChosen())
    }

    @Test fun `asking again drops the file still being read, before the new one is picked`() {
        val slow = CompletableDeferred<StatsShareFile?>()
        comparisons.read(place()) { slow.await() }
        comparisons.dropPending()
        slow.complete(file(2025))
        assertNull(comparisons.answer.value)
    }

    @Test fun `a file asked for on one Home tab opens nothing over another`() {
        val slow = CompletableDeferred<StatsShareFile?>()
        comparisons.read(place()) { slow.await() }
        tab = "library"
        slow.complete(file(2025))
        open()
        assertEquals(AppScreen.Home, stack.current.screen)
    }

    private fun place() = placeOf(stack.current, tab)

    private fun file(year: Int) = StatsShareFile(year = year)

    private fun open() = comparisons.open(checkNotNull(comparisons.answer.value), place(), stack, { shown += "unreadable" }, { shown += "entered" })
}
