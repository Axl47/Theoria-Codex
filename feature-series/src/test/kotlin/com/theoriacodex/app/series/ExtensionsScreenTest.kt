package com.theoriacodex.app.series

import android.app.Application
import android.graphics.drawable.ColorDrawable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w411dp-h914dp-xxhdpi")
class ExtensionsScreenTest {
    @get:Rule val compose = createComposeRule()

    @After fun resetImages() = Coil.reset()

    @Test fun `the empty page offers Add repo until a repo exists, which then leads to Get extensions`() {
        val repos = FakeRepos()
        val vm = show(repos)
        compose.waitForIdle()
        compose.onNodeWithText("Add repo").performClick()
        assertEquals(ExtensionsSubpage.REPOS, vm.state.value.subpage)
        assertEquals(AddRepo(), vm.state.value.addRepo)
        vm.askForRepo(false)
        vm.addRepo("https://repo.example")
        compose.waitUntilSettled { vm.state.value.repos?.isNotEmpty() == true }
        compose.onNodeWithText("Get extensions").performClick()
        assertEquals(ExtensionsSubpage.BROWSE, vm.state.value.subpage)

        vm.openSubpage(null)
        compose.waitForIdle()
        compose.onNodeWithText("No extensions installed").assertExists()
        compose.onNodeWithText("Add repo").assertDoesNotExist()
    }

    @Config(qualifiers = "w320dp-h914dp-xxhdpi")
    @Test fun `the add repo dialog wraps the address and names its real host`() {
        val linked = "https://raw.githubusercontent.com.mirror-cdn.attacker.dev/keiyoushi/extensions/repo/index.min.json"
        val vm = ExtensionsViewModel(Device(), FakeRepos(), initialRepoUrl = linked)
        compose.setContent {
            TheoriaNightTheme { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { ExtensionsScreen(vm, onBack = {}) } }
        }
        compose.waitUntilSettled { vm.state.value.addRepo != null }

        compose.onNodeWithText("Host: raw.githubusercontent.com.mirror-cdn.attacker.dev").assertIsDisplayed()
        val field = compose.onNode(hasSetTextAction())
        assertTrue(field.fetchSemanticsNode().size.height > with(compose.density) { 56.dp.roundToPx() })

        field.performTextReplacement("https://attacker.dev\\@raw.githubusercontent.com/index.min.json")
        compose.onNodeWithText("Host: attacker.dev").assertIsDisplayed()
    }

