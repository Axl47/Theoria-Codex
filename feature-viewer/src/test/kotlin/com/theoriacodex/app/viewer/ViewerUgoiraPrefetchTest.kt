package com.theoriacodex.app.viewer

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkInfo
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.app.viewer.state.ViewerMediaState
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PIXIV_UGOIRA_MIME
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.VideoQuality
import com.theoriacodex.sources.credentials.PixivAuthTokens
import com.theoriacodex.sources.credentials.SourceCredentialsProvider
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkInfo

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerUgoiraPrefetchTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val archiveDownloads = AtomicInteger()

    @Test
    fun `an unmetered ugoira neighbour has its archive cached before it is opened`() = runTest {
        setMetered(false)
        val client = client()

        val result = prefetchViewerMedia(context, ugoiraMedia(), VideoQuality.AUTO, ugoiraClient = client)

        assertEquals(ViewerPrefetchOutcome.WARMED, result.outcome)
        assertEquals(1, archiveDownloads.get())
        client.warmArchive("77")
        assertEquals(1, archiveDownloads.get())
    }

    @Test
    fun `a metered network leaves the archive alone`() = runTest {
        setMetered(true)

        val result = prefetchViewerMedia(context, ugoiraMedia(), VideoQuality.AUTO, ugoiraClient = client())

        assertEquals(ViewerPrefetchOutcome.SKIPPED, result.outcome)
        assertEquals(0, archiveDownloads.get())
    }

    @Test
    fun `on a metered network the poster warm queues for admission and is granted when its neighbour is opened (ADR 0239)`() = runBlocking(Dispatchers.IO) {
        setMetered(true)
        val admission = MediaAdmission(turns = 1, maxSpeculativeInFlight = 1)
        val holding = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val holder = launch { admission.admitted(MutableStateFlow(AdmissionRole.DISTANT_PREFETCH)) { holding.complete(Unit); gate.await() } }
        holding.await()

        val role = MutableStateFlow(AdmissionRole.NEXT_SWIPE)
        val prefetch = async {
            prefetchViewerMedia(context, ugoiraMedia(), VideoQuality.AUTO, ugoiraClient = client(), role = role, admission = admission)
        }
        delay(SETTLE_MS)
        assertFalse(prefetch.isCompleted)

        role.value = AdmissionRole.ACTIVE

        val promoted = withTimeoutOrNull(TIMEOUT_MS) { prefetch.await() }
        gate.complete(Unit)
        assertEquals(ViewerPrefetchOutcome.SKIPPED, promoted?.outcome)
        assertEquals(0, archiveDownloads.get())
        holder.join()
    }

    private fun setMetered(metered: Boolean) {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val type = if (metered) ConnectivityManager.TYPE_MOBILE else ConnectivityManager.TYPE_WIFI
        shadowOf(manager).setActiveNetworkInfo(
            ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, type, 0, true, NetworkInfo.State.CONNECTED),
        )
    }

    private fun ugoiraMedia() = ViewerMediaState(
        key = ViewerMediaKey(PostId(SourceKey.PIXIV, "77"), 0),
        ref = ImageRef(url = null, localPath = null, mime = PIXIV_UGOIRA_MIME),
        kind = ViewerMediaKind.UGOIRA,
        displayLocation = null,
    )

    private fun client() = PixivUgoiraClient(
        credentialsProvider = Credentials,
        httpClient = NoHttp,
        archiveDirectory = temporaryFolder.newFolder(),
        metadataFetcher = { _, _ ->
            TextResponse(
                200,
                """{"ugoira_metadata":{"zip_urls":{"medium":"https://example.test/a.zip"},"frames":[{"file":"0001.jpg","delay":50}]}}""",
            )
        },
        downloadClient = archiveClient { archiveDownloads.incrementAndGet() },
    )

    private fun archiveClient(onRequest: () -> Unit = {}): OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
        onRequest()
        val archive = File.createTempFile("ugoira", ".zip").also(::writeZip)
        val bytes = archive.readBytes().also { archive.delete() }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(bytes.toResponseBody("application/zip".toMediaType())).build()
    }.build()

    private fun writeZip(destination: File) {
        ZipOutputStream(FileOutputStream(destination)).use { zip ->
            zip.putNextEntry(ZipEntry("0001.jpg"))
            zip.write(byteArrayOf(1, 2, 3))
            zip.closeEntry()
        }
    }

    private object Credentials : SourceCredentialsProvider {
        override suspend fun getPixivTokens() = PixivAuthTokens("access", "refresh", Long.MAX_VALUE)
        override suspend fun savePixivTokens(tokens: PixivAuthTokens) = Unit
        override suspend fun clearPixivTokens() = Unit
    }

    private object NoHttp : SourceHttpClient {
        override suspend fun get(url: String, query: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
            error("unused")

        override suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
            error("unused")
    }

    private companion object {
        const val SETTLE_MS = 300L
        const val TIMEOUT_MS = 10_000L
    }
}
