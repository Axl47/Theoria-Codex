@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.theoriacodex.app.diagnostics.MediaProtocol
import com.theoriacodex.app.diagnostics.MediaTransport
import java.io.InterruptedIOException
import java.lang.ref.WeakReference
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Connection
import okhttp3.Dispatcher
import okhttp3.EventListener
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response

private const val VIDEO_CONNECT_TIMEOUT_MS = 12_000L
private const val VIDEO_READ_TIMEOUT_MS = 24_000L
private const val VIDEO_MAX_REQUESTS = 64

fun videoHttpClient(shared: OkHttpClient = OkHttpClient()): OkHttpClient =
    videoHttpClient(shared, extraListener = null)

internal class RevokedVideoTransfer : java.io.IOException("Video transfer revoked")

internal fun videoHttpClient(
    shared: OkHttpClient,
    extraListener: EventListener?,
): OkHttpClient {
    val inherited = shared.eventListenerFactory
    return shared.newBuilder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectTimeout(VIDEO_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(VIDEO_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .dispatcher(Dispatcher().apply {
            maxRequests = VIDEO_MAX_REQUESTS
            maxRequestsPerHost = VIDEO_MAX_REQUESTS
        })
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            if (request.tag(VideoTransfers.Transfer::class.java)?.allowExchange() == false) throw RevokedVideoTransfer()
            chain.proceed(request)
        }
        .eventListenerFactory { call ->
            val base = inherited.create(call)
            val withExtra = extraListener?.let { base + it } ?: base
            call.request().tag(HttpTransport::class.java)?.let { withExtra + it } ?: withExtra
        }
        .build()
}

class AbandoningHttpDataSourceFactory(private val client: Call.Factory) : DataSource.Factory {
    override fun createDataSource(): DataSource = AbandoningHttpDataSource(client)
}

internal class AbandoningHttpDataSource(client: Call.Factory) : DataSource, MediaTransport {
    @Volatile private var current: ResponseHandoff? = null
    private var transport: HttpTransport? = null

    private val upstream = OkHttpDataSource.Factory { request ->
        val observed = HttpTransport().also { transport = it }
        val tagged = request.newBuilder().tag(HttpTransport::class.java, observed).build()
        checkNotNull(current).track(client.newCall(tagged))
    }.createDataSource()

    override val mediaProtocol: MediaProtocol? get() = transport?.protocol

    override val openedConnection: Boolean get() = transport?.openedConnection != false

    override val responseStatus: Int? get() = upstream.responseCode.takeIf { it > 0 }

    override val responseContentType: String? get() = upstream.responseHeaders["Content-Type"]?.firstOrNull()

    override fun addTransferListener(transferListener: TransferListener) =
        upstream.addTransferListener(RelayedTransfers(transferListener, this))

    override fun open(dataSpec: DataSpec): Long {
        val handoff = ResponseHandoff()
        current = handoff
        try {
            val length = upstream.open(dataSpec)
            handoff.claim()
            return length
        } finally {
            if (!handoff.claimed) {
                handoff.cancel()
                upstream.close()
            }
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = upstream.read(buffer, offset, length)

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        val handoff = current ?: return
        handoff.cancel()
        if (handoff.claimed) upstream.close()
    }
}

private class ResponseHandoff {
    private var call: Call? = null
    private var pending: Response? = null
    private var cancelled = false
    var claimed = false
        private set

    fun track(real: Call): Call {
        val abandoned = synchronized(this) {
            if (!cancelled) call = real
            cancelled
        }
        if (abandoned) real.cancel()
        return object : Call by real {
            override fun enqueue(responseCallback: Callback) {
                real.enqueue(object : Callback by responseCallback {
                    override fun onResponse(call: Call, response: Response) {
                        if (offer(response)) {
                            responseCallback.onResponse(call, response)
                        } else {
                            response.close()
                            responseCallback.onFailure(call, InterruptedIOException())
                        }
                    }
                })
            }
        }
    }

    @Synchronized
    private fun offer(response: Response): Boolean {
        if (cancelled) return false
        pending = response
        return true
    }

    @Synchronized
    fun claim() {
        if (cancelled) throw InterruptedIOException()
        pending = null
        claimed = true
    }

    fun cancel() {
        val abandoned: Response?
        val active: Call?
        synchronized(this) {
            if (cancelled) return
            cancelled = true
            active = call
            call = null
            abandoned = pending
            pending = null
        }
        active?.cancel()
        abandoned?.close()
    }
}

internal class RelayedTransfers(private val listener: TransferListener, private val source: DataSource) : TransferListener {
    private var active: DataSpec? = null

    override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) =
        listener.onTransferInitializing(this.source, dataSpec, isNetwork)

    @Synchronized override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
        active = dataSpec
        listener.onTransferStart(this.source, dataSpec, isNetwork)
    }

    @Synchronized override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
        if (active != null) listener.onBytesTransferred(this.source, dataSpec, isNetwork, bytesTransferred)
    }

    override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = end()

    @Synchronized fun end() {
        val spec = active ?: return
        active = null
        listener.onTransferEnd(source, spec, true)
    }
}

