package com.theoriacodex.app.update

import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UpdateRetirementTest {
    @get:Rule val temporary = TemporaryFolder()

    private val harness by lazy { UpdateHarness(temporary.root).apply { publish(release) } }
    private val release get() = harness.release
    private val newer get() = harness.newer
    private val installer get() = harness.installer

    @Test
    fun `a newer release found while a stored update is recovered is not restored (ADR 0204)`() = runTest {
        write(release)
        harness.store.snapshot = harness.store.snapshot.withPendingTarget(release.key)
        val owner = owner()
        harness.store.afterRead = {
            harness.store.afterRead = {}
            discover(owner)
        }

        owner.recover()
        runCurrent()

        assertRetired(owner)
    }

    @Test
    fun `a newer release found while an unstored update is adopted is not restored (ADR 0204)`() = runTest {
        write(release)
        val owner = owner()
        harness.store.afterWrite = { _, _ ->
            harness.store.afterWrite = { _, _ -> }
            discover(owner)
        }

        owner.recover()
        runCurrent()

        assertRetired(owner)
    }

    @Test
    fun `a recovery whose caller leaves after publishing still checks the winner (ADR 0204)`() = runTest {
        write(release)
        val owner = owner()
        val held = CompletableDeferred<Unit>()
        harness.store.afterWrite = { _, _ ->
            harness.store.afterWrite = { _, _ -> }
            discover(owner)
            backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
                harness.store.duringWrite = { held.await() }
                harness.store.update { it }
            }
        }
        val caller = backgroundScope.launch { owner.recover() }
        runCurrent()
        assertEquals(UpdateState.Ready(release), owner.state.value)

        caller.cancel()
        harness.store.duringWrite = {}
        held.complete(Unit)
        runCurrent()

        assertRetired(owner)
    }

    @Test
    fun `a download started while recovery re-checks the winner is left running (ADR 0204)`() = runTest {
        write(release)
        harness.store.snapshot = harness.store.snapshot.withPendingTarget(release.key)
        val owner = owner()
        var reads = 0
        harness.store.afterRead = {
            if (++reads == 2) {
                discover(owner)
                owner.download(newer)
            }
        }

        owner.recover()
        runCurrent()

        assertEquals(UpdateState.Ready(newer), owner.state.value)
    }

    @Test
    fun `nothing is cleaned up before recovery has decided (ADR 0204)`() = runTest {
        write(release)
        harness.store.snapshot = harness.store.snapshot.withPendingTarget(release.key)

        owner().reconcile(harness.installed)
        runCurrent()

        assertEquals(listOf(harness.apkName(release)), harness.files.updateFiles())
        assertEquals(release.key, harness.pendingTarget())
    }

    @Test
    fun `a newer release found once the handoff is stored opens no installer (ADR 0204)`() = runTest {
        val owner = ready()
        harness.store.afterWrite = { _, _ ->
            harness.store.afterWrite = { _, _ -> }
            discover(owner)
        }

        owner.install(release.key, installer, backgroundScope) {}
        runCurrent()

        assertTrue(installer.launched.isEmpty())
        assertRetired(owner)
    }

    @Test
    fun `a newer release found as the installer opens keeps the handed-off file (ADR 0204)`() = runTest {
        val owner = ready()
        installer.onLaunch = { discover(owner) }

        owner.install(release.key, installer, backgroundScope) {}
        runCurrent()

        assertEquals(listOf(harness.apk(release)), installer.launched)
        assertEquals(UpdateState.Idle(), owner.state.value)
        assertEquals(listOf(harness.apkName(release)), harness.files.updateFiles())
        assertNull(harness.pendingTarget())
    }

    private fun TestScope.owner(): UpdateTargetOwner {
        val dispatcher = backgroundScope.coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        return UpdateTargetOwner(
            files = ApkDownloadManager(FilesContext(temporary.root), LEGACY_APK, harness.transport, io = dispatcher),
            validator = harness.validator,
            stateStore = harness.store,
            scope = backgroundScope,
            installedVersionCode = { harness.installed },
            io = dispatcher,
            main = dispatcher,
        )
    }

    private suspend fun TestScope.ready(): UpdateTargetOwner {
        val owner = owner()
        owner.recover()
        owner.download(release)
        runCurrent()
        return owner
    }

    private fun discover(owner: UpdateTargetOwner) {
        harness.publish(newer, release)
        owner.retire(listOf(newer, release))
    }

    private fun assertRetired(owner: UpdateTargetOwner) {
        assertEquals(UpdateState.Idle(), owner.state.value)
        assertTrue(harness.files.updateFiles().isEmpty())
        assertNull(harness.pendingTarget())
    }

    private fun write(release: RemoteUpdate) = harness.apk(release).writeText(apkBytes(release))
}
