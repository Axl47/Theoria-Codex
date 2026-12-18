package com.theoriacodex.app.series

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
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
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.SourceAvailability
import com.theoriacodex.domain.series.SourceOff
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ExtensionsViewModelTest {
    @After
    fun resetMainDispatcher() = Dispatchers.resetMain()

    @Test
    fun theOpenPageFollowsAnExtensionRemovedAndInstalled() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val device = FakeSeriesExtensions(listOf(InstalledExtension(id = "/a.apk", name = "A", versionName = "1.0", signer = "key", on = false)))
        val viewModel = ExtensionsViewModel(device, FakeExtensionRepos())
        advanceUntilIdle()
        assertEquals(listOf("A"), viewModel.state.value.extensions?.map { it.name })

        val removed = device.listed.also { device.listed = emptyList() }
        device.revision.value++
        advanceUntilIdle()
        assertEquals(emptyList<InstalledExtension>(), viewModel.state.value.extensions)

        device.listed = removed
        device.revision.value++
        advanceUntilIdle()
        assertEquals(removed, viewModel.state.value.extensions)
    }

    @Test
    fun `an update installs, a failure shows on its row, and updates follow the repos`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repos = FakeExtensionRepos()
        repos.offered = listOf(offered("a", RepoExtension.Status.UPDATE), offered("b", RepoExtension.Status.UPDATE), offered("c", RepoExtension.Status.AVAILABLE))
        repos.refusing = mapOf("b" to "Not signed with the repo's key")
        val viewModel = ExtensionsViewModel(FakeSeriesExtensions(emptyList()), repos)
        advanceUntilIdle()
        assertEquals(listOf("a", "b"), viewModel.state.value.updates.map { it.packageName })

        viewModel.updateAll()
        advanceUntilIdle()

        assertEquals(listOf("a", "b"), repos.installed)
        assertEquals(listOf("b"), viewModel.state.value.updates.map { it.packageName })
        assertEquals(mapOf("b" to "Not signed with the repo's key"), viewModel.state.value.failures)
        assertEquals(emptySet<String>(), viewModel.state.value.installing)
    }

    @Test
    fun `a refused repo keeps the question open with why, and an added one closes it`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repos = FakeExtensionRepos()
        val viewModel = ExtensionsViewModel(FakeSeriesExtensions(emptyList()), repos)
        viewModel.askForRepo(true)

        viewModel.addRepo("https://bad.example")
        advanceUntilIdle()
        assertEquals(AddRepo(problem = "Not an extension repo", initialUrl = "https://bad.example"), viewModel.state.value.addRepo)

        viewModel.addRepo("https://repo.example")
        advanceUntilIdle()
        assertNull(viewModel.state.value.addRepo)
        assertEquals(listOf("https://repo.example"), viewModel.state.value.repos?.map { it.url })
    }

    @Test
    fun `a shared repo link opens the question prefilled once, or says the repo is already added (ADR 0240)`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repos = FakeExtensionRepos()
        val saved = SavedStateHandle()
        val fresh = ExtensionsViewModel(FakeSeriesExtensions(emptyList()), repos, initialRepoUrl = " https://repo.example ", savedState = saved)
        advanceUntilIdle()
        assertEquals(ExtensionsSubpage.REPOS, fresh.state.value.subpage)
        assertEquals(AddRepo(initialUrl = "https://repo.example"), fresh.state.value.addRepo)

        fresh.askForRepo(false)
        val restored = ExtensionsViewModel(FakeSeriesExtensions(emptyList()), repos, initialRepoUrl = "https://repo.example", savedState = saved)
        advanceUntilIdle()
        assertNull("Dismissed before process death", restored.state.value.addRepo)

        fresh.addRepo("https://repo.example")
        advanceUntilIdle()
        val again = ExtensionsViewModel(FakeSeriesExtensions(emptyList()), repos, initialRepoUrl = "https://repo.example/index.min.json")
        advanceUntilIdle()
        assertEquals(ExtensionsSubpage.REPOS, again.state.value.subpage)
        assertNull(again.state.value.addRepo)
        assertTrue(again.state.value.repoAlreadyAdded)
        again.repoNoticeShown()
        assertFalse(again.state.value.repoAlreadyAdded)
        assertEquals(1, repos.repos().size)
    }

    @Test
    fun `a shared repo link asks again after process death until it is dismissed or added (ADR 0240)`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repos = FakeExtensionRepos()
        val saved = SavedStateHandle()
        fun linked() = ExtensionsViewModel(FakeSeriesExtensions(emptyList()), repos, initialRepoUrl = "https://bad.example", savedState = saved)
        linked()
        advanceUntilIdle()
        assertEquals("Open when the process died", AddRepo(initialUrl = "https://bad.example"), linked().also { advanceUntilIdle() }.state.value.addRepo)

        val failing = linked()
        advanceUntilIdle()
        failing.addRepo("https://bad.example")
        advanceUntilIdle()
        assertEquals("A failed add keeps asking", AddRepo(initialUrl = "https://bad.example"), linked().also { advanceUntilIdle() }.state.value.addRepo)

        failing.addRepo("https://repo.example")
        advanceUntilIdle()
        assertNull("An added repo stops asking", linked().also { advanceUntilIdle() }.state.value.addRepo)
    }

    @Test
    fun `a repo check that announces its own change fetches the repos once`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repos = FakeExtensionRepos()
        repos.addElsewhere("https://repo.example")
        repos.announceRefresh = true
        ExtensionsViewModel(FakeSeriesExtensions(emptyList()), repos)
        advanceUntilIdle()

        assertEquals(listOf(true), repos.listings)
    }

    @Test
    fun `a repo added elsewhere updates the listing, and a linked extension opens its page (ADR 0240)`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repos = FakeExtensionRepos()
        val device = FakeSeriesExtensions(listOf(InstalledExtension(id = "/a.apk", name = "A", versionName = "1.0", signer = "key", on = true)))
        val viewModel = ExtensionsViewModel(device, repos, entryExtension = "/a.apk")
        advanceUntilIdle()
        assertEquals("/a.apk", viewModel.state.value.openId)
        assertEquals(emptyList<ExtensionRepo>(), viewModel.state.value.repos)

        repos.offered = listOf(offered("a", RepoExtension.Status.AVAILABLE))
        repos.addElsewhere("https://repo.example")
        advanceUntilIdle()

        assertEquals(listOf("https://repo.example"), viewModel.state.value.repos?.map { it.url })
        assertEquals(listOf("a"), viewModel.state.value.listing?.extensions?.map { it.packageName })
    }

    @Test
    fun `a slow first check of the repos does not bring back a repo removed meanwhile`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repos = FakeExtensionRepos()
        repos.offered = listOf(offered("a", RepoExtension.Status.UPDATE))
        repos.addElsewhere("https://repo.example")
        repos.refreshDelay = 1_000
        val viewModel = ExtensionsViewModel(FakeSeriesExtensions(emptyList()), repos)
        runCurrent()

        viewModel.removeRepo("https://repo.example")
        advanceUntilIdle()

        assertEquals(emptyList<RepoExtension>(), viewModel.state.value.updates)
    }

    @Test
    fun `a listing that replaces a slow first check still checks the repos`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repos = FakeExtensionRepos()
        val update = offered("b", RepoExtension.Status.UPDATE).copy(repo = "https://other.example")
        repos.offered = listOf(offered("a"), update)
        repos.cached = listOf(offered("a"), update.copy(status = RepoExtension.Status.INSTALLED))
        repos.addElsewhere("https://repo.example")
        repos.refreshDelay = 1_000
        val viewModel = ExtensionsViewModel(FakeSeriesExtensions(emptyList()), repos)
        runCurrent()

        viewModel.removeRepo("https://repo.example")
        advanceUntilIdle()

        assertEquals(listOf(update), viewModel.state.value.updates)
    }

    @Test
    fun `browsing shows the device's languages and every-language extensions, also while searching`() {
        val extensions = listOf(offered("pt", languages = listOf("pt-BR")), offered("all", languages = listOf("all")), offered("ja", languages = listOf("ja")), offered("En2", languages = listOf("en")))
        assertEquals(listOf("all", "En2", "pt"), browseRows(extensions, "", listOf("en-US", "pt-PT")).map { it.name })
        assertEquals(emptyList<String>(), browseRows(extensions, " J", listOf("en-US")).map { it.name })
        assertEquals(listOf("ja"), browseRows(extensions, " J", listOf("en-US"), LanguageFilter.Every).map { it.name })
    }

    @Test
    fun `browsing narrows to a chosen language, every language, or one kind`() {
        val manga = offered("es manga", languages = listOf("es-419")).copy(kind = SeriesKind.MANGA)
        val extensions = listOf(offered("es", languages = listOf("es")), offered("all", languages = listOf("all")), offered("ja", languages = listOf("ja")), manga)
        val english = listOf("en-US")
        assertEquals(listOf("all", "es", "es manga"), browseRows(extensions, "", english, LanguageFilter.Only("es")).map { it.name })
        assertEquals(listOf("es manga"), browseRows(extensions, "man", english, LanguageFilter.Only("es")).map { it.name })
        assertEquals(listOf("all", "es", "ja"), browseRows(extensions, "", english, LanguageFilter.Every, SeriesKind.ANIME).map { it.name })
        assertEquals(listOf("es", "ja"), offeredLanguages(extensions.flatMap { it.languages }).sortedBy { it })
        val noneHere = browseRows(extensions, "ja", english)
        assertEquals(1, otherLanguageMatches(extensions, noneHere, "ja", english, LanguageFilter.Yours, null))
        assertEquals(0, otherLanguageMatches(extensions, noneHere, "", english, LanguageFilter.Yours, null))
    }

    private class Write(val name: String, val act: (ExtensionsViewModel) -> Unit, val written: () -> Int)

    private fun writes(device: FakeSeriesExtensions, repos: FakeExtensionRepos): List<Write> {
        val extension = InstalledExtension(id = "/a.apk", name = "A", versionName = "1.0", signer = "key", on = false)
        val toggle = ExtensionSetting.Toggle("k", "K", null, enabled = true, on = true)
        return listOf(
            Write("trust", { it.setOn(extension, true) }) { device.switched.size },
            Write("language", { it.setLanguage("/a.apk", "en", false) }) { device.languagesSet.size },
            Write("reading languages", { it.chooseReadingLanguages(setOf("ja")) }) { device.readingSet.size },
            Write("source setting", { it.change("/a.apk", "7", toggle) }) { device.changed.size },
            Write("repo removal", { it.removeRepo("https://repo.example") }) { repos.removed.size },
            Write("uninstall", { it.uninstall(extension) }) { repos.uninstalled.size },
        )
    }

    @Test
    fun `every extension setting that fails to save says so once (ADR 0319)`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val device = FakeSeriesExtensions(emptyList())
        val repos = FakeExtensionRepos()
        val viewModel = ExtensionsViewModel(device, repos)
        advanceUntilIdle()
        val diskFull: suspend () -> Unit = { throw IOException("No space left on device") }
        device.beforeWrite = diskFull
        repos.beforeWrite = diskFull

        for (write in writes(device, repos)) {
            write.act(viewModel)
            advanceUntilIdle()
            assertTrue(write.name, viewModel.state.value.notSaved)
            viewModel.notSavedShown()
            assertFalse(write.name, viewModel.state.value.notSaved)
        }
        assertEquals(emptySet<String>(), viewModel.state.value.readingLanguages)
    }

    @Test
    fun `a source setting that fails to save shows what the extension kept (ADR 0319)`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val device = FakeSeriesExtensions(emptyList())
        val before = ExtensionSetting.Toggle("k", "K", null, enabled = true, on = false)
        device.stored = listOf(ExtensionSourceSettings("7", "Source", "en", listOf(before)))
        val viewModel = ExtensionsViewModel(device, FakeExtensionRepos())
        viewModel.open("/a.apk")
        advanceUntilIdle()
        val committedLate = listOf(ExtensionSourceSettings("7", "Source", "en", listOf(before.copy(on = true))))
        device.beforeWrite = {
            device.stored = committedLate
            throw IOException("Source settings did not answer in time")
        }

        viewModel.change("/a.apk", "7", before.copy(on = true))
        advanceUntilIdle()

        assertTrue(viewModel.state.value.notSaved)
        assertEquals(committedLate, viewModel.state.value.settings)

        device.beforeWrite = {
            device.stored = emptyList()
            throw IOException("Source settings did not answer in time")
        }
        viewModel.change("/a.apk", "7", before)
        advanceUntilIdle()

        assertEquals(committedLate, viewModel.state.value.settings)
    }

    @Test
    fun `leaving the page while a setting waits to be written still writes it (ADR 0319)`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        for (index in writes(FakeSeriesExtensions(emptyList()), FakeExtensionRepos()).indices) {
            val device = FakeSeriesExtensions(emptyList())
            val repos = FakeExtensionRepos()
            val registryFree = CompletableDeferred<Unit>()
            val waitForRegistry: suspend () -> Unit = { registryFree.await() }
            device.beforeWrite = waitForRegistry
            repos.beforeWrite = waitForRegistry
            val viewModel = ExtensionsViewModel(device, repos)
            advanceUntilIdle()
            val write = writes(device, repos)[index]

            write.act(viewModel)
            viewModel.viewModelScope.cancel()
            registryFree.complete(Unit)
            advanceUntilIdle()

            assertEquals(write.name, 1, write.written())
        }
    }

    private fun offered(name: String, status: RepoExtension.Status = RepoExtension.Status.AVAILABLE, languages: List<String> = listOf("en")) =
        RepoExtension("https://repo.example", name, name, languages, "1.0", SeriesKind.ANIME, status)
}

