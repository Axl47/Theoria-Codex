@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import com.theoriacodex.app.media.MediaNetworkOwner
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.json.JSONObject

internal class FeedTransferCase(context: Context, private val name: String, base: String) {
    private val host = object : ContextWrapper(context), MediaNetworkOwner {
        override fun getApplicationContext(): Context = this
        override fun getCacheDir() = File(super.getCacheDir(), "transfer-probe")
        override val mediaNetworkMeteredChanges = MutableStateFlow(false)
        override val mediaNetworkMetered get() = mediaNetworkMeteredChanges.value
    }
    private val path = if (name == "tailSeek") "tail/clip_1.mp4" else "clip_1.mp4"
    private val file = File(context.cacheDir, "media-bench/$path")
    private val request = VideoPlaybackRequest("$base/$path?probe=$name", emptyMap())
    private val calls = AtomicInteger()
    private val reads = AtomicInteger()
    private val blocked = CountDownLatch(1)
    private val release = CountDownLatch(1)
    private val cancelled = CountDownLatch(1)
    @Volatile private var held: Call? = null
    @Volatile private var cancelledAt = 0L
    private val listener = object : EventListener() {
        override fun canceled(call: Call) {
            if (held === call) {
                cancelledAt = SystemClock.elapsedRealtime()
                cancelled.countDown()
            }
        }
    }
    private val client = OkHttpClient.Builder().eventListener(listener).addInterceptor { chain ->
        val index = calls.incrementAndGet()
        if (index != (if (name == "tailSeek") 2 else 1)) {
            check(held == null || held?.isCanceled() == true) { "Replacement before cancellation" }
            return@addInterceptor chain.proceed(chain.request())
        }
        held = chain.call()
        val outgoing = if (name == "refusedHead") chain.request().newBuilder().removeHeader("Range").build() else chain.request()
        val response = chain.proceed(outgoing)
        val body = response.body
        val observed = object : ForwardingSource(body.source()) {
            override fun read(sink: Buffer, byteCount: Long): Long {
                reads.incrementAndGet()
                if (name == "meteredDrain") barrier()
                return super.read(sink, byteCount)
            }
        }.buffer().asResponseBody(body.contentType(), body.contentLength())
        if (name != "meteredDrain") barrier()
        response.newBuilder().body(observed).build()
    }.build()
    private val video = VideoPlaybackInfrastructure(host, client)
    private val feed = video.feedWindow()

    private fun barrier() {
        blocked.countDown()
        check(release.await(8, TimeUnit.SECONDS)) { "Unreleased $name barrier" }
    }

    suspend fun run(): JSONObject = withContext(Dispatchers.IO) {
        feed.show()
        val reader = video.feedReader(request)
        try {
            when (name) {
                "viewerPress" -> checkNotNull(video.captureFeedPress())(request)
                "lookaheadHeaders" -> feed.adjacent(listOf(request))
                "meteredDrain" -> reader.open(request.feedSpec(0, 65536))
                "headHeaders", "tailSeek", "sameKey", "refusedHead" -> feed.visible(listOf(request))
                else -> error("Unknown transfer case $name")
            }
            check(blocked.await(5, TimeUnit.SECONDS)) { "No $name barrier" }
            val start = SystemClock.elapsedRealtime()
            when (name) {
                "viewerPress" -> {
                    video.viewerCovering(true)
                    feed.adjacent(listOf(request))
                    delay(600)
                    check(calls.get() == 1)
                }
                "meteredDrain" -> host.mediaNetworkMeteredChanges.value = true
                else -> {
                    if (name == "sameKey") {
                        feed.adjacent(listOf(request))
                        checkNotNull(video.captureFeedPress())(request)
                        delay(600)
                        check(calls.get() == 1)
                    }
                    if (name == "refusedHead" || name == "sameKey") {
                        launch(Dispatchers.IO) {
                            withTimeout(2_000L) { while (!video.claimed(request)) delay(2) }
                            release.countDown()
                        }
                    }
                    val offset = if (name == "tailSeek") file.length() - 4096L else 0L
                    val expected = ByteArray(4096)
                    RandomAccessFile(file, "r").use { it.seek(offset); it.readFully(expected) }
                    repeat(3) {
                        val before = calls.get()
                        reader.open(request.feedSpec(offset, expected.size.toLong()))
                        val bytes = ByteArray(expected.size)
                        var read = 0
                        while (read < bytes.size) {
                            val count = reader.read(bytes, read, bytes.size - read)
                            check(count > 0)
                            read += count
                        }
                        reader.close()
                        check(bytes.contentEquals(expected))
                        if (it == 0) {
                            release.countDown()
                            withTimeout(2_000) { checkNotNull(held).awaitVideoWriterClose() }
                        }
                        if (it == 2) check(calls.get() == before) { "Replay missed the cache" }
                    }
                }
            }
            check(cancelled.await(1, TimeUnit.SECONDS)) { "No $name cancellation" }
            val elapsed = cancelledAt - start
            if (name == "headHeaders") check(elapsed in 1190L..1250L) { "Claim held $elapsed ms" }
            if (name in setOf("viewerPress", "lookaheadHeaders", "tailSeek", "meteredDrain")) check(elapsed <= 50L)
            if (name == "sameKey") check(calls.get() == 1) else if (name != "meteredDrain") check(reads.get() == 0)
            JSONObject().put("feedTransferCase", name).put("calls", calls.get()).put("heldReads", reads.get())
                .put("cancelMs", elapsed).put("cancelled", true)
        } finally {
            release.countDown()
            reader.close()
            feed.hide()
            video.removeCached(request.location, request.headers)
        }
    }
}
