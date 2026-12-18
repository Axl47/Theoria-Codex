package com.theoriacodex.app.appshell

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.ui.state.AppRouteSavedStateKeys
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class IncomingUriKind {
    PIXIV_AUTH_CALLBACK,
    CODEX_IMPORT,
    EXTERNAL_CONTENT,
    UNCLASSIFIED,
}

internal data class PendingIncomingUri(
    val value: String,
    val kind: IncomingUriKind,
    val arrival: Long,
)

internal class IncomingUriWorkflow(
    private val savedStateHandle: SavedStateHandle,
) {
    private val mutablePending = MutableStateFlow(restore())
    private val mutableSignIn = MutableStateFlow(restoreSignIn())

    val pending: StateFlow<PendingIncomingUri?> = mutablePending.asStateFlow()
    val signIn: StateFlow<PendingIncomingUri?> = mutableSignIn.asStateFlow()

    fun accept(
        uri: String,
        isPixivAuthorizationCallback: Boolean,
    ): PendingIncomingUri {
        val arrival = lastArrival() + 1
        savedStateHandle[ARRIVAL_KEY] = arrival
        if (isPixivAuthorizationCallback) {
            savedStateHandle[SIGN_IN_KEY] = uri
            return PendingIncomingUri(uri, IncomingUriKind.PIXIV_AUTH_CALLBACK, arrival).also { mutableSignIn.value = it }
        }
        val kind = if (uri.startsWith("content:", ignoreCase = true)) {
            IncomingUriKind.UNCLASSIFIED
        } else {
            IncomingUriKind.EXTERNAL_CONTENT
        }
        return publish(PendingIncomingUri(uri, kind, arrival))
    }

    fun classify(expected: PendingIncomingUri, isCodexImport: Boolean) {
        if (mutablePending.value != expected || expected.kind != IncomingUriKind.UNCLASSIFIED) return
        publish(expected.copy(kind = if (isCodexImport) IncomingUriKind.CODEX_IMPORT else IncomingUriKind.EXTERNAL_CONTENT))
    }

    private fun publish(incoming: PendingIncomingUri): PendingIncomingUri {
        savedStateHandle[AppRouteSavedStateKeys.PENDING_INCOMING_URI] = incoming.value
        savedStateHandle[KIND_KEY] = incoming.kind.name
        mutablePending.value = incoming
        return incoming
    }

    fun consume(expected: PendingIncomingUri) {
        if (mutableSignIn.value == expected) {
            savedStateHandle[SIGN_IN_KEY] = null
            mutableSignIn.value = null
        }
        if (mutablePending.value != expected) return
        savedStateHandle[AppRouteSavedStateKeys.PENDING_INCOMING_URI] = null
        savedStateHandle[KIND_KEY] = null
        mutablePending.value = null
    }

    private fun restore(): PendingIncomingUri? {
        val uri = savedStateHandle.get<String>(AppRouteSavedStateKeys.PENDING_INCOMING_URI)
            ?.takeIf(String::isNotBlank)
            ?: return null
        val kind = savedStateHandle.get<String>(KIND_KEY)
            ?.let { stored -> IncomingUriKind.entries.firstOrNull { it.name == stored } }
            ?: IncomingUriKind.EXTERNAL_CONTENT
        return PendingIncomingUri(value = uri, kind = kind, arrival = lastArrival())
    }

    private fun restoreSignIn(): PendingIncomingUri? = savedStateHandle.get<String>(SIGN_IN_KEY)
        ?.takeIf(String::isNotBlank)
        ?.let { PendingIncomingUri(it, IncomingUriKind.PIXIV_AUTH_CALLBACK, lastArrival()) }

    private fun lastArrival(): Long = savedStateHandle.get<Long>(ARRIVAL_KEY) ?: 0L

    private companion object {
        const val KIND_KEY = "pending_incoming_uri_kind"
        const val ARRIVAL_KEY = "pending_incoming_uri_arrival"
        const val SIGN_IN_KEY = "pending_sign_in_callback"
    }
}
