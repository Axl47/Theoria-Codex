package com.theoriacodex.app.ui

import android.content.Context
import androidx.core.content.edit
import com.theoriacodex.app.resume.InProgressItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal class InProgressDismissals(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(IN_PROGRESS_HIDDEN_PREFERENCES, Context.MODE_PRIVATE)
    private val current = MutableStateFlow(preferences.all.mapNotNull { (key, value) -> (value as? String)?.let { key to it } }.toMap())
    val hidden: StateFlow<Map<String, String>> = current.asStateFlow()

    fun hide(item: InProgressItem) {
        preferences.edit { putString(item.key, item.marker) }
        current.update { it + (item.key to item.marker) }
    }

    fun forgetChangedPositions(visible: List<InProgressItem>) {
        if (current.value.isEmpty()) return
        visible.forEach { item ->
            val hiddenAt = current.value[item.key]
            if (hiddenAt != null && hiddenAt != item.marker) restore(item)
        }
    }

    fun restore(item: InProgressItem) {
        preferences.edit { remove(item.key) }
        current.update { it - item.key }
    }
}

const val IN_PROGRESS_HIDDEN_PREFERENCES = "in_progress_hidden"
