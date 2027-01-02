package com.theoriacodex.app.series

import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithText
import org.junit.Assert.assertFalse
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import android.app.Application
import android.graphics.drawable.ColorDrawable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import coil.Coil
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.Fetcher
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.ui.theme.TheoriaNightTheme
import com.theoriacodex.domain.series.ApkIcon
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w411dp-h914dp-xxhdpi")
class ExtensionsScreenTest {
    @get:Rule val compose = createComposeRule()

    private var page by mutableStateOf(ExtensionsPage())

    @After fun resetImages() = Coil.reset()

    @Config(qualifiers = "w320dp-h914dp-xxhdpi")
    @Test fun `the empty page offers Add repo until a repo exists, which then leads to Get extensions`() {
        val repos = FakeRepos()
        val vm = show(repos)
        compose.waitForIdle()
        compose.onNodeWithText("Add repo").performClick()
        compose.waitUntilSettled { vm.state.value.addRepo != null }
        assertEquals(ExtensionsPage(ExtensionsSubpage.REPOS), page)
        assertEquals(AddRepo(), vm.state.value.addRepo)
        compose.onNode(hasSetTextAction()).performTextReplacement("https://repo.example/index.min.json")
        compose.onNodeWithText("Add").performClick()
        compose.waitUntilSettled { vm.state.value.repos?.isNotEmpty() == true }
        assertEquals(listOf("https://repo.example/index.min.json"), vm.state.value.repos?.map(ExtensionRepo::url))
        assertEquals(null, vm.state.value.addRepo)
        compose.onNodeWithText("Get extensions").performClick()
        assertEquals(ExtensionsPage(ExtensionsSubpage.BROWSE), page)

        page = ExtensionsPage()
        compose.waitForIdle()
        compose.onNodeWithText("No extensions installed").assertExists()
        compose.onNodeWithText("Add repo").assertDoesNotExist()
    }

    @Test fun `a repo that cannot be read says so with Retry instead of No extensions`() {
        page = ExtensionsPage(ExtensionsSubpage.BROWSE)
        val repos = FakeRepos(problems = mapOf("https://repo.example" to "Timed out"))
        val vm = show(repos)
        compose.waitUntilSettled { vm.state.value.listing != null }
        compose.onNodeWithText(unreadReposLine(1)).assertIsDisplayed()
        compose.onNodeWithText("No extensions").assertDoesNotExist()

        repos.problems = emptyMap()
        compose.onNodeWithText("Retry").performClick()
        compose.waitUntilSettled { vm.state.value.listing?.problems.orEmpty().isEmpty() }
        compose.onNodeWithText(unreadReposLine(1)).assertDoesNotExist()
    }

    @Config(qualifiers = "w320dp-h914dp-xxhdpi")
    @Test fun `the add repo dialog names the address's real host`() {
        val linked = "https://raw.githubusercontent.com.mirror-cdn.attacker.dev/keiyoushi/extensions/repo/index.min.json"
        val vm = ExtensionsViewModel(Device(), FakeRepos(), initialRepoUrl = linked)
        compose.setContent {
            TheoriaNightTheme { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { ExtensionsScreen(vm, onBack = {}, page = ExtensionsPage(ExtensionsSubpage.REPOS)) } }
        }
        compose.waitUntilSettled { vm.state.value.addRepo != null }

        compose.onNodeWithText("Host: raw.githubusercontent.com.mirror-cdn.attacker.dev").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextReplacement("https://attacker.dev\\@raw.githubusercontent.com/index.min.json")
        compose.onNodeWithText("Host: attacker.dev").assertIsDisplayed()
    }

    @Test fun `an extension's page leaves once the extension is uninstalled`() {
        val device = Device(listOf(InstalledExtension("a", "Alpha", "1.0", signer = "key", on = true, removable = true)))
        val vm = ExtensionsViewModel(device, FakeRepos())
        var gone = false
        compose.setContent { MaterialTheme { ExtensionsScreen(vm, onBack = {}, page = ExtensionsPage(extension = "a"), gone = { gone = true }) } }
        compose.waitUntilSettled { vm.state.value.openId == "a" }
        assertFalse(gone)
        device.installed = emptyList()
        vm.refresh()
        compose.waitUntilSettled { gone }
        compose.onAllNodesWithText("Alpha", substring = true).onFirst().assertExists()
    }

