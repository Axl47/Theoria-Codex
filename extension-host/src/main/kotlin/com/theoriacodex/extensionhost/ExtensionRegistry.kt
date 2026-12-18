package com.theoriacodex.extensionhost

import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.ApkIcon
import com.theoriacodex.domain.series.ExtensionChoiceStore
import com.theoriacodex.domain.series.ExtensionChoices
import com.theoriacodex.domain.series.ExtensionLanguage
import com.theoriacodex.domain.series.ExtensionSetting
import com.theoriacodex.domain.series.ExtensionSourceSettings
import com.theoriacodex.domain.series.InstalledExtension
import com.theoriacodex.domain.series.SeriesExtensions
import com.theoriacodex.domain.series.SeriesSource
import com.theoriacodex.domain.series.SourceAvailability
import com.theoriacodex.domain.series.SourceOff
import com.theoriacodex.domain.series.languagesFor
import com.theoriacodex.domain.series.readingLanguagesOr
import com.theoriacodex.domain.series.trusts
import com.theoriacodex.sources.http.HostOutageTracker
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

data class ExtensionSite(val name: String, val hosts: Set<String>)

class ExtensionRegistry(
    private val packages: () -> List<ExtensionPackage>,
    private val load: (ExtensionPackage, HostServices) -> List<HostedSource>,
    private val choices: ExtensionChoiceStore,
    private val images: ExtensionImages,
    private val settings: (SettingsHook) -> SourceSettings,
    private val deviceLanguages: () -> List<String>,
    private val limitMs: Long = LIMIT_MS,
    private val log: (String) -> Unit = {},
    fatal: (Throwable) -> Unit = ::endTheProcess,
) : SeriesExtensions {
    private class Loaded(val sources: List<HostedSource>, val problem: String? = null, val timedOut: Boolean = false)

    private val mutex = Mutex()

    private val settingsMutex = Mutex()

    private val loaded = HashMap<ExtensionPackage, Loaded>()

    private val retried = HashSet<ExtensionPackage>()

    @Volatile
    private var active: Map<String, List<HostedSource>> = emptyMap()

    private val challengedHosts = MutableStateFlow<Map<SourceKey, Set<String>>>(emptyMap())

    private val services = HostServices(images, log, fatal = fatal) { source, host ->
        challengedHosts.update { hosts -> hosts + (source to hosts[source].orEmpty() + host) }
    }

    val siteChanges: StateFlow<*> = challengedHosts

    fun sites(): Map<SourceKey, ExtensionSite> {
        val challenged = challengedHosts.value
        return active.values.flatten().mapNotNull { source ->
            val site = runCatching { source.siteAddress() }.getOrNull()?.let(HostOutageTracker::hostKey)
            val hosts = setOfNotNull(site) + challenged[source.key].orEmpty()
            if (hosts.isEmpty()) null else source.key to ExtensionSite(source.name, hosts)
        }.toMap()
    }

    private class Offer(val sources: List<SeriesSource>, val packages: List<ExtensionPackage>, val complete: Boolean) {
        fun find(key: SourceKey): SeriesSource? = sources.firstOrNull { it.key == key }
    }

    @Volatile
    private var offer: Offer? = null

    private val mutableRevision = MutableStateFlow(0)
    override val revision: StateFlow<Int> = mutableRevision

    fun loadedSources(): List<SeriesSource> = offer?.sources.orEmpty()

    suspend fun sources(): List<SeriesSource> = offer?.takeIf { it.complete }?.sources ?: locked {
        loadEverything()
        offer?.sources.orEmpty()
    }

    override suspend fun availability(): SourceAvailability = locked {
        loadEverything()
        val choices = choices.choices()
        val on = offer?.sources.orEmpty().mapTo(HashSet()) { it.key }
        val off = HashMap<SourceKey, SourceOff>()
        for (extension in offer?.packages.orEmpty()) {
            if (extension.unsupported != null || extension.signer == null) continue
            if (choices.trusts(extension.identity, extension.signer)) {
                loaded[extension]?.sources.orEmpty().filter { it.key !in on }
                    .forEach { off.putIfAbsent(it.key, SourceOff(extension.label, it.language, extension.id)) }
            } else {
                choices.owners.filterValues { it == extension.identity }.keys.mapNotNull(SourceKey::parse).filter { it !in on }
                    .forEach { off.putIfAbsent(it, SourceOff(extension.label)) }
            }
        }
        SourceAvailability(on, off, choices.sourceNames())
    }

    suspend fun source(key: SourceKey, searchAll: Boolean = true): SeriesSource? {
        offer?.let { current ->
            current.find(key)?.let { return it }
            if (current.complete) return null
        }
        return locked {
            offer?.find(key)?.let { return@locked it }
            if (offer?.complete == true) return@locked null
            listed = true
            val owner = choices.choices().owners[key.id]
            val settled = owner != null && ownerSettles(key, owner)
            if (!settled && searchAll) loadEverything()
            offer?.find(key)
        }
    }

    private suspend fun ownerSettles(key: SourceKey, owner: String): Boolean {
        val newlyWanted = wanted.add(owner)
        if (newlyWanted || offer == null) {
            var refreshed = false
            try {
                refresh(offer?.packages, all = false)
                refreshed = true
            } finally {
                if (newlyWanted && !refreshed) wanted -= owner
            }
        }
        if (offer?.find(key) != null) return true
        if (offer?.packages.orEmpty().none { it.identity == owner }) return false
        val code = loaded.entries.firstOrNull { it.key.identity == owner }?.value
        return code == null || code.sources.any { it.key == key }
    }

    private var listed = false

    private var everything = false

    private val wanted = HashSet<String>()

    suspend fun recheck() {
        locked { if (listed) refresh() }
    }

    override suspend fun installed(): List<InstalledExtension> = locked { refresh(all = true, retry = true) }

    override suspend fun setOn(id: String, signer: String, on: Boolean): List<InstalledExtension> = locked {
        val onDevice = packages()
        val extension = onDevice.firstOrNull { it.id == id }
        when {
            extension == null -> Unit
            !on -> choices.update { it.copy(trusted = it.trusted - extension.identity) }
            extension.signer == signer -> {
                choices.update { it.copy(trusted = it.trusted + (extension.identity to signer)) }
                if (loaded[extension]?.problem != null) loaded -= extension
            }
        }
        refresh(onDevice, all = true)
    }

    override suspend fun setLanguage(id: String, language: String, on: Boolean): List<InstalledExtension> = locked {
        val onDevice = packages()
        val extension = onDevice.firstOrNull { it.id == id }
        val languages = extension?.let { loaded[it] }?.sources?.map { it.language }
        if (extension != null && languages != null) {
            val current = choices.choices().languagesFor(extension.packageName, languages.distinct(), deviceLanguages())
            choices.update { it.copy(languages = it.languages + (extension.packageName to if (on) current + language else current - language)) }
        }
        refresh(onDevice, all = true)
    }

    override suspend fun readingLanguages(): Set<String> = choices.choices().readingLanguages

    override suspend fun setReadingLanguages(languages: Set<String>) = withContext(Dispatchers.IO) {
        val onDevice = packages()
        choices.update { current ->
            val before = readingLanguagesOr(current.readingLanguages, deviceLanguages())
            val on = onDevice.filter { current.trusts(it.identity, it.signer) }.map { it.packageName }
            val kept = (on - current.defaultsFrom.keys).associateWith { before }
            current.copy(readingLanguages = languages, defaultsFrom = current.defaultsFrom + kept)
        }
    }

    override suspend fun settings(id: String): List<ExtensionSourceSettings> {
        val sources = locked {
            loadEverything()
            active[id].orEmpty()
        }
        return settingsLocked { listSettings(sources) }
    }

    override suspend fun change(id: String, sourceId: String, setting: ExtensionSetting): List<ExtensionSourceSettings> {
        val sources = locked { active[id].orEmpty() }
        val source = sources.firstOrNull { it.key.id == sourceId }
        val hook = source?.settings
        return settingsLocked {
            if (hook != null) {
                when (val failure = limited("${source.name} settings", limitMs) { settings(hook).change(setting) }.exceptionOrNull()) {
                    null -> Unit
                    is IOException -> throw failure
                    else -> throw IOException("${source.name} settings were not saved", failure)
                }
            }
            listSettings(sources)
        }
    }

    private suspend fun <T> locked(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            val before = offer
            block().also {
                val moved = before?.packages != offer?.packages || before?.complete == true && before.sources != offer?.sources
                if (moved) mutableRevision.update { it + 1 }
            }
        }
    }

    private suspend fun loadEverything() {
        if (everything && offer?.complete == true) return
        refresh(all = true)
    }

    private suspend fun refresh(
        found: List<ExtensionPackage>? = null,
        all: Boolean = everything,
        retry: Boolean = false,
    ): List<InstalledExtension> {
        listed = true
        if (all) everything = true
        val onDevice = found ?: packages()
        val choices = choices.choices()
        val device = deviceLanguages()
        val taken = HashSet<SourceKey>()
        val on = LinkedHashMap<String, List<HostedSource>>()
        val learned = HashMap<String, String>()
        val disabledLearned = HashMap<String, String>()
        val named = HashMap<String, String>()
        loaded.keys.retainAll(onDevice.toSet())
        val listed = try {
            val mapped = onDevice.map { extension ->
                val trusted = choices.trusts(extension.identity, extension.signer)
                val listing = InstalledExtension(
                    id = extension.id,
                    name = extension.label,
                    versionName = extension.versionName,
                    signer = extension.signer,
                    on = trusted,
                    problem = extension.unsupported ?: NOT_SIGNED.takeIf { extension.signer == null },
                    kind = extension.kind.seriesKind,
                    removable = extension.origin == ExtensionOrigin.PRIVATE,
                    icon = ApkIcon(extension.packageName, extension.versionCode, extension.apk.path, extension.modified, extension.size),
                )
                if (!trusted || extension.unsupported != null) return@map listing
                val kept = loaded[extension]?.takeUnless { retry && it.timedOut && retried.add(extension) }
                val code = kept ?: if (all || extension.identity in wanted) {
                    load(extension).also { loaded[extension] = it }
                } else {
                    return@map listing
                }
                code.sources.forEach { source -> source.name.trim().takeIf { it.isNotEmpty() }?.let { named.putIfAbsent(source.key.id, it) } }
                val languages = code.sources.map { it.language }.distinct()
                val chosen = choices.languagesFor(extension.packageName, languages, device)
                val activeSources = code.sources.filter { it.language in chosen && taken.add(it.key) }
                activeSources.forEach { learned.putIfAbsent(it.key.id, extension.identity) }
                code.sources.filter { it.language !in chosen }.forEach { disabledLearned.putIfAbsent(it.key.id, extension.identity) }
                on[listing.id] = activeSources
                listing.copy(problem = code.problem, languages = languages.map { ExtensionLanguage(it, it in chosen) })
            }
            if (all) addDisabledFallbacks(learned, disabledLearned, on)
            mapped
        } finally {
            persistLearned(learned, named, choices)
        }
        active = on
        val sources = on.values.flatten()
        images.publish(sources)
        val series = sources.map { it.series }
        offer = Offer(offer?.sources?.takeIf { it == series } ?: series, onDevice, complete = all)
        return listed
    }

    private fun addDisabledFallbacks(
        learned: MutableMap<String, String>,
        disabledLearned: Map<String, String>,
        activeByExtension: Map<String, List<HostedSource>>,
    ) {
        val activeIds = activeByExtension.values.flatten().mapTo(HashSet()) { it.key.id }
        disabledLearned.forEach { (id, owner) -> if (id !in activeIds) learned.putIfAbsent(id, owner) }
    }

    private suspend fun persistLearned(learned: Map<String, String>, named: Map<String, String>, existing: ExtensionChoices) {
        val owners = learned.filter { (id, owner) -> existing.owners[id] != owner }
        val names = named.filter { (id, name) -> name.isNotEmpty() && existing.names[id] != name }
        if (owners.isEmpty() && names.isEmpty()) return
        withContext(NonCancellable) {
            runCatchingPreservingCancellation { choices.update { it.copy(owners = it.owners + owners, names = it.names + names) } }
                .onFailure { Diagnostics.report(LOG_AREA, "Which extension offers each source could not be kept", it) }
        }
    }

    private suspend fun load(extension: ExtensionPackage): Loaded = limited(extension.name, limitMs, ends = { false }) { load.invoke(extension, services) }.fold(
        onSuccess = { sources ->
            log("Loaded ${extension.name} ${extension.versionName}: ${sources.size} sources, signer ${extension.signer}")
            Loaded(sources, NO_SOURCES.takeIf { sources.isEmpty() })
        },
        onFailure = { error -> Loaded(emptyList(), error.message ?: error.toString(), timedOut = error is TimeoutException) },
    )

    private suspend fun settingsOf(source: HostedSource, budget: SettingsBudget): ExtensionSourceSettings? {
        val hook = source.settings ?: return null
        val list = budget.run("${source.name} settings") { settings(hook).list() }.getOrNull().orEmpty()
        return list.takeIf { it.isNotEmpty() }?.let { ExtensionSourceSettings(source.key.id, source.name, source.language, it) }
    }

    private suspend fun <T> settingsLocked(block: suspend () -> T): T = withContext(Dispatchers.IO) { settingsMutex.withLock { block() } }

    private suspend fun listSettings(sources: List<HostedSource>): List<ExtensionSourceSettings> {
        val budget = SettingsBudget(services.clock() + TimeUnit.MILLISECONDS.toNanos(limitMs))
        return try {
            sources.mapNotNull { settingsOf(it, budget) }
        } finally {
            budget.reportSkipped()
        }
    }

    private inner class SettingsBudget(private val deadline: Long) {
        private val skipped = mutableListOf<String>()

        suspend fun <T : Any> run(what: String, block: () -> T): Result<T> {
            val leftMs = TimeUnit.NANOSECONDS.toMillis(deadline - services.clock())
            if (leftMs <= 0) {
                skipped += what
                return Result.failure(TimeoutException(tookLongerThan(limitMs)))
            }
            return limited(what, leftMs, block = block)
        }

        fun reportSkipped() {
            if (skipped.isNotEmpty()) Diagnostics.report(LOG_AREA, "Skipped ${skipped.joinToString()}: ${tookLongerThan(limitMs).lowercase()} together")
        }
    }

    @Suppress("SuspendFunSwallowedCancellation")
    private suspend fun <T : Any> limited(
        what: String,
        runMs: Long,
        ends: (Throwable) -> Boolean = Throwable::endsTheProcess,
        block: () -> T,
    ): Result<T> {
        val outcome = try {
            Result.success(services.work.limited(services.loads, runMs, ends = ends) { block() } ?: throw TimeoutException(tookLongerThan(limitMs)))
        } catch (error: Throwable) {
            if (error is CancellationException) currentCoroutineContext().ensureActive()
            Result.failure(error)
        }
        outcome.exceptionOrNull()?.let { Diagnostics.report(LOG_AREA, "Skipped $what", it) }
        return outcome
    }

    private val ExtensionPackage.label: String get() = if (origin == ExtensionOrigin.FILE) "$name (file)" else name

    private companion object {
        const val LIMIT_MS = 15_000L
        const val NOT_SIGNED = "Not signed"
        const val NO_SOURCES = "No sources"
        const val LOG_AREA = "extensions"
    }
}
