package com.theoriacodex.app.viewer

import android.graphics.Bitmap
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.spool.ScriptedMediaHost
import com.theoriacodex.sources.credentials.PixivAuthTokens
import com.theoriacodex.sources.credentials.PixivCredentialSession
import com.theoriacodex.sources.credentials.SourceCredentialsProvider
import com.theoriacodex.sources.http.HostOutageTracker
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import com.theoriacodex.sources.pixiv.PixivUgoiraMetadataCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.rules.TemporaryFolder

internal const val END_OF_CENTRAL_DIRECTORY_BYTES = 22

internal fun TemporaryFolder.fixtureClient(
    directory: File = newFolder(),
    timeoutMs: Long = 30_000L,
    decode: UgoiraFrameDecoder = ::decodeUgoiraFrames,
    credentials: SourceCredentialsProvider = FixedCredentialsProvider,
    httpClient: SourceHttpClient = UnusedHttpClient,
    frames: String = """[{"file":"0001.png","delay":50}]""",
    host: ScriptedMediaHost = ScriptedMediaHost(frameZip("0001.png")),
    downloadClient: OkHttpClient = host.client,
    admission: MediaAdmission = MediaAdmission(),
    offlineArchiveLookup: suspend (String) -> File? = { null },
    retiredArchiveDirectory: File? = null,
    archiveCacheMaxFiles: Int = 128,
    decodedCacheMaxBytes: Long = UGOIRA_DECODED_CACHE_MAX_BYTES,
    metadataFetcher: (String, String) -> TextResponse = { _, _ -> fixtureMetadata(frames) },
    metadataCache: PixivUgoiraMetadataCache = PixivUgoiraMetadataCache(),
    idleTimeoutMs: Long = UGOIRA_IDLE_TIMEOUT_MS,
    trickleMs: Long = 120_000L,
    outages: HostOutageTracker? = null,
    firstFrameDeadline: suspend () -> Unit = { delay(timeoutMs) },
) = PixivUgoiraClient(
    credentialsProvider = credentials,
    httpClient = httpClient,
    archiveDirectory = directory,
    metadataFetcher = metadataFetcher,
    decode = decode,
    operationTimeoutMs = timeoutMs,
    offlineArchiveLookup = offlineArchiveLookup,
    downloadClient = downloadClient,
    admission = admission,
    retiredArchiveDirectory = retiredArchiveDirectory,
    archiveCacheMaxFiles = archiveCacheMaxFiles,
    decodedCacheMaxBytes = decodedCacheMaxBytes,
    metadataCache = metadataCache,
    idleTimeoutMs = idleTimeoutMs,
    trickleMs = trickleMs,
    outages = outages,
    firstFrameDeadline = firstFrameDeadline,
)

internal fun fixtureMetadata(frames: String, zipUrl: String = FIXTURE_ZIP_URL) = TextResponse(
    200,
    """{"ugoira_metadata":{"zip_urls":{"medium":"$zipUrl"},"frames":$frames}}""",
)

internal fun framesJson(vararg names: String, delayMs: Int = 50): String =
    names.joinToString(",", "[", "]") { """{"file":"$it","delay":$delayMs}""" }

internal const val FIXTURE_ZIP_URL = "https://example.test/a.zip"

internal fun pngFrame(color: Int = 0xFF336699.toInt(), sizePx: Int = 2): ByteArray {
    val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
    return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray().also { bitmap.recycle() }
}

internal fun frameZip(vararg names: String, layout: ZipLayout = ZipLayout.SIZED_STORED): ByteArray =
    buildZip(names.map { name -> ZipPart(name, pngFrame()) }, layout)

internal fun firstFrameEnd(zip: ByteArray): Long {
    fun u16(at: Int) = (zip[at].toLong() and 0xFF) or ((zip[at + 1].toLong() and 0xFF) shl 8)
    return 30L + u16(26) + u16(28) + (u16(18) or (u16(20) shl 16))
}

internal enum class ZipLayout(val deflated: Boolean, val descriptor: Boolean) {
    SIZED_STORED(deflated = false, descriptor = false),
    SIZED_DEFLATED(deflated = true, descriptor = false),
    DESCRIPTOR_DEFLATED(deflated = true, descriptor = true),
}

internal class ZipPart(
    val name: String,
    val bytes: ByteArray,
    val declaredSize: Long? = null,
    val descriptor: Boolean? = null,
    val listed: Boolean = true,
)

internal fun buildZip(parts: List<ZipPart>, layout: ZipLayout = ZipLayout.SIZED_STORED): ByteArray {
    val out = ByteArrayOutputStream()
    val central = ByteArrayOutputStream()
    parts.forEach { part ->
        val offset = out.size()
        val data = if (layout.deflated) deflate(part.bytes) else part.bytes
        val crc = CRC32().apply { update(part.bytes) }.value
        val size = part.declaredSize ?: part.bytes.size.toLong()
        val name = part.name.toByteArray()
        val descriptor = part.descriptor ?: layout.descriptor
        val flags = if (descriptor) 0x8 else 0
        val method = if (layout.deflated) 8 else 0
        out.le(0x04034b50, 4).le(20, 2).le(flags, 2).le(method, 2).le(0, 4)
        if (descriptor) out.le(0, 4).le(0, 4).le(0, 4) else out.le(crc, 4).le(data.size.toLong(), 4).le(size, 4)
        out.le(name.size, 2).le(0, 2).write(name)
        out.write(data)
        if (descriptor) out.le(0x08074b50, 4).le(crc, 4).le(data.size.toLong(), 4).le(size, 4)
        if (!part.listed) return@forEach
        central.le(0x02014b50, 4).le(20, 2).le(20, 2).le(flags, 2).le(method, 2).le(0, 4)
            .le(crc, 4).le(data.size.toLong(), 4).le(size, 4).le(name.size, 2).le(0, 2).le(0, 2).le(0, 2).le(0, 2).le(0, 4)
            .le(offset.toLong(), 4).write(name)
    }
    val centralOffset = out.size()
    out.write(central.toByteArray())
    val listed = parts.count(ZipPart::listed)
    out.le(0x06054b50, 4).le(0, 2).le(0, 2).le(listed, 2).le(listed, 2).le(central.size().toLong(), 4)
        .le(centralOffset.toLong(), 4).le(0, 2)
    return out.toByteArray()
}

