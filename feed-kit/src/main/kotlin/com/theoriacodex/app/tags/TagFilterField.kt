package com.theoriacodex.app.tags

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction

@Composable
fun TagFilterField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    onClose: (() -> Unit)? = null,
    onSearch: (() -> Unit)? = null,
) {
    val showButton = value.isNotEmpty() || onClose != null
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        label = { Text("Filter tags") },
        singleLine = true,
        keyboardOptions = if (onSearch != null) KeyboardOptions(imeAction = ImeAction.Search) else KeyboardOptions.Default,
        keyboardActions = KeyboardActions(onSearch = { onSearch?.invoke() }),
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = if (showButton) {
            {
                IconButton(onClick = {
                    onValueChange("")
                    onClose?.invoke()
                }) {
                    Icon(Icons.Default.Close, contentDescription = if (onClose != null) "Close tag filter" else "Clear tag filter")
                }
            }
        } else {
            null
        },
    )
}

fun String.normalizedTagFilterText(): String = trim()
    .lowercase()
    .replace('_', ' ')
    .replace(TAG_FILTER_WHITESPACE, " ")

private val TAG_FILTER_WHITESPACE = Regex("\\s+")
