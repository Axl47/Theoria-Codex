package com.theoriacodex.app.ui

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.InMemoryReadingPositionRepository
import com.theoriacodex.data.repository.InMemoryRecentsRepository
import com.theoriacodex.data.repository.ReadingPosition
import com.theoriacodex.data.repository.RecentPostSection
import com.theoriacodex.data.repository.ViewerStreamSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class InProgressViewModelTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val recents = InMemoryRecentsRepository()
    private val positions = InMemoryReadingPositionRepository()
    private val post = testPost(mediaCount = 8)

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `hide survives a restart until new progress, and Undo restores without touching progress`() = runTest {
        recents.recordWatchedPost(post, ViewerStreamSource.SEARCH, null, RecentPostSection.WATCHED, 5)
        read(page = 5)
        val first = owner()
        val item = first.items.value.single()

        first.hide(item)
        assertEquals(0, first.items.value.size)
        first.restore(item)
        assertEquals(1, first.items.value.size)

        first.hide(item)
        read(page = 5)
        val restarted = owner()
        assertEquals(0, restarted.items.value.size)
        assertEquals(1, positions.snapshot().size)

        read(page = 4)
        assertEquals(1, restarted.items.value.size)
        read(page = 5)
        assertEquals(1, restarted.items.value.size)
    }

    private suspend fun read(page: Int) =
        positions.record(ReadingPosition(post.id, RecentPostSection.WATCHED, page, System.currentTimeMillis()))

    private fun TestScope.owner() = InProgressViewModel(recents, positions, null, InProgressDismissals(context)).also {
        it.items.launchIn(backgroundScope + UnconfinedTestDispatcher(testScheduler))
    }
}
