package com.theoriacodex.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.ui.components.TheoriaDialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.theoriacodex.app.appshell.AppShellUiState
import com.theoriacodex.app.appshell.UpdateSheetContent
import com.theoriacodex.app.appshell.UpdateSheetPrimary
import com.theoriacodex.app.appshell.UpdaterDialog
import com.theoriacodex.app.applock.appLockViewModel
import com.theoriacodex.app.update.AndroidApkInstaller
import com.theoriacodex.app.update.ApkInstaller
import com.theoriacodex.app.update.ReleaseChangelogEntry

@Composable
internal fun ShellUpdateHost(shell: TheoriaShell, appShellState: AppShellUiState) {
    val owner = shell.appShellOwner
    val installer = rememberShellApkInstaller(shell)
    val scope = rememberCoroutineScope()
    when (val dialog = appShellState.updaterDialog) {
        is UpdaterDialog.Notes -> PostInstallChangelogDialog(
            releases = appShellState.postInstallReleaseHistory,
            installedVersionCode = rememberInstalledVersionCode(shell),
            onDismiss = owner::dismissPostInstallChangelog,
        )
        is UpdaterDialog.History -> ShellWhatsNewDialog(shell, dialog.whatsNew) { key ->
            owner.installRelease(key, installer, scope)
        }
        is UpdaterDialog.Sheet -> UpdateSheetDialog(shell, appShellState.updateHistory, dialog.content) {
            owner.installUpdate(installer, scope)
        }
        null -> Unit
    }
}

@Composable
private fun UpdateSheetDialog(
    shell: TheoriaShell,
    history: List<ReleaseChangelogEntry>,
    content: UpdateSheetContent,
    install: () -> Unit,
) {
    val owner = shell.appShellOwner
    TheoriaDialog(
        onDismissRequest = owner::dismissUpdateSheet,
        properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false),
    ) {
        when (content) {
            is UpdateSheetContent.Prompt -> UpdatePromptCard(
                releases = history,
                installedVersionCode = rememberInstalledVersionCode(shell),
                primaryLabel = content.primary.label,
                onPrimary = when (content.primary) {
                    UpdateSheetPrimary.Download -> owner::downloadUpdate
                    UpdateSheetPrimary.Install -> install
                },
                onSkip = owner::skipUpdate,
                onRemindLater = owner::remindUpdateLater,
            )
            is UpdateSheetContent.Progress -> UpdateOperationCard(owner::continueCurrentVersion) {
                CircularProgressIndicator()
                Text(content.status)
            }
            is UpdateSheetContent.Ready -> UpdateOperationCard(owner::continueCurrentVersion) {
                Text("Update available (${content.tagName})")
                content.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Button(onClick = install) { Text(UpdateSheetPrimary.Install.label) }
            }
            is UpdateSheetContent.Failed -> UpdateOperationCard({ owner.dismissFailedUpdate(content.failure) }) {
                Text(content.failure.message, color = MaterialTheme.colorScheme.error)
                Button(onClick = owner::downloadUpdate) { Text("Retry") }
            }
        }
    }
}

@Composable
private fun rememberShellApkInstaller(shell: TheoriaShell): ApkInstaller {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lock = appLockViewModel()
    val owner = shell.appShellOwner
    val updater = shell.updates.updater
    val installerResult = rememberLauncherForActivityResult(StartActivityForResult()) {
        owner.reconcileUpdate(updater)
    }
    val settingsResult = rememberLauncherForActivityResult(StartActivityForResult()) {
        owner.reconcileUpdate(updater, shell.appContext.packageManager.canRequestPackageInstalls())
    }
    LaunchedEffect(updater) {
        if (shell.updates.enabled) owner.reconcileUpdate(updater)
    }
    return remember(activity, lifecycle, lock, installerResult, settingsResult) {
        AndroidApkInstaller(
            context = shell.appContext,
            isPresentable = {
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                    activity?.isInPictureInPictureMode != true &&
                    !lock.locked
            },
            launchInstaller = installerResult::launch,
            launchSettings = settingsResult::launch,
        )
    }
}

@Composable
private fun UpdateOperationCard(onContinue: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp).padding(horizontal = 16.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            content()
            TextButton(onClick = onContinue) { Text("Continue current version") }
        }
    }
}
