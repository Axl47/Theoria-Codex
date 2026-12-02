package com.theoriacodex.app.appshell

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.update.ApkTransport
import com.theoriacodex.app.update.AppUpdater
import com.theoriacodex.app.update.ReleaseFeedPhase
import com.theoriacodex.app.update.ReleaseFeedResponse
import com.theoriacodex.app.update.UpdateHarness
import com.theoriacodex.app.update.UpdateState
import com.theoriacodex.app.update.apkBytes
import com.theoriacodex.app.update.installationNotes
import com.theoriacodex.app.update.key
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WhatsNewOwnershipTest {
    @get:Rule val temporary = TemporaryFolder()

    private val harness by lazy { UpdateHarness(temporary.root).apply { publish(release) } }
    private val release get() = harness.release
    private val newer get() = harness.newer
    private val installer get() = harness.installer

    @Test
    fun `What's New opens before the feed answers and takes the answer when it comes (ADR 0237)`() = runTest {
        harness.store.snapshot = harness.store.snapshot.copy(releaseFeedCache = null)
        val answer = CompletableDeferred<Unit>()
        harness.feed.answer = {
            answer.await()
            ReleaseFeedResponse.Releases(listOf(release), etag = null)
        }
        val updater = harness.updater(backgroundScope)
        val owner = AppShellViewModel(SavedStateHandle(), backgroundScope)

        owner.openWhatsNew(updater)

        assertEquals(UpdaterDialog.History(WhatsNew()), owner.state.value.updaterDialog)
        runCurrent()
        assertEquals(ReleaseFeedPhase.Checking, updater.feed.value.phase)
        answer.complete(Unit)
        runCurrent()
        assertEquals(listOf(release), updater.feed.value.releases)
    }

    @Test
    fun `history that cannot be read says so instead of loading forever`() = runTest {
        harness.installedAnswers.clear()
        harness.store.afterRead = { throw IOException("unreadable") }
        val updater = harness.updater(backgroundScope)
        val owner = AppShellViewModel(SavedStateHandle(), backgroundScope)

        owner.openWhatsNew(updater)
        runCurrent()

        assertEquals(WhatsNew(loadFailed = true), owner.state.value.whatsNew)
    }

    @Test
    fun `opening What's New closes the prompt without a decision (ADR 0236)`() = runTest {
        val handle = SavedStateHandle()
        val updater = harness.updater(backgroundScope)
        val owner = visit(updater, handle)
        assertNotNull(owner.state.value.updateSheet)

        owner.openWhatsNew(updater)
        runCurrent()
        owner.closeWhatsNew()

        assertNull(owner.state.value.updaterDialog)
        assertNull(harness.store.snapshot.ignoredReleaseId)
        assertNull(harness.store.snapshot.remindLaterReleaseId)
    }

    @Test
    fun `a prompt that arrives while What's New is open is dropped (ADR 0236)`() = runTest {
        val answer = CompletableDeferred<Unit>()
        harness.feed.answer = {
            answer.await()
            ReleaseFeedResponse.Releases(listOf(release), etag = null)
        }
        val updater = harness.updater(backgroundScope)
        val owner = visit(updater)
        owner.openWhatsNew(updater)

        answer.complete(Unit)
        runCurrent()

        assertNull(owner.state.value.updateSheet)
        owner.closeWhatsNew()
        assertNull(owner.state.value.updaterDialog)
    }

    @Test
    fun `a saved update sheet does not return over What's New (ADR 0236)`() = runTest {
        val handle = SavedStateHandle()
        val first = visit(harness.updater(backgroundScope), handle)
        first.downloadUpdate()
        runCurrent()
        val updater = harness.updater(backgroundScope)
        val restored = AppShellViewModel(handle, backgroundScope)

        restored.beginStartup(updater, harness.installed, true)
        restored.openWhatsNew(updater)
        runCurrent()

        assertNull(restored.state.value.updateSheet)
    }

    @Test
    fun `installed notes come before What's New, which comes before the sheet (ADR 0236)`() = runTest {
        val notes = release.installationNotes(fromVersionCode = 10)
        harness.installed = release.versionCode
        harness.publish(newer, release)
        harness.store.snapshot = harness.store.snapshot.copy(pendingPostInstallChangelog = notes)
        val updater = harness.updater(backgroundScope)
        val owner = visit(updater)
        assertNotNull(owner.state.value.updateSheet)
        assertEquals(UpdaterDialog.Notes(notes), owner.state.value.updaterDialog)

        owner.openWhatsNew(updater)
        assertEquals(UpdaterDialog.Notes(notes), owner.state.value.updaterDialog)
        owner.dismissPostInstallChangelog()
        runCurrent()

        assertEquals(UpdaterDialog.History(WhatsNew()), owner.state.value.updaterDialog)
    }

    @Test
    fun `a manual check reports up to date, a failure or the wait GitHub asked for (ADR 0237)`() = runTest {
        harness.installed = release.versionCode
        val updater = harness.updater(backgroundScope)
        val owner = open(updater)
        fun check(): ManualCheck? {
            harness.now += 2 * 60_000L
            owner.checkForUpdates()
            runCurrent()
            return owner.state.value.whatsNew?.check
        }

        assertEquals(ManualCheck.UpToDate, check())
        harness.feed.answer = { throw IOException("offline") }
        assertEquals(ManualCheck.Failed, check())
        harness.feed.answer = { ReleaseFeedResponse.Throttled(retryAfterSeconds = 7_200L, resetEpochSeconds = null) }
        val held = check() as ManualCheck.Held
        val requests = harness.feed.calls
        assertEquals(held, check())
        assertEquals(requests, harness.feed.calls)
        harness.now = held.retryNotBeforeEpochMs
        harness.feed.serve(newer, release)
        assertNull(check())
        assertEquals(listOf(newer, release), updater.feed.value.releases)
    }

    @Test
    fun `a check pending when What's New closes leaves the next opening clean`() = runTest {
        val updater = harness.updater(backgroundScope)
        val owner = open(updater)
        val answer = CompletableDeferred<Unit>()
        harness.feed.answer = {
            answer.await()
            throw IOException("offline")
        }
        harness.now += DAY_MS
        owner.checkForUpdates()
        owner.checkForUpdates()
        runCurrent()
        assertEquals(ManualCheck.Running, owner.state.value.whatsNew?.check)

        owner.closeWhatsNew()
        owner.openWhatsNew(updater)
        answer.complete(Unit)
        runCurrent()

        assertEquals(WhatsNew(), owner.state.value.whatsNew)
    }

    @Test
    fun `a skipped release can be downloaded and installed from What's New (ADR 0236)`() = runTest {
        val updater = harness.updater(backgroundScope)
        updater.skip(release)
        val owner = open(updater)
        assertNull(owner.state.value.updateSheet)

        owner.downloadRelease(release)
        runCurrent()

        assertEquals(UpdateState.Ready(release), updater.target.value)
        assertNull(harness.store.snapshot.ignoredReleaseId)
        owner.installRelease(release.key, installer, backgroundScope)
        runCurrent()
        assertEquals(1, installer.launched.size)
        assertNull(owner.state.value.updateSheet)
    }

    @Test
    fun `What's New cancels a download and retries a failed one`() = runTest {
        harness.transport = ApkTransport { _, _, _ -> awaitCancellation() }
        val updater = harness.updater(backgroundScope)
        val owner = open(updater)
        owner.downloadRelease(release)
        runCurrent()
        owner.cancelUpdate(release.key)
        assertEquals(UpdateState.Idle(), updater.target.value)

        harness.transport = ApkTransport { _, _, _ -> throw IOException("connection reset") }
        owner.downloadRelease(release)
        runCurrent()
        assertNotNull((updater.target.value as UpdateState.Idle).failure)
        harness.transport = ApkTransport { release, target, _ -> target.writeText(apkBytes(release)) }
        owner.downloadRelease(release)
        runCurrent()

        assertEquals(UpdateState.Ready(release), updater.target.value)
    }

    @Test
    fun `a control that no longer matches the update changes nothing (ADR 0204)`() = runTest {
        val updater = harness.updater(backgroundScope)
        val owner = open(updater)
        owner.downloadRelease(release)
        runCurrent()

        owner.downloadRelease(release)
        owner.cancelUpdate(release.key)
        owner.installRelease(newer.key, installer, backgroundScope)
        runCurrent()
        assertEquals(UpdateState.Ready(release), updater.target.value)
        assertEquals(1, harness.transfers.size)
        assertTrue(installer.launched.isEmpty())

        val checked = CompletableDeferred<Unit>()
        harness.validator.beforeAnswer = { checked.await() }
        owner.installRelease(release.key, installer, backgroundScope)
        owner.installRelease(release.key, installer, backgroundScope)
        checked.complete(Unit)
        runCurrent()
        assertEquals(1, installer.launched.size)
    }

    @Test
    fun `a denied install permission stays beside Install without a message elsewhere (ADR 0236)`() = runTest {
        installer.permitted = false
        val updater = harness.updater(backgroundScope)
        val owner = open(updater)
        val effects = collectEffects(owner)
        owner.downloadRelease(release)
        runCurrent()
        owner.installRelease(release.key, installer, backgroundScope)
        runCurrent()

        owner.reconcileUpdate(updater, permissionGranted = false)
        runCurrent()

        assertEquals(UpdateState.Ready(release, "Install permission was not granted"), updater.target.value)
        assertTrue(effects.isEmpty())
    }

    @Test
    fun `a decision being stored takes no download from What's New (ADR 0236)`() = runTest {
        val updater = harness.updater(backgroundScope)
        val owner = visit(updater)
        val written = CompletableDeferred<Unit>()
        harness.store.beforeWrite = { written.await() }
        owner.skipUpdate()
        owner.openWhatsNew(updater)
        runCurrent()

        owner.downloadRelease(release)
        runCurrent()
        assertTrue(harness.transfers.isEmpty())

        written.complete(Unit)
        runCurrent()
        owner.downloadRelease(release)
        runCurrent()
        assertEquals(1, harness.transfers.size)
        assertNull(harness.store.snapshot.ignoredReleaseId)
    }

    @Test
    fun `a failure is announced only once What's New no longer shows it (ADR 0236)`() = runTest {
        val transfer = CompletableDeferred<Unit>()
        harness.transport = ApkTransport { _, _, _ ->
            transfer.await()
            throw IOException("connection reset")
        }
        val updater = harness.updater(backgroundScope)
        val owner = open(updater)
        val effects = collectEffects(owner)
        owner.downloadRelease(release)
        runCurrent()
        transfer.complete(Unit)
        runCurrent()
        assertTrue(effects.isEmpty())

        owner.closeWhatsNew()
        owner.downloadRelease(release)
        runCurrent()

        assertEquals(listOf(AppShellEffect.UpdateFailed("Could not download update APK")), effects)
    }

    @Test
    fun `a build without the updater loads history and takes no update command (ADR 0236)`() = runTest {
        harness.store.snapshot = harness.store.snapshot.copy(releaseFeedCache = null)
        val updater = harness.updater(backgroundScope)
        val owner = AppShellViewModel(SavedStateHandle(), backgroundScope)
        owner.beginStartup(updater, harness.installed, false)
        owner.openWhatsNew(updater)
        runCurrent()
        val requests = harness.feed.calls

        harness.now += DAY_MS
        owner.checkForUpdates()
        owner.downloadRelease(release)
        owner.installRelease(release.key, installer, backgroundScope)
        runCurrent()

        assertEquals(listOf(release), updater.feed.value.releases)
        assertEquals(requests, harness.feed.calls)
        assertEquals(UpdateState.Unloaded, updater.target.value)
        assertEquals(WhatsNew(), owner.state.value.whatsNew)
    }

    private fun TestScope.visit(updater: AppUpdater, handle: SavedStateHandle = SavedStateHandle()): AppShellViewModel {
        val owner = AppShellViewModel(handle, backgroundScope)
        owner.beginStartup(updater, harness.installed, true)
        runCurrent()
        return owner
    }

    private fun TestScope.open(updater: AppUpdater): AppShellViewModel {
        val owner = visit(updater)
        owner.openWhatsNew(updater)
        runCurrent()
        return owner
    }

    private fun TestScope.collectEffects(owner: AppShellViewModel): List<AppShellEffect> {
        val effects = mutableListOf<AppShellEffect>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { owner.effects.collect { effects += it } }
        return effects
    }

    private companion object {
        const val DAY_MS = 24L * 60L * 60L * 1000L
    }
}
