package com.theoriacodex.app.appshell

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.theoriacodex.app.sourceauth.CredentialStoreRecoveryState
import com.theoriacodex.app.ui.state.RouteStateOwner
import com.theoriacodex.app.update.ApkInstaller
import com.theoriacodex.app.update.AppUpdater
import com.theoriacodex.app.update.PendingPostInstallChangelog
import com.theoriacodex.app.update.ReleaseChangelogEntry
import com.theoriacodex.app.update.RemoteUpdate
import com.theoriacodex.app.update.UpdateCheckHeldException
import com.theoriacodex.app.update.UpdateFailure
import com.theoriacodex.app.update.UpdateKey
import com.theoriacodex.app.update.UpdateState
import com.theoriacodex.app.update.key
import com.theoriacodex.app.update.mergeReleaseHistory
import com.theoriacodex.app.update.release
import com.theoriacodex.app.update.toReleaseHistoryEntry
import com.theoriacodex.domain.coroutines.SoleJob
import com.theoriacodex.domain.coroutines.launchRecorded
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class AppShellUiState(
    val pendingIncomingUri: PendingIncomingUri? = null,
    val pendingSignIn: String? = null,
    val updateSheet: UpdateSheet? = null,
    val updateHistory: List<ReleaseChangelogEntry> = emptyList(),
    val updateTarget: UpdateState = UpdateState.Unloaded,
    val releases: List<RemoteUpdate>? = null,
    val postInstallChangelog: PendingPostInstallChangelog? = null,
    val postInstallReleaseHistory: List<ReleaseChangelogEntry> = emptyList(),
    val whatsNew: WhatsNew? = null,
) {
    val updateSheetContent: UpdateSheetContent?
        get() = updateSheet?.let { updateSheetContent(it, updateTarget, releases) }

    val updaterDialog: UpdaterDialog?
        get() = postInstallChangelog?.let(UpdaterDialog::Notes)
            ?: whatsNew?.let(UpdaterDialog::History)
            ?: updateSheetContent?.let(UpdaterDialog::Sheet)
}

internal sealed interface AppShellAction {
    data class AcceptIncomingUri(val uri: String) : AppShellAction
    data class ConsumeIncomingUri(val incoming: PendingIncomingUri) : AppShellAction
    data class AcceptSignInCallback(val uri: String) : AppShellAction
    data object ExternalEntry : AppShellAction
}

internal sealed interface AppShellEffect {
    data class UpdateFailed(val message: String) : AppShellEffect
    data class SignInFinished(val errorMessage: String?) : AppShellEffect
}

