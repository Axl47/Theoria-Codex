package com.theoriacodex.app.ui

import com.theoriacodex.app.appshell.AppShellAction
import com.theoriacodex.app.appshell.IncomingUriKind

internal fun TheoriaShell.yieldToImageDelivery() {
    appShellOwner.state.value.pendingIncomingUri?.takeIf { it.kind != IncomingUriKind.PIXIV_AUTH_CALLBACK }
        ?.let { appShellOwner.onAction(AppShellAction.ConsumeIncomingUri(it)) }
    owners.codexImports.withdrawPrompt()
}
