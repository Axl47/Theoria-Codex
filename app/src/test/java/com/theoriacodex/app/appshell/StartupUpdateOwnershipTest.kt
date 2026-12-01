package com.theoriacodex.app.appshell

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.update.PendingPostInstallChangelog
import com.theoriacodex.app.update.RemoteUpdate
import com.theoriacodex.app.update.StartupUpdateOperations
import com.theoriacodex.app.update.StartupUpdateOutcome
import com.theoriacodex.app.update.StartupUpdateState
import com.theoriacodex.app.update.UpdateStateSnapshot
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class StartupUpdateOwnershipTest {
    @Test fun `repeated UI attachment retains one check and one installation until installer return`() = runTest {
        val gateway = Gateway()
        val owner = AppShellViewModel(SavedStateHandle(), this)
        repeat(2) { owner.beginStartup(gateway, 10, true) }
        runCurrent()
        assertEquals(1, gateway.checks)
        gateway.checked.complete(Unit)
        runCurrent()
        assertEquals(gateway.remote, owner.state.value.startup.choice)
        owner.chooseUpdate(StartupUpdateChoice.INSTALL)
        owner.chooseUpdate(StartupUpdateChoice.INSTALL)
        runCurrent()
        repeat(2) { owner.beginStartup(gateway, 10, true) }
        assertEquals(1, gateway.installs)
        assertTrue(owner.state.value.startup.actionLocked)
        gateway.installed.complete(Unit)
        runCurrent()
        assertTrue(owner.state.first().startup.awaitingInstallerReturn)
        owner.onInstallerReturn(11)
        runCurrent()
        assertClosed(owner)
        assertEquals(1, gateway.checks)
        assertEquals(1, gateway.installs)
    }

    @Test fun `installed release notes show before the update check answers and take its refreshed history`() = runTest {
        val pending = PendingPostInstallChangelog(releaseId = 1, fromVersionCode = 9, versionCode = 10, tagName = "v0.1.0")
        val gateway = Gateway().apply { snapshot = UpdateStateSnapshot(pendingPostInstallChangelog = pending) }
        val owner = AppShellViewModel(SavedStateHandle(), this)

        owner.beginStartup(gateway, 10, true)
        runCurrent()

        assertEquals(1, gateway.checks)
        assertEquals(pending, owner.state.value.postInstallChangelog)
        assertEquals(listOf(10), owner.state.value.postInstallReleaseHistory.map { it.versionCode })
        val refreshed = RemoteUpdate(releaseId = 1, versionCode = 10, changelogMarkdown = "## Fixed\n- refreshed")
        gateway.history = listOf(refreshed)
        gateway.checked.complete(Unit)
        runCurrent()
        assertEquals(listOf(refreshed.changelogMarkdown), owner.state.value.postInstallReleaseHistory.map { it.changelogMarkdown })
    }

    @Test fun `an installer return inside the running app finishes or keeps waiting by installed version (ADR 0236)`() = runTest {
        val owner = AppShellViewModel(SavedStateHandle(), this)
        val gateway = Gateway().apply { checked.complete(Unit); installed.complete(Unit) }
        owner.beginStartup(gateway, 10, true)
        runCurrent()
        owner.chooseUpdate(StartupUpdateChoice.INSTALL)
        runCurrent()
        owner.onInstallerReturn(10)
        runCurrent()
        assertTrue(owner.state.value.startup.awaitingInstallerReturn)
        assertTrue(owner.state.value.startup.actionLocked)
        owner.onInstallerReturn(11)
        runCurrent()
        assertClosed(owner)
    }

    @Test fun `skip and postpone decisions commit before the prompt closes`() = runTest {
        for (choice in listOf(StartupUpdateChoice.SKIP, StartupUpdateChoice.REMIND_LATER)) {
            val gateway = Gateway().apply { checked.complete(Unit) }
            val owner = AppShellViewModel(SavedStateHandle(), this)
            owner.beginStartup(gateway, 10, true)
            runCurrent()
            owner.chooseUpdate(choice)
            assertEquals(gateway.remote, owner.state.value.startup.choice)
            runCurrent()
            assertEquals(listOf(choice), gateway.choices)
            assertClosed(owner)
            assertEquals(0, gateway.installs)
        }
    }

    @Test fun `a failed background check stays silent and does not repeat (ADR 0236)`() = runTest {
        val gateway = Gateway().apply { checked.complete(Unit); failure = true }
        val owner = AppShellViewModel(SavedStateHandle(), this)
        val effects = collectEffects(owner)
        owner.beginStartup(gateway, 10, true)
        runCurrent()
        assertTrue(owner.state.value.startup.updateState is StartupUpdateState.Failed)
        assertClosed(owner)
        owner.beginStartup(gateway, 10, true)
        runCurrent()
        assertEquals(1, gateway.checks)
        assertTrue(effects.isEmpty())
    }

    @Test fun `a failure after the user chose to install tells them at once and closes the update (ADR 0236)`() = runTest {
        val gateway = Gateway().apply { checked.complete(Unit); installed.complete(Unit); installError = "Could not download update APK" }
        val owner = AppShellViewModel(SavedStateHandle(), this)
        val effects = collectEffects(owner)
        owner.beginStartup(gateway, 10, true)
        runCurrent()
        owner.chooseUpdate(StartupUpdateChoice.INSTALL)
        runCurrent()
        assertEquals(listOf(AppShellEffect.UpdateFailed("Could not download update APK")), effects)
        assertClosed(owner)
    }

    @Test fun `an install permission screen that cannot open tells them at once and closes the update (ADR 0236)`() = runTest {
        val gateway = Gateway().apply { checked.complete(Unit); installed.complete(Unit); needsPermission = true }
        val owner = AppShellViewModel(SavedStateHandle(), this)
        val effects = collectEffects(owner)
        owner.beginStartup(gateway, 10, true)
        runCurrent()
        owner.chooseUpdate(StartupUpdateChoice.INSTALL)
        runCurrent()
        assertTrue(owner.state.value.startup.awaitingUnknownSources)
        owner.unknownSourcesSettingsUnavailable()
        assertEquals(AppShellEffect.UpdateFailed("Could not open install permission settings"), effects.last())
        assertClosed(owner)
    }

    @Test fun `continuing with the current version during a download stops it and closes the update (ADR 0236)`() = runTest {
        val gateway = Gateway().apply { checked.complete(Unit) }
        val owner = AppShellViewModel(SavedStateHandle(), this)
        owner.beginStartup(gateway, 10, true)
        runCurrent()
        owner.chooseUpdate(StartupUpdateChoice.INSTALL)
        runCurrent()
        assertEquals(StartupUpdateState.Downloading(null), owner.state.value.startup.updateState)
        owner.continueCurrentVersion()
        runCurrent()
        assertTrue(gateway.installCancelled)
        assertClosed(owner)
    }

    @Test fun `a visit that arrives with a link or notification never gets the automatic prompt (ADR 0236)`() = runTest {
        val linked = Gateway()
        val linkedOwner = AppShellViewModel(SavedStateHandle(), this)
        linkedOwner.beginStartup(linked, 10, true)
        runCurrent()
        linkedOwner.onAction(AppShellAction.AcceptIncomingUri("https://example.test/post", false, false))
        linked.checked.complete(Unit)
        runCurrent()
        assertClosed(linkedOwner)
        assertTrue(linked.choices.isEmpty())

        val prompted = Gateway().apply { checked.complete(Unit) }
        val promptedOwner = AppShellViewModel(SavedStateHandle(), this)
        promptedOwner.beginStartup(prompted, 10, true)
        runCurrent()
        assertEquals(prompted.remote, promptedOwner.state.value.startup.choice)
        promptedOwner.onAction(AppShellAction.ExternalEntry)
        assertClosed(promptedOwner)
        assertTrue(prompted.choices.isEmpty())
    }

    @Test fun `an external entry never interrupts an install the user started (ADR 0236)`() = runTest {
        val gateway = Gateway().apply { checked.complete(Unit) }
        val owner = AppShellViewModel(SavedStateHandle(), this)
        owner.beginStartup(gateway, 10, true)
        runCurrent()
        owner.chooseUpdate(StartupUpdateChoice.INSTALL)
        runCurrent()
        owner.onAction(AppShellAction.ExternalEntry)
        assertTrue(owner.state.value.startup.actionLocked)
        gateway.installed.complete(Unit)
        runCurrent()
        assertTrue(owner.state.value.startup.awaitingInstallerReturn)
        assertFalse(gateway.installCancelled)
    }

    @Test fun `a visit restored after process death checks again only after an install`() = runTest {
        val handle = SavedStateHandle()
        val first = Gateway().apply { checked.complete(Unit) }
        AppShellViewModel(handle, this).beginStartup(first, 10, true)
        runCurrent()
        val restored = Gateway().apply { checked.complete(Unit) }
        val owner = AppShellViewModel(handle, this)
        owner.beginStartup(restored, 10, true)
        runCurrent()
        assertEquals(0, restored.checks)
        assertClosed(owner)
        val updated = Gateway().apply { checked.complete(Unit) }
        AppShellViewModel(handle, this).beginStartup(updated, 11, true)
        runCurrent()
        assertEquals(1, updated.checks)
    }

    private fun assertClosed(owner: AppShellViewModel) {
        val startup = owner.state.value.startup
        assertNull(startup.choice)
        assertNull(startup.pendingInstall)
        assertFalse(startup.actionLocked)
        assertFalse(startup.awaitingInstallerReturn)
    }

    private fun TestScope.collectEffects(owner: AppShellViewModel): List<AppShellEffect> {
        val effects = mutableListOf<AppShellEffect>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { owner.effects.collect { effects += it } }
        return effects
    }

    private class Gateway : StartupUpdateOperations {
        val checked = CompletableDeferred<Unit>()
        val installed = CompletableDeferred<Unit>()
        val choices = mutableListOf<StartupUpdateChoice>()
        val remote = RemoteUpdate(1, "v0.1.1", 11, "abcdef0", "https://example.test/app.apk", 10)
        var checks = 0
        var installs = 0
        var failure = false
        var installError: String? = null
        var installCancelled = false
        var needsPermission = false
        override suspend fun checkForEligibleUpdate(onState: (StartupUpdateState) -> Unit): Result<RemoteUpdate?> {
            checks++
            checked.await()
            if (failure) error("controlled failure")
            return Result.success(remote)
        }
        override suspend fun installUpdate(remote: RemoteUpdate, onState: (StartupUpdateState) -> Unit): StartupUpdateOutcome {
            installs++
            try {
                installed.await()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                installCancelled = true
                throw cancelled
            }
            onState(StartupUpdateState.Downloading(0.5f))
            if (needsPermission) return StartupUpdateOutcome.AwaitingUnknownSources(remote, File("app.apk"))
            return installError?.let(StartupUpdateOutcome::ContinueToAppWithError)
                ?: StartupUpdateOutcome.InstallerLaunched(remote, File("app.apk"))
        }
        override suspend fun retryPendingInstall(remote: RemoteUpdate, onState: (StartupUpdateState) -> Unit) =
            StartupUpdateOutcome.InstallerLaunched(remote, File("app.apk"))
        override suspend fun onUserChoseYes(remote: RemoteUpdate) { choices += StartupUpdateChoice.INSTALL }
        override suspend fun onUserChoseNo(remote: RemoteUpdate) { choices += StartupUpdateChoice.SKIP }
        override suspend fun onUserChoseRemindLater(remote: RemoteUpdate, nowEpochMs: Long?) { choices += StartupUpdateChoice.REMIND_LATER }
        var snapshot = UpdateStateSnapshot()
        override suspend fun pendingSnapshot() = snapshot
        override suspend fun dismissPostInstallChangelog() = Unit
        var history: List<RemoteUpdate>? = null
        override suspend fun releaseHistory() = history ?: listOf(remote)
    }
}