internal class FakeExtensionRepos : ExtensionRepos {
    var offered = emptyList<RepoExtension>()
    var refusing = emptyMap<String, String>()
    var problems = emptyMap<String, String>()
    var refreshDelay = 0L
    var cached: List<RepoExtension>? = null
    var failing = false
    val installed = mutableListOf<String>()
    val listings = mutableListOf<Boolean>()
    var announceRefresh = false
    private val added = mutableListOf<ExtensionRepo>()
    override val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    fun addElsewhere(url: String) {
        added += ExtensionRepo(url, "Repo", "key")
        changes.tryEmit(Unit)
    }

    override suspend fun repos() = added.toList()

    override suspend fun add(repos: List<NewExtensionRepo>): Map<String, String> {
        val (good, bad) = repos.partition { it.url == "https://repo.example" }
        good.forEach { added += ExtensionRepo(it.url, "Repo", "key") }
        changes.tryEmit(Unit)
        return bad.associate { it.url to "Not an extension repo" }
    }

    override suspend fun restore(repos: List<ExtensionRepo>): Map<String, String> = error("unused")

    var beforeWrite: suspend () -> Unit = {}
    val removed = mutableListOf<String>()
    val uninstalled = mutableListOf<String>()

    override suspend fun remove(url: String) {
        beforeWrite()
        removed += url
        added.removeAll { it.url == url }
        offered = offered.filterNot { it.repo == url }
        cached = cached?.filterNot { it.repo == url }
        changes.tryEmit(Unit)
    }

