package com.theoriacodex.app.viewer

import android.graphics.Movie
import androidx.compose.runtime.State
import androidx.compose.runtime.snapshots.Snapshot
import com.sun.net.httpserver.HttpServer
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

internal class ObservedGifPlayers {
    private val seen = CopyOnWriteArrayList<WeakReference<StreamedViewerGif>>()
    private var pageSlot = WeakReference<State<*>>(null)
    private val observer = Snapshot.registerApplyObserver { changed, _ ->
        changed.forEach { state ->
            val slot = state as? State<*> ?: return@forEach
            val player = (slot.value as? ViewerGifLoad.Streaming)?.gif ?: return@forEach
            pageSlot = WeakReference(slot)
            if (seen.none { it.get() === player }) {
                seen += WeakReference(player)
                held?.let { player.hold(it) }
            }
        }
    }

    @Volatile private var held: CountDownLatch? = null

    fun holdDraws(until: CountDownLatch) {
        held = until
        alive().forEach { it.hold(until) }
    }

    private fun StreamedViewerGif.hold(until: CountDownLatch) = lane.execute { until.await() }

    val size get() = seen.size

    fun pageLoad(): ViewerGifLoad = checkNotNull(pageSlot.get()) { "the page state is gone" }.value as ViewerGifLoad

    fun first(): StreamedViewerGif? = seen.first().get()

    fun alive(): List<StreamedViewerGif> = seen.mapNotNull { it.get() }

    fun dispose() = observer.dispose()
}

internal fun HttpServer.stopAndAwaitHandlers() {
    stop(0)
    val handlers = executor as ExecutorService
    handlers.shutdown()
    check(handlers.awaitTermination(HANDLER_EXIT_S, TimeUnit.SECONDS)) { "a fixture response handler outlived its test" }
}

@Implements(Movie::class)
class RefusingMovie {
    companion object {
        val offered = CopyOnWriteArrayList<ByteArray>()
        @Volatile var gate: CountDownLatch? = null

        fun reset() {
            gate?.countDown()
            gate = null
            offered.clear()
        }

        @JvmStatic
        @Implementation
        fun decodeByteArray(data: ByteArray, offset: Int, length: Int): Movie? {
            offered += data.copyOfRange(offset, offset + length)
            gate?.await()
            return null
        }
    }
}

internal val TRUNCATED_GIF = byteArrayOf(
    0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 0x01, 0x00, 0x01, 0x00, 0x80.toByte(), 0x00, 0x00,
    0x00, 0x00, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
    0x2C, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
    0x02, 0x10, 0x44, 0x01,
)

private const val HANDLER_EXIT_S = 10L