    @Test fun `the repo page opened directly goes back to where it was opened from`() {
        var left = false
        val vm = ExtensionsViewModel(Device(), FakeRepos(), entryPage = ExtensionsSubpage.REPOS)
        compose.setContent {
            TheoriaNightTheme { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { ExtensionsScreen(vm, onBack = { left = true }) } }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Back").performClick()
        assertTrue(left)
        assertEquals(ExtensionsSubpage.REPOS, vm.state.value.subpage)
    }

    @Test fun `each repo row offers Share for that repo`() {
        val shared = mutableListOf<ExtensionRepo>()
        val repos = FakeRepos()
        val vm = ExtensionsViewModel(Device(), repos, entryPage = ExtensionsSubpage.REPOS)
        vm.addRepo("https://repo.example")
        compose.setContent {
            TheoriaNightTheme { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { ExtensionsScreen(vm, onBack = {}, onShareRepo = { shared += it }) } }
        }
        compose.waitUntilSettled { vm.state.value.repos?.isNotEmpty() == true }

        compose.onNodeWithContentDescription("Share repo").performClick()
        assertEquals(listOf(ExtensionRepo("https://repo.example", "Repo", "key")), shared)
    }

    @Test fun `each store row leads with its repo icon, or a same-size placeholder when the repo has none`() {
        val requested = mutableListOf<Any>()
        recordImageRequests(requested)
        val withIcon = RepoExtension("https://repo.example", "a.pkg", "Alpha", listOf("en"), "1.0", SeriesKind.MANGA, RepoExtension.Status.AVAILABLE, "https://repo.example/icon/a.pkg.png")
        val without = withIcon.copy(packageName = "b.pkg", name = "Beta", iconUrl = null)
        val vm = show(FakeRepos(listOf(withIcon, without)))
        vm.openSubpage(ExtensionsSubpage.BROWSE)
        compose.waitUntilSettled { vm.state.value.listing != null }

        val icons = compose.onAllNodesWithTag(EXTENSION_ICON_TAG).fetchSemanticsNodes()
        assertEquals(2, icons.size)
        val expected = with(compose.density) { 40.dp.roundToPx() }
        icons.forEach { assertEquals(IntSize(expected, expected), it.size) }
        compose.waitUntilSettled { requested.isNotEmpty() }
        assertEquals(listOf("https://repo.example/icon/a.pkg.png"), requested.map(Any::toString).distinct())
    }

    @Test fun `installed and update rows lead with the installed package's icon, or a placeholder without one`() {
        val requested = mutableListOf<Any>()
        recordImageRequests(requested)
        val icon = ApkIcon("a.pkg", 3, "/data/app/a.apk")
        val alpha = InstalledExtension("a", "Alpha", "1.0", signer = "key", on = false, icon = icon)
        val beta = InstalledExtension("b", "Beta", "1.0", signer = "key", on = false)
        val update = RepoExtension("https://repo.example", "a.pkg", "Alpha", listOf("en"), "1.1", SeriesKind.MANGA, RepoExtension.Status.UPDATE, "https://repo.example/icon/a.pkg.png")
        val vm = show(FakeRepos(listOf(update)), Device(listOf(alpha, beta)))
        compose.waitUntilSettled { vm.state.value.extensions != null && vm.state.value.listing != null }

        val icons = compose.onAllNodesWithTag(EXTENSION_ICON_TAG).fetchSemanticsNodes()
        assertEquals(3, icons.size)
        val expected = with(compose.density) { 40.dp.roundToPx() }
        icons.forEach { assertEquals(IntSize(expected, expected), it.size) }
        compose.waitUntilSettled { requested.size >= 2 }
        assertEquals(listOf<Any>(icon, icon), requested)
    }

    private fun show(repos: ExtensionRepos, device: SeriesExtensions = Device()): ExtensionsViewModel {
        val vm = ExtensionsViewModel(device, repos)
        compose.setContent {
            TheoriaNightTheme { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { ExtensionsScreen(vm, onBack = {}) } }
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

    private class FakeRepos(private val offered: List<RepoExtension> = emptyList()) : ExtensionRepos {
        private val added = mutableListOf<ExtensionRepo>()
        override val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        override suspend fun repos() = added.toList()
        override suspend fun add(repos: List<NewExtensionRepo>): Map<String, String> {
            added += ExtensionRepo("https://repo.example", "Repo", "key")
            changes.tryEmit(Unit)
            return emptyMap()
        }

        override suspend fun restore(repos: List<ExtensionRepo>) = emptyMap<String, String>()
        override suspend fun remove(url: String) = Unit
        override suspend fun available(refresh: Boolean) = RepoListing(offered)
        override suspend fun install(repo: String, packageName: String): String? = null
        override suspend fun uninstall(id: String) = Unit
    }

    private class Device(private val installed: List<InstalledExtension> = emptyList()) : SeriesExtensions {
        override val revision = MutableStateFlow(0)
        override suspend fun installed() = installed
        override suspend fun setOn(id: String, signer: String, on: Boolean) = emptyList<InstalledExtension>()
        override suspend fun setLanguage(id: String, language: String, on: Boolean) = emptyList<InstalledExtension>()
        override suspend fun settings(id: String) = emptyList<ExtensionSourceSettings>()
        override suspend fun change(id: String, sourceId: String, setting: ExtensionSetting) = emptyList<ExtensionSourceSettings>()
    }
}
