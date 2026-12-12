@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpUtil
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.theoriacodex.app.diagnostics.MediaProtocol
import com.theoriacodex.app.diagnostics.MediaTransport
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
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
private const val HTTP_OK = 200
private const val HTTP_PARTIAL_CONTENT = 206
private const val HTTP_RANGE_NOT_SATISFIABLE = 416

fun videoHttpClient(shared: OkHttpClient = OkHttpClient()): OkHttpClient =
    videoHttpClient(shared, extraListener = null)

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
        .eventListenerFactory { call ->
            val base = inherited.create(call)
            val withExtra = extraListener?.let { base + it } ?: base
            call.request().tag(HttpTransport::class.java)?.let { withExtra + it } ?: withExtra
        }
        .build()
}

internal fun fileTailOnly(client: OkHttpClient): OkHttpClient = refusingBeforeBody(client) { range, response ->
    range == null || response.code == HTTP_PARTIAL_CONTENT && response.header("Content-Range")?.trim() == fileTailContentRange(range)
}

internal fun rangeHonouringOnly(client: OkHttpClient): OkHttpClient = refusingBeforeBody(client) { range, response ->
    val start = range?.substringAfter("bytes=")?.substringBefore('-')?.toLongOrNull() ?: 0L
    val contentRange = response.header("Content-Range")
    when (response.code) {
        HTTP_OK -> start == 0L
        HTTP_PARTIAL_CONTENT -> contentRange?.substringAfter("bytes ")?.substringBefore('-')?.trim()?.toLongOrNull() == start
        HTTP_RANGE_NOT_SATISFIABLE -> HttpUtil.getDocumentSize(contentRange) == start
        else -> false
    }
}

private fun refusingBeforeBody(client: OkHttpClient, accepts: (range: String?, response: Response) -> Boolean): OkHttpClient = client.newBuilder()
    .dispatcher(Dispatcher())
    .apply {
        interceptors().add(0) { chain ->
            val request = chain.request()
            chain.proceed(request).also { response ->
                if (!accepts(request.header("Range"), response)) {
                    chain.call().cancel()
                    response.close()
                    throw IOException("Response refused before its body: ${response.code} ${response.header("Content-Range")}")
                }
            }
        }
    }
    .build()

private fun fileTailContentRange(range: String): String {
    val (start, end) = range.substringAfter("bytes=").split('-').map(String::toLongOrNull).let { it.getOrNull(0) to it.getOrNull(1) }
    return if (start != null && end != null) "bytes $start-$end/${end + 1}" else "bounded range required"
}

internal class CancellableCalls(private val client: Call.Factory) : Call.Factory {
    private val calls = ConcurrentLinkedQueue<Call>()

    @Volatile private var cancelled = false

    override fun newCall(request: Request): Call = client.newCall(request).also { call ->
        calls += call
        if (cancelled) call.cancel()
    }

    fun cancel() {
        cancelled = true
        calls.forEach(Call::cancel)
    }
}

class AbandoningHttpDataSourceFactory(private val client: Call.Factory) : DataSource.Factory {
    override fun createDataSource(): DataSource = AbandoningHttpDataSource(client)
}

internal class AbandoningHttpDataSource(client: Call.Factory) : DataSource, MediaTransport {
    @Volatile private var call: Call? = null
    private var transport: HttpTransport? = null

    private val upstream = OkHttpDataSource.Factory { request ->
        val observed = HttpTransport().also { transport = it }
        client.newCall(request.newBuilder().tag(HttpTransport::class.java, observed).build()).also { call = it }
    }.createDataSource()

    override val mediaProtocol: MediaProtocol? get() = transport?.protocol

    override val openedConnection: Boolean get() = transport?.openedConnection != false

    override val responseStatus: Int? get() = upstream.responseCode.takeIf { it > 0 }

    override val responseContentType: String? get() = upstream.responseHeaders["Content-Type"]?.firstOrNull()

    override fun addTransferListener(transferListener: TransferListener) =
        upstream.addTransferListener(RelayedTransfers(transferListener, this))

    override fun open(dataSpec: DataSpec): Long = upstream.open(dataSpec)

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = upstream.read(buffer, offset, length)

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    internal fun cancelActiveCall() {
        call?.cancel()
    }

    override fun close() {
        call?.cancel()
        call = null
        upstream.close()
    }
}

