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

    @Before fun setMain() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After fun resetMain() = Dispatchers.resetMain()

    @Test fun `a readable file opens Compare over the page that asked, once`() {
        stack.push(AppScreen.Settings(SettingsPage.STATS))
        comparisons.read(stack.current.id) { file(2025) }
        open()
        assertEquals(listOf("entered"), shown)
        assertEquals(AppScreen.Settings(SettingsPage.STATS_COMPARE), stack.current.screen)
        assertEquals(file(2025), comparisons.takeChosen())
        assertNull(comparisons.takeChosen())
        assertNull(comparisons.answer.value)
    }

    @Test fun `an unreadable file says so and moves nothing`() {
        comparisons.read(stack.current.id) { null }
        open()
        assertEquals(listOf("unreadable"), shown)
        assertEquals(AppScreen.Home, stack.current.screen)
    }

    @Test fun `a file read after leaving the page that asked opens nothing`() {
        stack.push(AppScreen.Settings(SettingsPage.STATS))
        val slow = CompletableDeferred<StatsShareFile?>()
        comparisons.read(stack.current.id) { slow.await() }
        stack.pop()
        slow.complete(file(2025))
        open()
        assertEquals(emptyList<String>(), shown)
        assertEquals(AppScreen.Home, stack.current.screen)
        assertNull(comparisons.takeChosen())
    }

    @Test fun `a newer pick replaces one still being read`() {
        val slow = CompletableDeferred<StatsShareFile?>()
        comparisons.read(stack.current.id) { slow.await() }
        comparisons.read(stack.current.id) { file(2026) }
        slow.complete(file(2025))
        open()
        assertEquals(file(2026), comparisons.takeChosen())
    }

    private fun file(year: Int) = StatsShareFile(year = year)

    private fun open() = comparisons.open(checkNotNull(comparisons.answer.value), stack, { shown += "unreadable" }, { shown += "entered" })
}
