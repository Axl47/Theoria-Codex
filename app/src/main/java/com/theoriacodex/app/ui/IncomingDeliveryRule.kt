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
                appShell.state.value.pendingIncomingUri?.takeIf { it.kind != IncomingUriKind.PIXIV_AUTH_CALLBACK }
                    ?.let(::consume)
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
        imports.start(pending.value)
        consume(pending)
    }

    fun beforeLink() = imports.withdrawPrompt()

    fun consume(pending: PendingIncomingUri) = appShell.onAction(AppShellAction.ConsumeIncomingUri(pending))
}

internal val TheoriaShell.deliveries: ShellDeliveries
    get() = ShellDeliveries(appShellOwner, owners.codexImports)
