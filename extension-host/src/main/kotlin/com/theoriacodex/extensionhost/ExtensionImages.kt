package com.theoriacodex.extensionhost

import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesCovers
import com.theoriacodex.domain.series.isExtensionSource
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

@Suppress("TooGenericExceptionCaught")
internal inline fun <T> failingAsIo(fatal: (Throwable) -> Unit, block: () -> T): T = try {
    block()
} catch (failure: IOException) {
    throw failure
} catch (failure: Throwable) {
    if (failure.endsTheProcess()) {
        fatal(failure)
        throw failure
    }
    throw IOException(failure)
}

fun interface SourceImages {
    fun fetch(address: String, url: HttpUrl, data: String?, caller: Call): Response

    fun stream(request: Request, caller: Call): Response? = null
}

internal fun Call.executeFor(caller: Call): Response {
    caller.onCanceled(::cancel)
    return execute()
}

internal fun <T> blockingFor(caller: Call, block: suspend () -> T): T = runBlocking {
    caller.onCanceled(coroutineContext.job::cancel)
    block()
}

private fun Call.onCanceled(action: () -> Unit) {
    if (isCanceled()) throw IOException(CANCELED)
    addEventListener(object : EventListener() {
        override fun canceled(call: Call) = action()
    })
    if (isCanceled()) throw IOException(CANCELED)
}

private const val CANCELED = "Canceled"

class ExtensionImages(
    private val key: Lazy<ByteArray> = lazy { ByteArray(KEY_BYTES).also(SecureRandom()::nextBytes) },
    private val fatal: (Throwable) -> Unit = ::endTheProcess,
    private val load: suspend (SourceKey) -> Unit = {},
) : Interceptor, SeriesCovers {
    @Volatile
    private var sources: Map<SourceKey, SourceImages> = emptyMap()

    private val unanswered = ConcurrentHashMap.newKeySet<SourceKey>()

    private val reported = ConcurrentHashMap.newKeySet<String>()

    @Synchronized
    internal fun publish(active: List<HostedSource>) {
        sources = active.mapNotNull { source -> source.images?.let { source.key to it } }.toMap()
        unanswered.clear()
    }

    @Suppress("TooGenericExceptionCaught")
    private fun published(source: SourceKey, caller: Call): SourceImages? = sources[source] ?: run {
        if (source in unanswered) return null
        try {
            blockingFor(caller) { load(source) }
        } catch (failure: Exception) {
            if (caller.isCanceled()) throw IOException(CANCELED)
            reportOnce("extensions failed to load for an image or episode: ${failure.javaClass.simpleName}")
        }
        sources[source] ?: null.also { unanswered += source }
    }

    override fun address(series: Series): String? {
        if (!series.id.source.isExtensionSource()) return series.coverUrl
        val stored = series.coverUrl?.substringBefore(FRAGMENT) ?: return null
        return tag(series.id.source, stored)
    }

    fun tag(source: SourceKey, address: String, data: String? = null): String {
        val url = address.toHttpUrlOrNull() ?: return address
        val own = url.encodedFragment?.takeIf(String::isNotEmpty)?.let { OWN_FRAGMENT.encodeToString(it.toByteArray()) }
        return url.newBuilder().fragment(marker(source, url, own, data)).build().toString()
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val streamSource = chain.request().header(STREAM_SOURCE) ?: return image(chain, chain.request())
        val request = chain.request().newBuilder().removeHeader(STREAM_SOURCE).build()
        return streamed(streamSource, request, chain.call()) ?: image(chain, request)
    }

    private fun streamed(named: String, request: Request, caller: Call): Response? {
        val source = SourceKey.parse(named)?.let { published(it, caller) }
        val response = failingAsIo(fatal) { source?.stream(request, caller) }
        if (response == null) reportOnce("${request.url.host} episode of source $named sent without its source: source not on")
        return response
    }

    private fun image(chain: Interceptor.Chain, request: Request): Response {
        val url = request.url
        val fragment = url.fragment.orEmpty()
        if (!fragment.startsWith(TAG)) return chain.proceed(request)
        val untagged = url.newBuilder().fragment(null).build()
        if (request.cacheControl.onlyIfCached) return chain.proceed(request.newBuilder().url(untagged).build())
        if (chain.call().isCanceled()) throw IOException(CANCELED)
        val issued = issued(untagged, fragment, chain.call()) ?: return chain.proceed(request.newBuilder().url(untagged).build())
        return failingAsIo(fatal) { issued.images.fetch(url.toString(), issued.url, issued.data, chain.call()) }
    }

    private class Issued(val images: SourceImages, val url: HttpUrl, val data: String?)

    private fun issued(url: HttpUrl, fragment: String, caller: Call): Issued? {
        val parts = fragment.removePrefix(TAG).split('/', limit = 2)
        val head = parts[0].split(OWN, limit = 2)
        val source = SourceKey.parse(head[0].substringBeforeLast('.')) ?: return null
        val own = head.getOrNull(1)
        val data = parts.getOrNull(1)
        if (!MessageDigest.isEqual(marker(source, url, own, data).toByteArray(), fragment.toByteArray())) {
            reportOnce("${url.host} image sent without its source: tag not issued here")
            return null
        }
        val images = published(source, caller)
        if (images == null) reportOnce("${url.host} image of source ${source.id} sent without its source: source not on")
        val named = own?.let { url.newBuilder().encodedFragment(String(Base64.getUrlDecoder().decode(it))).build() } ?: url
        return images?.let { Issued(it, named, data) }
    }

    private fun reportOnce(message: String) {
        if (reported.add(message)) Diagnostics.report(LOG_AREA, message)
    }

    private fun marker(source: SourceKey, url: HttpUrl, own: String?, data: String?): String {
        val kept = own?.let { "$OWN$it" }.orEmpty()
        val signed = "$TAG${source.id}$kept/${data.orEmpty()}\n${url.newBuilder().fragment(null).build()}"
        val code = Mac.getInstance(MAC).apply { init(SecretKeySpec(key.value, MAC)) }.doFinal(signed.toByteArray())
        val shown = code.take(CODE_BYTES).joinToString("") { (it.toInt() and BYTE).toString(HEX).padStart(2, '0') }
        return "$TAG${source.id}.$shown$kept" + if (data == null) "" else "/$data"
    }

    internal companion object {
        private const val TAG = "mihon="

        const val FRAGMENT = "#$TAG"
        private const val OWN = "~"
        private val OWN_FRAGMENT = Base64.getUrlEncoder().withoutPadding()

        const val STREAM_SOURCE = "X-Theoria-Stream-Source"

        const val KEY_BYTES = 32
        private const val MAC = "HmacSHA256"
        private const val CODE_BYTES = 16
        private const val BYTE = 0xff
        private const val HEX = 16
        private const val LOG_AREA = "extension-image"
    }
}
