package com.theoriacodex.app.recents

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.SavedSearchRepository
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SavedSearchViewModel(private val repository: SavedSearchRepository) : ViewModel() {
    val savedSearches = repository.observeSavedSearches()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private val messages = Channel<String>(Channel.BUFFERED)
    val effects = messages.receiveAsFlow()
    private val justSaved = MutableStateFlow<String?>(null)
    private var confirmation: Job? = null

    val justSavedId: StateFlow<String?> = justSaved.asStateFlow()

    fun save(name: String, entry: RecentSearchEntry) = mutate("Search saved.") {
        repository.save(name, entry)
    }

    fun saveOnce(name: String, entry: RecentSearchEntry) = mutate(successMessage = null) {
        if (repository.saveUnlessReplayed(name, entry) != null) messages.send("Search saved.")
    }

    fun saveInPlace(name: String, entry: RecentSearchEntry) = mutate(successMessage = null) {
        repository.saveUnlessReplayed(name, entry)?.let { confirm(it.id) }
    }

    fun rename(id: String, name: String) = mutate("Saved search renamed.") {
        justSaved.compareAndSet(id, null)
        repository.rename(id, name)
    }

    fun update(id: String, search: RecentSearchEntry) = mutate(successMessage = null) {
        if (repository.update(id, search)) messages.send("Saved search updated.")
    }

    fun remove(id: String, onRemoved: (restore: () -> Unit) -> Unit) = mutate(successMessage = null) {
        val entries = repository.observeSavedSearches().first()
        val position = entries.indexOfFirst { it.id == id }
        if (position < 0) return@mutate
        repository.remove(id)
        onRemoved { mutate(successMessage = null) { repository.restore(entries[position], position) } }
    }

    private fun confirm(id: String) {
        justSaved.value = id
        confirmation?.cancel()
        confirmation = viewModelScope.launch {
            delay(SAVED_CONFIRM_MS)
            justSaved.compareAndSet(id, null)
        }
    }

    private fun mutate(successMessage: String?, operation: suspend () -> Unit) {
        viewModelScope.launch {
            val outcome = runCatchingPreservingCancellation { operation() }
            outcome.fold(
                onSuccess = { successMessage },
                onFailure = { failure ->
                    (failure as? IllegalArgumentException)?.message
                        ?: "Could not update saved searches. Please try again."
                },
            )?.let { messages.send(it) }
        }
    }

    private companion object {
        const val SAVED_CONFIRM_MS = 5_000L
    }
}
