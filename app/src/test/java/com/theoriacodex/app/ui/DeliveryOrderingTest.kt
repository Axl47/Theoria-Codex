package com.theoriacodex.app.ui

import android.app.Application
import android.content.Intent
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.appshell.AppShellViewModel
import com.theoriacodex.app.appshell.IncomingUriKind
import com.theoriacodex.app.appshell.PendingIncomingUri
import com.theoriacodex.app.codex.transfer.CodexImportState
import com.theoriacodex.app.codex.transfer.CodexImportViewModel
import com.theoriacodex.app.codex.transfer.CodexTransferService
import com.theoriacodex.app.IncomingDelivery
import com.theoriacodex.app.LatestDelivery
import com.theoriacodex.app.clearDeliveries
import com.theoriacodex.app.hasIncomingPayload
import com.theoriacodex.app.incomingDeliveries
import com.theoriacodex.app.imagelookup.ImageLookupState
import com.theoriacodex.app.imagelookup.ImageLookupViewModel
import com.theoriacodex.app.imagelookup.LookupPicture
import com.theoriacodex.app.series.SeriesLink
import com.theoriacodex.app.sourceauth.CredentialStoreRecoveryState
import com.theoriacodex.app.sourceauth.isPixivAuthorizationCallback
import com.theoriacodex.app.vision.PictureResult
import com.theoriacodex.data.repository.InMemoryCacheRepository
import com.theoriacodex.data.repository.InMemoryCodexLikesTransactions
import com.theoriacodex.data.repository.InMemoryCodexRepository
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.stubs.StubAdapterRegistry
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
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
        scope.cancel()
        clearDeliveries()
    }

    private sealed interface Shown {
        data object Nothing : Shown
        data class Image(val picture: LookupPicture) : Shown
        data class File(val title: String) : Shown
        data class Link(val uri: String) : Shown
    }

    private inner class App {
        val saved = SavedStateHandle()
        val appShell = AppShellViewModel(saved, scope)
        val activity = incomingDeliveries { appShell }
        private val repository = InMemoryCodexRepository()
        val imports = CodexImportViewModel(
            CodexTransferService(repository, InMemoryCodexLikesTransactions(codices = repository), InMemoryCacheRepository(), StubAdapterRegistry(), workerDispatcher = Dispatchers.Unconfined),
            { document -> """{"version":1,"title":"$document","posts":[{"source":"PIXIV","sourcePostId":"1"}]}""" },
            { "target" },
            scope,
        )
        var read: LookupPicture? = null
        val lookup = ImageLookupViewModel(
            read = { picture -> read = picture; null },
            analyse = { PictureResult.Unavailable }, copies = { _, _, _ -> emptyList() }, resolve = { null },
            baseRates = { emptyMap() }, modelId = { null }, scopeOverride = scope,
        )
        val shell = ShellDeliveries(appShell, imports)
        private val withdrawing = scope.launch { activity.withdrawOlder() }
        var locked = false
        var navigated: String? = null
        val typeLookups = mutableListOf<Pair<PendingIncomingUri, CompletableDeferred<Boolean>>>()
        val awaitingType get() = appShell.state.value.pendingIncomingUri?.kind == IncomingUriKind.UNCLASSIFIED

        fun lock() {
            locked = true
            lookup.dismiss()
        }

        fun unlock() {
            locked = false
            settle()
        }

        fun deliver(intent: Intent) {
            if (intent.hasIncomingPayload() && !intent.isSignIn()) navigated = null
            activity.receive(intent)
            if (!locked) settle()
        }

        fun grab(picture: LookupPicture.Grabbed) {
            navigated = null
            activity.image(picture)
            if (!locked) settle()
        }

        fun tap(notice: IncomingDelivery.Notice) {
            navigated = null
            LatestDelivery.offer(notice)
            if (!locked) settle()
        }

        fun accept(uri: String) = present(IncomingDelivery.Link(uri.toUri()))

        private fun present(delivery: IncomingDelivery) = shell.present(delivery, lookup) { navigated = it.name }

        fun openLink(pending: PendingIncomingUri) {
            scope.launch { shell.openLink(pending) { navigated = it } }
        }

        fun lookUpType(pending: PendingIncomingUri) {
            appShell.classifyIncomingUri(pending) {
                CompletableDeferred<Boolean>().also { typeLookups += pending to it }.await()
            }
        }

        fun finishTypeLookup(index: Int) {
            val (pending, answer) = typeLookups.removeAt(index)
            answer.complete(pending.value.endsWith(".json"))
            if (!locked) settle()
        }

        fun finishTypeLookups() {
            while (typeLookups.isNotEmpty()) finishTypeLookup(0)
        }

        private fun settle() {
            LatestDelivery.waiting.value?.takeIf(LatestDelivery::take)?.let(::present)
            repeat(3) {
                val pending = appShell.state.value.pendingIncomingUri
                when (pending?.kind) {
                    IncomingUriKind.UNCLASSIFIED -> lookUpType(pending)
                    IncomingUriKind.CODEX_IMPORT -> shell.openFile(pending)
                    IncomingUriKind.EXTERNAL_CONTENT -> openLink(pending)
                    else -> Unit
                }
            }
        }

        fun modal(): List<Shown> = buildList {
            if (lookup.state.value != ImageLookupState.Idle) add(Shown.Image(checkNotNull(read)))
            (imports.state.value as? CodexImportState.Confirm)?.let { add(Shown.File(it.title)) }
        }
    }

    @Test
    fun `whatever order images, grabbed pages or frames, links, Codex files and notification taps arrive in, around App Lock, only the latest is shown (ADR 0246)`() {
        repeat(400) { seed ->
            clearDeliveries()
            val random = Random(seed)
            val app = App()
            var latest: Shown = Shown.Nothing
            val trace = StringBuilder("seed $seed:")
            var signIn: String? = null
            repeat(random.nextInt(1, 12)) { step ->
                when (random.nextInt(10)) {
                    0 -> "content://com.example.chat/shared/$step".toUri().let { picture ->
                        trace.append(" image")
                        app.deliver(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, picture))
                        latest = Shown.Image(LookupPicture.Shared(picture))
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
                    4 -> LookupPicture.Grabbed(byteArrayOf(step.toByte())).let { picture ->
                        trace.append(" grab")
                        app.grab(picture)
                        latest = Shown.Image(picture)
                    }
                    5, 6 -> if (app.typeLookups.isNotEmpty()) {
                        trace.append(" type")
                        app.finishTypeLookup(random.nextInt(app.typeLookups.size))
                    }
                    7 -> "$CALLBACK&step=$step".let { callback ->
                        trace.append(" sign-in")
                        signIn = callback
                        app.deliver(Intent(Intent.ACTION_VIEW, callback.toUri()))
                    }
                    8 -> {
                        val notice = if (random.nextBoolean()) IncomingDelivery.Inbox() else seriesNotice("$step")
                        trace.append(" ${notice.name}")
                        app.tap(notice)
                        latest = Shown.Link(notice.name)
                    }
                    else -> {
                        trace.append(" launcher")
                        app.deliver(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER))
                    }
                }
                when {
                    app.locked -> Unit
                    app.awaitingType -> assertEquals(trace.toString(), emptyList<Shown>(), app.modal())
                    else -> app.assertShows(latest, trace.toString())
                }
            }
            if (app.locked) {
                trace.append(" unlock")
                app.unlock()
            }
            app.finishTypeLookups()
            app.assertShows(latest, trace.toString())
            assertEquals(trace.toString(), signIn, app.appShell.pendingSignIn.value)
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
            "locked: link, then image" to Triple(true, listOf(site, image), Shown.Image(LookupPicture.Shared(picture))),
            "locked: image, then file" to Triple(true, listOf(image, file), Shown.File("content://files/codex.json")),
            "open: sheet, then link" to Triple(false, listOf(image, site), Shown.Link("https://example.test/post/2")),
            "open: sheet, then file" to Triple(false, listOf(image, file), Shown.File("content://files/codex.json")),
            "open: confirmation, then image" to Triple(false, listOf(file, image), Shown.Image(LookupPicture.Shared(picture))),
            "locked: image, then the same link twice" to Triple(true, listOf(image, site, site), Shown.Link("https://example.test/post/2")),
        )
        orders.forEach { (name, order) ->
            clearDeliveries()
            val (locked, intents, latest) = order
            val app = App()
            if (locked) app.lock()
            intents.forEach { app.deliver(Intent(it)) }
            if (locked) app.unlock()
            app.finishTypeLookups()
            app.assertShows(latest, name)
        }
    }

    @Test
    fun `what a newer delivery replaced cannot open, from a stale composition or a late type answer (ADR 0243)`() {
        val address = "content://files/codex.json"
        val stale = App()
        stale.accept(address)
        stale.lookUpType(checkNotNull(stale.appShell.state.value.pendingIncomingUri))
        stale.typeLookups.removeAt(0).second.complete(true)
        val older = checkNotNull(stale.appShell.state.value.pendingIncomingUri)
        stale.accept("content://files/newer.json")
        stale.shell.openFile(older)
        assertEquals(emptyList<Shown>(), stale.modal())

        val link = App()
        link.accept("https://example.test/post/1")
        val replaced = checkNotNull(link.appShell.state.value.pendingIncomingUri)
        link.accept("https://example.test/post/2")
        link.openLink(replaced)
        assertEquals(null, link.navigated)

        val again = App()
        again.accept(address)
        again.lookUpType(checkNotNull(again.appShell.state.value.pendingIncomingUri))
        again.accept(address)
        val second = checkNotNull(again.appShell.state.value.pendingIncomingUri)
        val first = again.typeLookups.single().first
        again.lookUpType(second)
        again.lookUpType(second)
        again.lookUpType(first)
        assertEquals(listOf(first, second), again.typeLookups.map { it.first })
        again.typeLookups.removeAt(0).second.complete(false)
        assertEquals(second, again.appShell.state.value.pendingIncomingUri)

        again.shell.openPicked("content://files/picked.json")
        again.typeLookups.removeAt(0).second.complete(true)
        assertEquals(null, again.appShell.state.value.pendingIncomingUri)
        assertEquals(listOf(Shown.File("content://files/picked.json")), again.modal())
    }

    @Test
    fun `a newer delivery withdraws an accepted link as it arrives, even behind App Lock or while the link is opening (ADR 0246)`() {
        val picture = Intent(Intent.ACTION_SEND).setType("image/png")
            .putExtra(Intent.EXTRA_STREAM, "content://com.example.chat/shared/1".toUri())
        val link = "https://example.test/post/1"
        val newerLink = Intent(Intent.ACTION_VIEW, "https://example.test/post/9".toUri())
        val newerFile = Intent(Intent.ACTION_VIEW).setDataAndType("content://files/codex.json".toUri(), "application/json")

        val locked = App()
        locked.accept(link)
        locked.lock()
        locked.deliver(Intent(picture))
        assertEquals(null, AppShellViewModel(locked.saved, scope).state.value.pendingIncomingUri)
        locked.unlock()
        assertEquals(null, locked.navigated)
        assertEquals(listOf(Shown.Image(LookupPicture.Shared("content://com.example.chat/shared/1".toUri()))), locked.modal())

        listOf<App.() -> Unit>(
            { deliver(Intent(picture)) },
            { accept("https://example.test/post/2") },
            { shell.openPicked("content://files/picked.json") },
            { lock(); deliver(Intent(newerLink)) },
            { lock(); deliver(Intent(newerFile)) },
            { tap(IncomingDelivery.Inbox()); navigated = null },
            { lock(); tap(seriesNotice("1")) },
        ).forEach { newer ->
            val app = App()
            app.accept(link)
            val pending = checkNotNull(app.appShell.state.value.pendingIncomingUri)
            val resolved = CompletableDeferred<Unit>()
            scope.launch {
                app.shell.openLink(pending) {
                    resolved.await()
                    app.navigated = it
                }
            }
            app.newer()
            resolved.complete(Unit)
            assertEquals(null, app.navigated)
        }

        listOf(newerLink, newerFile).forEach { newer ->
            val app = App()
            app.accept(link)
            app.lock()
            app.deliver(Intent(newer))
            assertEquals(null, AppShellViewModel(app.saved, scope).state.value.pendingIncomingUri)
        }
    }

    @Test
    fun `a sign-in callback is not a delivery, so it replaces nothing and nothing replaces it, locked or not (ADR 0246)`() {
        val picture = Intent(Intent.ACTION_SEND).setType("image/png")
            .putExtra(Intent.EXTRA_STREAM, "content://com.example.chat/shared/1".toUri())
        val link = "https://example.test/post/1"
        val newerLink = Intent(Intent.ACTION_VIEW, "https://example.test/post/9".toUri())
        val newerFile = Intent(Intent.ACTION_VIEW).setDataAndType("content://files/codex.json".toUri(), "application/json")
        val callback = "$CALLBACK&step=1"
        val redirect = Intent(Intent.ACTION_VIEW, callback.toUri())
        val signingIn = App()
        signingIn.deliver(Intent(redirect))
        listOf(picture, newerLink, newerFile).forEach { signingIn.deliver(Intent(it)) }
        assertEquals(callback, signingIn.appShell.pendingSignIn.value)
        val restored = AppShellViewModel(signingIn.saved, scope)
        assertEquals(callback, restored.pendingSignIn.value)
        restored.completeSignIns(MutableStateFlow(CredentialStoreRecoveryState.Ready)) { Result.success(Unit) }
        assertEquals(null, AppShellViewModel(signingIn.saved, scope).pendingSignIn.value)

        val accepted = App()
        accepted.accept(link)
        accepted.lock()
        accepted.deliver(Intent(redirect))
        assertEquals(link, accepted.appShell.state.value.pendingIncomingUri?.value)

        val waitingBehindLock = App()
        waitingBehindLock.lock()
        waitingBehindLock.deliver(Intent(newerLink))
        waitingBehindLock.deliver(Intent(redirect))
        waitingBehindLock.unlock()
        assertEquals(newerLink.dataString, waitingBehindLock.navigated)
        assertEquals(callback, waitingBehindLock.appShell.pendingSignIn.value)
    }

    private fun seriesNotice(address: String) = IncomingDelivery.Series(SeriesLink(SeriesId(SourceKey.PIXIV, address)))

    private val IncomingDelivery.Notice.name: String
        get() = when (this) {
            is IncomingDelivery.Series -> "series ${link.series.address}"
            is IncomingDelivery.Inbox -> "inbox"
        }

    private fun Intent.isSignIn() = data?.let(::isPixivAuthorizationCallback) == true

    private fun App.assertShows(latest: Shown, trace: String) {
        when (latest) {
            is Shown.Link -> {
                assertEquals(trace, emptyList<Shown>(), modal())
                assertEquals(trace, latest.uri, navigated)
            }
            Shown.Nothing -> assertEquals(trace, emptyList<Shown>(), modal())
            else -> {
                assertEquals(trace, listOf(latest), modal())
                assertEquals(trace, null, navigated)
            }
        }
    }

    private companion object {
        const val CALLBACK = "theoriacodex://pixiv-auth/callback?code=1"
    }
}
