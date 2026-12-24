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
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
fun TheoriaDialog(onDismissRequest: () -> Unit, properties: DialogProperties = DialogProperties(), content: @Composable () -> Unit) {
    val locals = callerLocals()
    Dialog(onDismissRequest, properties) { CompositionLocalProvider(*locals, content = content) }
}

@Composable
fun TheoriaAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) {
    val locals = callerLocals()
    fun (@Composable () -> Unit).withCallerLocals(): @Composable () -> Unit = { CompositionLocalProvider(*locals, content = this) }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton.withCallerLocals(),
        dismissButton = dismissButton?.withCallerLocals(),
        title = title?.withCallerLocals(),
        text = text?.withCallerLocals(),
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
    val locals = callerLocals()
    DatePickerDialog(onDismissRequest = onDismissRequest, confirmButton = confirmButton, dismissButton = dismissButton) {
        CompositionLocalProvider(*locals) { content() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TheoriaBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    sheetMaxWidth: Dp = BottomSheetDefaults.SheetMaxWidth,
    dragHandle: (@Composable () -> Unit)? = { BottomSheetDefaults.DragHandle() },
    content: @Composable ColumnScope.() -> Unit,
) {
    val locals = callerLocals()
    val belowStatusBar = if (windowIsSideways()) Modifier.statusBarsPadding() else Modifier
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = belowStatusBar.then(modifier),
        sheetState = sheetState,
        sheetMaxWidth = sheetMaxWidth,
        dragHandle = dragHandle,
    ) {
        CompositionLocalProvider(*locals) { content() }
    }
}

@Composable
fun windowIsSideways(): Boolean = LocalWindowInfo.current.containerSize.let { it.width > it.height }

@Composable
fun windowIsSidewaysPhone(): Boolean = with(LocalDensity.current) {
    LocalWindowInfo.current.containerSize.let { it.width >= SIDEWAYS_PHONE_MIN_WIDTH.toPx() && it.height < SIDEWAYS_PHONE_MAX_HEIGHT.toPx() }
}

@Composable
private fun callerLocals(): Array<ProvidedValue<*>> = arrayOf(
    LocalClipboard provides LocalClipboard.current,
    LocalConfiguration provides LocalConfiguration.current,
)

private val SIDEWAYS_PHONE_MIN_WIDTH = 600.dp
private val SIDEWAYS_PHONE_MAX_HEIGHT = 480.dp