    override suspend fun available(refresh: Boolean): RepoListing {
        listings += refresh
        if (failing) error("listing unreadable")
        val now = cached?.takeUnless { refresh } ?: offered
        if (refresh) delay(refreshDelay)
        if (refresh && announceRefresh) changes.tryEmit(Unit)
        return RepoListing(now, problems)
    }

    override suspend fun updateCount(): Int {
        if (failing) error("health unreadable")
        return offered.count { it.status == RepoExtension.Status.UPDATE }
    }

    override suspend fun install(repo: String, packageName: String): String? {
        installed += packageName
        refusing[packageName]?.let { return it }
        offered = offered.map { if (it.packageName == packageName) it.copy(status = RepoExtension.Status.INSTALLED) else it }
        return null
    }

    override suspend fun uninstall(id: String) {
        beforeWrite()
        uninstalled += id
    }
}

internal class FakeSeriesExtensions(var listed: List<InstalledExtension>) : SeriesExtensions {
    override val revision = MutableStateFlow(0)

    override suspend fun installed() = listed

    var beforeWrite: suspend () -> Unit = {}

    val switched = mutableListOf<Triple<String, String, Boolean>>()

    override suspend fun setOn(id: String, signer: String, on: Boolean): List<InstalledExtension> {
        beforeWrite()
        switched += Triple(id, signer, on)
        return listed
    }

    val languagesSet = mutableListOf<Triple<String, String, Boolean>>()

    override suspend fun setLanguage(id: String, language: String, on: Boolean): List<InstalledExtension> {
        beforeWrite()
        languagesSet += Triple(id, language, on)
        return listed
    }

    var off: Map<SourceKey, SourceOff> = emptyMap()
    var names: Map<SourceKey, String> = emptyMap()

    override suspend fun availability() = SourceAvailability(off = off, names = names)

    var stored = emptyList<ExtensionSourceSettings>()

    override suspend fun settings(id: String) = stored

    val changed = mutableListOf<ExtensionSetting>()

    override suspend fun change(id: String, sourceId: String, setting: ExtensionSetting): List<ExtensionSourceSettings> {
        beforeWrite()
        changed += setting
        return emptyList()
    }

    val readingSet = mutableListOf<Set<String>>()

    override suspend fun setReadingLanguages(languages: Set<String>) {
        beforeWrite()
        readingSet += languages
    }
}