internal object EarlyHeadCallTag

internal class VideoHostConnections(
    private val defaultWaitMs: Long = REUSE_SLOT_WAIT_MS,
    private val reference: (Connection) -> WeakReference<Connection> = ::WeakReference,
) {
    private data class HostKey(val host: String, val port: Int)

    private class Slot(val key: HostKey, val connection: WeakReference<Connection>) {
        var depth = 0
        var active = 0
    }

    private val lock = Any()
    private val slots = mutableListOf<Slot>()
    private val waitersPerHost = HashMap<HostKey, ArrayDeque<CompletableDeferred<Unit>>>()

    val listener: EventListener = object : EventListener() {
        override fun connectionAcquired(call: Call, connection: Connection) {
            synchronized(lock) {
                pruneLocked()
                val slot = slots.firstOrNull { it.connection.get() === connection }
                    ?: Slot(connection.hostKey(), reference(connection)).also(slots::add)
                slot.depth++
                if (!call.isEarlyHeadCall()) slot.active++
            }
        }

        override fun connectionReleased(call: Call, connection: Connection) {
            val key = connection.hostKey()
            val trackActive = !call.isEarlyHeadCall()
            val wake = synchronized(lock) { releaseLocked(key, connection, trackActive) }
            wake.forEach { it.complete(Unit) }
        }
    }

    suspend fun awaitReusableSlot(
        location: String,
        bypassSignal: Deferred<Unit>? = null,
        maxWaitMs: Long = defaultWaitMs,
    ) {
        if (bypassSignal?.isCompleted == true) return
        val key = hostKeyOf(location) ?: return
        val waiter = synchronized(lock) { reserveOrEnqueueLocked(key) } ?: return
        try {
            if (bypassSignal == null) {
                withTimeoutOrNull(maxWaitMs) { waiter.await() }
            } else {
                withTimeoutOrNull(maxWaitMs) {
                    select<Unit> {
                        waiter.onAwait {}
                        bypassSignal.onAwait {}
                    }
                }
            }
        } finally {
            synchronized(lock) {
                val queue = waitersPerHost[key] ?: return@synchronized
                queue.remove(waiter)
                if (queue.isEmpty()) waitersPerHost.remove(key)
            }
        }
    }

    private fun releaseLocked(
        key: HostKey,
        connection: Connection,
        trackActive: Boolean,
    ): List<CompletableDeferred<Unit>> {
        pruneLocked()
        val slot = slots.firstOrNull { it.connection.get() === connection }
        if (slot != null) {
            if (trackActive) slot.active--
            slot.depth--
            if (slot.depth > 0) return emptyList()
        }
        val queue = waitersPerHost[key] ?: return emptyList()
        val wakeCount = if (slot != null) {
            slots.remove(slot)
            1
        } else {
            (queue.size - activeLocked(key)).coerceAtLeast(0)
        }
        val wake = List(wakeCount) { queue.removeFirst() }
        if (queue.isEmpty()) waitersPerHost.remove(key)
        return wake
    }

    private fun reserveOrEnqueueLocked(key: HostKey): CompletableDeferred<Unit>? {
        pruneLocked()
        val idle = slots.firstOrNull { it.key == key && it.depth == 0 }
        if (idle != null) {
            slots.remove(idle)
            return null
        }
        val queued = waitersPerHost[key]?.size ?: 0
        if (activeLocked(key) <= queued) return null
        return CompletableDeferred<Unit>().also { deferred ->
            waitersPerHost.getOrPut(key) { ArrayDeque() }.addLast(deferred)
        }
    }

    private fun activeLocked(key: HostKey): Int = slots.sumOf { if (it.key == key) it.active else 0 }

    private fun pruneLocked() {
        slots.removeAll { it.connection.get()?.socket()?.isClosed != false }
    }

    private fun Call.isEarlyHeadCall(): Boolean = request().tag(EarlyHeadCallTag::class.java) != null

    private fun Connection.hostKey(): HostKey = route().address.url.let { HostKey(it.host, it.port) }

    private fun hostKeyOf(location: String): HostKey? = location.toHttpUrlOrNull()?.let { HostKey(it.host, it.port) }

    internal companion object {
        const val REUSE_SLOT_WAIT_MS = 40L
    }
}

internal class HttpTransport : EventListener() {
    @Volatile var protocol: MediaProtocol? = null
        private set

    @Volatile var openedConnection = false
        private set

    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
        openedConnection = true
    }

    override fun connectionAcquired(call: Call, connection: Connection) {
        protocol = when (connection.protocol()) {
            Protocol.HTTP_1_1 -> MediaProtocol.HTTP_1_1
            Protocol.HTTP_2, Protocol.H2_PRIOR_KNOWLEDGE -> MediaProtocol.HTTP_2
            Protocol.HTTP_3, Protocol.QUIC -> MediaProtocol.HTTP_3
            else -> MediaProtocol.HTTP
        }
    }
}