private fun deflate(bytes: ByteArray): ByteArray {
    val sink = ByteArrayOutputStream()
    val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
    DeflaterOutputStream(sink, deflater).use { it.write(bytes) }
    deflater.end()
    return sink.toByteArray()
}

private fun ByteArrayOutputStream.le(value: Number, bytes: Int): ByteArrayOutputStream = apply {
    val number = value.toLong()
    repeat(bytes) { index -> write(((number shr (8 * index)) and 0xFF).toInt()) }
}

internal fun writeFrameZip(destination: File) = writeFramesZip(destination, "0001.png")

internal fun writeFramesZip(destination: File, vararg names: String) {
    val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
    val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    bitmap.recycle()
    ZipOutputStream(FileOutputStream(destination)).use { zip ->
        names.forEach { name ->
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
        }
    }
}

internal fun damageEntryData(archive: File, name: String) {
    val bytes = archive.readBytes()
    val header = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + name.toByteArray()
    val start = (0..bytes.size - header.size).first { offset ->
        (0 until 4).all { bytes[offset + it] == header[it] } &&
            (0 until name.length).all { bytes[offset + LOCAL_HEADER_BYTES + it] == header[4 + it] }
    }
    val extra = (bytes[start + 28].toInt() and 0xFF) or ((bytes[start + 29].toInt() and 0xFF) shl 8)
    bytes[start + LOCAL_HEADER_BYTES + name.length + extra] = 0xFF.toByte()
    archive.writeBytes(bytes)
}

private const val LOCAL_HEADER_BYTES = 30

internal class CancellingCredentialsProvider(
    private val cancellation: CancellationException,
) : SourceCredentialsProvider {
    override suspend fun getPixivTokens(): PixivAuthTokens? = throw cancellation
    override suspend fun savePixivTokens(tokens: PixivAuthTokens) = Unit
    override suspend fun clearPixivTokens() = Unit
}

internal object FixedCredentialsProvider : SourceCredentialsProvider {
    fun getTokens() = PixivAuthTokens(accessToken = "access", refreshToken = "refresh", expiresAtEpochMs = Long.MAX_VALUE)
    override suspend fun getPixivTokens(): PixivAuthTokens = getTokens()
    override suspend fun savePixivTokens(tokens: PixivAuthTokens) = Unit
    override suspend fun clearPixivTokens() = Unit
}

internal object UnusedHttpClient : SourceHttpClient {
    override suspend fun get(
        url: String,
        query: Map<String, String>,
        headers: Map<String, String>,
    ): SourceHttpResponse = error("HTTP should not be reached after credential cancellation")

    override suspend fun postForm(
        url: String,
        form: Map<String, String>,
        headers: Map<String, String>,
    ): SourceHttpResponse = error("HTTP should not be reached after credential cancellation")
}

internal fun runIo(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(IO_TEST_TIMEOUT_MS) { block() } }

internal suspend fun awaitUntil(condition: () -> Boolean) {
    withTimeout(IO_TEST_TIMEOUT_MS) { while (!condition()) delay(POLL_MS) }
}

internal fun heldMetadata(postId: String) =
    PixivUgoiraMetadataCache().apply { put(postId, perPostMetadata()(postId, "").body) }

internal fun perPostMetadata(frames: String = framesJson("0001.png")): (String, String) -> TextResponse =
    { postId, _ -> fixtureMetadata(frames, "https://example.test/$postId.zip") }

internal fun ScriptedMediaHost.requestsFor(postId: String) = synchronized(requests) { requests.filter { it.url.encodedPath == "/$postId.zip" } }

internal suspend fun CoroutineScope.occupySpeculativeTurn(admission: MediaAdmission): CompletableDeferred<Unit> {
    val gate = CompletableDeferred<Unit>()
    val holding = CompletableDeferred<Unit>()
    val transfer = admission.transfer()
    val consumer = transfer.join(AdmissionRole.DISTANT_PREFETCH)
    launch {
        transfer.withTurn {
            holding.complete(Unit)
            gate.await()
        }
        consumer.close()
    }
    holding.await()
    return gate
}

internal fun File.spoolFiles(): List<File> =
    File(this, "archives").listFiles().orEmpty().filter { it.isFile && !it.name.startsWith(".") }

private const val IO_TEST_TIMEOUT_MS = 30_000L
private const val POLL_MS = 5L

internal class SavingCredentialsProvider : SourceCredentialsProvider {
    private var tokens: PixivAuthTokens? = FixedCredentialsProvider.getTokens()
    override suspend fun getPixivTokens(): PixivAuthTokens? = tokens
    override suspend fun savePixivTokens(tokens: PixivAuthTokens) {
        this.tokens = tokens
    }
    override suspend fun clearPixivTokens() {
        tokens = null
    }
    override suspend fun commitPixivRefresh(session: PixivCredentialSession, tokens: PixivAuthTokens?): Boolean {
        this.tokens = tokens
        return true
    }
}

internal object RefreshingHttpClient : SourceHttpClient by UnusedHttpClient {
    override suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String>) =
        SourceHttpResponse(200, """{"access_token":"fresh","refresh_token":"refresh","expires_in":3600}""")
}
