package com.theoriacodex.app.appshell

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppShellViewModelTest {
    @Test
    fun `incoming handoff is retained and only current value is consumed`() {
        val handle = SavedStateHandle()
        val owner = AppShellViewModel(handle)
        owner.onAction(AppShellAction.AcceptIncomingUri("content://first", false, true))
        val first = requireNotNull(owner.state.value.pendingIncomingUri)
        owner.onAction(AppShellAction.AcceptIncomingUri("https://example.test/post", false, false))
        val current = requireNotNull(owner.state.value.pendingIncomingUri)

        owner.onAction(AppShellAction.ConsumeIncomingUri(first))
        assertEquals(current, owner.state.value.pendingIncomingUri)

        owner.onAction(AppShellAction.ConsumeIncomingUri(current))
        assertNull(owner.state.value.pendingIncomingUri)
        assertNull(AppShellViewModel(handle).state.value.pendingIncomingUri)
    }
}
