package com.theoriacodex.app.appshell

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.theoriacodex.app.ui.state.RouteStateOwner
import com.theoriacodex.app.update.StartupUpdateWorkflowEffect
import com.theoriacodex.app.update.StartupUpdateWorkflowEvent
import com.theoriacodex.app.update.StartupUpdateWorkflowReducer
import com.theoriacodex.app.update.StartupUpdateWorkflowState
import com.theoriacodex.app.update.PendingPostInstallChangelog
import com.theoriacodex.app.update.ReleaseChangelogEntry
import com.theoriacodex.app.update.RemoteUpdate
import com.theoriacodex.app.update.StartupUpdateOperations
import com.theoriacodex.app.update.StartupUpdateOutcome
import com.theoriacodex.app.update.mergeReleaseHistory
import com.theoriacodex.app.update.toReleaseHistoryEntry
import com.theoriacodex.domain.coroutines.SoleJob
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update

internal data class AppShellUiState(
    val startup: StartupUpdateWorkflowState = StartupUpdateWorkflowState(),
    val pendingIncomingUri: PendingIncomingUri? = null,
    val startupReleaseHistory: List<ReleaseChangelogEntry> = emptyList(),
    val latestInstalledChangelog: PendingPostInstallChangelog? = null,
    val postInstallChangelog: PendingPostInstallChangelog? = null,
    val postInstallReleaseHistory: List<ReleaseChangelogEntry> = emptyList(),
)

internal sealed interface AppShellAction {
    data class AcceptIncomingUri(
        val uri: String,
        val isPixivAuthorizationCallback: Boolean,
        val isCodexImport: Boolean,
    ) : AppShellAction

    data class ConsumeIncomingUri(val incoming: PendingIncomingUri) : AppShellAction
    data class UpdateStartup(val event: StartupUpdateWorkflowEvent) : AppShellAction
    data object ExternalEntry : AppShellAction
}

internal sealed interface AppShellEffect {
    data class Startup(val effect: StartupUpdateWorkflowEffect) : AppShellEffect
    data class UpdateFailed(val message: String) : AppShellEffect
}

