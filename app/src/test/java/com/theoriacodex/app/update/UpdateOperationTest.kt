package com.theoriacodex.app.update

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UpdateOperationTest {
    @get:Rule val temporary = TemporaryFolder()

    private val harness by lazy { UpdateHarness(temporary.root).apply { publish(release) } }
    private val release get() = harness.release
    private val newer get() = harness.newer
    private val installer get() = harness.installer

    @Test
    fun `a download is validated while staged, then published under its release and stored as pending (ADR 0204)`() = runTest {
        val updater = ready()

        assertEquals(UpdateState.Ready(release), updater.target.value)
        assertTrue(harness.validator.inspected.single().name.endsWith(".part"))
        assertEquals(apkBytes(release), harness.apk(release).readText())
        assertEquals(listOf(harness.apkName(release)), harness.files.updateFiles())
        assertEquals(release.key, harness.pendingTarget())
        assertNull(harness.store.snapshot.pendingPostInstallChangelog)
        assertTrue(installer.launched.isEmpty())
    }

    @Test
    fun `progress and verification are visible while a download runs`() = runTest {
        val transferred = CompletableDeferred<Unit>()
        val validated = CompletableDeferred<Unit>()
        harness.transport = ApkTransport { release, target, onProgress ->
            onProgress(0.5f)
            transferred.await()
            target.writeText(apkBytes(release))
        }
        harness.validator.beforeAnswer = { validated.await() }
        val updater = ready()

        assertEquals(Triple(release, 0.5f, AcquisitionPhase.Transferring), updater.acquiring())
        transferred.complete(Unit)
        runCurrent()
        assertEquals(Triple(release, null, AcquisitionPhase.Verifying), updater.acquiring())
        validated.complete(Unit)
        runCurrent()
        assertEquals(UpdateState.Ready(release), updater.target.value)
    }

    @Test
    fun `a rejected download is never published and a retry downloads it again`() = runTest {
        harness.validator.rejection = "Update package does not match"
        val updater = ready()

        assertEquals(release to "Update package does not match", updater.target.value.failed())
        assertTrue(harness.files.updateFiles().isEmpty())
        assertNull(harness.pendingTarget())

        harness.validator.rejection = null
        updater.download(release)
        runCurrent()

        assertEquals(UpdateState.Ready(release), updater.target.value)
        assertEquals(2, harness.transfers.size)
    }

    @Test
    fun `a failed transfer keeps nothing and says the download failed`() = runTest {
        harness.transport = ApkTransport { _, target, _ ->
            target.writeText("half")
            throw IOException("connection reset")
        }

        val updater = ready()

        assertEquals(release to "Could not download update APK", updater.target.value.failed())
        assertTrue(harness.files.updateFiles().isEmpty())
        assertTrue(harness.validator.inspected.isEmpty())
    }

    @Test
    fun `a publication that cannot be stored deletes the file so a retry downloads again (ADR 0204)`() = runTest {
        harness.validator.beforeAnswer = { harness.store.failWrites = true }
        val updater = ready()

        assertEquals(release to "Could not update app", updater.target.value.failed())
        assertTrue(harness.files.updateFiles().isEmpty())
    }

    @Test
    fun `every handoff validates the file again and a rejected one never reaches the installer (ADR 0204)`() = runTest {
        val updater = ready()
        updater.installAndAwait(release.key, installer)
        assertEquals(1, installer.launched.size)
        assertEquals(2, harness.validator.inspected.size)

        harness.validator.rejection = "Update signature does not match"
        updater.installAndAwait(release.key, installer)
        runCurrent()

        assertEquals(1, installer.launched.size)
        assertEquals(release to "Update signature does not match", updater.target.value.failed())
        assertFalse(harness.apk(release).exists())
        assertNull(harness.pendingTarget())

        updater.installAndAwait(release.key, installer)
        assertEquals(1, installer.launched.size)
    }

    @Test
    fun `the changelog and pending target are stored before the installer starts (ADR 0204)`() = runTest {
        val updater = ready()
        var stored: UpdateStateSnapshot? = null
        installer.onLaunch = { stored = harness.store.snapshot }

        updater.installAndAwait(release.key, installer)

        assertEquals(release.installationNotes(fromVersionCode = 10), stored?.pendingPostInstallChangelog)
        assertEquals(release.versionCode, stored?.pendingInstallVersionCode)
        assertEquals(listOf(harness.apk(release)), installer.launched)
        assertEquals(UpdateState.Ready(release), updater.target.value)
        assertNull(updater.installedNotes.value.unseen)
    }

    @Test
    fun `nothing launches when the changelog cannot be stored (ADR 0204)`() = runTest {
        val updater = ready()
        harness.store.failWrites = true

        updater.installAndAwait(release.key, installer)

        assertTrue(installer.launched.isEmpty())
        assertEquals(UpdateState.Ready(release, "Could not update app"), updater.target.value)
    }

    @Test
    fun `a launch that fails says so at once and keeps the update ready`() = runTest {
        val updater = ready()
        installer.launchFailure = IOException("no installer")

        updater.installAndAwait(release.key, installer)
        assertEquals(UpdateState.Ready(release, "Could not launch Android installer"), updater.target.value)

        installer.launchFailure = null
        updater.installAndAwait(release.key, installer)
        assertEquals(UpdateState.Ready(release), updater.target.value)
        assertEquals(1, installer.launched.size)
    }

    @Test
    fun `a screen that cannot present the installer launches nothing`() = runTest {
        val updater = ready()
        installer.presentable = false

        updater.installAndAwait(release.key, installer)

        assertTrue(installer.launched.isEmpty())
        assertEquals(UpdateState.Ready(release), updater.target.value)
    }

    @Test
    fun `a cancel made while the screen is asked to present opens nothing (ADR 0204)`() = runTest {
        val updater = ready()
        installer.onCanPresent = { updater.cancel(release.key) }
        updater.installAndAwait(release.key, installer)
        installer.permitted = false
        updater.installAndAwait(release.key, installer)
        assertEquals(0, installer.launched.size + installer.settingsOpened)
    }

    @Test
    fun `a missing install permission opens settings, installs nothing and reports a denial`() = runTest {
        val updater = ready()
        installer.permitted = false

        updater.installAndAwait(release.key, installer)
        assertEquals(1, installer.settingsOpened)
        assertEquals(UpdateState.Ready(release), updater.target.value)

        updater.permissionResult(granted = false)
        assertEquals(UpdateState.Ready(release, "Install permission was not granted"), updater.target.value)
        updater.permissionResult(granted = true)
        assertEquals(UpdateState.Ready(release), updater.target.value)
        assertTrue(installer.launched.isEmpty())
        assertEquals(1, installer.settingsOpened)

        installer.permitted = true
        updater.installAndAwait(release.key, installer)
        assertEquals(1, installer.launched.size)
        assertEquals(2, harness.validator.inspected.size)
    }

    @Test
    fun `settings that cannot open say so at once`() = runTest {
        val updater = ready()
        installer.permitted = false
        installer.settingsFailure = IOException("no settings")

        updater.installAndAwait(release.key, installer)

        assertEquals(
            UpdateState.Ready(release, "Could not open install permission settings"),
            updater.target.value,
        )
    }

    @Test
    fun `reconciling keeps the update below its version and removes it once installed (ADR 0204)`() = runTest {
        val updater = ready()
        updater.installAndAwait(release.key, installer)

        updater.reconcile()
        assertEquals(UpdateState.Ready(release), updater.target.value)
        assertTrue(harness.apk(release).exists())
        assertNull(harness.store.snapshot.lastInstalledChangelog)

        harness.installed = release.versionCode
        updater.reconcile()
        runCurrent()

        assertEquals(UpdateState.Idle(), updater.target.value)
        assertFalse(harness.apk(release).exists())
        assertNull(harness.pendingTarget())
        assertEquals(release.versionCode, updater.installedNotes.value.unseen?.versionCode)
        assertEquals(release.releaseId, harness.store.snapshot.lastSeenReleaseId)
    }

    @Test
    fun `cancel stops a download and removes its partial`() = runTest {
        var stopped = false
        harness.transport = ApkTransport { _, target, _ ->
            target.writeText("half")
            try {
                kotlinx.coroutines.awaitCancellation()
            } finally {
                stopped = true
            }
        }
        val updater = ready()
        assertEquals(1, harness.files.updateFiles().size)

        updater.cancel(release.key)
        runCurrent()

        assertTrue(stopped)
        assertEquals(UpdateState.Idle(), updater.target.value)
        assertTrue(harness.files.updateFiles().isEmpty())
    }

    @Test
    fun `cancel while preparing launches nothing, records nothing and keeps the update (ADR 0204)`() = runTest {
        val updater = ready()
        val validated = CompletableDeferred<Unit>()
        harness.validator.beforeAnswer = { validated.await() }
        backgroundScope.launch { updater.installAndAwait(release.key, installer) }
        runCurrent()
        assertTrue(updater.target.value is UpdateState.Preparing)

        updater.cancel(release.key)
        validated.complete(Unit)
        runCurrent()

        assertTrue(installer.launched.isEmpty())
        assertEquals(0, installer.prepared)
        assertNull(harness.store.snapshot.pendingPostInstallChangelog)
        assertEquals(UpdateState.Ready(release), updater.target.value)
    }

    @Test
    fun `a cancel while the handoff is being stored launches nothing (ADR 0204)`() = runTest {
        val updater = ready()
        val written = CompletableDeferred<Unit>()
        harness.store.beforeWrite = { written.await() }
        backgroundScope.launch { updater.installAndAwait(release.key, installer) }
        runCurrent()
        updater.cancel(release.key)
        written.complete(Unit)
        runCurrent()

        assertTrue(installer.launched.isEmpty())
        assertNull(harness.store.snapshot.pendingPostInstallChangelog)
        assertEquals(UpdateState.Ready(release), updater.target.value)

        updater.installAndAwait(release.key, installer)
        assertEquals(1, installer.launched.size)
    }

    @Test
    fun `every command takes effect before it returns (ADR 0204)`() = runTest {
        val updater = recovered()

        assertTrue(updater.download(release))
        assertTrue(updater.target.value is UpdateState.Acquiring)
        assertTrue(updater.cancel(release.key))
        assertEquals(UpdateState.Idle(), updater.target.value)
        runCurrent()
        assertTrue(harness.transfers.isEmpty())

        updater.download(release)
        runCurrent()
        val validated = CompletableDeferred<Unit>()
        harness.validator.beforeAnswer = { validated.await() }
        updater.install(release.key, installer, this)
        assertTrue(updater.target.value is UpdateState.Preparing)
        assertTrue(updater.cancel(release.key))
        assertEquals(UpdateState.Ready(release), updater.target.value)
        validated.complete(Unit)
        runCurrent()
        assertTrue(installer.launched.isEmpty())
    }

    @Test
    fun `an install whose host is gone before it runs still releases its claim (ADR 0204)`() = runTest {
        val updater = ready()
        val gone = CoroutineScope(coroutineContext + Job().apply { cancel() })

        assertTrue(updater.install(release.key, installer, gone))
        runCurrent()

        assertEquals(UpdateState.Ready(release), updater.target.value)
        assertTrue(installer.launched.isEmpty())
    }

    @Test
    fun `a claim cancelled before it starts leaves nothing an earlier claim published (ADR 0204)`() {
        val tasks = SteppedDispatcher()
        val process = CoroutineScope(tasks + SupervisorJob())
        val updater = harness.updater(process)
        process.launch { updater.reconcile() }
        tasks.drain()
        val written = CompletableDeferred<Unit>()
        harness.validator.beforeAnswer = {
            harness.store.beforeWrite = {
                written.await()
                throw IOException("Update state could not be written")
            }
        }
        updater.download(release)
        tasks.drain()
        assertEquals(listOf(harness.apkName(release)), harness.files.updateFiles())
        written.complete(Unit)
        while (updater.target.value !is UpdateState.Idle) tasks.step()
        harness.store.beforeWrite = {}

        assertTrue(updater.download(release))
        assertTrue(updater.cancel(release.key))
        tasks.drain()

        assertEquals(UpdateState.Idle(), updater.target.value)
        assertTrue(harness.files.updateFiles().isEmpty())
        assertNull(harness.pendingTarget())
        process.cancel()
    }

    @Test
    fun `nothing can be claimed before recovery has published (ADR 0204)`() = runTest {
        val updater = harness.updater(backgroundScope)
        assertEquals(UpdateState.Unloaded, updater.target.value)

        assertFalse(updater.download(release))
        assertFalse(updater.cancel(release.key))
        assertFalse(updater.installAndAwait(release.key, installer))
        runCurrent()
        assertEquals(UpdateState.Unloaded, updater.target.value)
        assertTrue(harness.transfers.isEmpty())

        updater.reconcile()
        assertTrue(updater.download(release))
    }

    @Test
    fun `cancel at the commit point is refused and the download finishes (ADR 0204)`() = runTest {
        val updater = recovered()
        var answer: Boolean? = null
        harness.onPublish = { answer = updater.cancel(release.key) }

        updater.download(release)
        runCurrent()

        assertEquals(false, answer)
        assertEquals(UpdateState.Ready(release), updater.target.value)
        assertEquals(listOf(harness.apkName(release)), harness.files.updateFiles())
        assertEquals(release.key, harness.pendingTarget())
    }

    @Test
    fun `cancel is refused while a finished download is being stored (ADR 0204)`() = runTest {
        val written = CompletableDeferred<Unit>()
        harness.validator.beforeAnswer = { harness.store.duringWrite = { written.await() } }
        val updater = ready()
        val committing = updater.target.value

        assertFalse(updater.cancel(release.key))
        assertEquals(committing, updater.target.value)
        written.complete(Unit)
        runCurrent()

        assertEquals(UpdateState.Ready(release), updater.target.value)
        assertEquals(release.key, harness.pendingTarget())
    }

    @Test
    fun `cancel refuses a failed download, which its own call clears (ADR 0204)`() = runTest {
        harness.validator.rejection = "bad"
        val updater = ready()

        assertFalse(updater.cancel(release.key))
        assertFalse(updater.clearFailure(UpdateFailure(release, "bad")))
        assertEquals(release to "bad", updater.target.value.failed())
        assertTrue(updater.clearFailure(checkNotNull((updater.target.value as UpdateState.Idle).failure)))
        assertEquals(UpdateState.Idle(), updater.target.value)
    }

    @Test
    fun `a late progress report leaves a committing download as it was (ADR 0204)`() = runTest {
        lateinit var report: (Float?) -> Unit
        harness.transport = ApkTransport { release, target, onProgress ->
            report = onProgress
            target.writeText(apkBytes(release))
        }
        val updater = recovered()
        val seen = mutableListOf<Any?>()
        harness.onPublish = {
            seen += updater.target.value
            report(0.9f)
            seen += updater.target.value
            seen += updater.cancel(release.key)
        }

        updater.download(release)
        runCurrent()

        assertEquals(listOf(seen[0], seen[0], false), seen)
        assertEquals(UpdateState.Ready(release), updater.target.value)
    }

    @Test
    fun `a cancel that lands as validation finishes stores nothing (ADR 0204)`() = runTest {
        val updater = recovered()
        val stored = mutableListOf<Int>()
        harness.store.afterWrite = { _, after -> after.pendingInstallVersionCode?.let(stored::add) }
        harness.validator.beforeAnswer = { updater.cancel(release.key) }

        updater.download(release)
        runCurrent()

        assertTrue(stored.isEmpty())
        assertEquals(UpdateState.Idle(), updater.target.value)
        assertTrue(harness.files.updateFiles().isEmpty())
    }

    @Test
    fun `a write whose claim was replaced for the same release changes nothing (ADR 0204)`() = runTest {
        val updater = recovered()
        updater.skip(release)
        val changed = mutableListOf<Boolean>()
        harness.store.onTransform = { _, before, after -> changed += before != after }
        harness.store.beforeWrite = {
            harness.store.beforeWrite = {}
            updater.cancel(release.key)
            updater.download(release)
        }

        updater.download(release)
        runCurrent()

        assertEquals(false, changed.first())
        assertNull(harness.store.snapshot.ignoredReleaseId)
        assertEquals(UpdateState.Ready(release), updater.target.value)
    }

    @Test
    fun `a cancel before the handoff is stored records no changelog (ADR 0204)`() = runTest {
        val updater = ready()
        harness.store.beforeWrite = { updater.cancel(release.key) }

        updater.installAndAwait(release.key, installer)

        assertNull(harness.store.snapshot.pendingPostInstallChangelog)
        assertTrue(installer.launched.isEmpty())
        assertEquals(UpdateState.Ready(release), updater.target.value)
    }

    @Test
    fun `dismissing notes that are not promoted keeps them (ADR 0204)`() = runTest {
        val updater = ready()
        val notes = release.installationNotes(fromVersionCode = 10)
        installer.onCanPresent = {
            backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { updater.dismissInstalledNotes(notes) }
        }
        var atLaunch: UpdateStateSnapshot? = null
        installer.onLaunch = { atLaunch = harness.store.snapshot }

        updater.installAndAwait(release.key, installer)
        runCurrent()

        assertEquals(notes, atLaunch?.pendingPostInstallChangelog)
        assertEquals(release.versionCode, atLaunch?.pendingInstallVersionCode)
        assertEquals(notes, harness.store.snapshot.pendingPostInstallChangelog)
    }

    @Test
    fun `an installer return in the same process promotes the notes and removes the update (ADR 0204)`() = runTest {
        val updater = ready()
        updater.installAndAwait(release.key, installer)
        val notes = checkNotNull(harness.store.snapshot.pendingPostInstallChangelog)
        harness.installed = release.versionCode

        updater.reconcile()
        runCurrent()

        assertEquals(UpdateState.Idle(), updater.target.value)
        assertTrue(harness.files.updateFiles().isEmpty())
        assertNull(harness.pendingTarget())
        assertEquals(notes, harness.store.snapshot.lastInstalledChangelog)
        assertEquals(notes, updater.installedNotes.value.unseen)
        updater.dismissInstalledNotes(notes)
        assertEquals(InstalledNotes(unseen = null, latest = notes), updater.installedNotes.value)
    }

    @Test
    fun `one reconcile uses one installed version for every step (ADR 0204)`() = runTest {
        val updater = ready()
        updater.installAndAwait(release.key, installer)
        harness.installed = release.versionCode
        harness.installedAnswers.add(10)

        updater.reconcile()
        runCurrent()

        assertNull(updater.installedNotes.value.unseen)
        assertEquals(UpdateState.Ready(release), updater.target.value)

        updater.reconcile()
        runCurrent()

        assertEquals(release.versionCode, updater.installedNotes.value.unseen?.versionCode)
        assertEquals(UpdateState.Idle(), updater.target.value)
    }

    @Test
    fun `a download uses the cached release, not the one the caller shows (ADR 0204)`() = runTest {
        val updater = recovered()

        updater.download(release.copy(assetDownloadUrl = "https://example.com/shown.apk"))
        runCurrent()

        assertEquals(listOf(release), harness.transfers)
        assertEquals(UpdateState.Ready(release), updater.target.value)
    }

    @Test
    fun `a second Install during preparation changes nothing and a cancelled caller releases it`() = runTest {
        val updater = ready()
        val validated = CompletableDeferred<Unit>()
        harness.validator.beforeAnswer = { validated.await() }
        val caller = backgroundScope.launch { updater.installAndAwait(release.key, installer) }
        runCurrent()
        updater.installAndAwait(release.key, installer)
        assertEquals(2, harness.validator.inspected.size)

        caller.cancel()
        runCurrent()
        assertEquals(UpdateState.Ready(release), updater.target.value)

        validated.complete(Unit)
        updater.installAndAwait(release.key, installer)
        assertEquals(1, installer.launched.size)
    }

    @Test
    fun `a newer release retires a ready update and its file`() = runTest {
        val updater = ready()
        harness.feed.serve(newer, release)

        updater.checkNow()
        runCurrent()

        assertEquals(UpdateState.Idle(), updater.target.value)
        assertTrue(harness.files.updateFiles().isEmpty())
        assertNull(harness.pendingTarget())
        updater.installAndAwait(release.key, installer)
        assertTrue(installer.launched.isEmpty())
    }

    @Test
    fun `a handed-off file outlives a newer release until the next process (ADR 0204)`() = runTest {
        val updater = ready()
        updater.installAndAwait(release.key, installer)
        harness.feed.serve(newer, release)
        updater.checkNow()
        updater.download(newer)
        runCurrent()

        assertEquals(UpdateState.Ready(newer), updater.target.value)
        assertEquals(listOf(harness.apkName(release), harness.apkName(newer)), harness.files.updateFiles())
        assertEquals(release.versionCode, harness.store.snapshot.pendingPostInstallChangelog?.versionCode)

        harness.updater(backgroundScope).checkForEligibleUpdate()
        runCurrent()

        assertEquals(listOf(harness.apkName(newer)), harness.files.updateFiles())
    }

    @Test
    fun `a newer release stops the running download`() = runTest {
        harness.transport = ApkTransport { _, target, _ ->
            target.writeText("half")
            kotlinx.coroutines.awaitCancellation()
        }
        val updater = ready()
        harness.feed.serve(newer, release)

        updater.checkNow()
        runCurrent()

        assertEquals(UpdateState.Idle(), updater.target.value)
        assertTrue(harness.files.updateFiles().isEmpty())
    }

    @Test
    fun `a release superseded while its handoff is being stored is neither recorded nor launched (ADR 0204)`() = runTest {
        val updater = ready()
        harness.store.beforeWrite = { harness.publish(newer, release) }

        updater.installAndAwait(release.key, installer)
        runCurrent()

        assertTrue(installer.launched.isEmpty())
        assertEquals(UpdateState.Idle(), updater.target.value)
        assertNull(harness.store.snapshot.pendingPostInstallChangelog)
        assertTrue(harness.files.updateFiles().isEmpty())
    }

    @Test
    fun `a release superseded while it is being published is deleted (ADR 0204)`() = runTest {
        harness.validator.beforeAnswer = {
            harness.store.beforeWrite = { harness.publish(newer, release) }
        }

        val updater = ready()

        assertEquals(release to "Could not update app", updater.target.value.failed())
        assertNull(harness.pendingTarget())
        assertTrue(harness.files.updateFiles().isEmpty())
    }

    @Test
    fun `commands naming anything but the current target change nothing`() = runTest {
        val updater = recovered()
        updater.download(newer)
        assertFalse(updater.installAndAwait(release.key, installer))
        runCurrent()
        assertEquals(UpdateState.Idle(), updater.target.value)
        assertTrue(harness.transfers.isEmpty())

        updater.download(release)
        runCurrent()
        assertFalse(updater.cancel(newer.key))
        assertFalse(updater.installAndAwait(newer.key, installer))
        assertFalse(updater.download(release))
        runCurrent()

        assertEquals(UpdateState.Ready(release), updater.target.value)
        assertEquals(1, harness.transfers.size)
        assertTrue(installer.launched.isEmpty())
    }

    private suspend fun TestScope.recovered(): AppUpdater =
        harness.updater(backgroundScope).also {
            it.reconcile()
            runCurrent()
        }

    private suspend fun TestScope.ready(): AppUpdater {
        val updater = recovered()
        updater.download(release)
        runCurrent()
        return updater
    }

    private fun AppUpdater.acquiring() =
        (target.value as UpdateState.Acquiring).let { Triple(it.release, it.progress, it.phase) }

    private fun UpdateState.failed() = (this as UpdateState.Idle).failure?.let { it.release to it.message }
}
