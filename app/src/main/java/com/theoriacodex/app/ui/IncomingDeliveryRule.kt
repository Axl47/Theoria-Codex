package com.theoriacodex.app.ui

import com.theoriacodex.app.appshell.AppShellAction
import com.theoriacodex.app.appshell.AppShellViewModel
import com.theoriacodex.app.appshell.IncomingUriKind
import com.theoriacodex.app.appshell.PendingIncomingUri
import com.theoriacodex.app.codex.transfer.CodexImportViewModel
import com.theoriacodex.app.imagelookup.ImageLookupRequest
import com.theoriacodex.app.imagelookup.ImageLookupViewModel

internal class ShellDeliveries(
    private val appShell: AppShellViewModel,
    private val imports: CodexImportViewModel,
) {
    fun present(request: ImageLookupRequest, lookup: ImageLookupViewModel) {
        when (request) {
            is ImageLookupRequest.Open -> {
                supersedePending()
                imports.withdrawPrompt()
                lookup.start(request.picture)
            }
            is ImageLookupRequest.Close -> lookup.dismiss()
        }
    }

    fun accept(uri: String, isPixivAuthorizationCallback: Boolean) {
        if (!isPixivAuthorizationCallback) imports.withdrawPrompt()
        appShell.onAction(AppShellAction.AcceptIncomingUri(uri, isPixivAuthorizationCallback))
    }

    fun openFile(pending: PendingIncomingUri) {
        if (!isPending(pending)) return
        imports.start(pending.value)
        consume(pending)
    }

    suspend fun openLink(pending: PendingIncomingUri, awaitReady: suspend () -> Unit, open: suspend (String) -> Unit) {
        if (!isPending(pending)) return
        awaitReady()
        if (isPending(pending)) {
            open(pending.value)
            consume(pending)
        }
    }

    fun openPicked(uri: String) {
        supersedePending()
        imports.start(uri)
    }

    private fun isPending(pending: PendingIncomingUri): Boolean = appShell.state.value.pendingIncomingUri == pending

    private fun consume(pending: PendingIncomingUri) = appShell.onAction(AppShellAction.ConsumeIncomingUri(pending))

    private fun supersedePending() {
        appShell.state.value.pendingIncomingUri?.takeIf { it.kind != IncomingUriKind.PIXIV_AUTH_CALLBACK }?.let(::consume)
    }
}

internal val TheoriaShell.deliveries: ShellDeliveries
    get() = ShellDeliveries(appShellOwner, owners.codexImports)
