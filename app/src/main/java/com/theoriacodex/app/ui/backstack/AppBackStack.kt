package com.theoriacodex.app.ui.backstack

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.theoriacodex.app.ui.findActivity
import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.domain.diagnostics.Diagnostics
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray

@Stable
internal class AppBackStack(restored: List<BackStackEntry> = emptyList()) {
    private val list = mutableStateListOf<BackStackEntry>().apply { addAll(restored.ifEmpty { listOf(BackStackEntry(AppScreen.Home, null)) }) }
    private val unreleased = mutableSetOf<String>()

    val entries: List<BackStackEntry> get() = list
    val current: BackStackEntry get() = list.last()

    fun push(screen: AppScreen, reuseTop: Boolean = false) {
        val top = current
        if (reuseTop && top.screen::class == screen::class) list[list.lastIndex] = top.reusedFor(screen) else list += BackStackEntry(screen, top)
    }

    fun replaceTop(screen: AppScreen) {
        val top = current
        if (top.below == null) return push(screen)
        unreleased += top.id
        list[list.lastIndex] = BackStackEntry(screen, top.below)
    }

    fun pop(): Boolean = popTo(current.below)

    fun backFrom(id: String?): Boolean = (id == null || !covers(id)) && pop()

    fun popToHome(): Boolean = popTo(list.first())

    fun popToLast(matches: (AppScreen) -> Boolean): Boolean = popTo(entries.lastOrNull { matches(it.screen) })

    fun popTo(entry: BackStackEntry?): Boolean {
        val kept = list.indexOf(entry) + 1
        if (kept == 0 || kept == list.size) return false
        list.subList(kept, list.size).mapTo(unreleased) { it.id }
        list.removeRange(kept, list.size)
        return true
    }

    fun covers(id: String): Boolean = list.indexOfFirst { it.id == id }.let { it >= 0 && it < list.lastIndex }

    fun released(id: Any) {
        unreleased -= id as String
    }

    fun releaseClosed(release: (String) -> Unit) {
        unreleased.forEach(release)
        unreleased.clear()
    }
}

@Serializable
private class SavedEntry(val id: String, val screen: AppScreen, val revision: Int = 0, val marks: EntryMarks = EntryMarks())

internal fun encodeBackStack(entries: List<BackStackEntry>): String =
    JsonArray(entries.map { DurableJson.encodeToJsonElement(SavedEntry(it.id, it.screen, it.revision, it.marks)) }).toString()

internal fun decodeBackStack(text: String?, savedState: (String) -> Bundle? = { null }): List<BackStackEntry> {
    val rows = text?.let { runCatching { DurableJson.parseToJsonElement(it).jsonArray }.getOrNull() }.orEmpty()
    val entries = mutableListOf<BackStackEntry>()
    for (row in rows) {
        val saved = runCatching { DurableJson.decodeFromJsonElement<SavedEntry>(row) }
            .onFailure { Diagnostics.report("navigation", "A saved screen could not be read", it) }.getOrNull() ?: break
        entries += BackStackEntry(saved.screen, entries.lastOrNull(), saved.id, saved.revision, saved.marks, savedState(saved.id))
    }
    val sound = entries.firstOrNull()?.screen == AppScreen.Home && entries.distinctBy { it.id }.size == entries.size
    return if (sound) entries else emptyList()
}

internal class AppBackStackOwner(saved: SavedStateHandle) : ViewModel() {
    val stack = saved.get<Bundle>(BACK_STACK_KEY).let { AppBackStack(decodeBackStack(it?.getString(ENTRIES_KEY)) { id -> it?.getBundle(id) }) }

    init {
        saved.setSavedStateProvider(BACK_STACK_KEY) {
            Bundle().apply {
                putString(ENTRIES_KEY, encodeBackStack(stack.entries))
                stack.entries.forEach { putBundle(it.id, it.savedState.save()) }
            }
        }
    }
}

@Composable
internal fun rememberAppBackStack(): AppBackStack = viewModel(
    viewModelStoreOwner = LocalContext.current.findActivity() as ComponentActivity,
    key = BACK_STACK_KEY,
) { AppBackStackOwner(createSavedStateHandle()) }.stack

private const val BACK_STACK_KEY = "app-back-stack"
private const val ENTRIES_KEY = "entries"
