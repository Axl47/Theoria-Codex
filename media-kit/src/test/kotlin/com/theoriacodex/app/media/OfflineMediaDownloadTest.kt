package com.theoriacodex.app.media

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.theoriacodex.app.viewer.PixivUgoiraClient
import com.theoriacodex.data.repository.InMemorySettingsRepository
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.credentials.PixivAuthTokens
import com.theoriacodex.sources.credentials.SourceCredentialsProvider
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import com.sun.net.httpserver.HttpServer
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.viewer.readRemoteViewerGif
import java.io.File
import java.net.InetSocketAddress
import kotlin.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import com.theoriacodex.domain.testing.FakeRegistry

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class OfflineMediaDownloadTest {
    @get:Rule val folder = TemporaryFolder()
    private val asked = mutableListOf<String>()
    private val answers = ArrayDeque<Pair<Int, ByteArray>>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            asked += exchange.requestURI.path
            val (status, bytes) = answers.removeFirst()
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        start()
    }

    @Before fun allowNetwork() {
        val connectivity = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)
        val unmetered = ShadowNetworkCapabilities.newInstance()
        listOf(NetworkCapabilities.NET_CAPABILITY_INTERNET, NetworkCapabilities.NET_CAPABILITY_NOT_METERED, NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)
            .forEach { shadowOf(unmetered).addCapability(it) }
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, unmetered)
    }

    @After fun stop() = server.stop(0)

    @Test
    fun `a save tries again after the site answers with a server error`() = runBlocking {
        answers += 503 to "busy".toByteArray()
        answers += 200 to PNG

        val saved = save("page.png")

        assertArrayEquals(PNG, saved.readBytes())
        assertEquals(listOf("/page.png", "/page.png"), asked)
    }

    @Test
    fun `a save does not repeat a request the site refused`() = runBlocking {
        answers += 404 to "gone".toByteArray()

        assertTrue(runCatching { save("gone.png") }.isFailure)
        assertEquals(listOf("/gone.png"), asked)
    }

    @Test
    fun `a GIF the Viewer already loaded is saved without downloading it again`() = runBlocking {
        answers += 200 to GIF
        readRemoteViewerGif(RuntimeEnvironment.getApplication(), SourceKey.PIXIV, url("seen.gif"), MutableStateFlow(AdmissionRole.NEXT_SWIPE), hold = {}) { }

        val saved = save("seen.gif")

        assertArrayEquals(GIF, saved.readBytes())
        assertEquals(listOf("/seen.gif"), asked)
    }

    private suspend fun save(path: String): File {
        val media = ImageRef(url = url(path), localPath = null, mime = null)
        val post = Post(
            id = PostId(SourceKey.PIXIV, "1"), preview = media, full = media, media = listOf(media), pageUrl = null, width = null, height = null,
            canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
        )
        return folder.newFile().also { acquisition().acquire(post, media, it) }
    }

    private fun url(path: String) = "http://127.0.0.1:${server.address.port}/$path"

    private fun acquisition() = OfflineMediaAcquisition(
        context = RuntimeEnvironment.getApplication(),
        registry = FakeRegistry(),
        settings = InMemorySettingsRepository(),
        ugoira = PixivUgoiraClient(NoCredentials, NoHttp, archiveDirectory = folder.newFolder()),
        retryDelay = Duration.ZERO,
        copyCachedVideo = { _, _, _ -> false },
    )

    private object NoCredentials : SourceCredentialsProvider {
        override suspend fun getPixivTokens(): PixivAuthTokens? = null
        override suspend fun savePixivTokens(tokens: PixivAuthTokens) = Unit
        override suspend fun clearPixivTokens() = Unit
    }

    private object NoHttp : SourceHttpClient {
        override suspend fun get(url: String, query: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
            error("HTTP is not used")
        override suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
            error("HTTP is not used")
    }

    private companion object {
        val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3)
        val GIF = "GIF89a warm fixture".toByteArray()
    }
}