internal class AppShellViewModel @JvmOverloads constructor(
    private val savedStateHandle: SavedStateHandle,
    scopeOverride: CoroutineScope? = null,
) : ViewModel(), RouteStateOwner<AppShellUiState, AppShellAction, AppShellEffect> {
    private val workScope = scopeOverride ?: viewModelScope
    private var updateEnvironment: UpdateEnvironment? = null
    private val decisionJob = SoleJob(workScope)
    private val checkJob = SoleJob(workScope)
    private val incomingUriWorkflow = IncomingUriWorkflow(savedStateHandle)
    private val typeLookup = SoleJob(workScope)
    private var lookedUpArrival: Long? = null
    private var openingLink: Job? = null
    private var signInExchanges: Job? = null
    private var externalEntry = incomingUriWorkflow.pending.value != null || incomingUriWorkflow.signIn.value != null
    private val mutableState = MutableStateFlow(
        AppShellUiState(pendingIncomingUri = incomingUriWorkflow.pending.value, pendingSignIn = incomingUriWorkflow.signIn.value),
    )
    private val effectChannel = Channel<AppShellEffect>(capacity = Channel.BUFFERED)

    override val state: StateFlow<AppShellUiState> = mutableState.asStateFlow()
    override val effects: Flow<AppShellEffect> = effectChannel.receiveAsFlow()

    override fun onAction(action: AppShellAction) {
        when (action) {
            is AppShellAction.AcceptIncomingUri -> {
                openingLink?.cancel()
                incomingUriWorkflow.accept(action.uri)
                publishIncoming()
                withdrawOfferForExternalEntry()
            }
            is AppShellAction.AcceptSignInCallback -> {
                incomingUriWorkflow.acceptSignIn(action.uri)
                publishIncoming()
                withdrawOfferForExternalEntry()
            }
            is AppShellAction.ConsumeIncomingUri -> {
                incomingUriWorkflow.consume(action.incoming)
                publishIncoming()
            }
            AppShellAction.ExternalEntry -> withdrawOfferForExternalEntry()
        }
    }

    suspend fun openIncomingUri(incoming: PendingIncomingUri, open: suspend () -> Unit) {
        coroutineScope {
            launchRecorded(
                record = { next ->
                    openingLink?.cancel()
                    openingLink = next
                },
            ) {
                if (incomingUriWorkflow.pending.value == incoming) {
                    open()
                    onAction(AppShellAction.ConsumeIncomingUri(incoming))
                }
            }
        }
    }

    fun withdrawIncomingUri() {
        val pending = incomingUriWorkflow.pending.value ?: return
        openingLink?.cancel()
        onAction(AppShellAction.ConsumeIncomingUri(pending))
    }

    private fun publishIncoming() {
        mutableState.update {
            it.copy(pendingIncomingUri = incomingUriWorkflow.pending.value, pendingSignIn = incomingUriWorkflow.signIn.value)
        }
    }

    fun classifyIncomingUri(incoming: PendingIncomingUri, isCodexImport: suspend () -> Boolean) {
        val waiting = incomingUriWorkflow.pending.value == incoming && incoming.kind == IncomingUriKind.UNCLASSIFIED
        if (!waiting || lookedUpArrival == incoming.arrival) return
        lookedUpArrival = incoming.arrival
        typeLookup.launchReplacing {
            incomingUriWorkflow.classify(incoming, isCodexImport())
            publishIncoming()
        }
    }

    fun completeSignIns(recovery: Flow<CredentialStoreRecoveryState>, exchange: suspend (String) -> Result<Unit>) {
        if (signInExchanges != null) return
        signInExchanges = workScope.launch {
            incomingUriWorkflow.signIn.collectLatest { callback ->
                if (callback == null) return@collectLatest
                recovery.first { it == CredentialStoreRecoveryState.Ready }
                val failure = exchange(callback).exceptionOrNull()
                effectChannel.send(AppShellEffect.SignInFinished(failure?.let { it.message ?: "Unknown error" }))
                incomingUriWorkflow.consumeSignIn(callback)
                publishIncoming()
            }
        }
    }

    fun beginStartup(updater: AppUpdater, installedVersion: Int, enabled: Boolean) {
        if (updateEnvironment != null || !enabled) return
        val environment = UpdateEnvironment(updater, installedVersion)
        updateEnvironment = environment
        val checkedThisVisit = savedStateHandle.get<Int>(KEY_CHECKED_VERSION) == installedVersion
        savedStateHandle[KEY_CHECKED_VERSION] = installedVersion
        observeTarget(updater)
        observeInstalledNotes(environment)
        workScope.launch {
            quietly {
                updater.reconcile()
                restoreOperationSheet(updater.target.value)
                if (!checkedThisVisit) offerEligibleUpdate(environment)
            }
        }
    }

    fun downloadUpdate() {
        val updater = updateEnvironment?.updater ?: return
        val release = actionableRelease() ?: return
        if (updater.download(release)) markActed(updater, release.key)
    }

    fun installUpdate(installer: ApkInstaller, host: CoroutineScope) {
        val updater = updateEnvironment?.updater ?: return
        val release = actionableRelease() ?: return
        if (updater.install(release.key, installer, host)) markActed(updater, release.key)
    }

    fun skipUpdate() = decideOnOffer { updater, release -> updater.skip(release) }

    fun remindUpdateLater() = decideOnOffer { updater, release -> updater.remindLater(release) }

    fun continueCurrentVersion() {
        val updater = updateEnvironment?.updater ?: return
        val release = state.value.updateSheet?.release ?: return
        updater.cancel(release.key)
        val failed = (updater.target.value as? UpdateState.Idle)?.failure?.release?.key
        if (failed != release.key) dismissUpdateSheet()
    }

    fun dismissFailedUpdate(shown: UpdateFailure) {
        val updater = updateEnvironment?.updater ?: return
        if (updater.clearFailure(shown)) dismissUpdateSheet()
    }

    fun dismissUpdateSheet() {
        savedStateHandle.remove<String>(KEY_OPERATION)
        mutableState.update { it.copy(updateSheet = null, updateHistory = emptyList()) }
    }

    fun openWhatsNew(updater: AppUpdater) {
        dismissUpdateSheet()
        mutableState.update { it.copy(whatsNew = WhatsNew()) }
        workScope.launch {
            runCatchingPreservingCancellation { updater.releaseHistory() }.onFailure { error ->
                Diagnostics.report("update", "Release history could not be loaded", error)
                updateWhatsNew { it.copy(loadFailed = true) }
            }
        }
    }

    fun closeWhatsNew() {
        checkJob.cancel()
        mutableState.update { it.copy(whatsNew = null) }
    }

    fun checkForUpdates() {
        val updater = updateEnvironment?.updater ?: return
        if (state.value.whatsNew == null || checkJob.isBusy) return
        updateWhatsNew { WhatsNew(ManualCheck.Running) }
        checkJob.launchIfIdle {
            val outcome = manualCheck(updater)
            updateWhatsNew { it.copy(check = outcome) }
        }
    }

    fun downloadRelease(release: RemoteUpdate) {
        if (!decisionJob.isBusy) whatsNewCommand { it.download(release) }
    }

    fun cancelUpdate(key: UpdateKey) = whatsNewCommand { it.cancel(key) }

    fun installRelease(key: UpdateKey, installer: ApkInstaller, host: CoroutineScope) =
        whatsNewCommand { it.install(key, installer, host) }

    fun reconcileUpdate(updater: AppUpdater, permissionGranted: Boolean? = null) {
        workScope.launch {
            quietly {
                if (permissionGranted == null) updater.reconcile() else updater.permissionResult(permissionGranted)
            }
        }
    }

    fun dismissPostInstallChangelog() {
        val updater = updateEnvironment?.updater ?: return
        val notes = state.value.postInstallChangelog ?: return
        workScope.launch { quietly { updater.dismissInstalledNotes(notes) } }
    }

    private fun observeTarget(updater: AppUpdater) {
        workScope.launch {
            updater.target
                .onEach { target -> mutableState.update { it.copy(updateTarget = target) } }
                .drop(1)
                .collect(::announceUnseenFailure)
        }
    }

    private fun observeInstalledNotes(environment: UpdateEnvironment) {
        workScope.launch {
            combine(environment.updater.installedNotes, environment.updater.feed) { notes, feed -> notes to feed }
                .collect { (notes, feed) ->
                    val unseen = notes.unseen
                    val history = unseen?.let { installedHistory(it, feed.releases, environment.installedVersion) }
                    mutableState.update { it.copy(
                        releases = feed.releases,
                        postInstallChangelog = unseen,
                        postInstallReleaseHistory = history.orEmpty(),
                    ) }
                }
        }
    }

    private fun installedHistory(
        installed: PendingPostInstallChangelog,
        releases: List<RemoteUpdate>?,
        installedVersion: Int,
    ): List<ReleaseChangelogEntry> {
        val after = installed.fromVersionCode ?: (installed.versionCode - 1)
        return mergeReleaseHistory(releases.orEmpty(), installed)
            .filter { it.versionCode > after && it.versionCode <= installedVersion }
            .ifEmpty { listOf(installed.toReleaseHistoryEntry()) }
    }

    private suspend fun offerEligibleUpdate(environment: UpdateEnvironment) {
        val remote = environment.updater.checkForEligibleUpdate().getOrThrow() ?: return
        if (externalEntry || state.value.updateSheet != null || state.value.whatsNew != null) return
        val history = mergeReleaseHistory(
            environment.updater.feed.value.releases.orEmpty(),
            environment.updater.installedNotes.value.latest,
        ).filter { it.versionCode > environment.installedVersion && it.versionCode <= remote.versionCode }
        mutableState.update { it.copy(
            updateSheet = UpdateSheet(remote, offer = true),
            updateHistory = history.ifEmpty { listOf(remote.toReleaseHistoryEntry()) },
            releases = environment.updater.feed.value.releases,
        ) }
    }

    private fun restoreOperationSheet(target: UpdateState) {
        val saved = savedStateHandle.get<String>(KEY_OPERATION) ?: return
        if (state.value.updateSheet != null) return
        val release = target.release?.takeIf { it.key.saved() == saved }
        if (release == null) {
            savedStateHandle.remove<String>(KEY_OPERATION)
        } else {
            mutableState.update { it.copy(updateSheet = UpdateSheet(release, offer = false), updateTarget = target) }
        }
    }

    private fun actionableRelease(): RemoteUpdate? =
        state.value.updateSheet?.release?.takeUnless { decisionJob.isBusy }

    private fun markActed(updater: AppUpdater, key: UpdateKey) {
        savedStateHandle[KEY_OPERATION] = key.saved()
        mutableState.update { current ->
            val sheet = current.updateSheet?.takeIf { it.release.key == key } ?: return@update current
            current.copy(updateSheet = sheet.copy(offer = false), updateTarget = updater.target.value)
        }
    }

    private fun decideOnOffer(decision: suspend (AppUpdater, RemoteUpdate) -> Unit) {
        val updater = updateEnvironment?.updater ?: return
        val release = state.value.updateSheet?.takeIf { it.offer }?.release ?: return
        val target = updater.target.value
        if (target is UpdateState.Acquiring || target is UpdateState.Preparing) return
        decisionJob.launchIfIdle {
            reportingFailure {
                decision(updater, release)
                if (state.value.updateSheet?.release?.key == release.key) dismissUpdateSheet()
            }
        }
    }

    private fun withdrawOfferForExternalEntry() {
        externalEntry = true
        if (state.value.updateSheet?.offer == true) dismissUpdateSheet()
    }

    private suspend fun manualCheck(updater: AppUpdater): ManualCheck? =
        runCatchingPreservingCancellation { updater.checkNow().getOrThrow() }.fold(
            onSuccess = { newer -> ManualCheck.UpToDate.takeIf { newer == null } },
            onFailure = { error ->
                if (error is UpdateCheckHeldException) {
                    ManualCheck.Held(error.retryNotBeforeEpochMs)
                } else {
                    Diagnostics.report("update", "Update check failed", error)
                    ManualCheck.Failed
                }
            },
        )

    private fun whatsNewCommand(command: (AppUpdater) -> Unit) {
        val updater = updateEnvironment?.updater ?: return
        command(updater)
        updateWhatsNew { WhatsNew(check = it.check.takeIf { check -> check == ManualCheck.Running }) }
    }

    private fun updateWhatsNew(change: (WhatsNew) -> WhatsNew) {
        mutableState.update { current ->
            current.whatsNew?.let { current.copy(whatsNew = change(it)) } ?: current
        }
    }

    private fun announceUnseenFailure(target: UpdateState) {
        if (state.value.whatsNew != null) return
        val message = when (target) {
            is UpdateState.Idle -> target.failure?.message
            is UpdateState.Ready -> target.error
            else -> null
        } ?: return
        if (state.value.updateSheet?.release?.key != target.release?.key) {
            effectChannel.trySend(AppShellEffect.UpdateFailed(message))
        }
    }

    private suspend fun quietly(work: suspend () -> Unit) {
        runCatchingPreservingCancellation { work() }
            .onFailure { Diagnostics.report("update", "Update check failed", it) }
    }

    private suspend fun reportingFailure(work: suspend () -> Unit) {
        runCatchingPreservingCancellation { work() }.onFailure { error ->
            Diagnostics.report("update", UPDATE_FAILED, error)
            effectChannel.trySend(AppShellEffect.UpdateFailed(UPDATE_FAILED))
        }
    }

    private fun UpdateKey.saved(): String = "$releaseId:$versionCode"

    private data class UpdateEnvironment(val updater: AppUpdater, val installedVersion: Int)

    private companion object {
        const val KEY_CHECKED_VERSION = "app_shell_update_checked_version"
        const val KEY_OPERATION = "app_shell_update_operation"
        const val UPDATE_FAILED = "Could not update app"
    }
}
