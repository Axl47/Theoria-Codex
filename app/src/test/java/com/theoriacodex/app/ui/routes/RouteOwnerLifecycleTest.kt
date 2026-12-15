package com.theoriacodex.app.ui.routes

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.theoriacodex.app.viewer.ViewerViewModel
import com.theoriacodex.app.viewer.testViewerOwner
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class RouteOwnerLifecycleTest {
    @Test
    fun `an old owner's clear cannot empty a slot holding its replacement`() {
        val first = RecordingViewModel()
        val second = RecordingViewModel()
        val slot = RouteOwnerSlot<RecordingViewModel>()

        slot.publish(first)
        slot.publish(second)
        clearViewModel(first)

        assertSame(second, slot.current)

        clearViewModel(second)

        assertNull(slot.current)
    }

    @Test
    fun `republishing one owner keeps one closeable on it, and several slots each empty on its clear`() {
        val viewModel = RecordingViewModel()
        val shellSlot = RouteOwnerSlot<RecordingViewModel>()
        val recreatedShellSlot = RouteOwnerSlot<RecordingViewModel>()

        shellSlot.publish(viewModel)
        val signal = viewModel.getCloseable<AutoCloseable>("route-owner-cleared")
        repeat(2) { shellSlot.publish(viewModel) }
        recreatedShellSlot.publish(viewModel)
        assertSame(signal, viewModel.getCloseable<AutoCloseable>("route-owner-cleared"))

        clearViewModel(viewModel)

        assertNull(shellSlot.current)
        assertNull(recreatedShellSlot.current)
    }

    @Test
    fun `an owner cleared before publication leaves the slot empty`() {
        val viewModel = RecordingViewModel()
        clearViewModel(viewModel)
        val slot = RouteOwnerSlot<RecordingViewModel>()

        slot.publish(viewModel)

        assertNull(slot.current)
    }

    @Test
    fun `a cleared slot ignores its former owner's later clear`() {
        val viewModel = RecordingViewModel()
        val slot = RouteOwnerSlot<RecordingViewModel>()
        slot.publish(viewModel)
        slot.clear()
        val replacement = RecordingViewModel()
        slot.publish(replacement)

        clearViewModel(viewModel)

        assertSame(replacement, slot.current)
    }

    @Test
    fun `the shell's Viewer slot empties when the Viewer's owner is cleared`() {
        val owner = testViewerOwner(SavedStateHandle(), scopeOverride = TestScope())
        val slot = RouteOwnerSlot<ViewerViewModel>().apply { publish(owner) }

        assertSame(owner, slot.current)

        clearViewModel(owner)

        assertNull(slot.current)
    }

    @Test
    fun `search resume observer delivers immediately when attached already resumed`() {
        var resumeCount = 0
        val observer = SearchRouteResumeObserver { resumeCount += 1 }

        observer.synchronize(Lifecycle.State.RESUMED)
        observer.onLifecycleEvent(Lifecycle.Event.ON_RESUME)

        assertEquals(1, resumeCount)
    }

    @Test
    fun `search resume observer delivers once in each resume period`() {
        var resumeCount = 0
        val observer = SearchRouteResumeObserver { resumeCount += 1 }

        observer.synchronize(Lifecycle.State.STARTED)
        observer.onLifecycleEvent(Lifecycle.Event.ON_RESUME)
        observer.onLifecycleEvent(Lifecycle.Event.ON_RESUME)
        observer.onLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        observer.onLifecycleEvent(Lifecycle.Event.ON_RESUME)

        assertEquals(2, resumeCount)
    }

    private inline fun <reified T : ViewModel> clearViewModel(viewModel: T) {
        val store = ViewModelStore()
        ViewModelProvider(store, viewModelFactory { initializer { viewModel } })[T::class.java]
        store.clear()
    }

    private class RecordingViewModel : ViewModel()
}
