package com.theoriacodex.app.ui.components

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidedValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
fun TheoriaDialog(onDismissRequest: () -> Unit, properties: DialogProperties = DialogProperties(), content: @Composable () -> Unit) {
    val clipboard = callerClipboard()
    Dialog(onDismissRequest, properties) { CompositionLocalProvider(clipboard, content = content) }
}

@Composable
fun TheoriaAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) {
    val clipboard = callerClipboard()
    fun (@Composable () -> Unit).keepingClipboard(): @Composable () -> Unit = { CompositionLocalProvider(clipboard, content = this) }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton.keepingClipboard(),
        dismissButton = dismissButton?.keepingClipboard(),
        title = title?.keepingClipboard(),
        text = text?.keepingClipboard(),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TheoriaDatePickerDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val clipboard = callerClipboard()
    DatePickerDialog(onDismissRequest = onDismissRequest, confirmButton = confirmButton, dismissButton = dismissButton) {
        CompositionLocalProvider(clipboard) { content() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TheoriaBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(),
    sheetMaxWidth: Dp = BottomSheetDefaults.SheetMaxWidth,
    dragHandle: (@Composable () -> Unit)? = { BottomSheetDefaults.DragHandle() },
    content: @Composable ColumnScope.() -> Unit,
) {
    val clipboard = callerClipboard()
    val window = LocalWindowInfo.current.containerSize
    val belowStatusBar = if (window.width > window.height) Modifier.statusBarsPadding() else Modifier
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = belowStatusBar.then(modifier),
        sheetState = sheetState,
        sheetMaxWidth = sheetMaxWidth,
        dragHandle = dragHandle,
    ) {
        CompositionLocalProvider(clipboard) { content() }
    }
}

@Composable
private fun callerClipboard(): ProvidedValue<Clipboard> = LocalClipboard provides LocalClipboard.current