internal class AppShellViewModel @JvmOverloads constructor(
    private val savedStateHandle: SavedStateHandle,
    scopeOverride: CoroutineScope? = null,
) : ViewModel(), RouteStateOwner<AppShellUiState, AppShellAction, AppShellEffect> {
    private val workScope = scopeOverride ?: viewModelScope
    private var updateEnvironment: UpdateEnvironment? = null
    private val updateJob = SoleJob(workScope)
    private val incomingUriWorkflow = IncomingUriWorkflow(savedStateHandle)
    private var externalEntry = incomingUriWorkflow.pending.value != null
    private val mutableState = MutableStateFlow(AppShellUiState(pendingIncomingUri = incomingUriWorkflow.pending.value))
    private val effectChannel = Channel<AppShellEffect>(capacity = Channel.BUFFERED)

    override val state: StateFlow<AppShellUiState> = mutableState.asStateFlow()
    override val effects: Flow<AppShellEffect> = effectChannel.receiveAsFlow()

    override fun onAction(action: AppShellAction) {
        when (action) {
            is AppShellAction.AcceptIncomingUri -> {
                val pending = incomingUriWorkflow.accept(
                    uri = action.uri,
                    isPixivAuthorizationCallback = action.isPixivAuthorizationCallback,
                    isCodexImport = action.isCodexImport,
                )
                mutableState.update { it.copy(pendingIncomingUri = pending) }
                withdrawPromptForExternalEntry()
            }
            is AppShellAction.ConsumeIncomingUri -> {
                incomingUriWorkflow.consume(action.incoming)
                mutableState.update { it.copy(
                    pendingIncomingUri = incomingUriWorkflow.pending.value,
                ) }
            }
            is AppShellAction.UpdateStartup -> {
                var effect: StartupUpdateWorkflowEffect? = null
                mutableState.update { current ->
                    val transition = StartupUpdateWorkflowReducer.reduce(current.startup, action.event)
                    effect = transition.effect
                    current.copy(startup = transition.state)
                }
                effect?.let { effectChannel.trySend(AppShellEffect.Startup(it)) }
            }
            AppShellAction.ExternalEntry -> withdrawPromptForExternalEntry()
        }
    }

    fun beginStartup(updater: StartupUpdateOperations, installedVersion: Int, enabled: Boolean) {
        if (updateEnvironment != null || !enabled) return
        updateEnvironment = UpdateEnvironment(updater, installedVersion)
        val checkedThisVisit = savedStateHandle.get<Int>(KEY_CHECKED_VERSION) == installedVersion
        savedStateHandle[KEY_CHECKED_VERSION] = installedVersion
        launchUpdate {
            loadInstalledChangelog()
            if (checkedThisVisit) return@launchUpdate
            val remote = updater.checkForEligibleUpdate(::updaterState).getOrThrow()
            loadInstalledHistory()
            val history = remote?.let {
                mergeReleaseHistory(updater.releaseHistory(), state.value.latestInstalledChangelog)
                    .filter { it.versionCode > installedVersion && it.versionCode <= remote.versionCode }
            }
            if (remote == null || history == null || externalEntry) {
                event(StartupUpdateWorkflowEvent.NoEligibleUpdate)
            } else {
                mutableState.update { it.copy(startupReleaseHistory = history.ifEmpty { listOf(remote.toReleaseHistoryEntry()) }) }
                event(StartupUpdateWorkflowEvent.EligibleUpdateFound(remote))
            }
        }
    }

    fun chooseUpdate(choice: StartupUpdateChoice) {
        val environment = updateEnvironment ?: return
        val remote = state.value.startup.choice ?: return
        if (state.value.startup.actionLocked || updateJob.isBusy) return
        event(StartupUpdateWorkflowEvent.InstallStarted)
        if (choice == StartupUpdateChoice.INSTALL) updaterState(com.theoriacodex.app.update.StartupUpdateState.Downloading(null))
        launchUpdate {
            when (choice) {
                StartupUpdateChoice.INSTALL -> {
                    environment.updater.onUserChoseYes(remote)
                    finishInstall(environment.updater.installUpdate(remote, ::updaterState))
                }
                StartupUpdateChoice.SKIP -> {
                    environment.updater.onUserChoseNo(remote)
                    event(StartupUpdateWorkflowEvent.ContinuedToApp)
                }
                StartupUpdateChoice.REMIND_LATER -> {
                    environment.updater.onUserChoseRemindLater(remote)
                    event(StartupUpdateWorkflowEvent.ContinuedToApp)
                }
            }
            mutableState.update { it.copy(startupReleaseHistory = emptyList()) }
        }
    }

    fun onInstallerReturn(installedVersion: Int) {
        val environment = updateEnvironment ?: return
        val current = state.value.startup
        val remote = current.pendingInstall ?: return
        launchUpdate {
            if (current.awaitingUnknownSources) {
                val outcome = environment.updater.retryPendingInstall(remote, ::updaterState)
                if (outcome is StartupUpdateOutcome.AwaitingUnknownSources) {
                    failUpdate("Install permission was not granted")
                } else finishInstall(outcome)
            } else if (current.awaitingInstallerReturn) {
                event(if (installedVersion >= remote.versionCode) StartupUpdateWorkflowEvent.ContinuedToApp
                    else StartupUpdateWorkflowEvent.InstallerStillPending)
            }
        }
    }

    fun unknownSourcesSettingsUnavailable() {
        if (state.value.startup.awaitingUnknownSources) failUpdate("Could not open install permission settings")
    }

    fun continueCurrentVersion() {
        updateJob.cancel()
        event(StartupUpdateWorkflowEvent.ContinuedToApp)
        mutableState.update { it.copy(startupReleaseHistory = emptyList()) }
    }

    fun dismissUpdatePrompt() {
        val startup = state.value.startup
        if (startup.choice == null || startup.actionLocked) return
        event(StartupUpdateWorkflowEvent.ContinuedToApp)
        mutableState.update { it.copy(startupReleaseHistory = emptyList()) }
    }

    fun dismissPostInstallChangelog() {
        val updater = updateEnvironment?.updater ?: return
        workScope.launch {
            runCatchingPreservingCancellation { updater.dismissPostInstallChangelog() }.onSuccess {
                mutableState.update { it.copy(postInstallChangelog = null, postInstallReleaseHistory = emptyList()) }
            }
        }
    }

    private suspend fun loadInstalledChangelog() {
        val environment = checkNotNull(updateEnvironment)
        val snapshot = environment.updater.pendingSnapshot()
        val pending = snapshot.pendingPostInstallChangelog?.takeIf { it.versionCode <= environment.installedVersion }
        mutableState.update { it.copy(latestInstalledChangelog = pending ?: snapshot.lastInstalledChangelog,
            postInstallChangelog = pending, postInstallReleaseHistory = listOfNotNull(pending?.toReleaseHistoryEntry())) }
        loadInstalledHistory()
    }

    private suspend fun loadInstalledHistory() {
        val environment = checkNotNull(updateEnvironment)
        val pending = state.value.postInstallChangelog ?: return
        val history = mergeReleaseHistory(environment.updater.releaseHistory(), pending)
            .filter { it.versionCode > (pending.fromVersionCode ?: pending.versionCode - 1) && it.versionCode <= environment.installedVersion }
            .ifEmpty { listOf(pending.toReleaseHistoryEntry()) }
        mutableState.update { if (it.postInstallChangelog == pending) it.copy(postInstallReleaseHistory = history) else it }
    }

    private fun launchUpdate(work: suspend () -> Unit) {
        updateJob.launchIfIdle {
            runCatchingPreservingCancellation { work() }.onFailure { failUpdate(it.message ?: "Could not update app") }
        }
    }

    private suspend fun finishInstall(outcome: StartupUpdateOutcome) {
        if (outcome is StartupUpdateOutcome.ContinueToAppWithError) failUpdate(outcome.message)
        else event(StartupUpdateWorkflowEvent.InstallFinished(outcome))
    }

    private fun withdrawPromptForExternalEntry() {
        externalEntry = true
        dismissUpdatePrompt()
    }

    private fun failUpdate(message: String) {
        com.theoriacodex.domain.diagnostics.Diagnostics.report("update", "Update failed: $message")
        val userStarted = state.value.startup.actionLocked
        event(StartupUpdateWorkflowEvent.Failed(message))
        if (userStarted) effectChannel.trySend(AppShellEffect.UpdateFailed(message))
    }

    private fun updaterState(state: com.theoriacodex.app.update.StartupUpdateState) =
        event(StartupUpdateWorkflowEvent.UpdaterStateChanged(state))
    private fun event(event: StartupUpdateWorkflowEvent) = onAction(AppShellAction.UpdateStartup(event))
    private data class UpdateEnvironment(val updater: StartupUpdateOperations, val installedVersion: Int)

    private companion object {
        const val KEY_CHECKED_VERSION = "app_shell_update_checked_version"
    }
}

internal enum class StartupUpdateChoice { INSTALL, SKIP, REMIND_LATER }
