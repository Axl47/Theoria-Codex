package com.theoriacodex.app.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.IncomingDeliveries
import com.theoriacodex.app.appshell.AppShellAction
import com.theoriacodex.app.appshell.AppShellViewModel
import com.theoriacodex.app.appshell.IncomingUriKind
import com.theoriacodex.app.codex.transfer.CodexImportState
import com.theoriacodex.app.codex.transfer.CodexImportViewModel
import com.theoriacodex.app.codex.transfer.CodexTransferService
import com.theoriacodex.app.imagelookup.ImageLookupState
import com.theoriacodex.app.imagelookup.ImageLookupViewModel
import com.theoriacodex.app.imagelookup.IncomingImages
import com.theoriacodex.app.vision.PictureResult
import com.theoriacodex.data.repository.InMemoryCacheRepository
import com.theoriacodex.data.repository.InMemoryCodexLikesTransactions
import com.theoriacodex.data.repository.InMemoryCodexRepository
import com.theoriacodex.stubs.StubAdapterRegistry
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DeliveryOrderingTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(120)

    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @After fun tearDown() {
        IncomingImages.drop()
        scope.cancel()
    }

    private sealed interface Shown {
        data object Nothing : Shown
        data class Image(val uri: Uri) : Shown
        data class File(val title: String) : Shown
        data class Link(val uri: String) : Shown
    }

    private inner class App {
        val activity = IncomingDeliveries()
        val appShell = AppShellViewModel(SavedStateHandle(), scope)
        private val repository = InMemoryCodexRepository()
        val imports = CodexImportViewModel(
            CodexTransferService(repository, InMemoryCodexLikesTransactions(codices = repository), InMemoryCacheRepository(), StubAdapterRegistry(), workerDispatcher = Dispatchers.Unconfined),
            { document -> """{"version":1,"title":"$document","posts":[{"source":"PIXIV","sourcePostId":"1"}]}""" },
            { "target" },
            scope,
        )
        var read: Uri? = null
        val lookup = ImageLookupViewModel(
            read = { uri -> read = uri; null },
            analyse = { PictureResult.Unavailable }, copies = { _, _, _ -> emptyList() }, resolve = { null },
            baseRates = { emptyMap() }, modelId = { null }, scopeOverride = scope,
        )
        val shell = ShellDeliveries(appShell, imports)
        var locked = false
        var navigated: String? = null

        fun lock() {
            locked = true
            lookup.dismiss()
        }

        fun unlock() {
            locked = false
            settle()
        }

        fun deliver(intent: Intent) {
            activity.receive(intent)
            if (!locked) settle()
        }

        private fun settle() {
            activity.uri?.let { uri ->
                appShell.onAction(AppShellAction.AcceptIncomingUri(uri.toString(), false, isCodexImport = uri.scheme == "content"))
                activity.consumed(uri)
            }
            repeat(3) {
                val pending = appShell.state.value.pendingIncomingUri
                when (pending?.kind) {
                    IncomingUriKind.CODEX_IMPORT -> shell.openFile(pending)
                    IncomingUriKind.EXTERNAL_CONTENT -> {
                        shell.beforeLink()
                        navigated = pending.value
                        shell.consume(pending)
                    }
                    else -> Unit
                }
                IncomingImages.offered.value?.takeIf(IncomingImages::take)?.let { shell.present(it, lookup) }
            }
        }

        fun modal(): List<Shown> = buildList {
            if (lookup.state.value != ImageLookupState.Idle) add(Shown.Image(checkNotNull(read)))
            (imports.state.value as? CodexImportState.Confirm)?.let { add(Shown.File(it.title)) }
        }
    }

    @Test
    fun `whatever order images, links and Codex files arrive in, around App Lock, only the latest is shown (ADR 0246)`() {
        repeat(400) { seed ->
            IncomingImages.drop()
            val random = Random(seed)
            val app = App()
            var latest: Shown = Shown.Nothing
            val trace = StringBuilder("seed $seed:")
            repeat(random.nextInt(1, 12)) { step ->
                when (random.nextInt(5)) {
                    0 -> "content://com.example.chat/shared/$step".toUri().let { picture ->
                        trace.append(" image")
                        app.deliver(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, picture))
                        latest = Shown.Image(picture)
                    }
                    1 -> "https://example.test/post/$step".let { link ->
                        trace.append(" link")
                        app.deliver(Intent(Intent.ACTION_VIEW, link.toUri()))
                        latest = Shown.Link(link)
                    }
                    2 -> "content://files/codex-$step.json".let { file ->
                        trace.append(" file")
                        app.deliver(Intent(Intent.ACTION_VIEW).setDataAndType(file.toUri(), "application/json"))
                        latest = Shown.File(file)
                    }
                    3 -> {
                        trace.append(" lock")
                        if (!app.locked && latest is Shown.Image) latest = Shown.Nothing
                        app.lock()
                    }
                    else -> {
                        trace.append(" launcher")
                        app.deliver(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER))
                    }
                }
                if (!app.locked) app.assertShows(latest, trace.toString())
            }
            if (app.locked) {
                trace.append(" unlock")
                app.unlock()
                app.assertShows(latest, trace.toString())
            }
        }
    }

    @Test
    fun `the review's orders end on the latest delivery alone (ADR 0246)`() {
        val picture = "content://com.example.chat/shared/1".toUri()
        val image = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, picture)
        val site = Intent(Intent.ACTION_VIEW, "https://example.test/post/2".toUri())
        val file = Intent(Intent.ACTION_VIEW).setDataAndType("content://files/codex.json".toUri(), "application/json")
        val orders = mapOf(
            "locked: image, then link" to Triple(true, listOf(image, site), Shown.Link("https://example.test/post/2")),
            "locked: link, then image" to Triple(true, listOf(site, image), Shown.Image(picture)),
            "locked: image, then file" to Triple(true, listOf(image, file), Shown.File("content://files/codex.json")),
            "open: sheet, then link" to Triple(false, listOf(image, site), Shown.Link("https://example.test/post/2")),
            "open: sheet, then file" to Triple(false, listOf(image, file), Shown.File("content://files/codex.json")),
            "open: confirmation, then image" to Triple(false, listOf(file, image), Shown.Image(picture)),
            "locked: image, then the same link twice" to Triple(true, listOf(image, site, site), Shown.Link("https://example.test/post/2")),
        )
        orders.forEach { (name, order) ->
            IncomingImages.drop()
            val (locked, intents, latest) = order
            val app = App()
            if (locked) app.lock()
            intents.forEach(app::deliver)
            if (locked) app.unlock()
            app.assertShows(latest, name)
        }
    }

    @Test
    fun `a link already accepted before App Lock opens under an image that waits for unlock, a known limit (ADR 0246)`() {
        val picture = "content://com.example.chat/shared/1".toUri()
        val app = App()
        app.appShell.onAction(AppShellAction.AcceptIncomingUri("https://example.test/post/2", false, isCodexImport = false))
        app.lock()
        app.deliver(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, picture))
        app.unlock()
        assertEquals(listOf(Shown.Image(picture)), app.modal())
        assertEquals("https://example.test/post/2", app.navigated)
    }

    private fun App.assertShows(latest: Shown, trace: String) {
        when (latest) {
            is Shown.Link -> {
                assertEquals(trace, emptyList<Shown>(), modal())
                assertEquals(trace, latest.uri, navigated)
            }
            Shown.Nothing -> assertEquals(trace, emptyList<Shown>(), modal())
            else -> assertEquals(trace, listOf(latest), modal())
        }
    }
}