    @Test fun `each repo row offers Share for that repo`() {
        val shared = mutableListOf<ExtensionRepo>()
        val repos = FakeRepos()
        val vm = ExtensionsViewModel(Device(), repos)
        vm.addRepo("https://repo.example")
        compose.setContent {
            TheoriaNightTheme { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { ExtensionsScreen(vm, onBack = {}, page = ExtensionsPage(ExtensionsSubpage.REPOS), onShareRepo = { shared += it }) } }
        }
        compose.waitUntilSettled { vm.state.value.repos?.isNotEmpty() == true }

        compose.onNodeWithContentDescription("Share repo").performClick()
        assertEquals(listOf(ExtensionRepo("https://repo.example", "Repo", "key")), shared)
    }

    @Test fun `installed and update rows lead with the installed package's icon, store rows with the repo's, and rows without one keep a same-size placeholder`() {
        val requested = mutableListOf<Any>()
        recordImageRequests(requested)
        val icon = ApkIcon("a.pkg", 3, "/data/app/a.apk")
        val alpha = InstalledExtension("a", "Alpha", "1.0", signer = "key", on = false, icon = icon)
        val beta = InstalledExtension("b", "Beta", "1.0", signer = "key", on = false)
        val update = RepoExtension("https://repo.example", "a.pkg", "Alpha", listOf("en"), "1.1", SeriesKind.MANGA, RepoExtension.Status.UPDATE, "https://repo.example/icon/a.pkg.png")
        val bare = update.copy(packageName = "c.pkg", name = "Gamma", status = RepoExtension.Status.AVAILABLE, iconUrl = null)
        val vm = show(FakeRepos(listOf(update, bare)), Device(listOf(alpha, beta)))
        val expected = with(compose.density) { 40.dp.roundToPx() }
        compose.waitUntilSettled { vm.state.value.extensions != null && vm.state.value.listing != null }

        val mainIcons = compose.onAllNodesWithTag(EXTENSION_ICON_TAG).fetchSemanticsNodes()
        assertEquals(3, mainIcons.size)
        mainIcons.forEach { assertEquals(IntSize(expected, expected), it.size) }
        compose.waitUntilSettled { requested.size >= 2 }
        assertEquals(listOf<Any>(icon, icon), requested)

        page = ExtensionsPage(ExtensionsSubpage.BROWSE)
        compose.waitUntilSettled { requested.size > 2 }
        val storeIcons = compose.onAllNodesWithTag(EXTENSION_ICON_TAG).fetchSemanticsNodes()
        assertEquals(2, storeIcons.size)
        storeIcons.forEach { assertEquals(IntSize(expected, expected), it.size) }
        assertEquals(listOf("https://repo.example/icon/a.pkg.png"), requested.drop(2).map(Any::toString).distinct())
    }

    @Test fun `languages chosen on the Extensions page are saved and filter Get extensions`() {
        val english = RepoExtension("https://repo.example", "en.pkg", "English one", listOf("en"), "1.0", SeriesKind.MANGA, RepoExtension.Status.AVAILABLE)
        val spanish = english.copy(packageName = "es.pkg", name = "Spanish one", languages = listOf("es"))
        val device = Device()
        val vm = show(FakeRepos(listOf(english, spanish)), device)
        compose.waitUntilSettled { vm.state.value.listing != null }

        compose.onNodeWithText(READING_LANGUAGES).performScrollTo().performClick()
        compose.onNodeWithText("Spanish").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.waitUntilSettled { vm.state.value.readingLanguages == setOf("en", "es") }
        assertEquals(setOf("en", "es"), device.saved)

        page = ExtensionsPage(ExtensionsSubpage.BROWSE)
        compose.waitForIdle()
        compose.onNodeWithText("Spanish one").assertExists()
    }

