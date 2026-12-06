package com.theoriacodex.app.codex.transfer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.theoriacodex.data.repository.DocumentTooLargeException
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface CodexImportState {
    data object Idle : CodexImportState
    data class Reading(val request: Long) : CodexImportState
    data class Confirm(val request: Long, val title: String, val postCount: Int) : CodexImportState
    data class Importing(val request: Long, val progress: CodexImportProgress? = null) : CodexImportState
}

data class CodexImportOutcome(val request: Long, val result: CodexImportResult)

class CodexImportViewModel(
    private val transfer: CodexTransferService,
    private val readDocument: suspend (String) -> String?,
    private val newTargetCodexId: suspend () -> String,
    scopeOverride: CoroutineScope? = null,
) : ViewModel() {
    private val scope = scopeOverride ?: viewModelScope
    private val mutableState = MutableStateFlow<CodexImportState>(CodexImportState.Idle)
    val state = mutableState.asStateFlow()
    private val messages = Channel<CodexImportOutcome>(Channel.BUFFERED)
    val effects = messages.receiveAsFlow()
    private var job: Job? = null
    private var request = 0L
    private var shown: CodexImportDocument? = null
    private var retained: Retained? = null

    private class Retained(val request: Long, val document: CodexImportDocument, val target: String?)

    fun start(document: String) {
        if (state.value is CodexImportState.Importing) return
        job?.cancel()
        shown = null
        retained = null
        val current = ++request
        mutableState.value = CodexImportState.Reading(current)
        job = scope.launch {
            val read = try {
                readDocument(document)?.let { transfer.read(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: DocumentTooLargeException) {
                return@launch finishRead(current, CodexImportResult.TooLarge)
            } catch (_: IllegalArgumentException) {
                return@launch finishRead(current, CodexImportResult.Invalid)
            } catch (_: Exception) {
                return@launch finishRead(current, CodexImportResult.Unreadable)
            }
            when (read) {
                null -> finishRead(current, CodexImportResult.Unreadable)
                CodexImportRead.NewerVersion -> finishRead(current, CodexImportResult.NewerVersion)
                CodexImportRead.Invalid -> finishRead(current, CodexImportResult.Invalid)
                is CodexImportRead.Ready -> {
                    currentCoroutineContext().ensureActive()
                    shown = read.document
                    mutableState.value = CodexImportState.Confirm(current, read.document.title, read.document.postCount)
                }
            }
        }
    }

    fun confirm(request: Long) {
        val document = shown?.takeIf { (state.value as? CodexImportState.Confirm)?.request == request } ?: return
        shown = null
        launchImport(request, document, null)
    }

    fun dismiss(request: Long) {
        val shownRequest = when (val current = state.value) {
            is CodexImportState.Reading -> current.request
            is CodexImportState.Confirm -> current.request
            else -> null
        }
        if (shownRequest != request) return
        job?.cancel()
        shown = null
        mutableState.value = CodexImportState.Idle
    }

    fun withdrawPrompt() {
        when (val current = state.value) {
            is CodexImportState.Reading -> dismiss(current.request)
            is CodexImportState.Confirm -> dismiss(current.request)
            else -> Unit
        }
    }

    fun retry(request: Long) {
        if (state.value != CodexImportState.Idle) return
        val failed = retained?.takeIf { it.request == request } ?: return
        retained = null
        launchImport(++this.request, failed.document, failed.target)
    }

    fun releaseRetry(request: Long) {
        if (retained?.request == request) retained = null
    }

    fun cancel(request: Long) {
        val importing = (state.value as? CodexImportState.Importing)?.takeIf { it.request == request } ?: return
        if (importing.progress?.committing != true) job?.cancel()
    }

    private suspend fun finishRead(current: Long, result: CodexImportResult) {
        currentCoroutineContext().ensureActive()
        mutableState.value = CodexImportState.Idle
        messages.send(CodexImportOutcome(current, result))
    }

    private fun launchImport(current: Long, document: CodexImportDocument, retainedTarget: String?) {
        mutableState.value = CodexImportState.Importing(current)
        job = scope.launch {
            try {
                val target = runCatchingExceptionsPreservingCancellation { retainedTarget ?: newTargetCodexId() }.getOrElse {
                    retained = Retained(current, document, null)
                    mutableState.value = CodexImportState.Idle
                    messages.send(CodexImportOutcome(current, CodexImportResult.Failure))
                    return@launch
                }
                val result = transfer.import(document, target) { progress ->
                    mutableState.update { state ->
                        val previous = (state as? CodexImportState.Importing)?.progress?.completed ?: 0
                        CodexImportState.Importing(current, progress.copy(completed = maxOf(progress.completed, previous)))
                    }
                }
                if (result == CodexImportResult.Failure || result == CodexImportResult.TimedOut) {
                    retained = Retained(current, document, target)
                }
                mutableState.value = CodexImportState.Idle
                messages.send(CodexImportOutcome(current, result))
            } finally {
                mutableState.update { if (it is CodexImportState.Importing) CodexImportState.Idle else it }
            }
        }
    }
}
