package com.theoriacodex.app.ui

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import com.theoriacodex.app.codex.transfer.readBoundedTextDocument
import com.theoriacodex.app.settings.SettingsAction
import com.theoriacodex.app.settings.SettingsLink
import com.theoriacodex.app.settings.SettingsPage
import com.theoriacodex.app.settings.SettingsViewModel
import com.theoriacodex.app.statistics.STATS_SHARE_MAX_BYTES
import com.theoriacodex.app.statistics.StatsShareFile
import com.theoriacodex.app.statistics.parseStatsShare
import com.theoriacodex.app.ui.backstack.AppBackStack
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val STATS_FILE_TYPES = arrayOf("application/json", "application/octet-stream", "text/plain")

@Composable
internal fun rememberStatsFilePicker(
    context: Context,
    scope: CoroutineScope,
    settings: SettingsViewModel,
    stack: AppBackStack,
): ActivityResultLauncher<Array<String>> = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) scope.launch {
        val file = readStatsFile(context, uri)
        if (file == null) {
            Toast.makeText(context, "That isn't a Theoria stats file", Toast.LENGTH_SHORT).show()
        } else {
            settings.onAction(SettingsAction.SetStatsComparison(file))
            stack.openSettingsPage(SettingsLink(SettingsPage.STATS_COMPARE))
        }
    }
}

private suspend fun readStatsFile(context: Context, uri: Uri): StatsShareFile? = runCatchingPreservingCancellation {
    readBoundedTextDocument(STATS_SHARE_MAX_BYTES) { context.contentResolver.openInputStream(uri) }
        ?.let { raw -> withContext(Dispatchers.Default) { parseStatsShare(raw) } }
}.onFailure { Diagnostics.report("stats-share", "Could not read a stats file", it) }.getOrNull()
