package com.theoriacodex.app.ui

import com.theoriacodex.app.IncomingDelivery
import com.theoriacodex.app.appshell.AppShellAction
import com.theoriacodex.app.appshell.AppShellViewModel
import com.theoriacodex.app.appshell.PendingIncomingUri
import com.theoriacodex.app.codex.transfer.CodexImportViewModel
import com.theoriacodex.app.imagelookup.ImageLookupViewModel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class ShellDeliveries(
    private val appShell: AppShellViewModel,
    private val imports: CodexImportViewModel,
) {
    fun present(delivery: IncomingDelivery, lookup: ImageLookupViewModel, openNotice: (IncomingDelivery.Notice) -> Unit) {
        appShell.withdrawIncomingUri()
        imports.withdrawPrompt()
        if (delivery !is IncomingDelivery.Picture) lookup.dismiss()
        when (delivery) {
            is IncomingDelivery.Picture -> lookup.start(delivery.picture)
            is IncomingDelivery.Link -> appShell.onAction(AppShellAction.AcceptIncomingUri(delivery.uri.toString()))
            is IncomingDelivery.Notice -> {
                appShell.onAction(AppShellAction.ExternalEntry)
                openNotice(delivery)
            }
        }
    }

    fun openFile(pending: PendingIncomingUri) {
        if (!isPending(pending)) return
        imports.start(pending.value)
        consume(pending)
    }

    suspend fun openLink(pending: PendingIncomingUri, open: suspend (String) -> Unit) {
        appShell.openIncomingUri(pending) {
            currentCoroutineContext().ensureActive()
            open(pending.value)
        }
    }

    fun openPicked(uri: String) {
        appShell.withdrawIncomingUri()
        imports.start(uri)
    }

    private fun isPending(pending: PendingIncomingUri): Boolean = appShell.state.value.pendingIncomingUri == pending

    private fun consume(pending: PendingIncomingUri) = appShell.onAction(AppShellAction.ConsumeIncomingUri(pending))
}

internal val TheoriaShell.deliveries: ShellDeliveries
    get() = ShellDeliveries(appShellOwner, owners.codexImports)
