package com.theoriacodex.app.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.theoriacodex.app.codex.transfer.readBoundedTextDocument
import com.theoriacodex.app.settings.SettingsPage
import com.theoriacodex.app.statistics.STATS_SHARE_MAX_BYTES
import com.theoriacodex.app.statistics.StatsShareFile
import com.theoriacodex.app.statistics.parseStatsShare
import com.theoriacodex.app.ui.backstack.AppBackStack
import com.theoriacodex.app.ui.backstack.AppScreen
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val STATS_FILE_TYPES = arrayOf("application/json", "application/octet-stream", "text/plain")

internal class StatsComparisons : ViewModel() {
    class Answer(val askedFrom: String, val file: StatsShareFile?)

    private val mutableAnswer = MutableStateFlow<Answer?>(null)
    val answer: StateFlow<Answer?> = mutableAnswer
    private var reading: Job? = null
    private var chosen: StatsShareFile? = null

    fun dropPending() {
        reading?.cancel()
        mutableAnswer.value = null
    }

    fun read(askedFrom: String, read: suspend () -> StatsShareFile?) {
        dropPending()
        reading = viewModelScope.launch { mutableAnswer.value = Answer(askedFrom, read()) }
    }

    fun open(answer: Answer, place: String, stack: AppBackStack, onUnreadable: () -> Unit, onEnter: () -> Unit) {
        mutableAnswer.value = null
        if (place != answer.askedFrom) return
        if (answer.file == null) return onUnreadable()
        chosen = answer.file
        onEnter()
        stack.push(AppScreen.Settings(SettingsPage.STATS_COMPARE))
    }

    fun takeChosen(): StatsShareFile? = chosen.also { chosen = null }
}

internal class ChosenStats(val file: StatsShareFile?) : ViewModel()

@Composable
internal fun rememberStatsFilePicker(context: Context, comparisons: StatsComparisons, place: () -> String): () -> Unit {
    var askedFrom by rememberSaveable { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) comparisons.read(askedFrom) { readStatsFile(context, uri) }
    }
    return {
        comparisons.dropPending()
        askedFrom = place()
        picker.launch(STATS_FILE_TYPES)
    }
}

@Composable
internal fun StatsComparisonEffect(shell: TheoriaShell) {
    LaunchedEffect(shell) {
        shell.statsComparisons.answer.filterNotNull().collect { answer ->
            shell.statsComparisons.open(answer, shell.navigation.place, shell.backStack, { shell.toast("That isn't a Theoria stats file") }, shell::enterSettings)
        }
    }
}

private suspend fun readStatsFile(context: Context, uri: Uri): StatsShareFile? = runCatchingPreservingCancellation {
    readBoundedTextDocument(STATS_SHARE_MAX_BYTES) { context.contentResolver.openInputStream(uri) }
        ?.let { raw -> withContext(Dispatchers.Default) { parseStatsShare(raw) } }
}.onFailure { Diagnostics.report("stats-share", "Could not read a stats file", it) }.getOrNull()
