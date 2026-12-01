package com.theoriacodex.app.update

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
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

class UpdateRecoveryTest {
    @get:Rule val temporary = TemporaryFolder()

    private val harness by lazy { UpdateHarness(temporary.root).apply { publish(release) } }
    private val release get() = harness.release
    private val newer get() = harness.newer

    @Test
    fun `a committed update is ready after a restart without being validated or downloaded (ADR 0204)`() = runTest {
        write(release)
        commit(release.key)

        val updater = recovered()

        assertEquals(UpdateState.Ready(release), updater.target.value)
        assertTrue(harness.validator.inspected.isEmpty())
        assertTrue(harness.transfers.isEmpty())
    }

    @Test
    fun `a file published but not committed is adopted once it validates (ADR 0204)`() = runTest {
        write(release)

        val updater = recovered()

        assertEquals(UpdateState.Ready(release), updater.target.value)
        assertEquals(listOf(harness.apk(release)), harness.validator.inspected)
        assertEquals(release.key, harness.pendingTarget())
    }

    @Test
    fun `a file published but not committed is deleted when it does not validate (ADR 0204)`() = runTest {
        write(release)
        harness.validator.rejection = "Downloaded update is invalid"
        val updater = harness.updater(backgroundScope)

        updater.reconcile()

        assertEquals(UpdateState.Idle(), updater.target.value)
        assertTrue(harness.files.updateFiles().isEmpty())
        assertNull(harness.pendingTarget())
    }

    @Test
    fun `an adoption that cannot be stored deletes the file`() = runTest {
        write(release)
        harness.store.failWrites = true

        val updater = recovered()

        assertEquals(UpdateState.Idle(), updater.target.value)
        assertTrue(harness.files.updateFiles().isEmpty())
    }

    @Test
    fun `a stop between storing the changelog and launching leaves the update ready and unannounced`() = runTest {
        write(release)
        commit(release.key)
        harness.store.snapshot = harness.store.snapshot.copy(
            pendingPostInstallChangelog = release.installationNotes(fromVersionCode = 10),
        )

        val updater = recovered()

        assertEquals(UpdateState.Ready(release), updater.target.value)
        assertEquals(InstalledNotes(), updater.installedNotes.value)
        assertTrue(harness.installer.launched.isEmpty())
    }

    @Test
    fun `orphaned partials and superseded files are removed and unrelated files are kept (ADR 0204)`() = runTest {
        write(release)
        commit(release.key)
        val removed = listOf("update-123.part", "update-99-9.apk", "update-100-12.apk", LEGACY_APK, "$LEGACY_APK.part")
        val kept = listOf("notes.txt", "update-1-2.apk.backup", "other.apk")
        (removed + kept).forEach { harness.files.updateFile(it).writeText("old") }
        val sibling = temporary.root.resolve("theoria_codex/update-9-9.apk").apply { writeText("elsewhere") }

        recovered()

        assertEquals((kept + harness.apkName(release)).sorted(), harness.files.updateFiles())
        assertTrue(sibling.exists())
    }

    @Test
    fun `the old shared download is removed and the release is offered again`() = runTest {
        harness.files.updateFile(LEGACY_APK).writeText("downloaded by the previous build")
        commit(release.key)

        val updater = recovered()

        assertEquals(UpdateState.Idle(), updater.target.value)
        assertTrue(harness.files.updateFiles().isEmpty())
        assertNull(harness.pendingTarget())
        assertEquals(release, updater.checkForEligibleUpdate().getOrThrow())
    }

    @Test
    fun `a partial or mismatched pending pair alone never makes an update ready`() = runTest {
        for ((releaseId, versionCode) in listOf(release.releaseId to null, null to 11, 7L to 11)) {
            harness.store.snapshot = harness.store.snapshot.copy(
                pendingInstallReleaseId = releaseId,
                pendingInstallVersionCode = versionCode,
            )

            val updater = recovered()

            assertEquals(UpdateState.Idle(), updater.target.value)
            assertNull(harness.store.snapshot.pendingInstallReleaseId)
            assertNull(harness.store.snapshot.pendingInstallVersionCode)
        }
    }

    @Test
    fun `a mismatched pending pair does not exempt the file from validation`() = runTest {
        write(release)
        commit(UpdateKey(release.releaseId, 99))
        harness.validator.rejection = "Downloaded update is invalid"

        assertEquals(UpdateState.Idle(), recovered().target.value)
        assertTrue(harness.files.updateFiles().isEmpty())
    }

    @Test
    fun `an older release's file is never recovered once a newer one is cached`() = runTest {
        write(release)
        commit(release.key)
        harness.publish(newer, release)

        val updater = recovered()

        assertEquals(UpdateState.Idle(), updater.target.value)
        assertTrue(harness.files.updateFiles().isEmpty())
        assertNull(harness.pendingTarget())
    }

    @Test
    fun `without a cached list there is no target and every owned file goes`() = runTest {
        write(release)
        commit(release.key)
        harness.store.snapshot = harness.store.snapshot.copy(releaseFeedCache = null)
        harness.feed.answer = { ReleaseFeedResponse.NotModified }

        val updater = recovered()

        assertEquals(UpdateState.Idle(), updater.target.value)
        assertTrue(harness.files.updateFiles().isEmpty())
        assertNull(harness.pendingTarget())
    }

