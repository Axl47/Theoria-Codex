package com.theoriacodex.app.series

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.theoriacodex.app.source.sourceFailure
import com.theoriacodex.app.ui.components.EmptyState
import com.theoriacodex.app.ui.components.ErrorState
import com.theoriacodex.domain.model.SourceKey

@Composable
internal fun SourceLoadFailure(
    message: String,
    source: SourceKey?,
    sourceName: String,
    onRetry: (() -> Unit)?,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val failure = sourceFailure(message, source, sourceName, onRetry)
    val action = failure.action
    when {
        compact -> FailureRow(action, modifier, failure.message, failure.actionLabel)
        action == null -> EmptyState(failure.message, modifier)
        else -> ErrorState(failure.message, action, modifier, failure.actionLabel)
    }
}
