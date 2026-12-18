package com.theoriacodex.app.series

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.ExtensionRepo
import com.theoriacodex.domain.series.ExtensionRepos
import com.theoriacodex.domain.series.ExtensionSetting
import com.theoriacodex.domain.series.ExtensionSourceSettings
import com.theoriacodex.domain.series.InstalledExtension
import com.theoriacodex.domain.series.NewExtensionRepo
import com.theoriacodex.domain.series.RepoExtension
import com.theoriacodex.domain.series.RepoListing
import com.theoriacodex.domain.series.SeriesExtensions
import com.theoriacodex.domain.series.SourceOff
import com.theoriacodex.domain.series.storedRepoAddress
import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ExtensionsSubpage { REPOS, BROWSE }

data class AddRepo(val busy: Boolean = false, val problem: String? = null, val initialUrl: String = "")

data class ExtensionsState(
    val extensions: List<InstalledExtension>? = null,
    val openId: String? = null,
    val settings: List<ExtensionSourceSettings>? = null,
    val asking: InstalledExtension? = null,
    val subpage: ExtensionsSubpage? = null,
    val repos: List<ExtensionRepo>? = null,
    val listing: RepoListing? = null,
    val installing: Set<String> = emptySet(),
    val failures: Map<String, String> = emptyMap(),
    val addRepo: AddRepo? = null,
    val sourcesOff: Map<SourceKey, SourceOff> = emptyMap(),
    val sourceNames: Map<SourceKey, String> = emptyMap(),
    val repoAlreadyAdded: Boolean = false,
    val readingLanguages: Set<String>? = null,
    val notSaved: Boolean = false,
) {
    val updates: List<RepoExtension> get() = listing?.extensions.orEmpty().filter { it.status == RepoExtension.Status.UPDATE }
}