    @Test
    fun `a cached release without an identity or download address is never a target`() = runTest {
        for (incomplete in listOf(release.copy(releaseId = 0L), release.copy(assetDownloadUrl = ""))) {
            harness.publish(incomplete)

            val updater = recovered()
            updater.download(incomplete)
            runCurrent()

            assertEquals(UpdateState.Idle(), updater.target.value)
            assertNull(updater.checkForEligibleUpdate().getOrThrow())
            assertTrue(harness.transfers.isEmpty())
        }
    }

    @Test
    fun `a cancelled caller does not make recovery run again over a running download (ADR 0204)`() {
        val callers = SteppedDispatcher()
        val files = SteppedDispatcher()
        val process = CoroutineScope(callers + SupervisorJob())
        val updater = harness.updater(process, io = files)
        fun drain() {
            while (!callers.isIdle || !files.isIdle) {
                callers.drain()
                files.drain()
            }
        }
        val first = process.launch { updater.reconcile() }
        while (updater.target.value == UpdateState.Unloaded) if (files.isIdle) callers.step() else files.step()
        first.cancel()
        drain()
        harness.transport = ApkTransport { _, target, _ ->
            target.writeText("half")
            awaitCancellation()
        }
        updater.download(release)
        drain()

        process.launch { updater.reconcile() }
        drain()

        assertEquals(listOf("half"), harness.files.updateFiles().map { harness.files.updateFile(it).readText() })
        process.cancel()
        drain()
    }

    @Test
    fun `installed notes and release history never wait on update files (ADR 0204)`() = runTest {
        val notes = release.installationNotes(fromVersionCode = 10)
        harness.installed = release.versionCode
        harness.publish(newer, release)
        harness.store.snapshot = harness.store.snapshot.copy(pendingPostInstallChangelog = notes)
        write(newer)
        val validated = CompletableDeferred<Unit>()
        harness.validator.beforeAnswer = { validated.await() }
        val updater = harness.updater(backgroundScope)

        val check = async { updater.checkForEligibleUpdate() }
        runCurrent()

        assertFalse(check.isCompleted)
        assertEquals(notes, updater.installedNotes.value.unseen)
        assertEquals(listOf(newer, release), updater.releaseHistory())

        validated.complete(Unit)
        assertEquals(newer, check.await().getOrThrow())
        assertEquals(UpdateState.Ready(newer), updater.target.value)
    }

    @Test
    fun `a recovery that loses to another one changes nothing (ADR 0204)`() = runTest {
        write(release)
        val slow = CompletableDeferred<Unit>()
        var checks = 0
        harness.validator.beforeAnswer = { if (++checks == 1) slow.await() }
        val updater = harness.updater(backgroundScope)
        backgroundScope.launch { updater.reconcile() }
        runCurrent()
        backgroundScope.launch { updater.reconcile() }
        runCurrent()
        assertEquals(UpdateState.Ready(release), updater.target.value)

        harness.validator.rejection = "bad"
        slow.complete(Unit)
        runCurrent()

        assertEquals(UpdateState.Ready(release), updater.target.value)
        assertEquals(listOf(harness.apkName(release)), harness.files.updateFiles())
    }

    @Test
    fun `a recovery cancelled before it publishes can run again (ADR 0204)`() = runTest {
        write(release)
        val gate = CompletableDeferred<Unit>()
        harness.validator.beforeAnswer = { gate.await() }
        val updater = harness.updater(backgroundScope)
        val first = backgroundScope.launch { updater.reconcile() }
        runCurrent()
        first.cancel()
        runCurrent()
        assertEquals(UpdateState.Unloaded, updater.target.value)

        harness.validator.beforeAnswer = {}
        updater.reconcile()
        runCurrent()

        assertEquals(UpdateState.Ready(release), updater.target.value)
    }

    @Test
    fun `a new release list is published while recovery is still validating (ADR 0204)`() = runTest {
        write(release)
        val gate = CompletableDeferred<Unit>()
        harness.validator.beforeAnswer = { gate.await() }
        val updater = harness.updater(backgroundScope)
        backgroundScope.launch { updater.reconcile() }
        runCurrent()
        harness.feed.serve(newer, release)

        updater.releaseHistory()
        runCurrent()

        assertEquals(ReleaseFeedState(listOf(newer, release), ReleaseFeedPhase.Cached), updater.feed.value)
        gate.complete(Unit)
        runCurrent()
        assertEquals(UpdateState.Idle(), updater.target.value)
        assertTrue(harness.files.updateFiles().isEmpty())
    }

    private suspend fun TestScope.recovered(): AppUpdater =
        harness.updater(backgroundScope).also {
            it.reconcile()
            runCurrent()
        }

    private fun write(release: RemoteUpdate) = harness.apk(release).writeText(apkBytes(release))

    private fun commit(key: UpdateKey) {
        harness.store.snapshot = harness.store.snapshot.withPendingTarget(key)
    }
}
