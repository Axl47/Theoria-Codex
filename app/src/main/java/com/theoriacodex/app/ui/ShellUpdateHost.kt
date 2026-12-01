package com.theoriacodex.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.theoriacodex.app.appshell.AppShellUiState
import com.theoriacodex.app.appshell.StartupUpdateChoice
import com.theoriacodex.app.update.StartupUpdateState
import com.theoriacodex.app.update.StartupUpdateWorkflowState
import com.theoriacodex.app.update.toReleaseHistoryEntry

@Composable
internal fun ShellUpdateHost(shell: TheoriaShell, appShellState: AppShellUiState) {
    val owner = shell.appShellOwner
    val startup = appShellState.startup
    val prompt = startup.choice?.takeIf { startup.updateState is StartupUpdateState.AwaitingUserChoice }
    if (prompt == null && !startup.actionLocked) return
    Dialog(
        onDismissRequest = { if (prompt != null) owner.dismissUpdatePrompt() },
        properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false),
    ) {
        if (prompt != null) {
            StartupUpdatePromptCard(
                releases = appShellState.startupReleaseHistory.ifEmpty { listOf(prompt.toReleaseHistoryEntry()) },
                installedVersionCode = rememberInstalledVersionCode(shell),
                actionEnabled = !startup.actionLocked,
                onYes = { owner.chooseUpdate(StartupUpdateChoice.INSTALL) },
                onNo = { owner.chooseUpdate(StartupUpdateChoice.SKIP) },
                onRemindLater = { owner.chooseUpdate(StartupUpdateChoice.REMIND_LATER) },
            )
        } else {
            UpdateProgressCard(startup, owner::continueCurrentVersion)
        }
    }
}

@Composable
private fun UpdateProgressCard(startup: StartupUpdateWorkflowState, onContinue: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp).padding(horizontal = 16.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!startup.awaitingInstallerReturn && !startup.awaitingUnknownSources) CircularProgressIndicator()
            Text(startup.statusMessage)
            TextButton(onClick = onContinue) { Text("Continue current version") }
        }
    }
}