class ExtensionsViewModel(
    private val extensions: SeriesExtensions,
    private val repos: ExtensionRepos,
    val entryPage: ExtensionsSubpage? = null,
    initialRepoUrl: String? = null,
    val entryExtension: String? = null,
    private val savedState: SavedStateHandle = SavedStateHandle(),
) : ViewModel() {
    private val mutableState = MutableStateFlow(ExtensionsState(subpage = entryPage))
    val state: StateFlow<ExtensionsState> = mutableState

    init {
        initialRepoUrl?.trim()?.takeIf(String::isNotEmpty)?.let(::offerLinkedRepo)
        var linkedExtension = entryExtension
        viewModelScope.launch { showReadingLanguages() }
        viewModelScope.launch {
            extensions.revision.collect {
                val installed = extensions.installed()
                show(installed)
                linkedExtension?.let { id -> if (installed.any { it.id == id }) open(id) }
                linkedExtension = null
                if (mutableState.value.listing != null) showListing(refresh = false)
            }
        }
        viewModelScope.launch { repos.changes.collect { if (repos.repos() != listedRepos) showListing(refresh = false) } }
        viewModelScope.launch { showListing(refresh = true) }
    }

    private fun offerLinkedRepo(url: String) {
        mutableState.update { it.copy(subpage = ExtensionsSubpage.REPOS) }
        if (savedState.get<Boolean>(LINKED_REPO_HANDLED) == true) return
        viewModelScope.launch {
            val address = storedRepoAddress(url)
            val added = repos.repos().any { storedRepoAddress(it.url) == address }
            if (added) linkedRepoHandled()
            mutableState.update { if (added) it.copy(repoAlreadyAdded = true) else it.copy(addRepo = AddRepo(initialUrl = url)) }
        }
    }

    fun repoNoticeShown() = mutableState.update { it.copy(repoAlreadyAdded = false) }

    fun refresh() {
        viewModelScope.launch { show(extensions.installed()) }
    }

    fun reloadListing(refresh: Boolean = false) {
        viewModelScope.launch { showListing(refresh) }
    }

    fun ask(extension: InstalledExtension?) = mutableState.update { it.copy(asking = extension) }

    fun setOn(extension: InstalledExtension, on: Boolean) {
        val shown = extension.signer ?: return
        mutableState.update { it.copy(asking = null) }
        save({ extensions.setOn(extension.id, shown, on) }) { listed ->
            show(listed)
            val now = listed.firstOrNull { it.id == extension.id }
            if (on && now != null && !now.on && now.signer != null && now.signer != shown) ask(now)
        }
    }

    fun setLanguage(id: String, language: String, on: Boolean) {
        save({ extensions.setLanguage(id, language, on) }) { listed ->
            show(listed)
            showSettings(id) { extensions.settings(id) }
        }
    }

    fun chooseReadingLanguages(languages: Set<String>) {
        save({ extensions.setReadingLanguages(languages) }) { showReadingLanguages() }
    }

    private suspend fun showReadingLanguages() {
        val saved = extensions.readingLanguages()
        mutableState.update { it.copy(readingLanguages = saved) }
    }

    fun open(id: String?) {
        mutableState.update { it.copy(openId = id, settings = null) }
        if (id != null) viewModelScope.launch { showSettings(id) { extensions.settings(id) } }
    }

    fun change(id: String, sourceId: String, setting: ExtensionSetting) {
        save(
            write = { extensions.change(id, sourceId, setting) },
            failed = { showSettings(id) { keepingShown(extensions.settings(id)) } },
        ) { settings -> showSettings(id) { settings } }
    }

    private fun keepingShown(listed: List<ExtensionSourceSettings>): List<ExtensionSourceSettings> {
        val shown = mutableState.value.settings ?: return listed
        val fresh = listed.associateBy { it.sourceId }
        return shown.map { fresh[it.sourceId] ?: it } + listed.filter { new -> shown.none { it.sourceId == new.sourceId } }
    }

    fun notSavedShown() = mutableState.update { it.copy(notSaved = false) }

    private fun <T> save(write: suspend () -> T, failed: suspend () -> Unit = {}, then: suspend (T) -> Unit = {}) {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val saved = try {
                withContext(NonCancellable) { write() }
            } catch (failure: IOException) {
                Diagnostics.report(LOG_AREA, "An extension setting could not be saved", failure)
                mutableState.update { it.copy(notSaved = true) }
                failed()
                return@launch
            }
            then(saved)
        }
    }

    fun openSubpage(subpage: ExtensionsSubpage?) = mutableState.update { it.copy(subpage = subpage) }

    fun askForRepo(open: Boolean) {
        if (!open) linkedRepoHandled()
        mutableState.update { it.copy(addRepo = if (open) AddRepo() else null) }
    }

    private fun linkedRepoHandled() {
        savedState[LINKED_REPO_HANDLED] = true
    }

    fun addRepo(url: String) {
        mutableState.update { it.copy(addRepo = AddRepo(busy = true, initialUrl = url)) }
        viewModelScope.launch {
            val problem = repos.add(listOf(NewExtensionRepo(url))).values.firstOrNull()
            if (problem == null) linkedRepoHandled()
            mutableState.update { it.copy(addRepo = problem?.let { reason -> AddRepo(problem = reason, initialUrl = url) }) }
        }
    }

    fun removeRepo(url: String) {
        save({ repos.remove(url) })
    }

    fun install(extension: RepoExtension) {
        viewModelScope.launch { installOne(extension) }
    }

    fun updateAll() {
        val updates = mutableState.value.updates
        viewModelScope.launch { updates.forEach { installOne(it) } }
    }

    fun uninstall(extension: InstalledExtension) {
        save({ repos.uninstall(extension.id) }) { if (mutableState.value.openId == extension.id) open(null) }
    }

    private suspend fun installOne(extension: RepoExtension) {
        val name = extension.packageName
        if (name in mutableState.value.installing) return
        mutableState.update { it.copy(installing = it.installing + name, failures = it.failures - name) }
        val problem = repos.install(extension.repo, name)
        mutableState.update { state ->
            state.copy(installing = state.installing - name, failures = problem?.let { state.failures + (name to it) } ?: state.failures)
        }
        showListing(refresh = false)
    }

    private var loadingListing = false
    private var listingQueued = false
    private var refreshQueued = false
    private var listedRepos: List<ExtensionRepo>? = null

    private suspend fun showListing(refresh: Boolean) {
        listingQueued = true
        refreshQueued = refreshQueued || refresh
        if (loadingListing) return
        loadingListing = true
        try {
            var fresh = false
            while (listingQueued) {
                fresh = fresh || refreshQueued
                listingQueued = false
                refreshQueued = false
                val shown = repos.repos()
                listedRepos = shown
                mutableState.update { it.copy(repos = shown) }
                val available = repos.available(fresh)
                mutableState.update { it.copy(listing = available) }
            }
        } finally {
            loadingListing = false
        }
    }

    private suspend fun show(listed: List<InstalledExtension>) {
        val availability = extensions.availability()
        mutableState.update { it.copy(extensions = listed, sourcesOff = availability.off, sourceNames = availability.names) }
    }

    private suspend fun showSettings(id: String, read: suspend () -> List<ExtensionSourceSettings>) {
        if (mutableState.value.openId != id) return
        val settings = read()
        mutableState.update { if (it.openId == id) it.copy(settings = settings) else it }
    }
}

private const val LINKED_REPO_HANDLED = "linkedRepoHandled"
private const val LOG_AREA = "extensions"
