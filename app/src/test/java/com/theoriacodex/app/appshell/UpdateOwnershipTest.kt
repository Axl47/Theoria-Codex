package com.theoriacodex.app.appshell

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.update.ApkTransport
import com.theoriacodex.app.update.AppUpdater
import com.theoriacodex.app.update.ReleaseFeedResponse
import com.theoriacodex.app.update.UpdateHarness
import com.theoriacodex.app.update.UpdateState
import com.theoriacodex.app.update.apkBytes
import com.theoriacodex.app.update.installationNotes
import com.theoriacodex.app.update.key
import com.theoriacodex.app.update.withPendingTarget
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UpdateOwnershipTest {
    @get:Rule val temporary = TemporaryFolder()

    private val harness by lazy { UpdateHarness(temporary.root).apply { publish(release) } }
    private val release get() = harness.release
    private val installer get() = harness.installer

    @Test
    fun `repeated UI attachment makes one check and downloads only when asked`() = runTest {
        val updater = harness.updater(backgroundScope)
        val owner = AppShellViewModel(SavedStateHandle(), backgroundScope)
        repeat(2) { owner.beginStartup(updater, harness.installed, true) }
        runCurrent()

        assertEquals(1, harness.feed.calls)
        assertEquals(prompt(UpdateSheetPrimary.Download), owner.content)
        assertEquals(listOf(release.versionCode), owner.state.value.updateHistory.map { it.versionCode })
        assertTrue(harness.transfers.isEmpty())

        owner.downloadUpdate()
        owner.downloadUpdate()
        runCurrent()

        assertEquals(1, harness.transfers.size)
        assertEquals(UpdateSheetContent.Ready(release.tagName, null), owner.content)
        assertTrue(installer.launched.isEmpty())

        owner.installUpdate(installer, backgroundScope)
        assertEquals(1, installer.launched.size)
    }

    @Test
    fun `an update already downloaded is offered for installation`() = runTest {
        harness.apk(release).writeText(apkBytes(release))
        harness.store.snapshot = harness.store.snapshot.withPendingTarget(release.key)

        val owner = visit()

        assertEquals(prompt(UpdateSheetPrimary.Install), owner.content)
        owner.installUpdate(installer, backgroundScope)
        runCurrent()
        assertEquals(1, installer.launched.size)
        assertEquals(UpdateSheetContent.Ready(release.tagName, null), owner.content)
    }

    @Test
    fun `progress shows each stage of the operation`() = runTest {
        val transferred = CompletableDeferred<Unit>()
        val validated = CompletableDeferred<Unit>()
        harness.transport = ApkTransport { release, target, onProgress ->
            onProgress(null)
            transferred.await()
            onProgress(0.42f)
            target.writeText(apkBytes(release))
        }
        harness.validator.beforeAnswer = { validated.await() }
        val owner = visit()

        owner.downloadUpdate()
        runCurrent()
        assertEquals(UpdateSheetContent.Progress("Downloading update..."), owner.content)
        transferred.complete(Unit)
        runCurrent()
        assertEquals(UpdateSheetContent.Progress("Validating update..."), owner.content)
        validated.complete(Unit)
        runCurrent()

        val preparing = CompletableDeferred<Unit>()
        harness.validator.beforeAnswer = { preparing.await() }
        owner.installUpdate(installer, backgroundScope)
        runCurrent()
        assertEquals(UpdateSheetContent.Progress("Opening installer..."), owner.content)
        assertEquals(
            UpdateSheetContent.Progress("Downloading update... 42%"),
            updateSheetContent(UpdateSheet(release, offer = false), UpdateState.Acquiring(release, Job(), 0.42f), null),
        )
    }

    @Test
    fun `installed release notes show before the update check answers and take its refreshed history`() = runTest {
        val notes = release.installationNotes(fromVersionCode = 10)
        harness.installed = release.versionCode
        harness.store.snapshot = harness.store.snapshot.copy(pendingPostInstallChangelog = notes)
        val answer = CompletableDeferred<Unit>()
        val refreshed = release.copy(changelogMarkdown = "## Fixed\n- refreshed")
        harness.feed.answer = {
            answer.await()
            ReleaseFeedResponse.Releases(listOf(refreshed), etag = null)
        }

        val updater = harness.updater(backgroundScope)
        val owner = visit(updater = updater)

        assertEquals(notes, owner.state.value.postInstallChangelog)
        assertEquals(listOf(11), owner.state.value.postInstallReleaseHistory.map { it.versionCode })
        answer.complete(Unit)
        runCurrent()
        assertEquals(
            listOf(refreshed.changelogMarkdown),
            owner.state.value.postInstallReleaseHistory.map { it.changelogMarkdown },
        )
        owner.dismissPostInstallChangelog()
        runCurrent()
        assertNull(owner.state.value.postInstallChangelog)
        assertEquals(notes, updater.installedNotes.value.latest)
    }

    @Test
    fun `skip and postpone are stored before the prompt closes`() = runTest {
        for (skip in listOf(true, false)) {
            harness.store.snapshot = harness.store.snapshot.copy(
                ignoredReleaseId = null,
                remindLaterReleaseId = null,
                remindLaterUntilEpochMs = null,
            )
            val owner = visit()
            val written = CompletableDeferred<Unit>()
            harness.store.beforeWrite = { written.await() }

            if (skip) owner.skipUpdate() else owner.remindUpdateLater()
            runCurrent()
            assertEquals(prompt(UpdateSheetPrimary.Download), owner.content)
            written.complete(Unit)
            runCurrent()

            assertNull(owner.state.value.updateSheet)
            val stored = harness.store.snapshot
            assertEquals(release.releaseId, if (skip) stored.ignoredReleaseId else stored.remindLaterReleaseId)
            harness.store.beforeWrite = {}
        }
        assertTrue(harness.transfers.isEmpty())
    }

    @Test
    fun `once Download is tapped the prompt takes no decision (ADR 0236)`() = runTest {
        val owner = visit()

        owner.downloadUpdate()
        owner.skipUpdate()
        owner.remindUpdateLater()
        runCurrent()

        assertNull(harness.store.snapshot.ignoredReleaseId)
        assertNull(harness.store.snapshot.remindLaterReleaseId)
        assertEquals(UpdateSheetContent.Ready(release.tagName, null), owner.content)
    }

    @Test
    fun `a decision being stored takes no download (ADR 0236)`() = runTest {
        val owner = visit()
        val written = CompletableDeferred<Unit>()
        harness.store.beforeWrite = { written.await() }

        owner.skipUpdate()
        runCurrent()
        owner.downloadUpdate()
        runCurrent()
        written.complete(Unit)
        runCurrent()

        assertNull(owner.state.value.updateSheet)
        assertTrue(harness.transfers.isEmpty())
    }

    @Test
    fun `a decision being stored takes no install (ADR 0236)`() = runTest {
        harness.apk(release).writeText(apkBytes(release))
        harness.store.snapshot = harness.store.snapshot.withPendingTarget(release.key)
        val owner = visit()
        val written = CompletableDeferred<Unit>()
        harness.store.beforeWrite = { written.await() }

        owner.remindUpdateLater()
        runCurrent()
        owner.installUpdate(installer, backgroundScope)
        runCurrent()
        written.complete(Unit)
        runCurrent()

        assertNull(owner.state.value.updateSheet)
        assertTrue(installer.launched.isEmpty())
    }

    @Test
    fun `once Install is tapped the prompt takes no decision (ADR 0236)`() = runTest {
        harness.apk(release).writeText(apkBytes(release))
        harness.store.snapshot = harness.store.snapshot.withPendingTarget(release.key)
        val owner = visit()

        owner.installUpdate(installer, backgroundScope)
        owner.remindUpdateLater()
        runCurrent()

        assertNull(harness.store.snapshot.remindLaterReleaseId)
        assertEquals(1, installer.launched.size)
    }

    @Test
    fun `a prompt whose release is already downloading takes no decision (ADR 0236)`() = runTest {
        harness.transport = ApkTransport { _, _, _ -> awaitCancellation() }
        val updater = harness.updater(backgroundScope)
        val owner = visit(updater = updater)

        updater.download(release)
        owner.skipUpdate()
        runCurrent()

        assertNull(harness.store.snapshot.ignoredReleaseId)
    }

    @Test
    fun `a decision that cannot be stored says so and leaves the prompt open`() = runTest {
        val owner = visit()
        val effects = collectEffects(owner)
        harness.store.failWrites = true

        owner.skipUpdate()
        runCurrent()

        assertEquals(listOf(AppShellEffect.UpdateFailed("Could not update app")), effects)
        assertEquals(prompt(UpdateSheetPrimary.Download), owner.content)
    }

    @Test
    fun `a failed background check stays silent and does not repeat (ADR 0236)`() = runTest {
        harness.store.snapshot = harness.store.snapshot.copy(releaseFeedCache = null)
        harness.feed.answer = { throw IOException("offline") }
        val updater = harness.updater(backgroundScope)
        val owner = AppShellViewModel(SavedStateHandle(), backgroundScope)
        val effects = collectEffects(owner)

        owner.beginStartup(updater, harness.installed, true)
        runCurrent()
        owner.beginStartup(updater, harness.installed, true)
        runCurrent()

        assertEquals(1, harness.feed.calls)
        assertNull(owner.state.value.updateSheet)
        assertTrue(effects.isEmpty())
    }

    @Test
    fun `a failure after the user started shows at once and offers a retry (ADR 0236)`() = runTest {
        val working = harness.transport
        harness.transport = ApkTransport { _, _, _ -> throw IOException("connection reset") }
        val owner = visit()
        val effects = collectEffects(owner)

        owner.downloadUpdate()
        runCurrent()

        assertEquals("Could not download update APK", owner.failure.message)
        assertTrue(effects.isEmpty())
        harness.transport = working
        owner.downloadUpdate()
        runCurrent()
        assertEquals(UpdateSheetContent.Ready(release.tagName, null), owner.content)
    }

    @Test
    fun `a failure after the update was closed still tells the user at once (ADR 0236)`() = runTest {
        val transfer = CompletableDeferred<Unit>()
        harness.transport = ApkTransport { _, _, _ ->
            transfer.await()
            throw IOException("connection reset")
        }
        val owner = visit()
        val effects = collectEffects(owner)
        owner.downloadUpdate()
        runCurrent()

        owner.dismissUpdateSheet()
        transfer.complete(Unit)
        runCurrent()

        assertEquals(listOf(AppShellEffect.UpdateFailed("Could not download update APK")), effects)
        assertNull(owner.state.value.updateSheet)
    }

    @Test
    fun `an install permission screen that cannot open says so at once (ADR 0236)`() = runTest {
        installer.permitted = false
        installer.settingsFailure = IOException("no settings")
        val owner = visit()
        owner.downloadUpdate()
        runCurrent()

        owner.installUpdate(installer, backgroundScope)
        runCurrent()

        assertEquals(
            UpdateSheetContent.Ready(release.tagName, "Could not open install permission settings"),
            owner.content,
        )
    }

    @Test
    fun `closing download progress leaves the download running`() = runTest {
        val transfer = CompletableDeferred<Unit>()
        harness.transport = ApkTransport { release, target, _ ->
            transfer.await()
            target.writeText(apkBytes(release))
        }
        val updater = harness.updater(backgroundScope)
        val owner = visit(updater = updater)
        owner.downloadUpdate()
        runCurrent()

        owner.dismissUpdateSheet()
        transfer.complete(Unit)
        runCurrent()

        assertEquals(UpdateState.Ready(release), updater.target.value)
        assertNull(owner.state.value.updateSheet)
    }

    @Test
    fun `continuing with the current version during a download stops it and closes the update (ADR 0236)`() = runTest {
        var stopped = false
        harness.transport = ApkTransport { _, _, _ ->
            try {
                awaitCancellation()
            } finally {
                stopped = true
            }
        }
        val updater = harness.updater(backgroundScope)
        val owner = visit(updater = updater)
        owner.downloadUpdate()
        runCurrent()

        owner.continueCurrentVersion()
        runCurrent()

        assertTrue(stopped)
        assertNull(owner.state.value.updateSheet)
        assertEquals(UpdateState.Idle(), updater.target.value)
    }

    @Test
    fun `continuing with the current version while a download is stored closes the update (ADR 0236)`() = runTest {
        val written = CompletableDeferred<Unit>()
        harness.validator.beforeAnswer = { harness.store.duringWrite = { written.await() } }
        val updater = harness.updater(backgroundScope)
        val owner = visit(updater = updater)
        owner.downloadUpdate()
        runCurrent()

        owner.continueCurrentVersion()
        written.complete(Unit)
        runCurrent()

        assertNull(owner.state.value.updateSheet)
        assertEquals(UpdateState.Ready(release), updater.target.value)
    }

    @Test
    fun `a failure that lands before Continue on the progress card runs stays on screen (ADR 0236)`() = runTest {
        val transfer = CompletableDeferred<Unit>()
        harness.transport = ApkTransport { _, _, _ ->
            transfer.await()
            throw IOException("connection reset")
        }
        val owner = visit()
        val effects = collectEffects(owner)
        owner.downloadUpdate()
        runCurrent()
        transfer.complete(Unit)
        runCurrent()

        owner.continueCurrentVersion()
        runCurrent()

        assertEquals("Could not download update APK", owner.failure.message)
        assertTrue(effects.isEmpty())
    }

    @Test
    fun `a download that fails after Continue was refused while storing is still announced (ADR 0236)`() = runTest {
        val written = CompletableDeferred<Unit>()
        harness.validator.beforeAnswer = {
            harness.store.duringWrite = {
                written.await()
                throw IOException("disk full")
            }
        }
        val owner = visit()
        val effects = collectEffects(owner)
        owner.downloadUpdate()
        runCurrent()

        owner.continueCurrentVersion()
        written.complete(Unit)
        runCurrent()

        assertNull(owner.content)
        assertEquals(listOf(AppShellEffect.UpdateFailed("Could not update app")), effects)
    }

    @Test
    fun `dismissing a failed update forgets the failure (ADR 0236)`() = runTest {
        harness.validator.rejection = "bad"
        val updater = harness.updater(backgroundScope)
        val owner = visit(updater = updater)
        owner.downloadUpdate()
        runCurrent()

        owner.dismissFailedUpdate(owner.failure)

        assertNull(owner.state.value.updateSheet)
        assertEquals(UpdateState.Idle(), updater.target.value)
    }

    @Test
    fun `a stale Continue from the failure card after Retry keeps the sheet and the new download (ADR 0236)`() = runTest {
        harness.transport = ApkTransport { _, _, _ -> throw IOException("connection reset") }
        val updater = harness.updater(backgroundScope)
        val owner = visit(updater = updater)
        owner.downloadUpdate()
        runCurrent()
        val shown = owner.failure
        harness.transport = ApkTransport { _, _, _ -> awaitCancellation() }

        owner.downloadUpdate()
        owner.dismissFailedUpdate(shown)
        runCurrent()

        assertEquals(UpdateSheetContent.Progress("Downloading update..."), owner.content)
        assertTrue(updater.target.value is UpdateState.Acquiring)
    }

    @Test
    fun `a second failure survives the first card's Continue (ADR 0236)`() = runTest {
        harness.transport = ApkTransport { _, _, _ -> throw IOException("connection reset") }
        val updater = harness.updater(backgroundScope)
        val owner = visit(updater = updater)
        owner.downloadUpdate()
        runCurrent()
        val first = owner.failure
        owner.downloadUpdate()
        runCurrent()

        owner.dismissFailedUpdate(first)

        assertEquals("Could not download update APK", owner.failure.message)
        assertSame(owner.failure, (updater.target.value as UpdateState.Idle).failure)
    }

    @Test
    fun `an installer return keeps the update below its version and closes it once installed (ADR 0236)`() = runTest {
        val updater = harness.updater(backgroundScope)
        val owner = visit(updater = updater)
        owner.downloadUpdate()
        runCurrent()
        owner.installUpdate(installer, backgroundScope)

        owner.reconcileUpdate(updater)
        runCurrent()
        assertEquals(UpdateSheetContent.Ready(release.tagName, null), owner.content)
        owner.reconcileUpdate(updater, permissionGranted = false)
        runCurrent()
        assertEquals(
            UpdateSheetContent.Ready(release.tagName, "Install permission was not granted"),
            owner.content,
        )

        harness.installed = release.versionCode
        owner.reconcileUpdate(updater)
        runCurrent()
        assertNull(owner.content)
        assertEquals(1, installer.launched.size)
        assertEquals(0, installer.settingsOpened)
    }

    @Test
    fun `a visit that arrives with a link or notification never gets the automatic prompt (ADR 0236)`() = runTest {
        val answer = CompletableDeferred<Unit>()
        harness.feed.answer = {
            answer.await()
            ReleaseFeedResponse.Releases(listOf(release), etag = null)
        }
        val linked = visit()
        linked.onAction(AppShellAction.AcceptIncomingUri("https://example.test/post"))
        val handle = SavedStateHandle()
        val signingIn = visit(handle)
        signingIn.onAction(AppShellAction.AcceptSignInCallback("theoriacodex://pixiv-auth/callback?code=1"))
        val restoredSigningIn = visit(SavedStateHandle(handle.keys().associateWith { handle.get<Any?>(it) }))
        answer.complete(Unit)
        runCurrent()
        assertNull(linked.state.value.updateSheet)
        assertNull(signingIn.state.value.updateSheet)
        assertNull(restoredSigningIn.state.value.updateSheet)

        val prompted = visit()
        assertEquals(prompt(UpdateSheetPrimary.Download), prompted.content)
        prompted.onAction(AppShellAction.ExternalEntry)
        assertNull(prompted.state.value.updateSheet)
        assertNull(harness.store.snapshot.ignoredReleaseId)
        assertNull(harness.store.snapshot.remindLaterReleaseId)
    }

    @Test
    fun `an external entry never interrupts an operation the user started (ADR 0236)`() = runTest {
        harness.transport = ApkTransport { _, _, _ -> awaitCancellation() }
        val owner = visit()
        owner.downloadUpdate()
        owner.onAction(AppShellAction.ExternalEntry)
        runCurrent()
        owner.onAction(AppShellAction.ExternalEntry)

        assertEquals(UpdateSheetContent.Progress("Downloading update..."), owner.content)
    }

    @Test
    fun `a visit restored after process death shows its update again offline and launches nothing`() = runTest {
        val handle = SavedStateHandle()
        val first = visit(handle)
        first.downloadUpdate()
        runCurrent()
        harness.feed.answer = { throw IOException("offline") }

        val restored = visit(handle)

        assertEquals(UpdateSheetContent.Ready(release.tagName, null), restored.content)
        assertEquals(1, harness.feed.calls)
        assertEquals(1, harness.transfers.size)
        assertTrue(installer.launched.isEmpty())
    }

    @Test
    fun `a restored visit whose download was lost with the process stays closed`() = runTest {
        harness.transport = ApkTransport { _, _, _ -> awaitCancellation() }
        val handle = SavedStateHandle()
        val first = visit(handle)
        first.downloadUpdate()
        runCurrent()

        val restored = visit(handle)

        assertNull(restored.state.value.updateSheet)
    }

    @Test
    fun `a visit restored after process death checks again only after an install`() = runTest {
        val handle = SavedStateHandle()
        visit(handle)
        harness.now += 24 * 60 * 60 * 1000L

        val restored = visit(handle)
        assertEquals(1, harness.feed.calls)
        assertNull(restored.state.value.updateSheet)

        harness.installed = release.versionCode
        visit(handle)
        assertEquals(2, harness.feed.calls)
    }

    private val AppShellViewModel.content: UpdateSheetContent? get() = state.value.updateSheetContent

    private val AppShellViewModel.failure get() = (content as UpdateSheetContent.Failed).failure

    private fun prompt(primary: UpdateSheetPrimary) = UpdateSheetContent.Prompt(primary)

    private fun TestScope.visit(
        handle: SavedStateHandle = SavedStateHandle(),
        updater: AppUpdater = harness.updater(backgroundScope),
    ): AppShellViewModel {
        val owner = AppShellViewModel(handle, backgroundScope)
        owner.beginStartup(updater, harness.installed, true)
        runCurrent()
        return owner
    }

    private fun TestScope.collectEffects(owner: AppShellViewModel): List<AppShellEffect> {
        val effects = mutableListOf<AppShellEffect>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { owner.effects.collect { effects += it } }
        return effects
    }
}
