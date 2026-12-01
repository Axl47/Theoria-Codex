package com.theoriacodex.app.update

import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val DOWNLOAD_FAILED = "Could not download update APK"
private const val INVALID_APK = "Downloaded update is invalid"
private const val UPDATE_FAILED = "Could not update app"
private const val LAUNCH_FAILED = "Could not launch Android installer"
private const val SETTINGS_FAILED = "Could not open install permission settings"
private const val PERMISSION_DENIED = "Install permission was not granted"

internal class UpdateTargetOwner(
    private val files: ApkDownloadManager,
    private val validator: ApkValidator,
    private val stateStore: UpdateStateStore,
    private val scope: CoroutineScope,
    private val installedVersionCode: () -> Int,
    private val io: CoroutineContext,
    private val main: CoroutineContext,
) {
    private enum class Finding { Stored, Valid, Invalid }

    private val custody = Mutex()
    private val granted = mutableSetOf<UpdateKey>()
    private val untidy = Channel<Unit>(Channel.CONFLATED)
    private val mutableState = MutableStateFlow<UpdateState>(UpdateState.Unloaded)
    val state: StateFlow<UpdateState> = mutableState.asStateFlow()

    init {
        scope.launch(io) { for (signal in untidy) custody.withLock { tidy() } }
    }

    fun download(release: RemoteUpdate): Boolean {
        val job = scope.launch(io, CoroutineStart.LAZY) { acquire(release.key) }
        val claimed = transition { current ->
            UpdateState.Acquiring(release, job).takeIf { current is UpdateState.Idle && release.isIdentified }
        } != null
        if (claimed) job.start() else job.cancel()
        return claimed
    }

    fun cancel(key: UpdateKey): Boolean {
        val (previous) = transition { current ->
            if (current.release?.key != key) return@transition null
            when (current) {
                is UpdateState.Acquiring ->
                    UpdateState.Idle().takeUnless { current.phase == AcquisitionPhase.Committing }
                is UpdateState.Preparing -> UpdateState.Ready(current.release)
                is UpdateState.Idle, is UpdateState.Ready, UpdateState.Unloaded -> null
            }
        } ?: return false
        (previous as? UpdateState.Acquiring)?.claim?.cancel()
        return true
    }

    fun clearFailure(shown: UpdateFailure): Boolean =
        transition { current ->
            UpdateState.Idle().takeIf { current is UpdateState.Idle && current.failure === shown }
        } != null

    fun install(
        key: UpdateKey,
        installer: ApkInstaller,
        host: CoroutineScope,
        handedOff: suspend () -> Unit,
    ): Boolean {
        val (_, claim) = transition { current ->
            (current as? UpdateState.Ready)?.takeIf { it.release.key == key }
                ?.let { UpdateState.Preparing(it.release) }
        } ?: return false
        host.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                runCatchingPreservingCancellation { withContext(io) { handOff(claim, installer) } }.onFailure { error ->
                    Diagnostics.report("update", UPDATE_FAILED, error)
                    move(claim) { UpdateState.Ready(claim.release, UPDATE_FAILED) }
                }
            } finally {
                move(claim) { UpdateState.Ready(claim.release) }
            }
            handedOff()
        }
        return true
    }

    fun permissionResult(key: UpdateKey?, allowed: Boolean) {
        transition { current ->
            (current as? UpdateState.Ready)?.takeIf { it.release.key == key }
                ?.copy(error = PERMISSION_DENIED.takeUnless { allowed })
        }
    }

    suspend fun recover() = withContext(io) {
        if (mutableState.value != UpdateState.Unloaded) return@withContext
        custody.withLock {
            if (mutableState.value != UpdateState.Unloaded) return@withContext
            files.sweepLeftovers()
        }
        val installed = installedVersionCode()
        val found = inspect(installed)
        val recovered = custody.withLock {
            if (mutableState.value != UpdateState.Unloaded) return@withContext
            val ready = found?.let { (release, finding) -> adopt(release, finding, installed) }
            transition { ready?.let { UpdateState.Ready(it) } ?: UpdateState.Idle() }
            untidy.trySend(Unit)
            ready
        } ?: return@withContext
        withContext(NonCancellable) {
            retire(stateStore.snapshot().releaseFeedCache?.entries, only = recovered.key)
        }
    }

    suspend fun reconcile(installed: Int) = withContext(io) {
        custody.withLock {
            granted.removeAll { it.versionCode <= installed }
            drop { it.versionCode <= installed }
        }
        untidy.trySend(Unit)
    }

    fun retire(releases: List<RemoteUpdate>?, only: UpdateKey? = null) {
        val installed = installedVersionCode()
        val newest = releases?.newestRelease()?.takeIf { it.isInstallable(installed) }?.key
        drop { it.key != newest && (only == null || it.key == only) }
    }

    private fun drop(stale: (RemoteUpdate) -> Boolean) {
        val (previous) = transition { current ->
            UpdateState.Idle().takeIf { current.release?.let(stale) == true }
        } ?: return
        (previous as? UpdateState.Acquiring)?.claim?.cancel()
    }

    private suspend fun acquire(key: UpdateKey) {
        val job = currentCoroutineContext().job
        var staged: File? = null
        try {
            runCatchingPreservingCancellation {
                val release = begin(job, key) ?: return@runCatchingPreservingCancellation
                if (custody.withLock { !files.apk(key).isFile }) staged = files.newStagingFile()
                produce(job, release, staged)
            }.onFailure { error -> fail(job, UPDATE_FAILED, error) }
        } finally {
            staged?.delete()
        }
    }

    private suspend fun begin(job: Job, key: UpdateKey): RemoteUpdate? {
        if (mutableState.value.token !== job) return null
        val installed = installedVersionCode()
        val snapshot = stateStore.snapshot()
        val release = snapshot.admissibleTarget(installed)?.takeIf { it.key == key }
        val admitted = release != null && (
            !snapshot.hasDecision(key.releaseId) ||
                commit(job, release, installed) { it.withoutDecision(key.releaseId) }
            )
        if (!admitted) {
            move(job) { UpdateState.Idle() }
            return null
        }
        return release.takeIf { move(job) { UpdateState.Acquiring(release, job) } }
    }

    private suspend fun produce(job: Job, release: RemoteUpdate, staged: File?) {
        if (staged != null) {
            val transfer = files.stage(release, staged) { progress -> reportProgress(job, progress) }
            transfer.exceptionOrNull()?.let { error ->
                fail(job, DOWNLOAD_FAILED, error)
                return
            }
        }
        if (!advance(job, release, AcquisitionPhase.Verifying)) return
        val invalid = validator.validate(staged ?: files.apk(release.key), release.versionCode).exceptionOrNull()
        val installed = installedVersionCode()
        custody.withLock { settle(job, release, staged, invalid, installed) }
    }

    private fun advance(job: Job, release: RemoteUpdate, phase: AcquisitionPhase): Boolean =
        move(job) { UpdateState.Acquiring(release, job, phase = phase) }

    private fun reportProgress(job: Job, progress: Float?) {
        move(job) { current ->
            if (current is UpdateState.Acquiring && current.phase == AcquisitionPhase.Transferring) {
                current.copy(progress = progress)
            } else {
                current
            }
        }
    }

    private suspend fun settle(job: Job, release: RemoteUpdate, staged: File?, invalid: Throwable?, installed: Int) {
        if (!advance(job, release, AcquisitionPhase.Committing)) return
        if (invalid != null) return discard(job, release.key, invalid)
        staged?.let { files.publish(it, release.key) }
        val admitted = commit(job, release, installed) { it.withPendingTarget(release.key) }
        move(job) {
            if (admitted) UpdateState.Ready(release) else UpdateState.Idle(UpdateFailure(release, UPDATE_FAILED))
        }
    }

    private suspend fun handOff(claim: UpdateState.Preparing, installer: ApkInstaller) {
        if (!installer.hasInstallPermission()) {
            present(claim, installer, SETTINGS_FAILED) { installer.openPermissionSettings() }
            return
        }
        val release = claim.release
        val invalid = validator.validate(files.apk(release.key), release.versionCode).exceptionOrNull()
        val installed = installedVersionCode()
        custody.withLock {
            if (mutableState.value !== claim) return
            if (invalid != null) {
                discard(claim, release.key, invalid)
            } else {
                launchInstaller(claim, installer, installed)
            }
        }
    }

    private suspend fun launchInstaller(claim: UpdateState.Preparing, installer: ApkInstaller, installed: Int) {
        val release = claim.release
        val launch = runCatching { installer.prepareInstaller(files.apk(release.key)) }.getOrElse { error ->
            Diagnostics.report("update", LAUNCH_FAILED, error)
            move(claim) { UpdateState.Ready(release, LAUNCH_FAILED) }
            return
        }
        val notes = release.installationNotes(installed)
        val recorded = commit(claim, release, installed) {
            it.copy(pendingPostInstallChangelog = notes).withPendingTarget(release.key)
        }
        if (!recorded) {
            move(claim) { UpdateState.Idle() }
            return
        }
        present(claim, installer, LAUNCH_FAILED) {
            launch()
            granted += release.key
        }
    }

    private suspend fun present(
        claim: UpdateState.Preparing,
        installer: ApkInstaller,
        failure: String,
        open: () -> Unit,
    ) = withContext(main) {
        val opened = runCatching { if (installer.canPresent() && mutableState.value === claim) open() }
        opened.exceptionOrNull()?.let { Diagnostics.report("update", failure, it) }
        move(claim) { UpdateState.Ready(claim.release, failure.takeIf { opened.isFailure }) }
    }

    private inline fun <T : UpdateState> transition(change: (UpdateState) -> T?): Pair<UpdateState, T>? {
        while (true) {
            val current = mutableState.value
            val next = change(current) ?: return null
            if (mutableState.compareAndSet(current, next)) {
                if (current.claimed != next.claimed) untidy.trySend(Unit)
                return current to next
            }
        }
    }

    private val UpdateState.claimed: UpdateKey?
        get() = takeUnless { it is UpdateState.Idle }?.release?.key

    private val UpdateState.token: Any?
        get() = when (this) {
            is UpdateState.Acquiring -> claim
            is UpdateState.Preparing, UpdateState.Unloaded -> this
            else -> null
        }

    private fun move(token: Any, next: (UpdateState) -> UpdateState): Boolean =
        transition { current -> current.takeIf { it.token === token }?.let(next) } != null

    private fun fail(token: Any, message: String, error: Throwable): Boolean {
        val failed = move(token) { current ->
            UpdateState.Idle(current.release?.let { UpdateFailure(it, message) })
        }
        if (failed) Diagnostics.report("update", message, error)
        return failed
    }

    private fun discard(token: Any, key: UpdateKey, invalid: Throwable) {
        if (fail(token, invalid.message ?: INVALID_APK, invalid)) delete(key)
    }

    private suspend fun inspect(installed: Int): Pair<RemoteUpdate, Finding>? {
        val snapshot = stateStore.snapshot()
        val release = snapshot.admissibleTarget(installed) ?: return null
        val file = files.apk(release.key)
        if (!file.isFile) return null
        if (snapshot.isPendingTarget(release.key)) return release to Finding.Stored
        val valid = validator.validate(file, release.versionCode).isSuccess
        return release to if (valid) Finding.Valid else Finding.Invalid
    }

    private suspend fun adopt(release: RemoteUpdate, finding: Finding, installed: Int): RemoteUpdate? =
        when (finding) {
            Finding.Stored -> release
            Finding.Valid -> release.takeIf {
                runCatchingPreservingCancellation {
                    commit(UpdateState.Unloaded, release, installed) { it.withPendingTarget(release.key) }
                }.getOrDefault(false)
            }
            Finding.Invalid -> {
                delete(release.key)
                null
            }
        }

    private suspend fun commit(
        claim: Any,
        release: RemoteUpdate,
        installed: Int,
        change: (UpdateStateSnapshot) -> UpdateStateSnapshot,
    ): Boolean {
        var admitted = false
        stateStore.update { current ->
            admitted = mutableState.value.token === claim &&
                current.admissibleTarget(installed)?.key == release.key
            if (admitted) change(current) else current
        }
        return admitted
    }

    private suspend fun tidy() {
        val current = mutableState.value
        if (current == UpdateState.Unloaded) return
        val claimed = current.claimed
        files.prune(keep = granted + listOfNotNull(claimed))
        val stale = { snapshot: UpdateStateSnapshot ->
            snapshot.hasPendingTarget && (claimed == null || !snapshot.isPendingTarget(claimed))
        }
        runCatchingPreservingCancellation {
            if (stale(stateStore.snapshot())) {
                stateStore.update { if (stale(it)) it.withPendingTarget(null) else it }
            }
        }.onFailure { Diagnostics.report("update", "Pending update could not be cleared", it) }
    }

    private fun delete(key: UpdateKey) {
        files.apk(key).delete()
        granted -= key
    }
}

private fun UpdateStateSnapshot.hasDecision(releaseId: Long): Boolean =
    ignoredReleaseId == releaseId || remindLaterReleaseId == releaseId

private fun UpdateStateSnapshot.withoutDecision(releaseId: Long): UpdateStateSnapshot {
    val reminded = remindLaterReleaseId == releaseId
    return copy(
        ignoredReleaseId = ignoredReleaseId.takeUnless { it == releaseId },
        remindLaterReleaseId = remindLaterReleaseId.takeUnless { reminded },
        remindLaterUntilEpochMs = remindLaterUntilEpochMs.takeUnless { reminded },
    )
}
