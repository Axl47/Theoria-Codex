package com.theoriacodex.app.update

import com.theoriacodex.sources.http.executeCancellableHttpConnection
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

fun interface ApkTransport {
    suspend fun fetch(release: RemoteUpdate, target: File, onProgress: (Float?) -> Unit)
}

class HttpApkTransport(
    private val connectionFactory: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    private val maximumBytes: Long = 512L * 1024 * 1024,
) : ApkTransport {
    override suspend fun fetch(release: RemoteUpdate, target: File, onProgress: (Float?) -> Unit) {
        val requestContext = currentCoroutineContext()
        val connection = connectionFactory(URL(release.assetDownloadUrl))
        executeCancellableHttpConnection(connection) {
            try { acquire(connection, release, target, requestContext, onProgress) }
            finally { if (!requestContext.isActive) target.delete() }
        }
        requestContext.ensureActive()
    }

    private fun acquire(
        connection: HttpURLConnection,
        release: RemoteUpdate,
        part: File,
        requestContext: CoroutineContext,
        onProgress: (Float?) -> Unit,
    ) {
        requestContext.ensureActive()
        connection.requestMethod = "GET"
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("Accept", "application/octet-stream")
        connection.setRequestProperty("Accept-Encoding", "identity")
        connection.setRequestProperty("User-Agent", "TheoriaCodexUpdater")
        connection.instanceFollowRedirects = true
        val status = connection.responseCode
        if (status != HttpURLConnection.HTTP_OK) throw IOException("Update download failed ($status)")
        val declared = connection.contentLengthLong.takeIf { it > 0 }
        val expected = release.assetSizeBytes?.takeIf { it > 0 } ?: declared
        if ((expected ?: 0) > maximumBytes || (declared ?: 0) > maximumBytes) throw IOException("Update APK exceeds the size limit")
        if (expected != null && declared != null && expected != declared) throw IOException("Update APK size does not match release metadata")
        val limit = expected ?: maximumBytes
        requestContext.ensureActive()
        connection.inputStream.use { input ->
            FileOutputStream(part).use { output ->
                copyApkBytes(input, output, limit, expected, requestContext, onProgress)
                requestContext.ensureActive()
                output.fd.sync()
            }
        }
    }

    private fun copyApkBytes(
        input: InputStream,
        output: FileOutputStream,
        limit: Long,
        expected: Long?,
        requestContext: CoroutineContext,
        onProgress: (Float?) -> Unit,
    ) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var downloaded = 0L
        var lastReported = -2
        while (true) {
            requestContext.ensureActive()
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), limit - downloaded + 1).toInt())
            if (read < 0) break
            requestContext.ensureActive()
            downloaded += read
            if (downloaded > limit) throw IOException("Update APK exceeds its expected size")
            output.write(buffer, 0, read)
            val progress = expected?.let { downloaded.toFloat() / it }
            val bucket = progress?.let { (it * 100).toInt() } ?: -1
            if (bucket != lastReported) { onProgress(progress); lastReported = bucket }
        }
        if (downloaded == 0L || expected != null && downloaded != expected) throw IOException("Update APK download is incomplete")
    }
}
