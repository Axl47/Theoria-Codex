package com.theoriacodex.app.ui

import com.theoriacodex.app.ui.backstack.AppBackStack
import com.theoriacodex.app.ui.backstack.AppScreen
import com.theoriacodex.app.ui.backstack.BackStackEntry

internal class CodexTagSheetRequest(val requested: Boolean, val onHandled: () -> Unit)

internal fun BackStackEntry.codexTagSheetRequest() =
    CodexTagSheetRequest(marks.tagSheetRequested) { marks = marks.copy(tagSheetRequested = false) }

internal fun TheoriaShell.openCodexTagSheet(codexId: String) {
    val codex = AppScreen.CodexDetail(codexId)
    if (backStack.current.screen != codex) backStack.push(codex)
    backStack.requestTagSheet()
}

internal fun TheoriaShell.openLibrarySearch(profileId: String) {
    backStack.push(AppScreen.LibrarySearch(profileId), reuseTop = true)
    backStack.requestTagSheet()
}

private fun AppBackStack.requestTagSheet() {
    current.marks = current.marks.copy(tagSheetRequested = true)
}