internal class RelayedTransfers(private val listener: TransferListener, private val source: DataSource) : TransferListener {
    override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) =
        listener.onTransferInitializing(this.source, dataSpec, isNetwork)

    override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) =
        listener.onTransferStart(this.source, dataSpec, isNetwork)

    override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) =
        listener.onBytesTransferred(this.source, dataSpec, isNetwork, bytesTransferred)

    override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) =
        listener.onTransferEnd(this.source, dataSpec, isNetwork)
}

internal object EarlyHeadCallTag

internal class VideoHostConnections(
    private val defaultWaitMs: Long = REUSE_SLOT_WAIT_MS,
) {
    private data class HostKey(val host: String, val port: Int)

    private val lock = Any()
    private val activePerHost = HashMap<HostKey, Int>()
    private val outstandingByConn = IdentityHashMap<Connection, Int>()
    private val idlePerHost = HashMap<HostKey, MutableSet<Connection>>()
    private val waitersPerHost = HashMap<HostKey, ArrayDeque<CompletableDeferred<Unit>>>()

    val listener: EventListener = object : EventListener() {
        override fun connectionAcquired(call: Call, connection: Connection) {
            val key = connection.hostKey()
            val trackActive = !call.isEarlyHeadCall()
            synchronized(lock) {
                outstandingByConn[connection] = (outstandingByConn[connection] ?: 0) + 1
                if (trackActive) activePerHost[key] = (activePerHost[key] ?: 0) + 1
                idlePerHost[key]?.remove(connection)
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
        pruneClosedIdleLocked()
        val connRefs = ((outstandingByConn[connection] ?: 0) - 1).coerceAtLeast(0)
        if (connRefs == 0) outstandingByConn.remove(connection) else outstandingByConn[connection] = connRefs
        val remaining = decrementActiveLocked(key, trackActive)
        if (connRefs > 0) return emptyList()
        val queue = waitersPerHost[key]
        if (!connection.socket().isClosed) {
            return handOffIdleConnectionLocked(key, connection, queue)
        }
        idlePerHost[key]?.remove(connection)
        return wakeExcessWaitersLocked(key, queue, remaining, trackActive)
    }

    private fun decrementActiveLocked(key: HostKey, trackActive: Boolean): Int {
        if (!trackActive) return activePerHost[key] ?: 0
        val nextCount = ((activePerHost[key] ?: 0) - 1).coerceAtLeast(0)
        if (nextCount == 0) activePerHost.remove(key) else activePerHost[key] = nextCount
        return nextCount
    }

    private fun handOffIdleConnectionLocked(
        key: HostKey,
        connection: Connection,
        queue: ArrayDeque<CompletableDeferred<Unit>>?,
    ): List<CompletableDeferred<Unit>> {
        val next = queue?.removeFirstOrNull()
        if (next != null) {
            if (queue.isEmpty()) waitersPerHost.remove(key)
            return listOf(next)
        }
        idlePerHost.getOrPut(key) { Collections.newSetFromMap(IdentityHashMap()) } += connection
        return emptyList()
    }

    private fun wakeExcessWaitersLocked(
        key: HostKey,
        queue: ArrayDeque<CompletableDeferred<Unit>>?,
        remaining: Int,
        trackActive: Boolean,
    ): List<CompletableDeferred<Unit>> {
        if (!trackActive || queue == null || queue.size <= remaining) return emptyList()
        val excess = ArrayList<CompletableDeferred<Unit>>(queue.size - remaining)
        while (queue.size > remaining) {
            excess += queue.removeFirst()
        }
        if (queue.isEmpty()) waitersPerHost.remove(key)
        return excess
    }

    private fun reserveOrEnqueueLocked(key: HostKey): CompletableDeferred<Unit>? {
        pruneClosedIdleLocked()
        val idle = idlePerHost[key]
        if (idle != null) {
            val claimed = idle.firstOrNull()
            if (claimed != null) {
                idle.remove(claimed)
                if (idle.isEmpty()) idlePerHost.remove(key)
                return null
            }
            idlePerHost.remove(key)
        }
        val active = activePerHost[key] ?: 0
        val queued = waitersPerHost[key]?.size ?: 0
        if (active <= queued) return null
        return CompletableDeferred<Unit>().also { deferred ->
            waitersPerHost.getOrPut(key) { ArrayDeque() }.addLast(deferred)
        }
    }

    private fun pruneClosedIdleLocked() {
        val entries = idlePerHost.entries.iterator()
        while (entries.hasNext()) {
            val connections = entries.next().value
            connections.removeAll { it.socket().isClosed }
            if (connections.isEmpty()) entries.remove()
        }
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
