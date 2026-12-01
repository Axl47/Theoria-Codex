package com.theoriacodex.app.viewer

import androidx.compose.runtime.State
import androidx.compose.runtime.snapshots.Snapshot
import com.sun.net.httpserver.HttpServer
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

internal class ObservedGifPlayers {
    private val seen = CopyOnWriteArrayList<WeakReference<StreamedViewerGif>>()
    var pageSlot = WeakReference<State<*>>(null)
        private set
    private val observer = Snapshot.registerApplyObserver { changed, _ ->
        changed.forEach { state ->
            val slot = state as? State<*> ?: return@forEach
            val player = slot.value as? StreamedViewerGif ?: return@forEach
            pageSlot = WeakReference(slot)
            if (seen.none { it.get() === player }) seen += WeakReference(player)
        }
    }

    val size get() = seen.size

    fun first(): StreamedViewerGif? = seen.first().get()

    fun alive(): List<StreamedViewerGif> = seen.mapNotNull { it.get() }

    fun dispose() = observer.dispose()
}

internal fun viewerGifRenderThread(): Executor =
    ViewerGifFrameRenderer::class.java.getDeclaredField("gifRenderThread").apply { isAccessible = true }.get(null) as Executor

internal fun HttpServer.stopAndAwaitHandlers() {
    stop(0)
    val handlers = executor as ExecutorService
    handlers.shutdown()
    check(handlers.awaitTermination(HANDLER_EXIT_S, TimeUnit.SECONDS)) { "a fixture response handler outlived its test" }
}

private const val HANDLER_EXIT_S = 10L
