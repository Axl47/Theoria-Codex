package com.theoriacodex.app.update

import java.io.File
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private const val SEEDS = 2_000
private const val ACTIONS = 80
private const val QUIET_EVERY = 16
private const val SLOW_ODDS = 8
private const val CHURN_LEVELS = 6
private const val CUT_RENAME = 3
private const val CUT_WRITE = 12
private const val CUT_PREPARE = 6
private const val FIRST_VERSION = 11
private const val SHOWN_URL = "https://example.com/shown.apk"

@OptIn(ExperimentalCoroutinesApi::class)
class UpdateInterleavingTest {
    @get:Rule val temporary = TemporaryFolder()

    private val reached = mutableMapOf<String, Int>()

    private class Task(val work: Runnable, var slow: Boolean)

    private class Queued(private val tasks: MutableList<Task>, private val random: Random) : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.add(Task(block, slow = random.nextInt(4) == 0))
        }
    }

    @Test
    fun `random orders of discovery, commands, failures and restarts keep every update invariant (ADR 0204)`() {
        repeat(SEEDS) { seed ->
            val files = temporary.newFolder("seed-$seed")
            try {
                Run(files, Random(seed)).play()
            } catch (failure: AssertionError) {
                throw AssertionError("seed $seed: ${failure.message}", failure)
            }
            files.deleteRecursively()
        }
        val expected = setOf(
            "launched", "launch failed", "ready", "rejected", "retired", "restarted", "adopted",
            "installed", "cancelled", "withdrawn", "write failed", "settings",
            "granted file outlived its target", "burst", "command before recovery", "cancelled while verifying",
            "downloaded again after a cancel", "cancelled before its body ran", "caller cancelled",
            "startup caller cancelled after recovery published", "published", "cut before a rename",
            "cancel refused past the commit point", "cancelled during a write", "promoted",
            "installed in process", "dismissed", "released during recovery",
        )
        assertEquals(emptySet<String>(), expected - reached.keys)
    }

    private fun note(event: String) {
        reached.merge(event, 1, Int::plus)
    }

    private inner class Gate(val open: CompletableDeferred<Boolean> = CompletableDeferred())

    private inner class Run(private val files: File, private val random: Random) {
        private val harness = UpdateHarness(files)
        private val releases = mutableListOf(release(FIRST_VERSION))
        private var nextVersion = FIRST_VERSION + 1
        private val transfers = mutableListOf<Gate>()
        private val validations = mutableListOf<Gate>()
        private val writes = mutableListOf<Gate>()
        private val commits = mutableListOf<Gate>()
        private var holdWrites = random.nextBoolean()
        private val transferring = mutableSetOf<Job>()
        private val callers = mutableListOf<Job>()
        private val unstarted = mutableSetOf<UpdateKey>()
        private var tasks = mutableListOf<Task>()
        private val pace = 1 + random.nextInt(9)
        private val churn = random.nextInt(CHURN_LEVELS)
        private var startup: Job? = null
        private var installerShowing = false
        private val claims = mutableSetOf<Job>()
        private val hosts = mutableSetOf<Job>()
        private val handoffs = mutableMapOf<UpdateState, Job>()
        private val revoked = mutableSetOf<Job>()
        private val staged = mutableMapOf<File, Job>()
        private val publishedBy = mutableMapOf<File, Job>()
        private val passes = mutableMapOf<Job, Pair<File, String>>()
        private var promised: PendingPostInstallChangelog? = null
        private var cleanedAfter = 0
        private var restarting = false
        private val granted = mutableMapOf<File, Pair<UpdateKey, String>>()
        private val rejected = mutableSetOf<File>()
        private val dropped = mutableSetOf<UpdateKey>()
        private var violation: Throwable? = null
        private val promotions = mutableListOf<Int>()
        private lateinit var process: CoroutineScope
        private lateinit var updater: AppUpdater

        fun play() {
            configure()
            harness.publish(*releases.toTypedArray())
            start()
            var actions = 0
            while (actions < ACTIONS) {
                if (runnable() && random.nextInt(10) < pace) {
                    step()
                    checkAlways()
                } else {
                    act()
                    checkAlways()
                    if (++actions % QUIET_EVERY == 0) settle()
                }
                assertTrue("two transfers are running", transferring.count { it.isActive } <= 1)
                if (tasks.isEmpty() && waiting().isEmpty()) checkNothingUnclaimed()
            }
            settle()
            process.cancel()
        }

        private fun configure() {
            harness.transport = ApkTransport { release, target, onProgress ->
                if (release.assetDownloadUrl == SHOWN_URL) violation = AssertionError("transferred the shown release")
                val running = currentCoroutineContext().job
                transferring += running
                owner(running, claims)?.let { staged[target] = it }
                try {
                    target.writeText("part")
                    onProgress(0.5f)
                    val delivered = await(transfers)
                    if (!target.isFile) violation = AssertionError("a running transfer lost its partial")
                    if (!delivered) throw IOException("connection reset")
                    target.writeText(apkBytes(release))
                } finally {
                    transferring -= running
                }
            }
            harness.store.beforeWrite = {
                if (random.nextInt(CUT_WRITE) == 0) cut()
                if (holdWrites && random.nextBoolean()) await(writes)
            }
            harness.store.duringWrite = {
                if (holdWrites && random.nextInt(3) == 0) await(commits)
            }
            harness.store.onTransform = { writer, before, after ->
                expect(before == after || owner(writer, revoked) == null) { "wrote after cancel returned true" }
                followPromise(before, after)
                checkNotesKept(before, after)
            }
            harness.store.afterWrite = { before, after ->
                val winner = after.releaseFeedCache?.entries?.newestRelease()?.versionCode
                val pending = after.pendingInstallVersionCode.takeIf { it != before.pendingInstallVersionCode }
                val notes = after.pendingPostInstallChangelog.takeIf { it != before.pendingPostInstallChangelog }
                listOfNotNull(pending, notes?.versionCode?.takeIf { it > harness.installed }).forEach { stored ->
                    if (stored != winner) violation = AssertionError("stored superseded $stored while $winner is newest")
                }
            }
        }

        private val validator = ApkValidator { file, version ->
            val caller = currentCoroutineContext().job
            val accepted = await(validations)
            val bytes = file.takeIf(File::isFile)?.readText()
            if (accepted && bytes != null && bytes.startsWith("apk ") && bytes.endsWith(" $version")) {
                owner(caller, hosts)?.let { passes[it] = file to bytes }
                Result.success(Unit)
            } else {
                rejected += file
                note("rejected")
                Result.failure(IOException("Downloaded update is invalid"))
            }
        }

        private fun owner(job: Job, owners: Set<Job>): Job? =
            generateSequence(job) { it.parent }.firstOrNull { it in owners }

        private fun expect(holds: Boolean, message: () -> String) {
            if (!holds && violation == null) violation = AssertionError(message())
        }

        private fun followPromise(before: UpdateStateSnapshot, after: UpdateStateSnapshot) {
            val notes = promised ?: return
            if (before.pendingPostInstallChangelog != notes || after.pendingPostInstallChangelog == notes) return
            if (after.lastInstalledChangelog == notes) return
            expect(after.pendingPostInstallChangelog != null || harness.installed > notes.versionCode) {
                "installed notes were dropped before promotion"
            }
            promised = null
        }

        private fun publish(source: File, target: File) {
            if (random.nextInt(CUT_RENAME) == 0) {
                note("cut before a rename")
                cut()
            }
            expect(staged[source] !in revoked) { "published after cancel returned true" }
            moveAtomically(source, target)
            staged[source]?.let { publishedBy[target] = it }
            note("published")
        }

        private fun cut() {
            if (restarting) return
            when (random.nextInt(4)) {
                0 -> burst()
                1 -> retap()
                else -> cancel()
            }
        }

        private suspend fun await(gates: MutableList<Gate>): Boolean {
            val gate = Gate().also(gates::add)
            try {
                return gate.open.await()
            } finally {
                gates.remove(gate)
            }
        }

        private fun start() {
            tasks = mutableListOf()
            val dispatcher = Queued(tasks, random)
            val failures = CoroutineExceptionHandler { _, error -> violation = error }
            process = CoroutineScope(dispatcher + SupervisorJob() + failures)
            val context = FilesContext(files)
            val io = Queued(tasks, random)
            updater = AppUpdater(
                context = context,
                feedClient = harness.feed,
                downloadManager = ApkDownloadManager(context, LEGACY_APK, harness.transport, io = io, move = ::publish),
                validator = validator,
                stateStore = harness.store,
                scope = process,
                installedVersionCodeProvider = { harness.installed },
                nowProvider = { harness.now },
                io = io,
                main = dispatcher,
            )
            val current = updater
            process.launch(Dispatchers.Unconfined) {
                current.target.collect { state ->
                    if (state is UpdateState.Ready && state.release.key in dropped) {
                        violation = AssertionError("${state.release.key} became ready after a cancel")
                    }
                }
            }
            process.launch(Dispatchers.Unconfined) {
                current.installedNotes.collect { notes ->
                    val unseen = notes.unseen ?: return@collect
                    expect(harness.store.snapshot.lastInstalledChangelog == unseen) { "showed notes that were not promoted" }
                }
            }
            startup = command { it.reconcile() }
        }

        private fun command(work: suspend (AppUpdater) -> Unit): Job {
            val current = updater
            return process.launch {
                try {
                    work(current)
                } catch (_: IOException) {
                    note("write failed")
                }
            }.also(callers::add)
        }

        private fun runnable(): Boolean =
            tasks.any { !it.slow } || (tasks.isNotEmpty() && random.nextInt(SLOW_ODDS) == 0)

        private fun step() {
            unstarted.clear()
            val next = tasks.filterNot(Task::slow).ifEmpty { tasks }.random(random)
            tasks.remove(next)
            next.work.run()
        }

        private fun cancelCaller() {
            callers.removeAll { it.isCompleted }
            val caller = (if (random.nextBoolean()) callers.firstOrNull() else callers.randomOrNull(random)) ?: return
            note("caller cancelled")
            if (caller === startup && updater.target.value != UpdateState.Unloaded) {
                note("startup caller cancelled after recovery published")
            }
            caller.cancel()
        }

        private fun act() {
            if (random.nextInt(10) < churn) return toggle()
            when (random.nextInt(100)) {
                in 0..10 -> download()
                in 11..20 -> install()
                in 21..31 -> complete()
                in 32..36 -> cancelCaller()
                in 37..42 -> cancelAndMaybePause()
                in 43..46 -> retap()
                in 47..50 -> burst()
                in 51..54 -> discoverNewer()
                in 55..56 -> withdrawNewest()
                in 57..59 -> command { it.checkForEligibleUpdate() }
                in 60..64 -> returnFromInstaller()
                in 65..67 -> finishInstall()
                in 68..69 -> command { it.reconcile() }
                in 70..71 -> command { it.permissionResult(random.nextBoolean()) }
                in 72..74 -> harness.installer.permitted = !harness.installer.permitted
                in 75..77 -> harness.store.failWrites = !harness.store.failWrites
                in 78..80 -> holdWrites = !holdWrites
                in 81..82 -> corruptFile()
                in 83..85 -> restart(installGranted = false)
                in 86..87 -> restart(installGranted = true)
                in 88..92 -> pause()
                in 93..94 -> dismiss()
                in 95..96 -> decide()
                in 97..99 -> browseHistory()
            }
        }

        private fun target(): UpdateKey =
            updater.target.value.release?.key?.takeIf { random.nextInt(8) > 0 }
                ?: (releases.firstOrNull() ?: release(FIRST_VERSION)).key

        private fun burst() {
            note("burst")
            repeat(2 + random.nextInt(3)) {
                when (random.nextInt(4)) {
                    0 -> download()
                    1 -> install()
                    else -> cancel()
                }
            }
        }

        private fun download() {
            val key = target()
            val before = updater.target.value
            if (before == UpdateState.Unloaded) note("command before recovery")
            val again = dropped.remove(key)
            val shown = release(key.versionCode).copy(assetDownloadUrl = SHOWN_URL)
            val queued = tasks.size
            val claimed = updater.download(shown)
            if (random.nextBoolean()) tasks.drop(queued).forEach { it.slow = true }
            expect((before is UpdateState.Idle) == claimed) { "Download from $before answered $claimed" }
            if (!claimed) return
            if (again) note("downloaded again after a cancel")
            unstarted += key
            val now = updater.target.value
            if (now is UpdateState.Acquiring) claims += now.claim
            expect(now is UpdateState.Acquiring && now.release.key == key) { "Download is not visible on return: $now" }
        }

        private fun cancel(): Boolean {
            val key = target()
            val before = updater.target.value
            val held = before.release?.key == key
            val owner = when (before) {
                is UpdateState.Acquiring -> before.claim
                is UpdateState.Preparing -> handoffs[before]
                else -> null
            }.takeIf { held }
            val cancelled = updater.cancel(key)
            val now = updater.target.value
            if (!cancelled) {
                expect(now == before) { "a refused cancel changed $before to $now" }
                if (held && before is UpdateState.Acquiring) note("cancel refused past the commit point")
                return false
            }
            when {
                before is UpdateState.Acquiring && before.phase == AcquisitionPhase.Verifying -> note("cancelled while verifying")
                before is UpdateState.Acquiring -> note("cancelled")
                before is UpdateState.Preparing -> note("withdrawn")
            }
            if (owner != null) {
                revoked += owner
                if (commits.isNotEmpty()) note("cancelled during a write")
                if (before is UpdateState.Acquiring && key in unstarted) note("cancelled before its body ran")
            }
            val claimed = now is UpdateState.Acquiring || now is UpdateState.Preparing
            expect(!claimed || now.release?.key != key) { "Cancel is not visible on return: $now" }
            if (now !is UpdateState.Ready || now.release.key != key) dropped += key
            return true
        }

        private fun cancelAndMaybePause() {
            val key = target()
            val before = updater.target.value
            if (!cancel() || before !is UpdateState.Acquiring || key in unstarted) return
            if (random.nextInt(3) == 0) pause()
        }

        private fun pause() {
            drain()
            checkAlways()
            checkNothingUnclaimed()
        }

        private fun toggle() {
            when (updater.target.value) {
                is UpdateState.Acquiring -> if (writes.isEmpty() && commits.isEmpty()) complete() else cancel()
                is UpdateState.Idle -> download()
                else -> complete()
            }
        }

        private fun retap() {
            cancel()
            download()
        }

        private fun complete() {
            val open = listOf(transfers, validations, writes, commits).flatten()
            if (open.isNotEmpty()) open.random(random).open.complete(random.nextInt(6) > 0)
        }

        private fun install() {
            val key = target()
            val ready = (updater.target.value as? UpdateState.Ready)?.release?.key == key
            val host = Job(process.coroutineContext.job)
            hosts += host
            val installer = object : ApkInstaller {
                override fun canPresent() = !installerShowing
                override fun hasInstallPermission() = harness.installer.permitted
                override fun prepareInstaller(apkFile: File): () -> Unit {
                    if (random.nextInt(CUT_PREPARE) == 0) cut()
                    return {
                        expect(host !in revoked) { "opened a screen after cancel returned true" }
                        launch(apkFile, key, host)
                    }
                }
                override fun openPermissionSettings() {
                    expect(host !in revoked) { "opened a screen after cancel returned true" }
                    installerShowing = true
                    note("settings")
                }
            }
            val claimed = updater.install(key, installer, CoroutineScope(process.coroutineContext + host))
            host.complete()
            callers += host
            if (claimed) {
                dropped -= key
                (updater.target.value as? UpdateState.Preparing)?.let { handoffs[it] = host }
            }
            if (ready) {
                val now = updater.target.value
                expect(now is UpdateState.Preparing && now.release.key == key) { "Install is not visible on return: $now" }
            }
        }

        private fun launch(apkFile: File, key: UpdateKey, host: Job) {
            runCatching { checkHandoff(apkFile, key, host) }.onFailure { violation = it }
            installerShowing = true
            if (random.nextInt(6) == 0) {
                note("launch failed")
                installerShowing = false
                throw IOException("no installer")
            }
            granted[apkFile] = key to apkFile.readText()
            rejected -= apkFile
            note("launched")
        }

        private fun checkHandoff(apkFile: File, key: UpdateKey, host: Job) {
            assertTrue("launched over a showing installer", !installerShowing)
            val (file, bytes) = checkNotNull(passes[host]) { "launched without validation" }
            assertEquals("validated another file", file, apkFile)
            assertEquals("launched bytes that were not validated", bytes, apkFile.readText())
            assertEquals("launched another release's file", "update-${key.releaseId}-${key.versionCode}.apk", apkFile.name)
            if (key.versionCode <= harness.installed) return
            assertEquals("changelog not stored", key.versionCode, harness.store.snapshot.pendingPostInstallChangelog?.versionCode)
            assertEquals("pending target not stored", key, harness.pendingTarget())
        }

        private fun finishInstall() {
            val version = granted.values.map { it.first.versionCode }.filter { it > harness.installed }
                .randomOrNull(random) ?: return
            pause()
            advance(version)
            note("installed in process")
            returnFromInstaller()
        }

        private fun advance(version: Int) {
            harness.installed = version
            promised = harness.store.snapshot.pendingPostInstallChangelog?.takeIf { it.versionCode == version }
        }

        private fun dismiss() {
            val shown = updater.installedNotes.value.unseen
            val notes = shown ?: harness.store.snapshot.pendingPostInstallChangelog ?: return
            if (shown != null) note("dismissed")
            command { it.dismissInstalledNotes(notes) }
        }

        private fun checkNotesKept(before: UpdateStateSnapshot, after: UpdateStateSnapshot) {
            val notes = before.pendingPostInstallChangelog ?: return
            if (after.pendingPostInstallChangelog != null || notes.versionCode < harness.installed) return
            expect(before.lastInstalledChangelog == notes) { "cleared notes that were not promoted" }
        }

        private fun decide() {
            val release = updater.target.value.release ?: releases.first()
            val skip = random.nextBoolean()
            command { if (skip) it.skip(release) else it.remindLater(release) }
        }

        private fun browseHistory() {
            releases.add(0, release(nextVersion++))
            harness.feed.serve(*releases.toTypedArray())
            harness.now += DiscoveryPolicy.SUCCESS_COOLDOWN_MS + 1L
            if (updater.target.value == UpdateState.Unloaded) note("released during recovery")
            command { it.releaseHistory() }
        }

        private fun returnFromInstaller() {
            installerShowing = false
            command { it.reconcile() }
        }

        private fun discoverNewer() {
            releases.add(0, release(nextVersion++))
            discover()
        }

        private fun withdrawNewest() {
            if (releases.size > 1) releases.removeAt(0)
            discover()
        }

        private fun discover() {
            harness.feed.serve(*releases.toTypedArray())
            harness.now += DiscoveryPolicy.MANUAL_DEBOUNCE_MS + 1L
            val before = updater.target.value.release
            command {
                it.checkNow()
                if (before != null && it.target.value.release == null) note("retired")
            }
        }

        private fun corruptFile() {
            if (updater.target.value is UpdateState.Preparing) return
            val file = files.resolve("theoria_codex/updates").listFiles().orEmpty()
                .filter { it.name.endsWith(".apk") }
                .sorted()
                .randomOrNull(random) ?: return
            file.writeText("corrupt")
            rejected += file
        }

        private fun restart(installGranted: Boolean) {
            checkAlways()
            val disk = files.resolve("theoria_codex/updates").listFiles().orEmpty().associateWith(File::readText)
            val stored = harness.store.snapshot
            restarting = true
            holdWrites = false
            process.cancel()
            while (tasks.isNotEmpty() || waiting().isNotEmpty()) {
                if (tasks.isEmpty()) waiting().forEach { it.open.complete(true) } else step()
            }
            restarting = false
            callers.clear()
            files.resolve("theoria_codex/updates").listFiles().orEmpty().forEach(File::delete)
            disk.forEach { (file, bytes) -> file.writeText(bytes) }
            harness.store.snapshot = stored
            promised = null
            val installable = granted.values.map { it.first.versionCode }.filter { it > harness.installed }
            if (installGranted && installable.isNotEmpty()) {
                advance(installable.random(random))
                note("installed")
            }
            disk.keys.forEach { file ->
                expect(publishedBy[file] !in revoked) { "a cancelled download's file survived into a restart" }
            }
            checkAlways()
            publishedBy.keys.retainAll(disk.keys)
            listOf(claims, hosts, revoked, dropped, rejected).forEach { it.clear() }
            listOf(handoffs, staged, passes, granted).forEach { it.clear() }
            installerShowing = false
            note("restarted")
            val committed = harness.pendingTarget()
            holdWrites = random.nextBoolean()
            start()
            command {
                it.reconcile()
                val recovered = it.target.value as? UpdateState.Ready
                if (recovered != null && recovered.release.key != committed) note("adopted")
            }
        }

        private fun checkAlways() {
            violation?.let { throw AssertionError(it.message, it) }
            granted.forEach { (file, grant) ->
                if (file !in rejected && grant.first.versionCode > harness.installed) {
                    assertTrue("handed-off ${file.name} was removed", file.isFile)
                    assertEquals("handed-off ${file.name} was rewritten", grant.second, file.readText())
                }
            }
            val promoted = harness.store.snapshot.lastInstalledChangelog?.versionCode
            if (promoted != null) {
                assertTrue("promoted a version that is not installed", promoted <= harness.installed)
                if (promotions.lastOrNull() != promoted) {
                    assertTrue("promoted $promoted twice or backwards", promotions.none { it >= promoted })
                    promotions += promoted
                }
            }
        }

        private fun settle() {
            holdWrites = false
            harness.store.failWrites = false
            pause()
            command { it.reconcile() }
            drain()
            checkAlways()
            checkQuiet()
            cleanedAfter = harness.store.failedWrites
            holdWrites = random.nextBoolean()
        }

        private fun waiting(): List<Gate> =
            listOf(transfers, validations, writes, commits).flatten().filterNot { it.open.isCompleted }

        private fun drain() {
            var rounds = 0
            while (tasks.isNotEmpty() || waiting().isNotEmpty()) {
                assertTrue("did not drain", ++rounds < 10_000)
                if (tasks.isEmpty()) waiting().forEach { it.open.complete(true) } else step()
            }
        }

        private fun checkQuiet() {
            assertEquals("a transfer outlived its target", 0, transferring.size)
            val state = updater.target.value
            assertTrue("did not settle: $state", state is UpdateState.Idle || state is UpdateState.Ready)
            checkNotes()
            val release = state.release
            if (release != null) {
                val winner = harness.store.snapshot.releaseFeedCache?.entries?.newestRelease()
                assertEquals("target is not the newest release", winner?.key, release.key)
                assertTrue("target is already installed", release.versionCode > harness.installed)
            }
            val target = (state as? UpdateState.Ready)?.let { harness.apk(it.release) }
            if (target != null) {
                assertTrue("ready without a file", target.isFile)
                note("ready")
            }
            if (granted.keys.any { it != target }) note("granted file outlived its target")
            checkNothingUnclaimed()
        }

        private fun checkNotes() {
            val stored = harness.store.snapshot
            val pending = stored.pendingPostInstallChangelog
            if (pending != null) {
                assertTrue("kept notes for a passed version", pending.versionCode >= harness.installed)
                val shown = updater.installedNotes.value.unseen
                if (pending.versionCode == harness.installed) {
                    assertEquals("installed notes were not promoted", pending, stored.lastInstalledChangelog)
                    assertEquals("installed notes are not shown", pending, shown)
                } else {
                    assertEquals("showed notes for a version that is not installed", null, shown)
                }
            }
            val expected = promised?.takeIf { it.versionCode == harness.installed } ?: return
            assertEquals("the installed update was not promoted", expected, stored.lastInstalledChangelog)
            note("promoted")
        }

        private fun checkNothingUnclaimed() {
            val state = updater.target.value
            if (state == UpdateState.Unloaded) return
            val held = state.release?.takeUnless { state is UpdateState.Idle }
            if (held != null && held.versionCode > harness.installed) {
                assertEquals("a held target is not stored as pending: $state", held.key, harness.pendingTarget())
            }
            if (state is UpdateState.Idle && harness.store.failedWrites == cleanedAfter) {
                assertEquals("idle with a pending target", null, harness.pendingTarget())
            }
            val claimed = state.takeUnless { it is UpdateState.Idle }?.release?.let(harness::apkName)
            val extra = files.updateFiles() - (granted.keys.map(File::getName) + listOfNotNull(claimed)).toSet()
            assertTrue("files belonging to nothing: $extra", extra.isEmpty())
        }

        private fun release(version: Int) = sampleRemote(releaseId = 100L + version, versionCode = version)
    }
}