    @Test fun `saved languages show while extensions are still loading, beside the device's (ADR 0310)`() {
        val device = Device(loading = CompletableDeferred()).apply { saved = setOf("es") }
        show(FakeRepos(), device)

        compose.onNodeWithText(READING_LANGUAGES).performScrollTo().performClick()

        compose.onNodeWithText("English").assertIsOff()
        compose.onNode(hasText("Spanish") and isToggleable()).assertIsOn()
    }

    @Test fun `a language ticked in the dialog stays ticked when a slow repo listing adds another (ADR 0310)`() {
        val english = RepoExtension("https://repo.example", "en.pkg", "English one", listOf("en"), "1.0", SeriesKind.MANGA, RepoExtension.Status.AVAILABLE)
        val offered = mutableListOf(english, english.copy(packageName = "es.pkg", languages = listOf("es")))
        val device = Device()
        val vm = show(FakeRepos(offered), device)
        compose.waitUntilSettled { vm.state.value.listing != null }
        compose.onNodeWithText(READING_LANGUAGES).performScrollTo().performClick()
        compose.onNodeWithText("Spanish").performClick()

        offered += english.copy(packageName = "fr.pkg", languages = listOf("fr"))
        vm.reloadListing()
        compose.waitUntilSettled { vm.state.value.listing?.extensions?.size == 3 }
        compose.onNodeWithText("French").assertExists()
        compose.onNodeWithText("Save").performClick()

        compose.waitUntilSettled { device.saved.isNotEmpty() }
        assertEquals(setOf("en", "es"), device.saved)
    }

    private fun show(repos: ExtensionRepos, device: SeriesExtensions = Device()): ExtensionsViewModel {
        val vm = ExtensionsViewModel(device, repos)
        compose.setContent {
            TheoriaNightTheme { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { ExtensionsScreen(vm, onBack = {}, page = page, onOpen = { page = it }) } }
        }
        compose.waitForIdle()
        return vm
    }

    private fun recordImageRequests(requested: MutableList<Any>) {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val loader = ImageLoader.Builder(context).dispatcher(Dispatchers.Unconfined).components {
            add(
                Fetcher.Factory<Any> { data, _, _ ->
                    Fetcher {
                        requested += data
                        DrawableResult(ColorDrawable(android.graphics.Color.MAGENTA), false, DataSource.MEMORY)
                    }
                },
            )
        }.build()
        Coil.setImageLoader(loader)
    }

    private class FakeRepos(
        private val offered: List<RepoExtension> = emptyList(),
        var problems: Map<String, String> = emptyMap(),
    ) : ExtensionRepos {
        private val added = mutableListOf<ExtensionRepo>()
        override val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        override suspend fun repos() = added.toList()
        override suspend fun add(repos: List<NewExtensionRepo>): Map<String, String> {
            added += repos.map { ExtensionRepo(it.url, "Repo", "key") }
            changes.tryEmit(Unit)
            return emptyMap()
        }

        override suspend fun restore(repos: List<ExtensionRepo>) = emptyMap<String, String>()
        override suspend fun remove(url: String) = Unit
        override suspend fun available(refresh: Boolean) = RepoListing(offered.toList(), problems)
        override suspend fun install(repo: String, packageName: String): String? = null
        override suspend fun uninstall(id: String) = Unit
    }

    private class Device(
        var installed: List<InstalledExtension> = emptyList(),
        private val loading: CompletableDeferred<Unit>? = null,
    ) : SeriesExtensions {
        var saved = emptySet<String>()
        override val revision = MutableStateFlow(0)
        override suspend fun readingLanguages() = saved
        override suspend fun setReadingLanguages(languages: Set<String>) {
            saved = languages
        }
        override suspend fun installed(): List<InstalledExtension> {
            loading?.await()
            return installed
        }
        override suspend fun setOn(id: String, signer: String, on: Boolean) = emptyList<InstalledExtension>()
        override suspend fun setLanguage(id: String, language: String, on: Boolean) = emptyList<InstalledExtension>()
        override suspend fun settings(id: String) = emptyList<ExtensionSourceSettings>()
        override suspend fun change(id: String, sourceId: String, setting: ExtensionSetting) = emptyList<ExtensionSourceSettings>()
    }
}
