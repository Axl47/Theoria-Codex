package com.theoriacodex.app.settings

import com.theoriacodex.sources.credentials.UserApiKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsAccountRefreshTest {
    @Test fun `a Pixiv sign-in that finishes during an older refresh stays connected`() = runTest {
        val accounts = FakeSettingsAccountGateway()
        val owner = settingsOwner(accounts = accounts)
        runCurrent()
        val olderRefresh = CompletableDeferred<Unit>()
        accounts.heldSnapshot = olderRefresh
        owner.onAction(SettingsAction.SettingsEntered)
        runCurrent()

        accounts.heldSnapshot = null
        accounts.pixivConnected = true
        owner.onAction(SettingsAction.PixivCallbackCompleted(null))
        runCurrent()
        olderRefresh.complete(Unit)
        runCurrent()

        assertTrue(owner.state.value.accounts.pixivConnected)
        assertEquals("Connected", owner.state.value.accounts.pixivStatusLabel)
    }

    @Test fun `a failed Pixiv sign-in stays on screen through a refresh, until a new connect, a disconnect or a connected account`() = runTest {
        val accounts = FakeSettingsAccountGateway()
        val owner = settingsOwner(accounts = accounts)
        runCurrent()

        owner.onAction(SettingsAction.PixivCallbackCompleted("session not started"))
        owner.onAction(SettingsAction.SettingsEntered)
        runCurrent()
        assertEquals("Connection failed: session not started", owner.state.value.accounts.pixivStatusLabel)

        owner.onAction(SettingsAction.ConnectPixiv)
        owner.onAction(SettingsAction.SettingsEntered)
        runCurrent()
        assertEquals("Not connected", owner.state.value.accounts.pixivStatusLabel)

        owner.onAction(SettingsAction.PixivCallbackCompleted("session not started"))
        runCurrent()
        owner.onAction(SettingsAction.DisconnectPixiv)
        runCurrent()
        assertEquals("Not connected", owner.state.value.accounts.pixivStatusLabel)

        accounts.pixivConnected = true
        owner.onAction(SettingsAction.PixivCallbackCompleted("code already used"))
        runCurrent()
        assertEquals("Connected", owner.state.value.accounts.pixivStatusLabel)
        accounts.pixivConnected = false
        owner.onAction(SettingsAction.SettingsEntered)
        runCurrent()
        assertEquals("Not connected", owner.state.value.accounts.pixivStatusLabel)
    }

    @Test fun `a saved sign-in callback keeps Connect disabled until it is answered (ADR 0194)`() = runTest {
        val owner = settingsOwner(accounts = FakeSettingsAccountGateway())
        runCurrent()

        owner.onAction(SettingsAction.PixivSignInPending(true))
        owner.onAction(SettingsAction.SettingsEntered)
        runCurrent()
        assertEquals("Awaiting authorization callback...", owner.state.value.accounts.pixivStatusText)
        assertFalse(owner.state.value.accounts.pixivConnectEnabled)

        owner.onAction(SettingsAction.PixivSignInPending(false))
        owner.onAction(SettingsAction.PixivCallbackCompleted("session not started"))
        runCurrent()
        assertEquals("Connection failed: session not started", owner.state.value.accounts.pixivStatusText)
        assertTrue(owner.state.value.accounts.pixivConnectEnabled)
    }

    @Test fun `a saved key stays configured when an older refresh finishes after the save`() = runTest {
        val accounts = FakeSettingsAccountGateway()
        val owner = settingsOwner(accounts = accounts)
        runCurrent()
        val olderRefresh = CompletableDeferred<Unit>()
        accounts.heldSnapshot = olderRefresh
        owner.onAction(SettingsAction.SettingsEntered)
        runCurrent()

        accounts.heldSnapshot = null
        owner.onAction(SettingsAction.SetGelbooruUserId("42"))
        owner.onAction(SettingsAction.SetGelbooruApiKey("key"))
        owner.onAction(SettingsAction.SaveGelbooruCredentials)
        runCurrent()
        olderRefresh.complete(Unit)
        runCurrent()

        assertEquals(UserApiKey("42", "key"), accounts.savedGelbooru)
        assertTrue(owner.state.value.accounts.gelbooruConfigured)
        assertEquals("Configured", owner.state.value.accounts.gelbooruStatusLabel)
    }
}
